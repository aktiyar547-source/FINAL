package com.middleeastcontainer.ui.components

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import com.middleeastcontainer.data.storage.ImageFileStore
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Renders a stored photo, decoded off the main thread.
 *
 * Reaches the store through a Hilt entry point rather than taking it as a
 * parameter: this is used from a dozen screens, and threading a dependency
 * through every one of them to satisfy an implementation detail — that photos
 * are now content URIs rather than file paths — would be the wrong trade.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface FileImageEntryPoint {
    fun imageFileStore(): ImageFileStore
}

@Composable
fun FileImage(
    absolutePath: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val store = remember(context) { storeFrom(context) }

    val bitmapState = produceState<ImageBitmap?>(initialValue = null, key1 = absolutePath) {
        value = loadBitmap(store, absolutePath)
    }

    val bitmap = bitmapState.value
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = contentDescription,
            modifier = modifier,
            contentScale = ContentScale.Fit,
        )
    }
}

private fun storeFrom(context: Context): ImageFileStore =
    EntryPointAccessors.fromApplication(
        context.applicationContext,
        FileImageEntryPoint::class.java,
    ).imageFileStore()

/** Decodes a downsampled bitmap on the IO dispatcher; null if missing or unreadable. */
private suspend fun loadBitmap(store: ImageFileStore, stored: String?): ImageBitmap? {
    if (stored == null) return null
    return withContext(Dispatchers.IO) {
        runCatching {
            val options = BitmapFactory.Options().apply { inSampleSize = 4 }
            store.openStream(stored)?.use {
                BitmapFactory.decodeStream(it, null, options)?.asImageBitmap()
            }
        }.getOrNull()
    }
}
