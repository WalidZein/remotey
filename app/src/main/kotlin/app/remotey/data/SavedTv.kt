package app.remotey.data

import kotlinx.serialization.Serializable

/**
 * A TV the user has used at least once.
 *
 * @param id `brandId:discoveredId`, which survives the TV changing IP address.
 * @param customName set when the user renames the TV, so discovery never overwrites it.
 * @param missingKeys names of the keys this TV turned out not to have, so they stay hidden next time.
 * @param favoriteApps app shortcuts on the remote, in order. Null until the user customises them.
 */
@Serializable
data class SavedTv(
    val id: String,
    val brandId: String,
    val discoveredName: String,
    val host: String,
    val customName: String? = null,
    val model: String? = null,
    val mac: String? = null,
    val lastUsedAt: Long = 0,
    val favoriteApps: List<SavedApp>? = null,
    val missingKeys: Set<String> = emptySet(),
) {
    val name: String get() = customName ?: discoveredName
}

@Serializable
data class SavedApp(val id: String, val name: String, val iconRef: String? = null)
