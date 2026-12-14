package com.calmed.calmedtics.util

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlin.math.roundToInt

class AndroidImagePicker(
    private val activity: ComponentActivity
) : ImagePicker {
    override fun pickImage(onImageSelected: (ByteArray?) -> Unit) {
        val key = "profile_image_picker_${UUID.randomUUID()}"
        val launcher = activity.activityResultRegistry.register(
            key,
            ActivityResultContracts.GetContent()
        ) { uri: Uri? ->
            if (uri == null) {
                onImageSelected(null)
                return@register
            }
            activity.lifecycleScope.launch {
                val bytes = try {
                    withContext(Dispatchers.IO) {
                        optimizeProfileImage(activity.contentResolver, uri)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                onImageSelected(bytes)
            }
        }
        launcher.launch("image/*")
    }
}

private const val PROFILE_IMAGE_EDGE = 1024
private const val PROFILE_IMAGE_MAX_BYTES = 2 * 1024 * 1024

private fun targetSize(width: Int, height: Int): Pair<Int, Int> {
    require(width > 0 && height > 0)
    val scale = minOf(1.0, PROFILE_IMAGE_EDGE.toDouble() / maxOf(width, height))
    return (width * scale).roundToInt().coerceAtLeast(1) to
        (height * scale).roundToInt().coerceAtLeast(1)
}

private fun optimizeProfileImage(resolver: ContentResolver, uri: Uri): ByteArray {
    val decoded = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        // ImageDecoder applies source orientation and resizes before returning the bitmap.
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            val (w, h) = targetSize(info.size.width, info.size.height)
            decoder.setTargetSize(w, h)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setOnPartialImageListener { false }
        }
    } else {
        decodeLegacyProfileImage(resolver, uri)
    }

    try {
        val (w, h) = targetSize(decoded.width, decoded.height)
        // Render pixels into a fresh, opaque bitmap. Do not copy EXIF/GPS or original bytes.
        val output = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(output)
            canvas.drawColor(Color.WHITE)
            canvas.drawBitmap(decoded, null, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
            return ByteArrayOutputStream().use { stream ->
                check(output.compress(Bitmap.CompressFormat.JPEG, 80, stream))
                stream.toByteArray().also {
                    require(it.isNotEmpty() && it.size <= PROFILE_IMAGE_MAX_BYTES)
                }
            }
        } finally {
            output.recycle()
        }
    } finally {
        decoded.recycle()
    }
}

private fun decodeLegacyProfileImage(resolver: ContentResolver, uri: Uri): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    require(bounds.outWidth > 0 && bounds.outHeight > 0)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample >= 2 * PROFILE_IMAGE_EDGE) {
        sample *= 2
    }
    val options = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        ?: error("Image could not be decoded")
    val orientation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        try {
            resolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (e: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
    } else {
        ExifInterface.ORIENTATION_NORMAL
    }
    val transform = Matrix().apply {
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
        }
    }
    if (transform.isIdentity) return bitmap
    return try {
        Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, transform, true)
            .also { if (it !== bitmap) bitmap.recycle() }
    } catch (e: Exception) {
        bitmap.recycle()
        throw e
    }
}
