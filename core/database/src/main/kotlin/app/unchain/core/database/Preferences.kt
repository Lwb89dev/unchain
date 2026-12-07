package app.unchain.core.database

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.unchain.core.model.AppSettings
import app.unchain.core.model.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

private val Context.preferences by preferencesDataStore(name = "settings")

private val SETTINGS = stringPreferencesKey("settings")
private val ACTIVE_ACCOUNT = stringPreferencesKey("active_account")

private val json = Json {
    ignoreUnknownKeys = true
    // A value written by a newer version falls back to the default instead of wiping everything.
    coerceInputValues = true
    encodeDefaults = true
}

class DataStoreSettingsRepository(context: Context) : SettingsRepository {
    private val store = context.applicationContext.preferences
    private val lock = Mutex()
    private val state = MutableStateFlow(AppSettings())
    override val settings: StateFlow<AppSettings> = state.asStateFlow()

    /** Must complete before settings that affect the network are used. */
    suspend fun load() = lock.withLock {
        val stored = store.data.first()[SETTINGS] ?: return@withLock
        state.value = runCatching { json.decodeFromString(AppSettings.serializer(), stored) }.getOrDefault(AppSettings())
    }

    override suspend fun update(change: (AppSettings) -> AppSettings) = lock.withLock {
        val next = change(state.value)
        store.edit { it[SETTINGS] = json.encodeToString(AppSettings.serializer(), next) }
        state.value = next
    }
}

class DataStoreActiveAccount(context: Context) : ActiveAccountStore {
    private val store = context.applicationContext.preferences

    override suspend fun read(): String? = store.data.first()[ACTIVE_ACCOUNT]

    override suspend fun write(pubkey: String?) {
        store.edit { if (pubkey == null) it.remove(ACTIVE_ACCOUNT) else it[ACTIVE_ACCOUNT] = pubkey }
    }
}
