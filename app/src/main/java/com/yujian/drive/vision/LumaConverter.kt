package com.yujian.drive.vision

import android.graphics.Bitmap
import com.yujian.core.domain.model.LumaImage
import kotlin.math.max
import kotlin.math.min

/**
 * Frame preparation for the analysis core. We center-crop to 16:9 before scaling so
 * lane geometry is not squeezed by whatever aspect ratio the camera chose.
 */
object LumaConverter {

    fun prepare(bitmap: Bitmap, targetWidth: Int = 320, targetHeight: Int = 180): Bitmap {
        val targetAspect = targetWidth.toDouble() / targetHeight
        val sourceAspect = bitmap.width.toDouble() / bitmap.height
        val cropped = if (kotlin.math.abs(sourceAspect - targetAspect) < 0.02) {
            bitmap
        } else if (sourceAspect > targetAspect) {
            val cropWidth = (bitmap.height * targetAspect).toInt().coerceAtLeast(1)
            val left = (bitmap.width - cropWidth) / 2
            Bitmap.createBitmap(bitmap, left, 0, cropWidth, bitmap.height)
        } else {
            val cropHeight = (bitmap.width / targetAspect).toInt().coerceAtLeast(1)
            val top = (bitmap.height - cropHeight) / 2
            Bitmap.createBitmap(bitmap, 0, top, bitmap.width, cropHeight)
        }
        return Bitmap.createScaledBitmap(cropped, targetWidth, targetHeight, true)
    }

    fun toLuma(bitmap: Bitmap): LumaImage {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val bytes = ByteArray(width * height)
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                val color = pixels[row + x]
                val r = (color shr 16) and 0xFF
                val g = (color shr 8) and 0xFF
                val b = color and 0xFF
                bytes[row + x] = ((r * 299 + g * 587 + b * 114) / 1000).toByte()
            }
        }
        return LumaImage(width, height, bytes)
    }

    fun cropRotated(bitmap: Bitmap, rotationDegrees: Int): Bitmap {
        if (rotationDegrees == 0) return bitmap
        val matrix = android.graphics.Matrix().apply { postRotate(rotationDegrees.toFloat()) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }
}
