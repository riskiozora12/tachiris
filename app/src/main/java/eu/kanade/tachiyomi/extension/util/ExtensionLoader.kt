package eu.kanade.tachiyomi.extension.util

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import eu.kanade.domain.extension.interactor.TrustExtension
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.util.ExtensionLoader.loadExtension
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import eu.kanade.tachiyomi.util.lang.Hash
import eu.kanade.tachiyomi.util.storage.copyAndSetReadOnlyTo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import mihon.app.di.appGraph
import mihon.data.dalvik.DelegateLastClassLoaderCompat
import mihon.domain.extension.model.ContentWarning
import mihon.domain.extension.model.ExtensionStore
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.source.model.legacyLang
import java.io.File
import java.io.IOException

/**
 * Class that handles the loading of the extensions. Supports two kinds of extensions:
 *
 * 1. Shared extension: This extension is installed to the system with package
 * installer, so other variants of Tachiyomi and its forks can also use this extension.
 *
 * 2. Private extension: This extension is put inside private data directory of the
 * running app, so this extension can only be used by the running app and not shared
 * with other apps.
 *
 * When both kinds of extensions are installed with a same package name, shared
 * extension will be used unless the version codes are different. In that case the
 * one with higher version code will be used.
 */
internal object ExtensionLoader {

    private const val EXTENSION_FEATURE = "tachiyomi.extension"
    private const val METADATA_SOURCE_CLASS = "tachiyomi.extension.class"
    private const val METADATA_SOURCE_FACTORY = "tachiyomi.extension.factory"

    private const val METADATA_NAME = "tachiyomix.name"
    private const val METADATA_EXTENSION_LIB = "tachiyomix.extensionLib"
    private const val METADATA_CONTENT_WARNING = "tachiyomix.contentWarning"

    val SUPPORTED_LIB_VERSIONS = listOf(1.6)

    @Suppress("DEPRECATION")
    private val PACKAGE_FLAGS = PackageManager.GET_CONFIGURATIONS or
        PackageManager.GET_META_DATA or
        PackageManager.GET_SIGNATURES or
        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else 0)

    private const val PRIVATE_EXTENSION_EXTENSION = "ext"

    private const val EXTENSION_LOAD_TIMEOUT_MS = 30_000L

    // SY -->
    private const val EXTENSION_LOAD_CONCURRENCY = 8
    // SY <--

    private fun getPrivateExtensionDir(context: Context) = File(context.filesDir, "exts")

    fun installPrivateExtensionFile(context: Context, file: File, extension: PackageInfo) {
        check(isPackageAnExtension(extension)) { "${extension.packageName} isn't an extension" }
        val currentExtension = getExtensionPackageInfoFromPkgName(context, extension.packageName)

        if (currentExtension != null) {
            check(
                PackageInfoCompat.getLongVersionCode(extension) >=
                    PackageInfoCompat.getLongVersionCode(currentExtension),
            ) { "The installed version is newer, and downgrading isn't allowed" }

            val extensionSignatures = getSignatures(extension)
            check(!extensionSignatures.isNullOrEmpty()) { "The extension isn't signed" }
            check(extensionSignatures.containsAll(getSignatures(currentExtension)!!)) {
                "It isn't signed with the same key as the installed extension"
            }
        }

        val target = File(getPrivateExtensionDir(context), "${extension.packageName}.$PRIVATE_EXTENSION_EXTENSION")
        val staged = File(target.parentFile, "${target.name}.part")
        try {
            file.copyAndSetReadOnlyTo(staged, overwrite = true)
            if (!staged.renameTo(target)) throw IOException("Unable to replace ${target.name}")
        } finally {
            staged.delete()
        }
        if (currentExtension != null) {
            ExtensionInstallReceiver.notifyReplaced(context, extension.packageName)
        } else {
            ExtensionInstallReceiver.notifyAdded(context, extension.packageName)
        }
    }

    fun uninstallPrivateExtension(context: Context, pkgName: String) {
        File(getPrivateExtensionDir(context), "$pkgName.$PRIVATE_EXTENSION_EXTENSION").delete()
    }

    fun getArchivePackageInfo(context: Context, file: File): PackageInfo? {
        return context.packageManager.getPackageArchiveInfo(file.absolutePath, PACKAGE_FLAGS)
    }

    // SY -->

    /** The manifest content warning, or null when the APK declares none. */
    fun archiveContentWarning(packageInfo: PackageInfo): ContentWarning? {
        val metaData = packageInfo.applicationInfo?.metaData ?: return null
        if (!metaData.containsKey(METADATA_CONTENT_WARNING)) return null
        return ContentWarning.fromManifestValue(metaData.getInt(METADATA_CONTENT_WARNING))
    }

    /**
     * Switching a store off only stops its catalog being fetched and shown.
     * It must not revoke signature vouching for extensions that are already
     * installed: the built-in Keiyoushi/Komikku stores are off by default, so
     * filtering them out here mass-marked their installed extensions
     * Untrusted and turned library sources into stubs (O8-01). Removing a
     * store entirely is what revokes its vouching. Both load paths use this
     * so an extension cannot flap between trusted and untrusted.
     */
    internal fun storesThatVouchForInstalledExtensions(
        stores: List<ExtensionStore>,
        @Suppress("UNUSED_PARAMETER") disabledStoreUrls: Set<String>,
    ): List<ExtensionStore> = stores
    // SY <--

    /**
     * Return a list of all the available extensions initialized concurrently.
     *
     * @param context The application context.
     * @param alreadyLoaded Extensions loaded by an earlier call. Any of these whose apk is unchanged
     * and which still passes every check is returned as is, so its sources keep working and its
     * update status survives. Pass nothing to load every extension from scratch.
     */
    suspend fun loadExtensions(
        context: Context,
        alreadyLoaded: Map<String, Extension.Loaded> = emptyMap(),
    ): List<Extension.Installed> {
        val trustExtension = context.appGraph.trustExtension
        val sourcePreferences = context.appGraph.sourcePreferences
        // SY -->
        val stores = storesThatVouchForInstalledExtensions(
            context.appGraph.extensionStoreRepository.getAllAsFlow().first(),
            sourcePreferences.disabledExtensionStores.get(),
        )
        // SY <--
        val enabledContentWarnings = sourcePreferences.enabledContentWarnings.get()
        val applyContentWarningsToInstalled = sourcePreferences.applyContentWarningsToInstalled.get()

        val pkgManager = context.packageManager

        // SY -->
        // Two passes: asking PackageManager for signatures and metadata of
        // every installed package is the expensive part of startup, and
        // almost none of them are extensions. The light pass only needs the
        // feature list to find extensions; the full flags are then fetched
        // per extension, in parallel. A package that vanishes between the
        // passes keeps its light info and surfaces as NotLoaded (unsigned)
        // instead of silently disappearing.
        val lightPkgs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pkgManager.getInstalledPackages(
                PackageManager.PackageInfoFlags.of(PackageManager.GET_CONFIGURATIONS.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            pkgManager.getInstalledPackages(PackageManager.GET_CONFIGURATIONS)
        }
        val sharedExtPkgs = withContext(Dispatchers.IO) {
            val semaphore = Semaphore(EXTENSION_LOAD_CONCURRENCY)
            lightPkgs
                .filter { isPackageAnExtension(it) }
                .map { light ->
                    async {
                        semaphore.withPermit {
                            val full = try {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    pkgManager.getPackageInfo(
                                        light.packageName,
                                        PackageManager.PackageInfoFlags.of(PACKAGE_FLAGS.toLong()),
                                    )
                                } else {
                                    @Suppress("DEPRECATION")
                                    pkgManager.getPackageInfo(light.packageName, PACKAGE_FLAGS)
                                }
                            } catch (e: PackageManager.NameNotFoundException) {
                                light
                            }
                            ExtensionInfo(packageInfo = full, isShared = true)
                        }
                    }
                }
                .awaitAll()
        }.asSequence()
        // SY <--

        val privateExtPkgs = getPrivateExtensionDir(context)
            .listFiles()
            ?.asSequence()
            ?.filter { it.isFile && it.extension == PRIVATE_EXTENSION_EXTENSION }
            ?.mapNotNull {
                // Just in case, since Android 14+ requires them to be read-only
                if (it.canWrite()) {
                    it.setReadOnly()
                }

                val path = it.absolutePath
                pkgManager.getPackageArchiveInfo(path, PACKAGE_FLAGS)
                    ?.also { pkg -> pkg.applicationInfo?.fixBasePaths(path) }
            }
            ?.filter { isPackageAnExtension(it) }
            ?.map { ExtensionInfo(packageInfo = it, isShared = false) }
            ?.toList()
            .orEmpty()
        val privateExtPkgsByName = privateExtPkgs.groupBy { it.packageInfo.packageName }

        val extPkgs = (sharedExtPkgs + privateExtPkgs)
            // Remove duplicates. Shared takes priority than private by default
            .distinctBy { it.packageInfo.packageName }
            // Compare version number
            .mapNotNull { sharedPkg ->
                val privatePkg = privateExtPkgsByName[sharedPkg.packageInfo.packageName]?.singleOrNull()
                selectExtensionPackage(sharedPkg, privatePkg)
            }
            .toList()

        if (extPkgs.isEmpty()) return emptyList()

        // Load each extension concurrently and wait for completion. One
        // extension whose constructor hangs must not hold the gate for
        // every source: it is abandoned (its thread may stay blocked) and
        // reported as failed to load.
        return withContext(Dispatchers.IO) {
            // SY -->
            // Bounded: hundreds of extensions constructing sources at once
            // thrashes a low-end phone; a small pool keeps the same total
            // work without the thread and memory spike.
            val semaphore = Semaphore(EXTENSION_LOAD_CONCURRENCY)
            // SY <--
            extPkgs
                .map { info ->
                    async {
                        semaphore.withPermit {
                            withTimeoutOrNull(EXTENSION_LOAD_TIMEOUT_MS) {
                                loadExtensionCatching(
                                    context = context,
                                    extensionInfo = info,
                                    trustExtension = trustExtension,
                                    stores = stores,
                                    enabledContentWarnings = enabledContentWarnings,
                                    applyContentWarningsToInstalled = applyContentWarningsToInstalled,
                                    alreadyLoaded = alreadyLoaded[info.packageInfo.packageName],
                                )
                            } ?: run {
                                val pkgInfo = info.packageInfo
                                logcat(LogPriority.ERROR) {
                                    "Extension load timed out: ${pkgInfo.packageName}"
                                }
                                val signatures = getSignatures(pkgInfo).orEmpty()
                                Extension.NotLoaded(
                                    name = pkgInfo.packageName,
                                    pkgName = pkgInfo.packageName,
                                    versionName = pkgInfo.versionName.orEmpty(),
                                    versionCode = PackageInfoCompat.getLongVersionCode(pkgInfo),
                                    isShared = info.isShared,
                                    contentWarning = ContentWarning.SAFE,
                                    signatures = signatures,
                                    store = stores.firstOrNull { it.signingKey in signatures },
                                    reason = Extension.NotLoaded.Reason.Failed(
                                        "Loading timed out",
                                        "Extension constructor did not finish within ${EXTENSION_LOAD_TIMEOUT_MS / 1000} seconds",
                                    ),
                                )
                            }
                        }
                    }
                }
                .awaitAll()
        }
    }

    /**
     * Attempts to load an extension from the given package name. It checks if the extension
     * contains the required feature flag before trying to load it.
     */
    suspend fun loadExtensionFromPkgName(context: Context, pkgName: String): Extension.Installed? {
        val extensionPackage = getExtensionInfoFromPkgName(context, pkgName)
        if (extensionPackage == null) {
            logcat(LogPriority.ERROR) { "Extension package is not found ($pkgName)" }
            return null
        }

        val sourcePreferences = context.appGraph.sourcePreferences
        return loadExtensionCatching(
            context = context,
            extensionInfo = extensionPackage,
            trustExtension = context.appGraph.trustExtension,
            // SY -->
            stores = storesThatVouchForInstalledExtensions(
                context.appGraph.extensionStoreRepository.getAll(),
                sourcePreferences.disabledExtensionStores.get(),
            ),
            // SY <--
            enabledContentWarnings = sourcePreferences.enabledContentWarnings.get(),
            applyContentWarningsToInstalled = sourcePreferences.applyContentWarningsToInstalled.get(),
        )
    }

    fun getExtensionPackageInfoFromPkgName(context: Context, pkgName: String): PackageInfo? {
        return getExtensionInfoFromPkgName(context, pkgName)?.packageInfo
    }

    private fun getExtensionInfoFromPkgName(context: Context, pkgName: String): ExtensionInfo? {
        val privateExtensionFile = File(getPrivateExtensionDir(context), "$pkgName.$PRIVATE_EXTENSION_EXTENSION")
        val privatePkg = if (privateExtensionFile.isFile) {
            context.packageManager.getPackageArchiveInfo(privateExtensionFile.absolutePath, PACKAGE_FLAGS)
                ?.takeIf { isPackageAnExtension(it) }
                ?.let {
                    it.applicationInfo?.fixBasePaths(privateExtensionFile.absolutePath)
                    ExtensionInfo(
                        packageInfo = it,
                        isShared = false,
                    )
                }
        } else {
            null
        }

        val sharedPkg = try {
            context.packageManager.getPackageInfo(pkgName, PACKAGE_FLAGS)
                .takeIf { isPackageAnExtension(it) }
                ?.let {
                    ExtensionInfo(
                        packageInfo = it,
                        isShared = true,
                    )
                }
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }

        return selectExtensionPackage(sharedPkg, privatePkg)
    }

    /**
     * [loadExtension] reports the failures it knows how to name, but an apk can be malformed in
     * ways it doesn't check for. Keep anything unforeseen to the extension that caused it instead of
     * letting it take down the load of every other extension.
     */
    private suspend fun loadExtensionCatching(
        context: Context,
        extensionInfo: ExtensionInfo,
        trustExtension: TrustExtension,
        stores: List<ExtensionStore>,
        enabledContentWarnings: Set<ContentWarning>,
        applyContentWarningsToInstalled: Boolean,
        alreadyLoaded: Extension.Loaded? = null,
    ): Extension.Installed {
        return try {
            loadExtension(
                context = context,
                extensionInfo = extensionInfo,
                trustExtension = trustExtension,
                stores = stores,
                enabledContentWarnings = enabledContentWarnings,
                applyContentWarningsToInstalled = applyContentWarningsToInstalled,
                alreadyLoaded = alreadyLoaded,
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            val pkgInfo = extensionInfo.packageInfo
            logcat(LogPriority.ERROR, e) { "Extension load error: ${pkgInfo.packageName}" }
            val signatures = getSignatures(pkgInfo).orEmpty()
            Extension.NotLoaded(
                name = pkgInfo.packageName,
                pkgName = pkgInfo.packageName,
                versionName = pkgInfo.versionName.orEmpty(),
                versionCode = PackageInfoCompat.getLongVersionCode(pkgInfo),
                isShared = extensionInfo.isShared,
                contentWarning = /* SY --> */ ContentWarning.MIXED /* SY <-- */,
                signatures = signatures,
                store = stores.firstOrNull { it.signingKey in signatures },
                reason = Extension.NotLoaded.Reason.Failed(e.rootMessage, e.stackTraceToString()),
            )
        }
    }

    /**
     * Loads an extension
     *
     * @param context The application context.
     * @param extensionInfo The extension to load.
     */
    private suspend fun loadExtension(
        context: Context,
        extensionInfo: ExtensionInfo,
        trustExtension: TrustExtension,
        stores: List<ExtensionStore>,
        enabledContentWarnings: Set<ContentWarning>,
        applyContentWarningsToInstalled: Boolean,
        alreadyLoaded: Extension.Loaded? = null,
    ): Extension.Installed {
        val pkgInfo = extensionInfo.packageInfo
        val appInfo = pkgInfo.applicationInfo
        val metaData = appInfo?.metaData
        val pkgName = pkgInfo.packageName

        val extName = metaData?.getString(METADATA_NAME) ?: pkgName
        val versionName = pkgInfo.versionName
        val versionCode = PackageInfoCompat.getLongVersionCode(pkgInfo)
        val signatures = getSignatures(pkgInfo).orEmpty()
        val store = stores.firstOrNull { it.signingKey in signatures }
        // SY -->
        val contentWarning = ContentWarning.fromManifestValue(
            metaData?.takeIf { it.containsKey(METADATA_CONTENT_WARNING) }
                ?.getInt(METADATA_CONTENT_WARNING),
        )
        // SY <--

        fun notLoaded(
            reason: Extension.NotLoaded.Reason,
            libVersion: Double? = null,
        ) = Extension.NotLoaded(
            name = extName,
            pkgName = pkgName,
            versionName = versionName.orEmpty(),
            versionCode = versionCode,
            isShared = extensionInfo.isShared,
            contentWarning = contentWarning,
            signatures = signatures,
            store = store,
            libVersion = libVersion,
            reason = reason,
        )

        if (appInfo == null || metaData == null) {
            logcat(LogPriority.WARN) { "Missing application info for extension $extName" }
            return notLoaded(Extension.NotLoaded.Reason.Malformed)
        }

        if (versionName.isNullOrEmpty()) {
            logcat(LogPriority.WARN) { "Missing versionName for extension $extName" }
            return notLoaded(Extension.NotLoaded.Reason.Malformed)
        }

        // Validate lib version
        val libVersion = metaData.getFloat(METADATA_EXTENSION_LIB)
            .takeUnless { it == 0.0f }
            ?.toString()
            ?.toDouble()
        if (libVersion == null || libVersion !in SUPPORTED_LIB_VERSIONS) {
            logcat(LogPriority.WARN) {
                "Lib version is $libVersion, while only version(s) ${SUPPORTED_LIB_VERSIONS.joinToString()} are supported"
            }
            return notLoaded(Extension.NotLoaded.Reason.UnsupportedLibVersion, libVersion)
        }

        if (signatures.isEmpty()) {
            logcat(LogPriority.WARN) { "Package $pkgName isn't signed" }
            return notLoaded(Extension.NotLoaded.Reason.Unsigned, libVersion)
        } else if (!trustExtension.isTrusted(pkgInfo, signatures, stores)) {
            logcat(LogPriority.WARN) { "Extension $pkgName isn't trusted" }
            return notLoaded(Extension.NotLoaded.Reason.Untrusted(signatures.last()), libVersion)
        }

        if (applyContentWarningsToInstalled && contentWarning !in enabledContentWarnings) {
            logcat(LogPriority.WARN) { "Extension $pkgName with $contentWarning not allowed" }
            return notLoaded(Extension.NotLoaded.Reason.Filtered, libVersion)
        }

        // Everything above is cheap to check again, everything below isn't. Nothing about this apk
        // changed and it still passes, so keep the sources that are already registered for it.
        if (alreadyLoaded != null &&
            alreadyLoaded.versionCode == versionCode &&
            alreadyLoaded.isShared == extensionInfo.isShared
        ) {
            return alreadyLoaded.copy(store = store)
        }

        val classLoader = try {
            DelegateLastClassLoaderCompat(appInfo.sourceDir, null, context.classLoader)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Extension load error: $extName ($pkgName)" }
            return notLoaded(Extension.NotLoaded.Reason.Failed(e.rootMessage, e.stackTraceToString()), libVersion)
        }

        val sourceClasses = metaData.getString(METADATA_SOURCE_CLASS)
        if (sourceClasses.isNullOrBlank()) {
            logcat(LogPriority.WARN) { "Missing source class for extension $extName" }
            return notLoaded(Extension.NotLoaded.Reason.Malformed, libVersion)
        }

        val sources = sourceClasses
            .split(";")
            .map {
                val sourceClass = it.trim()
                if (sourceClass.startsWith(".")) {
                    pkgInfo.packageName + sourceClass
                } else {
                    sourceClass
                }
            }
            // P22-API-D2: same class listed twice = two instances, same id.
            .distinct()
            .flatMap {
                try {
                    when (val obj = Class.forName(it, false, classLoader).getDeclaredConstructor().newInstance()) {
                        is Source -> listOf(obj)
                        is SourceFactory -> obj.createSources()
                        else -> {
                            // P19-605: name the real cause when the object
                            // implements a same-named Source from another
                            // classloader (bundled host API copy).
                            val shadowed = generateSequence(obj.javaClass as Class<*>?) { it.superclass }
                                .flatMap { it.interfaces.asSequence() }
                                .any { it.name == Source::class.java.name && it !== Source::class.java }
                            throw Exception(
                                if (shadowed) {
                                    "Extension bundles its own copy of the host source API " +
                                        "(${obj.javaClass}); it cannot be loaded"
                                } else {
                                    "Unknown source class type: ${obj.javaClass}"
                                },
                            )
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    logcat(LogPriority.ERROR, e) { "Extension load error: $extName ($it)" }
                    return notLoaded(
                        Extension.NotLoaded.Reason.Failed(e.rootMessage, e.stackTraceToString()),
                        libVersion,
                    )
                }
            }

        // P19-607: zero sources is a failed extension, not a Loaded one
        // that silently provides nothing.
        if (sources.isEmpty()) {
            logcat(LogPriority.WARN) { "Extension $extName ($pkgName) produced no sources" }
            return notLoaded(
                Extension.NotLoaded.Reason.Failed("Extension produced no sources", ""),
                libVersion,
            )
        }

        val langs = sources.map { it.legacyLang }.toSet()
        val lang = when (langs.size) {
            0 -> ""
            1 -> langs.first()
            else -> "all"
        }

        return Extension.Loaded(
            name = extName,
            pkgName = pkgName,
            versionName = versionName,
            versionCode = versionCode,
            libVersion = libVersion,
            lang = lang,
            contentWarning = contentWarning,
            sources = sources.distinctBy { it.id },
            pkgFactory = metaData.getString(METADATA_SOURCE_FACTORY),
            isShared = extensionInfo.isShared,
            signatures = signatures,
            store = store,
        )
    }

    /**
     * Choose which extension package to use based on version code
     *
     * @param shared extension installed to system
     * @param private extension installed to data directory
     */
    private fun selectExtensionPackage(shared: ExtensionInfo?, private: ExtensionInfo?): ExtensionInfo? {
        when {
            private == null && shared != null -> return shared
            shared == null && private != null -> return private
            shared == null && private == null -> return null
        }

        return if (PackageInfoCompat.getLongVersionCode(shared!!.packageInfo) >=
            PackageInfoCompat.getLongVersionCode(private!!.packageInfo)
        ) {
            shared
        } else {
            private
        }
    }

    /**
     * Returns true if the given package is an extension.
     *
     * @param pkgInfo The package info of the application.
     */
    private fun isPackageAnExtension(pkgInfo: PackageInfo): Boolean {
        return pkgInfo.reqFeatures.orEmpty().any { it.name == EXTENSION_FEATURE }
    }

    /**
     * Returns the signatures of the package or null if it's not signed.
     *
     * @param pkgInfo The package info of the application.
     * @return List SHA256 digest of the signatures
     */
    // P26-603: SHA-256 of every extension's cert on every pref toggle is waste;
    // cache per package+version+update-time.
    private val signatureCache = java.util.concurrent.ConcurrentHashMap<String, List<String>>()

    fun getSignatures(pkgInfo: PackageInfo): List<String>? {
        val cacheKey = pkgInfo.packageName + ":" +
            androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(pkgInfo) + ":" + pkgInfo.lastUpdateTime
        signatureCache[cacheKey]?.let { return it }
        val result = computeSignatures(pkgInfo)
        if (result != null) signatureCache[cacheKey] = result
        return result
    }

    private fun computeSignatures(pkgInfo: PackageInfo): List<String>? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = pkgInfo.signingInfo
            when {
                signingInfo == null -> null
                signingInfo.hasMultipleSigners() -> signingInfo.apkContentsSigners
                else -> signingInfo.signingCertificateHistory
            }
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.signatures
        }
            ?.map { Hash.sha256(it.toByteArray()) }
            ?.toList()
    }

    /**
     * On Android 13+ the ApplicationInfo generated by getPackageArchiveInfo doesn't
     * have sourceDir which breaks assets loading (used for getting icon here).
     */
    private fun ApplicationInfo.fixBasePaths(apkPath: String) {
        if (sourceDir == null) {
            sourceDir = apkPath
        }
        if (publicSourceDir == null) {
            publicSourceDir = apkPath
        }
    }

    private data class ExtensionInfo(
        val packageInfo: PackageInfo,
        val isShared: Boolean,
    )
}

/**
 * The message of the deepest cause, which is the one that actually says what went wrong.
 */
private val Throwable.rootMessage: String
    get() {
        val root = generateSequence(this) { it.cause }.last()
        return listOfNotNull(root::class.simpleName, root.message).joinToString(": ")
    }
