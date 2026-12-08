package app.unchain.feature.library

import app.unchain.core.model.AppServices
import app.unchain.core.model.MediaItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Removes a file from the device and the library, with what was kept next to it. */
internal suspend fun AppServices.deleteFromDevice(item: MediaItem) {
    storage.delete(item.location)
    library.remove(item.id)
    withContext(Dispatchers.IO) {
        storage.thumbnailFile(item.sha256).delete()
        storage.subtitleDir(item.sha256).deleteRecursively()
    }
}
