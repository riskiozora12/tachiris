package eu.kanade.tachiyomi.ui.reader.model

import java.io.InputStream

class InsertPage(val parent: ReaderPage) : ReaderPage(parent.index, parent.url, parent.imageUrl, parent.musicKey) {

    override var chapter: ReaderChapter = parent.chapter

    // The second half reads through the parent, so a retry or cache
    // eviction that replaces the parent's stream is picked up instead of
    // serving the stream captured when this page was created.
    override var stream: (() -> InputStream)?
        get() = parent.stream
        set(value) {
            parent.stream = value
        }

    init {
        status = State.Ready
    }
}
