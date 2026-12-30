package eu.kanade.tachiyomi.network.interceptor

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/**
 * Catches any uncaught exceptions from later in the chain and rethrows as a non-fatal
 * IOException to avoid catastrophic failure.
 *
 * This should be the first interceptor in the client.
 *
 * See https://square.github.io/okhttp/4.x/okhttp/okhttp3/-interceptor/
 */
class UncaughtExceptionInterceptor : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        return try {
            chain.proceed(chain.request())
        } catch (e: Throwable) {
            // P19-602: extension interceptor Errors (linkage, recursion)
            // become a non-fatal IOException like any other failure, except
            // truly fatal JVM errors.
            if (e is kotlinx.coroutines.CancellationException) {
                throw e
            } else if (e is IOException) {
                throw e
            } else if (e is VirtualMachineError && e !is StackOverflowError) {
                throw e
            } else {
                throw IOException(e)
            }
        }
    }
}
