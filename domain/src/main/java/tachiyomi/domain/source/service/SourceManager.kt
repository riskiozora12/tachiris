package tachiyomi.domain.source.service

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.source.model.StubSource

interface SourceManager {

    val sources: Flow<List<Source>>

    suspend fun get(sourceKey: Long): Source?

    suspend fun getOrStub(sourceKey: Long): Source

    // SY -->

    /**
     * The live source if extensions have loaded, else the stub known from the database, without
     * waiting for extension loading. For first render paths (Library) that only need a name and
     * language; callers that need a working source must use [getOrStub].
     */
    fun getOrStubCached(sourceKey: Long): Source = StubSource(id = sourceKey, language = "", name = "")
    // SY <--

    suspend fun getAll(): List<Source>

    suspend fun getOnlineSources(): List<HttpSource>

    // SY -->

    suspend fun getVisibleOnlineSources(): List<HttpSource>

    suspend fun getVisibleSources(): List<Source>
    // SY <--

    suspend fun getStubSources(): List<StubSource>
}
