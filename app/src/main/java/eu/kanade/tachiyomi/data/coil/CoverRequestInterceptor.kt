package eu.kanade.tachiyomi.data.coil

import coil3.intercept.Interceptor
import coil3.request.ImageResult
import coil3.request.SuccessResult
import eu.kanade.domain.manga.model.PagePreview
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaCover

/**
 * De-duplicates concurrent requests for the same cover at the same size. Lists like updates show an entry's cover on
 * every row, and requests that start together would each miss the memory cache and decode the cover again, so the
 * waiting ones are served from the memory cache once the first one finishes.
 */
class CoverRequestInterceptor : Interceptor {

    private val concurrentRequests = DeDupeConcurrentRequests<ImageResult> { it is SuccessResult }

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val data = chain.request.data
        if (data !is MangaCover && data !is Manga && data !is PagePreview) return chain.proceed()

        // A preview shown at two sizes is one fetch; key it by identity,
        // not by the requested size.
        val key = if (data is PagePreview) {
            data.cacheKey to null
        } else {
            data to chain.size
        }
        return concurrentRequests.apply(key) { chain.proceed() }
    }
}
