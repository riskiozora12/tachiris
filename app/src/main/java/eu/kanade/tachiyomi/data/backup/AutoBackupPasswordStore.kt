package eu.kanade.tachiyomi.data.backup

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * SY-specific file
 *
 * Opt-in password for automatic backups and pre-restore/pre-update
 * snapshots, which otherwise always wrote plain copies next to the user's
 * encrypted manual backup (BK2-05). The password itself is wrapped with an
 * AndroidKeyStore AES-GCM key and kept in a private preferences file that
 * is never included in a backup; only this device can unwrap it. Restoring
 * an automatic backup still asks for the password like any encrypted
 * backup.
 */
object AutoBackupPasswordStore {

    private const val PREFS_NAME = "auto_backup_password"
    private const val KEY_IV = "iv"
    private const val KEY_DATA = "data"
    private const val KEY_ALIAS = "tachirust_auto_backup_password"

    fun isSet(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).contains(KEY_DATA)

    fun set(context: Context, password: CharArray) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val plain = String(password).toByteArray(Charsets.UTF_8)
        try {
            val encrypted = cipher.doFinal(plain)
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putString(KEY_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .putString(KEY_DATA, Base64.encodeToString(encrypted, Base64.NO_WRAP))
                .apply()
        } finally {
            plain.fill(0)
        }
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().apply()
    }

    /** The stored password, or null when unset or no longer unwrappable. */
    fun get(context: Context): CharArray? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val iv = prefs.getString(KEY_IV, null) ?: return null
        val data = prefs.getString(KEY_DATA, null) ?: return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                secretKey(),
                GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)),
            )
            val plain = cipher.doFinal(Base64.decode(data, Base64.NO_WRAP))
            try {
                String(plain, Charsets.UTF_8).toCharArray()
            } finally {
                plain.fill(0)
            }
        } catch (e: Exception) {
            // Key invalidated (lock screen change, restore to a new device):
            // forget the unusable copy instead of failing every auto backup
            logcat(LogPriority.WARN, e) { "Stored auto-backup password cannot be unwrapped; clearing it" }
            clear(context)
            null
        }
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }
}
