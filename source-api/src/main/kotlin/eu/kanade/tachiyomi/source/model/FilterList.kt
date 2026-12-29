package eu.kanade.tachiyomi.source.model

import androidx.compose.runtime.Stable

@Stable
data class FilterList(val list: List<Filter<*>>) : List<Filter<*>> by list {

    constructor(vararg fs: Filter<*>) : this(if (fs.isNotEmpty()) fs.asList() else emptyList())

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FilterList) return false
        return list == other.list
    }

    override fun hashCode(): Int {
        return list.hashCode()
    }
}
