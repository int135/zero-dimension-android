package com.example.write.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.util.AtomicFile
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

private const val COVER_MAX_SIDE = 2048
// AtomicFile requires caller-side exclusion; paging may load a cover during replacement.
private val coverIoLock = Mutex()

// One optional, app-private image per immutable creative copy id. The image is the
// only copied material. No text, chapter, active selection, or synopsis is written.
private fun coverFile(context: Context, copy: String): File =
    File(File(context.filesDir, "bookshelf-covers"), "cover_" + Uri.encode(copy) + ".png")

internal suspend fun saveBookshelfCover(context: Context, copy: String, uri: Uri) =
    withContext(Dispatchers.IO) {
        val bitmap = if (Build.VERSION.SDK_INT >= 28) decodeModernCover(context, uri)
            else decodeLegacyCover(context, uri)
        try {
            // The incoming read grant is only needed until import finishes. Retain the
            // bounded, decoded image, not a provider path or global storage permission.
            val file = coverFile(context, copy)
            val parent = checkNotNull(file.parentFile)
            check(parent.isDirectory || parent.mkdirs())
            coverIoLock.withLock {
                val atomic = AtomicFile(file)
                val output = atomic.startWrite()
                try {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                    atomic.finishWrite(output)
                } catch (t: Throwable) {
                    atomic.failWrite(output)
                    throw t
                }
            }
        } finally {
            bitmap.recycle()
        }
    }

internal suspend fun loadBookshelfCover(context: Context, copy: String): Bitmap? =
    withContext(Dispatchers.IO) {
        val file = coverFile(context, copy)
        try {
            coverIoLock.withLock { AtomicFile(file).openRead().use { BitmapFactory.decodeStream(it) } }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

@RequiresApi(28)
private fun decodeModernCover(context: Context, uri: Uri): Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
        val longest = max(info.size.width, info.size.height)
        if (longest > COVER_MAX_SIDE) {
            val scale = COVER_MAX_SIDE.toFloat() / longest
            decoder.setTargetSize(
                (info.size.width * scale).roundToInt().coerceAtLeast(1),
                (info.size.height * scale).roundToInt().coerceAtLeast(1),
            )
        }
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }

private fun decodeLegacyCover(context: Context, uri: Uri): Bitmap {
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    checkNotNull(resolver.openInputStream(uri)).use { BitmapFactory.decodeStream(it, null, bounds) }
    check(bounds.outWidth > 0 && bounds.outHeight > 0)
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / sample > COVER_MAX_SIDE) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return checkNotNull(checkNotNull(resolver.openInputStream(uri)).use {
        BitmapFactory.decodeStream(it, null, options)
    })
}
