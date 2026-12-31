package com.sudokulens.ai.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Point
import android.os.Build
import android.util.Base64
import android.view.WindowManager
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

object ScreenUtils {

    data class ScreenSize(val width: Int, val height: Int)

    fun getRealScreenSize(context: Context): ScreenSize {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            ScreenSize(bounds.width(), bounds.height())
        } else {
            @Suppress("DEPRECATION")
            val point = Point()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealSize(point)
            ScreenSize(point.x, point.y)
        }
    }

    fun dpToPx(context: Context, dp: Float): Int {
        return (dp * context.resources.displayMetrics.density).roundToInt()
    }

    fun encodeBitmapToJpegBase64(bitmap: Bitmap, maxDim: Int = 1280, quality: Int = 82): String {
        val scaled = scaleDown(bitmap, maxDim)
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
        val bytes = out.toByteArray()
        if (scaled !== bitmap) scaled.recycle()
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    fun scaleDown(bitmap: Bitmap, maxDim: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val longest = maxOf(w, h)
        if (longest <= maxDim) return bitmap
        val ratio = maxDim.toFloat() / longest.toFloat()
        val nw = (w * ratio).roundToInt().coerceAtLeast(1)
        val nh = (h * ratio).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, nw, nh, true)
    }
}
