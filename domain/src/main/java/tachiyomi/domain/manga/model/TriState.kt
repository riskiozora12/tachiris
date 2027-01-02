package tachiyomi.domain.manga.model

import tachiyomi.core.common.preference.TriState
import tachiyomi.core.common.util.system.RustWave5

inline fun applyFilter(filter: TriState, predicate: () -> Boolean): Boolean =
    // SY -->
    RustWave5.triStateApply(filter.name, filter != TriState.DISABLED && predicate()) ?: when (filter) {
        // SY <--
        TriState.DISABLED -> true
        TriState.ENABLED_IS -> predicate()
        TriState.ENABLED_NOT -> !predicate()
    }
