package tachiyomi.core.common.preference

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn

/**
 * Local-copy implementation of PreferenceStore mostly for test and preview purposes
 */
class InMemoryPreferenceStore(
    initialPreferences: Sequence<InMemoryPreference<*>> = sequenceOf(),
) : PreferenceStore {

    // SY -->
    // One shared Preference per key: callers that fetch the same key twice
    // (getSyncSettings/setSyncSettings) must see each other's writes, like
    // the SharedPreferences-backed store.
    private val preferences: MutableMap<String, Preference<*>> =
        initialPreferences.toList().associateBy { it.key() }.toMutableMap()

    @Suppress("UNCHECKED_CAST")
    private fun <T> cached(key: String, defaultValue: T): Preference<T> {
        return preferences.getOrPut(key) { InMemoryPreference(key, null, defaultValue) } as Preference<T>
    }

    override fun getString(key: String, defaultValue: String): Preference<String> = cached(key, defaultValue)

    override fun getLong(key: String, defaultValue: Long): Preference<Long> = cached(key, defaultValue)

    override fun getInt(key: String, defaultValue: Int): Preference<Int> = cached(key, defaultValue)

    override fun getFloat(key: String, defaultValue: Float): Preference<Float> = cached(key, defaultValue)

    override fun getBoolean(key: String, defaultValue: Boolean): Preference<Boolean> = cached(key, defaultValue)

    override fun getStringSet(key: String, defaultValue: Set<String>): Preference<Set<String>> =
        cached(key, defaultValue)

    override fun <T> getObjectFromString(
        key: String,
        defaultValue: T,
        serializer: (T) -> String,
        deserializer: (String) -> T,
    ): Preference<T> = cached(key, defaultValue)

    override fun <T> getObjectFromInt(
        key: String,
        defaultValue: T,
        serializer: (T) -> Int,
        deserializer: (Int) -> T,
    ): Preference<T> = cached(key, defaultValue)

    override fun <T> getObjectSetFromStringSet(
        key: String,
        defaultValue: Set<T>,
        serializer: (T) -> String,
        deserializer: (String) -> T?,
    ): Preference<Set<T>> = cached(key, defaultValue)
    // SY <--

    override fun getAll(): Map<String, *> {
        return preferences.filterValues { it.isSet() }.mapValues { it.value.get() }
    }

    class InMemoryPreference<T>(
        private val key: String,
        private var data: T?,
        private val defaultValue: T,
    ) : Preference<T> {
        override fun key(): String = key

        override fun get(): T = data ?: defaultValue()

        override fun isSet(): Boolean = data != null

        override fun delete() {
            data = null
        }

        override fun defaultValue(): T = defaultValue

        override fun changes(): Flow<T> = flow { data }

        override fun stateIn(scope: CoroutineScope): StateFlow<T> {
            return changes().stateIn(scope, SharingStarted.Eagerly, get())
        }

        override fun set(value: T) {
            data = value
        }
    }
}
