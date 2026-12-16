package cn.limpu.hita.ui.main

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.util.DisplayMetrics
import cn.limpu.hita.utils.WallpaperColorAnalyzer
import com.bumptech.glide.Glide
import com.bumptech.glide.RequestManager
import com.bumptech.glide.load.resource.bitmap.DownsampleStrategy
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import java.io.File
import kotlin.math.sqrt

internal interface WallpaperImageSource {
    val viewportRatio: Float get() = 0f
    fun load(path: String, ready: (Bitmap) -> Unit, cleared: () -> Unit): AutoCloseable
}

/** Owns both the bitmap and its colors; stale callbacks cannot update either. */
internal class WallpaperLoader(
    private val images: WallpaperImageSource,
    private var publish: ((Bitmap?, Boolean, Int, Int) -> Unit)?,
) : AutoCloseable {
    constructor(activity: Activity, publish: (Bitmap?, Boolean, Int, Int) -> Unit) :
        this(GlideWallpaperImageSource(Glide.with(activity), activity.resources.displayMetrics), publish)

    private var generation = 0L
    private var closed = false
    private var request: AutoCloseable? = null
    private var lastPath: String? = null

    fun load(path: String?, crop: WallpaperCrop = WallpaperCrop()) {
        if (closed || path == lastPath) return
        lastPath = path
        val expected = ++generation
        request?.close()
        request = null
        publish?.invoke(null, false, Color.WHITE, Color.WHITE)
        if (path.isNullOrBlank()) return
        request = images.load(path, ready = { resource ->
            if (!closed && expected == generation) {
                val area = crop.region(resource.width.toFloat() / resource.height, images.viewportRatio)
                publish?.invoke(
                    resource, true,
                    WallpaperColorAnalyzer.sampleRegion(resource, area.left, area.top, area.width, area.height * .12f),
                    WallpaperColorAnalyzer.sampleRegion(
                        resource, area.left, area.top + area.height * .12f, area.width * .08f, area.height * .88f,
                    ),
                )
            }
        }, cleared = {
            if (!closed && expected == generation) publish?.invoke(null, false, Color.WHITE, Color.WHITE)
        })
    }

    override fun close() {
        closed = true
        generation++
        publish = null
        request?.close()
        request = null
    }
}

// Keep the native crop in MainScreen. Avoid allocating a second full-screen bitmap or
// enlarging small originals. Limit both the area of a photo and the long edge of panoramas.
internal object WallpaperDownsample : DownsampleStrategy() {
    override fun getScaleFactor(sw: Int, sh: Int, tw: Int, th: Int): Float {
        if (sw <= 0 || sh <= 0) return 1f
        val fill = maxOf(tw.coerceAtLeast(1).toFloat() / sw, th.coerceAtLeast(1).toFloat() / sh)
        val areaLimit = sqrt(3_000_000.0 / sw / sh).toFloat()
        return minOf(1f, fill, areaLimit, 4096f / maxOf(sw, sh))
    }

    override fun getSampleSizeRounding(sw: Int, sh: Int, tw: Int, th: Int) = SampleSizeRounding.QUALITY
}

/** Glide requests are Activity-scoped, and every target has an explicit clear handle. */
private class GlideWallpaperImageSource(
    private val requests: RequestManager,
    private val display: DisplayMetrics,
) : WallpaperImageSource {
    override val viewportRatio get() = display.widthPixels.toFloat() / display.heightPixels.coerceAtLeast(1)

    override fun load(path: String, ready: (Bitmap) -> Unit, cleared: () -> Unit): AutoCloseable =
        requests.loadWallpaper(File(path.removePrefix("local://")), display, ready, cleared)
}

internal fun RequestManager.loadWallpaper(
    model: Any, display: DisplayMetrics, ready: (Bitmap) -> Unit,
    cleared: () -> Unit, failed: () -> Unit = {},
): AutoCloseable {
    val target = object : CustomTarget<Bitmap>(
        display.widthPixels.coerceAtLeast(1), display.heightPixels.coerceAtLeast(1)
    ) {
        override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) = ready(resource)
        override fun onLoadCleared(placeholder: Drawable?) = cleared()
        override fun onLoadFailed(errorDrawable: Drawable?) = failed()
    }
    asBitmap().load(model)
        .downsample(WallpaperDownsample)
        .disallowHardwareConfig() // The color sampler reads pixels on a software canvas.
        .into(target)
    return AutoCloseable { clear(target) }
}
