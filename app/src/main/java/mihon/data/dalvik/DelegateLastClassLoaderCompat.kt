package mihon.data.dalvik

import android.os.Build
import dalvik.system.DelegateLastClassLoader
import dalvik.system.PathClassLoader
import java.net.URL
import java.util.Collections
import java.util.Enumeration

@Suppress("FunctionName")
fun DelegateLastClassLoaderCompat(
    dexPath: String,
    librarySearchPath: String?,
    parent: ClassLoader,
): ClassLoader {
    // ART recognizes the built-in loader and maps app images compiled for this app's class loader chain, and before
    // Android 17 a damaged one crashes every launch until the app is updated. ART doesn't recognize the backport.
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN) {
        HostApiFirstDelegateLastClassLoader(dexPath, librarySearchPath, parent)
    } else {
        DelegateLastPathClassLoader(dexPath, librarySearchPath, parent)
    }
}

/**
 * A [PathClassLoader] that looks up classes like [DelegateLastClassLoader]: the boot class loader first, then its own
 * dex path, then the parent.
 */
private class DelegateLastPathClassLoader(
    dexPath: String,
    librarySearchPath: String?,
    parent: ClassLoader,
) : PathClassLoader(dexPath, librarySearchPath, parent) {

    private val bootClassLoader: ClassLoader? = Any::class.java.classLoader

    override fun loadClass(name: String?, resolve: Boolean): Class<*> {
        findLoadedClass(name)?.let { return it }

        // P19-605: host API packages must keep host identity; an extension
        // bundling its own copy would otherwise shadow them.
        if (name != null && HOST_API_PACKAGES.any { name.startsWith(it) }) {
            try {
                return parent.loadClass(name)
            } catch (_: ClassNotFoundException) {}
        }

        if (bootClassLoader != null) {
            try {
                return bootClassLoader.loadClass(name)
            } catch (_: ClassNotFoundException) {}
        }

        val fromSuper = try {
            return findClass(name)
        } catch (e: ClassNotFoundException) {
            e
        }

        return try {
            parent.loadClass(name)
        } catch (_: ClassNotFoundException) {
            throw fromSuper
        }
    }

    override fun getResource(name: String?): URL? {
        return bootClassLoader?.getResource(name)
            ?: findResource(name)
            ?: parent?.getResource(name)
    }

    override fun getResources(name: String?): Enumeration<URL> {
        val resources = buildList {
            bootClassLoader?.getResources(name)?.let { addAll(it.toList()) }
            findResources(name)?.let { addAll(it.toList()) }
            parent?.getResources(name)?.let { addAll(it.toList()) }
        }
        return Collections.enumeration(resources)
    }
}


/** Packages whose class identity must match the host (P19-605). */
private val HOST_API_PACKAGES = listOf(
    "eu.kanade.tachiyomi.source.",
    "exh.source.",
    "tachiyomi.source.",
)

private class HostApiFirstDelegateLastClassLoader(
    dexPath: String,
    librarySearchPath: String?,
    parent: ClassLoader,
) : DelegateLastClassLoader(dexPath, librarySearchPath, parent) {

    override fun loadClass(name: String?, resolve: Boolean): Class<*> {
        if (name != null && HOST_API_PACKAGES.any { name.startsWith(it) }) {
            try {
                return parent.loadClass(name)
            } catch (_: ClassNotFoundException) {}
        }
        return super.loadClass(name, resolve)
    }
}
