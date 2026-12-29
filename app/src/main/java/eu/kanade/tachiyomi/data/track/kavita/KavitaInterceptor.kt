package eu.kanade.tachiyomi.data.track.kavita

import eu.kanade.tachiyomi.BuildConfig
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

class KavitaInterceptor(private val kavita: Kavita) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()
        val apiUrl = kavita.api.getApiFromUrl(originalRequest.url.toString())
        if (kavita.authentications?.getToken(apiUrl) == null) {
            kavita.loadOAuth(apiUrl)
        }
        val jwtToken = kavita.authentications?.getToken(apiUrl)
            ?: throw IOException("Could not log in to the Kavita server at $apiUrl")

        val response = chain.proceed(originalRequest.withAuth(jwtToken))

        // P19-102: an expired/rotated JWT used to 401 forever until the
        // process died. Invalidate it, reload once from the source API key,
        // and retry the request exactly once.
        if (response.code != 401 || originalRequest.body?.isOneShot() == true) {
            return response
        }
        response.close()
        kavita.authentications?.clearToken(apiUrl)
        kavita.loadOAuth(apiUrl)
        val freshToken = kavita.authentications?.getToken(apiUrl)
            ?: throw IOException("Could not log in to the Kavita server at $apiUrl")
        return chain.proceed(originalRequest.withAuth(freshToken))
    }

    private fun Request.withAuth(jwtToken: String): Request = newBuilder()
        .header("Authorization", "Bearer $jwtToken")
        .header("User-Agent", /* SY --> */ "TachiRust v${BuildConfig.VERSION_NAME} (${BuildConfig.APPLICATION_ID})" /* SY <-- */)
        .build()
}
