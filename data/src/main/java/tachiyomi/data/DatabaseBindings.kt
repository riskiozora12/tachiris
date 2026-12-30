package tachiyomi.data

import android.app.ActivityManager
import android.content.Context
import androidx.core.content.getSystemService
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteConcurrencyModel.MultipleReadersSingleWriter
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteConfigurableDriver
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteConfiguration
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteConnectionFactory
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteDatabaseType
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteDriver
import com.eygraber.sqldelight.androidx.driver.FileProvider
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.util.storage.CbzCrypto
import mihon.data.database.DatabaseRepositoryImpl
import net.zetetic.database.sqlcipher.driver.SQLCipherDriver

@ContributesTo(AppScope::class)
@BindingContainer
object DatabaseBindings {

    // SY -->
    @Provides
    @SingleIn(AppScope::class)
    fun providesSqlDriver(
        context: Context,
        securityPreferences: SecurityPreferences,
        cbzCrypto: CbzCrypto,
        databaseRepository: DatabaseRepositoryImpl,
    ): SqlDriver {
        val isLowRam = context.getSystemService<ActivityManager>()?.isLowRamDevice == true
        val configuration = AndroidxSqliteConfiguration(
            isForeignKeyConstraintsEnabled = true,
            concurrencyModel = MultipleReadersSingleWriter(isWal = true, walCount = if (isLowRam) 1 else 4),
        )
        // Runs before the driver compares the schema version, and onOpen once the schema is ready
        val onConfigure: suspend AndroidxSqliteConfigurableDriver.() -> Unit = {
            val version = executePragmaQuery("user_version", { QueryResult.Value(it.apply { next() }.getLong(0)) })
            databaseRepository.isMigrating.value = version in 1..<Database.Schema.version
        }
        val onOpen: suspend SqlDriver.() -> Unit = {
            databaseRepository.isMigrating.value = false
            databaseRepository.isOpen.value = true
        }
        // Toggling encryption used to just point at the other (empty)
        // file, so the library looked wiped. Migrate the live database
        // across with sqlcipher_export before opening either side; the
        // source is renamed aside as a backup, never deleted. On failure
        // the preference is reverted so the app opens the real data.
        runCatching {
            migrateDatabaseEncryption(context, securityPreferences, cbzCrypto)
        }
        if (securityPreferences.encryptDatabase.get()) {
            System.loadLibrary("sqlcipher")
            val sqlPassword = runCatching { cbzCrypto.getDecryptedPasswordSql() }.getOrNull()
            if (sqlPassword == null) {
                // Keystore key lost: the encrypted database cannot be
                // opened by anyone. Archive it aside (never delete), turn
                // encryption off, and open the plain database instead of
                // crash-looping on every launch.
                val stamp = System.currentTimeMillis()
                listOf("", "-wal", "-shm", "-journal").forEach { suffix ->
                    val file = context.getDatabasePath(CbzCrypto.DATABASE_NAME + suffix)
                    if (file.exists()) {
                        file.renameTo(
                            java.io.File(file.parentFile, file.name + ".keylost-" + stamp),
                        )
                    }
                }
                securityPreferences.sqlPassword.set("")
                securityPreferences.encryptDatabase.set(false)
            } else {
                return AndroidxSqliteDriver(
                    connectionFactory = busyTimeoutConnectionFactory(
                        SQLCipherDriver(
                            sqlPassword,
                            null,
                            null,
                        ),
                    ),
                    databaseType = AndroidxSqliteDatabaseType.FileProvider(context, CbzCrypto.DATABASE_NAME),
                    schema = Database.Schema,
                    configuration = configuration,
                    onConfigure = onConfigure,
                    onOpen = onOpen,
                )
            }
        }
        return AndroidxSqliteDriver(
            connectionFactory = busyTimeoutConnectionFactory(BundledSQLiteDriver()),
            databaseType = AndroidxSqliteDatabaseType.FileProvider(context, "tachiyomi.db"),
            schema = Database.Schema,
            configuration = configuration,
            onConfigure = onConfigure,
            onOpen = onOpen,
        )
    }

    private fun migrateDatabaseEncryption(
        context: Context,
        securityPreferences: SecurityPreferences,
        cbzCrypto: CbzCrypto,
    ) {
        val encrypt = securityPreferences.encryptDatabase.get()
        val plain = context.getDatabasePath("tachiyomi.db")
        val encrypted = context.getDatabasePath(CbzCrypto.DATABASE_NAME)
        val source = if (encrypt) plain else encrypted
        val target = if (encrypt) encrypted else plain
        if (!source.exists() || source.length() == 0L) return
        // Steady state: the active file is the newest. Only migrate when
        // the other side holds the newer (live) data.
        if (target.exists() && target.length() > 0L &&
            target.lastModified() >= source.lastModified()
        ) {
            return
        }
        // Inside runCatching: a load failure must revert the preference,
        // not crash-loop on the unguarded loadLibrary in providesSqlDriver.
        if (runCatching { System.loadLibrary("sqlcipher") }.isFailure) {
            securityPreferences.encryptDatabase.set(!encrypt)
            return
        }
        val password = runCatching { cbzCrypto.getDecryptedPasswordSql() }.getOrNull()
        if (password == null) {
            if (encrypt) securityPreferences.encryptDatabase.set(false)
            return
        }
        val tmp = java.io.File(target.parentFile, target.name + ".migrating")
        tmp.delete()
        val passwordText = String(password, Charsets.UTF_8).replace("'", "''")
        val tmpPath = tmp.absolutePath.replace("'", "''")
        val ok = runCatching {
            val driver = SQLCipherDriver(if (encrypt) null else password, null, null)
            driver.open(source.absolutePath).use { connection ->
                connection.execSQL("PRAGMA wal_checkpoint(TRUNCATE)")
                val key = if (encrypt) "'$passwordText'" else "''"
                connection.execSQL("ATTACH DATABASE '$tmpPath' AS migrated KEY $key")
                try {
                    connection.prepare("SELECT sqlcipher_export('migrated')").use { statement ->
                        statement.step()
                    }
                    connection.execSQL("PRAGMA migrated.user_version = " + readUserVersion(connection))
                } finally {
                    connection.execSQL("DETACH DATABASE migrated")
                }
            }
            tmp.exists() && tmp.length() > 0L
        }.getOrDefault(false)
        if (!ok) {
            tmp.delete()
            securityPreferences.encryptDatabase.set(!encrypt)
            return
        }
        val stamp = System.currentTimeMillis()
        val archived = mutableListOf<Pair<java.io.File, java.io.File>>()
        listOf("", "-wal", "-shm", "-journal").forEach { suffix ->
            listOf(target, source).forEach { file ->
                val old = java.io.File(file.parentFile, file.name + suffix)
                if (old.exists()) {
                    val aside = java.io.File(old.parentFile, old.name + ".pre-migration-" + stamp)
                    if (old.renameTo(aside)) archived += aside to old
                }
            }
        }
        if (!tmp.renameTo(target)) {
            // Never leave the active side missing: put the archived files
            // back and revert, or opening creates an empty database and the
            // library looks wiped (BUG-DB-001).
            archived.forEach { (aside, old) -> aside.renameTo(old) }
            tmp.delete()
            securityPreferences.encryptDatabase.set(!encrypt)
        }
    }

    private fun readUserVersion(connection: SQLiteConnection): Long =
        connection.prepare("PRAGMA user_version").use { statement ->
            if (statement.step()) statement.getLong(0) else 0L
        }

    private fun busyTimeoutConnectionFactory(sqliteDriver: SQLiteDriver) = object : AndroidxSqliteConnectionFactory {
        override val driver: SQLiteDriver = sqliteDriver

        override fun createConnection(name: String): SQLiteConnection {
            return driver.open(name).apply {
                execSQL("PRAGMA busy_timeout = 3000")
            }
        }
    }
    // SY <--

    @Provides
    @SingleIn(AppScope::class)
    fun providesDatabase(driver: SqlDriver): Database {
        return Database(
            driver = driver,
            historyAdapter = History.Adapter(
                read_atAdapter = InstantColumnAdapter,
            ),
            mangaAdapter = Manga.Adapter(
                remote_genreAdapter = StringListColumnAdapter,
                remote_statusAdapter = MangaStatusColumnAdapter,
                remote_update_strategyAdapter = UpdateStrategyColumnAdapter,
                remote_memoAdapter = MemoColumnAdapter,
                remote_alt_titlesAdapter = StringListColumnAdapter,
                remote_content_ratingAdapter = ContentRatingColumnAdapter,
                remote_ratingAdapter = MangaRatingColumnAdapter,
                remote_external_linksAdapter = ExternalLinksColumnAdapter,
                remote_extra_infoAdapter = ExtraInfoColumnAdapter,
                remote_trackersAdapter = MangaTrackersColumnAdapter,
                remote_statsAdapter = MangaStatsColumnAdapter,
                user_favorite_atAdapter = InstantColumnAdapter,
                // SY -->
                user_genreAdapter = StringListColumnAdapter,
                // SY <--
                state_chapter_last_updateAdapter = InstantColumnAdapter,
                state_chapter_next_updateAdapter = InstantColumnAdapter,
                state_cover_last_modifiedAdapter = InstantColumnAdapter,
            ),
            chapterAdapter = Chapter.Adapter(
                remote_scanlatorsAdapter = StringListColumnAdapter,
                remote_unlock_atAdapter = InstantColumnAdapter,
                remote_thumbnailAdapter = ChapterThumbnailColumnAdapter,
                remote_statsAdapter = ChapterStatsColumnAdapter,
                remote_date_uploadAdapter = InstantColumnAdapter,
                remote_memoAdapter = MemoColumnAdapter,
                user_last_page_readAdapter = IntColumnAdapter,
                state_date_fetchAdapter = InstantColumnAdapter,
            ),
            manga_trackAdapter = Manga_track.Adapter(
                start_dateAdapter = InstantColumnAdapter,
                finish_dateAdapter = InstantColumnAdapter,
            ),
        )
    }
}
