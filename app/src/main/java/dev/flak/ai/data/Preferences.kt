package dev.flak.ai.data

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.map

private val Context.store by preferencesDataStore("settings")

@Singleton
class Preferences @Inject constructor(@ApplicationContext private val context: Context) {
    val values =
        context.store.data.map { p ->
            p.asMap().mapKeys { it.key.name }.mapValues { it.value.toString() }
        }

    suspend fun update(key: String, transform: (String?) -> String) {
        context.store.edit { values ->
            val preference = stringPreferencesKey(key)
            values[preference] = transform(values[preference])
        }
    }

    suspend fun set(key: String, value: String) {
        context.store.edit { it[stringPreferencesKey(key)] = value }
    }

    /** Removes every key starting with one of [prefixes]; returns how many were removed. */
    suspend fun removeWithPrefix(vararg prefixes: String): Int {
        var removed = 0
        context.store.edit { values ->
            values.asMap().keys.filter { k -> prefixes.any { k.name.startsWith(it) } }.forEach {
                values.remove(it)
                removed++
            }
        }
        return removed
    }
}
