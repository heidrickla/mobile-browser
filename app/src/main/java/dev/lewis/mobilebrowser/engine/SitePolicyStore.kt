package dev.lewis.mobilebrowser.engine

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.policyDataStore by preferencesDataStore(name = "site_policies")

/**
 * Persists the per-origin [JsPolicy] map.
 *
 * Backed by Preferences DataStore with one entry per origin, so a site the user
 * has never visited costs nothing and lookups stay O(1).
 */
class SitePolicyStore(private val context: Context) {

    val policies: Flow<Map<Origin, JsPolicy>> =
        context.policyDataStore.data.map { prefs ->
            prefs.asMap().mapNotNull { (key, value) ->
                val policy = runCatching { JsPolicy.valueOf(value as String) }.getOrNull()
                    ?: return@mapNotNull null
                Origin(key.name) to policy
            }.toMap()
        }

    suspend fun set(origin: Origin, policy: JsPolicy) {
        context.policyDataStore.edit { prefs ->
            prefs[stringPreferencesKey(origin.value)] = policy.name
        }
    }

    suspend fun clear(origin: Origin) {
        context.policyDataStore.edit { prefs ->
            prefs.remove(stringPreferencesKey(origin.value))
        }
    }
}
