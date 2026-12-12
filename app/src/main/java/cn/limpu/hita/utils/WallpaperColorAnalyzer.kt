package cn.limpu.hita.utils

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect

object WallpaperColorAnalyzer {

    private const val THRESHOLD = 128.0
    private const val SAMPLE_SIZE = 10

    /**
     * 心理学亮度公式：人眼对绿色最敏感、蓝色最迟钝。
     * Y = 0.299R + 0.587G + 0.114B
     */
    fun luminance(r: Int, g: Int, b: Int): Double =
        0.299 * r + 0.587 * g + 0.114 * b

    /**
     * 对 bitmap 的指定矩形区域降采样到 [sampleSize]×[sampleSize]，
     * 取像素平均色 → 算亮度 → 返回推荐文字色。
     *
     * @return 浅底用深灰字，深底用白字。
     */
    fun sampleRegion(
        bitmap: Bitmap,
        leftRatio: Float,
        topRatio: Float,
        widthRatio: Float,
        heightRatio: Float,
        sampleSize: Int = SAMPLE_SIZE,
        viewportRatio: Float = 0f,
    ): Int {
        require(sampleSize > 0)
        // Match the centered ContentScale.Crop used by the timetable, without copying
        // the full image or recycling a bitmap owned by Glide.
        val width = bitmap.width
        val height = bitmap.height
        val ratio = viewportRatio.takeIf { it.isFinite() && it > 0f } ?: (width.toFloat() / height)
        val bw = (height * ratio).toInt().coerceIn(1, width)
        val bh = (width / ratio).toInt().coerceIn(1, height)
        val x = (bw * leftRatio).toInt().coerceIn(0, bw - 1)
        val y = (bh * topRatio).toInt().coerceIn(0, bh - 1)
        val left = (width - bw) / 2 + x
        val top = (height - bh) / 2 + y
        val right = left + (bw * widthRatio).toInt().coerceIn(1, bw - x)
        val bottom = top + (bh * heightRatio).toInt().coerceIn(1, bh - y)
        val pixels = IntArray(sampleSize * sampleSize)
        val sample = Bitmap.createBitmap(sampleSize, sampleSize, Bitmap.Config.ARGB_8888)
        try {
            Canvas(sample).drawBitmap(
                bitmap, Rect(left, top, right, bottom), Rect(0, 0, sampleSize, sampleSize),
                Paint(Paint.FILTER_BITMAP_FLAG)
            )
            sample.getPixels(pixels, 0, sampleSize, 0, 0, sampleSize, sampleSize)
        } finally {
            sample.recycle()
        }

        var sumR = 0L; var sumG = 0L; var sumB = 0L
        for (p in pixels) {
            sumR += Color.red(p)
            sumG += Color.green(p)
            sumB += Color.blue(p)
        }
        val n = pixels.size
        val yVal = luminance(
            (sumR / n).toInt(),
            (sumG / n).toInt(),
            (sumB / n).toInt()
        )
        return if (yVal >= THRESHOLD) Color.rgb(0x33, 0x33, 0x33) else Color.WHITE
    }
}
