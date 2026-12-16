package cn.limpu.hita.ui.main

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cn.limpu.hita.R
import com.bumptech.glide.Glide
import kotlin.math.roundToInt

private val cropSaver = Saver<WallpaperCrop, String>(save = { it.encode() }, restore = { WallpaperCrop.decode(it) })

@Composable
internal fun WallpaperCropDialog(
    source: Uri,
    initial: WallpaperCrop,
    onCancel: () -> Unit,
    onApply: (WallpaperCrop) -> Unit,
) {
    val context = LocalContext.current
    val display = context.resources.displayMetrics
    val host = LocalView.current
    val viewportRatio = if (host.width > 0 && host.height > 0) host.width.toFloat() / host.height
        else display.widthPixels.toFloat() / display.heightPixels.coerceAtLeast(1)
    var crop by rememberSaveable(source, stateSaver = cropSaver) { mutableStateOf(initial) }
    var bitmap by remember(source) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(source) { mutableStateOf(false) }
    DisposableEffect(context, source) {
        val request = Glide.with(context).loadWallpaper(
            source, display, ready = { bitmap = it }, cleared = { bitmap = null }, failed = { failed = true },
        )
        onDispose { request.close() }
    }

    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier.safeDrawingPadding().padding(horizontal = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { crop = WallpaperCrop() }, enabled = bitmap != null) {
                        Text(stringResource(R.string.wallpaper_crop_reset))
                    }
                    Button(onClick = { onApply(crop) }, enabled = bitmap != null) {
                        Text(stringResource(R.string.wallpaper_crop_apply))
                    }
                }
                val image = bitmap
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    when {
                        failed -> Text(stringResource(R.string.wallpaper_crop_failed))
                        image == null -> CircularProgressIndicator()
                        else -> WallpaperImage(
                            image, crop,
                            Modifier.aspectRatio(viewportRatio).pointerInput(image, viewportRatio) {
                                val ratio = image.width.toFloat() / image.height
                                detectTransformGestures { focus, pan, scale, _ ->
                                    crop = crop.transform(
                                        ratio, viewportRatio, crop.zoom * scale,
                                        pan.x / size.width, pan.y / size.height,
                                        focus.x / size.width, focus.y / size.height,
                                    )
                                }
                            },
                        )
                    }
                }
                if (image != null) {
                    Text(stringResource(R.string.wallpaper_crop_hint), style = MaterialTheme.typography.bodySmall)
                    val zoomLabel = stringResource(R.string.wallpaper_crop_zoom)
                    Slider(
                        value = crop.zoom,
                        onValueChange = { crop = crop.transform(image.width.toFloat() / image.height, viewportRatio, it) },
                        valueRange = 1f..WallpaperCrop.MAX_ZOOM,
                        modifier = Modifier.semantics { contentDescription = zoomLabel },
                    )
                }
            }
        }
    }
}

/** Preview and timetable sample the same source rectangle without allocating a cropped bitmap. */
@Composable
internal fun WallpaperImage(bitmap: Bitmap, crop: WallpaperCrop, modifier: Modifier) {
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val label = stringResource(R.string.timetable_wallpaper_description)
    Canvas(modifier.semantics { contentDescription = label }) {
        if (size.isEmpty()) return@Canvas
        val region = crop.region(image.width.toFloat() / image.height, size.width / size.height)
        val w = (region.width * image.width).roundToInt().coerceIn(1, image.width)
        val h = (region.height * image.height).roundToInt().coerceIn(1, image.height)
        drawImage(
            image = image,
            srcOffset = IntOffset(
                (region.left * image.width).roundToInt().coerceIn(0, image.width - w),
                (region.top * image.height).roundToInt().coerceIn(0, image.height - h),
            ),
            srcSize = IntSize(w, h),
            dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
        )
    }
}
