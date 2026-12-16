package app.remotey.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import app.remotey.core.Credentials
import app.remotey.core.DiscoveredTv
import app.remotey.core.RemoteKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** The TVs the user has used, and the pairing credentials for each. */
class TvRepository(private val store: DataStore<Preferences>) {

    /** Most recently used first. */
    val tvs: Flow<List<SavedTv>> = store.data.map(::read).distinctUntilChanged()

    suspend fun get(id: String): SavedTv? = tvs.first().find { it.id == id }

    /** Remembers [tv] as the one in use. Keeps the name and shortcuts the user already chose. */
    suspend fun markUsed(tv: DiscoveredTv, now: Long): SavedTv {
        val id = tv.savedId
        var saved: SavedTv? = null
        edit { current ->
            val updated = (current.find { it.id == id } ?: tv.toSavedTv()).refreshedFrom(tv).copy(lastUsedAt = now)
            saved = updated
            current.filterNot { it.id == id } + updated
        }
        return checkNotNull(saved)
    }

    suspend fun markUsed(id: String, now: Long) = update(id) { it.copy(lastUsedAt = now) }

    /** Follows a saved TV to its new address or name. TVs the user never chose are ignored. */
    suspend fun refresh(tv: DiscoveredTv) = update(tv.savedId) { it.refreshedFrom(tv) }

    suspend fun rename(id: String, name: String) =
        update(id) { it.copy(customName = name.trim().ifEmpty { null }) }

    /** Changes the app shortcuts in one step, so quick changes after each other all count. */
    suspend fun updateFavoriteApps(id: String, change: (List<SavedApp>?) -> List<SavedApp>) =
        update(id) { it.copy(favoriteApps = change(it.favoriteApps)) }

    suspend fun setMissingKeys(id: String, keys: Set<RemoteKey>) =
        update(id) { tv -> tv.copy(missingKeys = keys.mapTo(mutableSetOf()) { it.name }) }

    /** Forgets the TV and its pairing. */
    suspend fun forget(id: String) {
        store.edit { preferences ->
            preferences[TVS] = encode(read(preferences).filterNot { it.id == id })
            preferences.removeCredentials(id)
        }
    }

    /** Forgets only the pairing, so the next connection starts by pairing again. */
    suspend fun unpair(id: String) {
        store.edit { it.removeCredentials(id) }
    }

    private fun MutablePreferences.removeCredentials(id: String) =
        asMap().keys.filter { it.name.startsWith(credentialPrefix(id)) }.forEach { remove(it) }

    fun credentials(id: String): Credentials = object : Credentials {
        override suspend fun get(name: String): String? = store.data.first()[key(name)]

        override suspend fun set(name: String, value: String?) {
            store.edit { if (value == null) it.remove(key(name)) else it[key(name)] = value }
        }

        private fun key(name: String) = stringPreferencesKey(credentialPrefix(id) + name)
    }

    private suspend fun update(id: String, change: (SavedTv) -> SavedTv) =
        edit { current -> current.map { if (it.id == id) change(it) else it } }

    private suspend fun edit(change: (List<SavedTv>) -> List<SavedTv>) {
        store.edit { it[TVS] = encode(change(read(it))) }
    }

    private fun read(preferences: Preferences): List<SavedTv> = try {
        preferences[TVS]?.let { json.decodeFromString<List<SavedTv>>(it) }.orEmpty()
            .sortedByDescending { it.lastUsedAt }
    } catch (_: SerializationException) {
        emptyList() // Damaged data should cost the user a re-pair, not a crash on every launch.
    }

    private fun encode(tvs: List<SavedTv>) = json.encodeToString(tvs)

    private companion object {
        val TVS = stringPreferencesKey("tvs")
        val json = Json { ignoreUnknownKeys = true }
        fun credentialPrefix(id: String) = "credential/$id/"
    }
}

val DiscoveredTv.savedId: String get() = "$brandId:$id"

private fun DiscoveredTv.toSavedTv() =
    SavedTv(id = savedId, brandId = brandId, discoveredName = name, host = host, model = model, mac = mac)

private fun SavedTv.refreshedFrom(tv: DiscoveredTv) =
    copy(discoveredName = tv.name, host = tv.host, model = tv.model ?: model, mac = tv.mac ?: mac)
