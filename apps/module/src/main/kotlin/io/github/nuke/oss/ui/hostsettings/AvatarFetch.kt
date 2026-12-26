package io.github.nuke.oss.ui.hostsettings

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.github.nuke.oss.app.shared.data.downloadImage

// Run off the main thread. A failed download or decode leaves the contact's initial visible.
internal fun fetchAvatar(url: String): ImageBitmap? {
    val bytes = downloadImage(url) ?: return null
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
}
