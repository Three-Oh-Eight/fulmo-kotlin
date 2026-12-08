package io.fulmo.analytics

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Persists the event queue (contract section 8.1). */
internal interface QueueStore {
    suspend fun load(): QueueState

    suspend fun save(state: QueueState)
}

/** Persists the install id `tid` (contract section 6.3). */
internal interface InstallIdStore {
    suspend fun read(): String?

    suspend fun write(tid: String)

    suspend fun clear()
}

/** JSON file in `noBackupFilesDir`, replaced atomically on every save. */
internal class FileQueueStore(
    private val file: File,
    private val ioDispatcher: CoroutineDispatcher,
    private val logger: FulmoLogger,
) : QueueStore {
    override suspend fun load(): QueueState =
        withContext(ioDispatcher) {
            if (!file.exists()) return@withContext QueueState()
            try {
                WireJson.decodeFromString(QueueState.serializer(), file.readText())
            } catch (e: IOException) {
                logger.warn("Fulmo: queue unreadable, starting empty", e)
                QueueState()
            } catch (e: IllegalArgumentException) {
                logger.warn("Fulmo: queue corrupt, starting empty", e)
                QueueState()
            }
        }

    override suspend fun save(state: QueueState) {
        withContext(ioDispatcher) {
            val dir = file.parentFile ?: return@withContext
            dir.mkdirs()
            val tmp = File(dir, "${file.name}.tmp")
            tmp.writeText(WireJson.encodeToString(QueueState.serializer(), state))
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }
}

/** Preferences DataStore in `noBackupFilesDir`, so the install id is never backed up. */
internal class DataStoreInstallIdStore(file: File, scope: CoroutineScope) : InstallIdStore {
    private val store: DataStore<Preferences> =
        PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
    private val key = stringPreferencesKey("tid")

    override suspend fun read(): String? = store.data.first()[key]

    override suspend fun write(tid: String) {
        store.edit { it[key] = tid }
    }

    override suspend fun clear() {
        store.edit { it.remove(key) }
    }
}
