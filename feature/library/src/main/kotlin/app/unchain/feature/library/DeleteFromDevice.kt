package app.unchain.feature.library

import app.unchain.core.model.AppServices
import app.unchain.core.model.MediaItem
import app.unchain.core.common.ErrorCode
import app.unchain.core.common.UnchainException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Removes a file from the device and the library, with what was kept next to it. */
internal suspend fun AppServices.deleteFromDevice(item: MediaItem) {
    if (!storage.delete(item.location)) {
        throw UnchainException(ErrorCode.UNKNOWN, "Could not delete the file from this device")
    }
    library.remove(item.id)
    withContext(Dispatchers.IO) {
        storage.thumbnailFile(item.sha256).delete()
        storage.subtitleDir(item.sha256).deleteRecursively()
    }
}
