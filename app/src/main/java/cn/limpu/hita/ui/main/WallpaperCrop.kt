package cn.limpu.hita.ui.main

/** Store the focus on the original image, independent of screen size and decoded resolution. */
internal data class WallpaperCrop(
    val centerX: Float = .5f,
    val centerY: Float = .5f,
    val zoom: Float = 1f,
) {
    data class Region(val left: Float, val top: Float, val width: Float, val height: Float)

    fun region(sourceRatio: Float, viewportRatio: Float): Region {
        val ratio = viewportRatio.takeIf { it > 0f && it.isFinite() } ?: sourceRatio
        val w = minOf(1f, ratio / sourceRatio) / zoom
        val h = minOf(1f, sourceRatio / ratio) / zoom
        return Region(
            (centerX - w / 2).coerceIn(0f, 1f - w),
            (centerY - h / 2).coerceIn(0f, 1f - h),
            w, h,
        )
    }

    /** Coordinates and deltas are fractions of the preview. Keep the pinch focus under the fingers. */
    fun transform(
        sourceRatio: Float, viewportRatio: Float, targetZoom: Float,
        panX: Float = 0f, panY: Float = 0f,
        focusX: Float = .5f, focusY: Float = .5f,
    ): WallpaperCrop {
        val old = region(sourceRatio, viewportRatio)
        val next = copy(zoom = targetZoom.coerceIn(1f, MAX_ZOOM))
        val frame = next.region(sourceRatio, viewportRatio)
        val left = old.left + focusX * (old.width - frame.width) - panX * frame.width
        val top = old.top + focusY * (old.height - frame.height) - panY * frame.height
        return next.copy(
            centerX = left.coerceIn(0f, 1f - frame.width) + frame.width / 2,
            centerY = top.coerceIn(0f, 1f - frame.height) + frame.height / 2,
        )
    }

    fun encode() = "$centerX,$centerY,$zoom"

    companion object {
        const val MAX_ZOOM = 5f

        fun decode(value: String?): WallpaperCrop {
            val fields = value?.split(',') ?: return WallpaperCrop()
            if (fields.size != 3) return WallpaperCrop()
            val (x, y, z) = fields.map { it.toFloatOrNull() ?: return WallpaperCrop() }
            return if (x in 0f..1f && y in 0f..1f && z in 1f..MAX_ZOOM) WallpaperCrop(x, y, z)
            else WallpaperCrop()
        }
    }
}
