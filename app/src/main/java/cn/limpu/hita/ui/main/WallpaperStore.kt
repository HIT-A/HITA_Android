package cn.limpu.hita.ui.main

import android.app.Application
import android.content.Context
import android.net.Uri
import cn.limpu.hita.data.repository.KEY_WALLPAPER_PATH
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

private const val WALLPAPER_CROP = "wallpaper_crop"

@Singleton
internal class WallpaperStore @Inject constructor(application: Application) {
    private val context = application.applicationContext
    private val preference = context.getSharedPreferences("timetable_style", Context.MODE_PRIVATE)
    private val files = WallpaperFiles(context.filesDir, object : WallpaperPath {
        override fun read() = preference.getString(KEY_WALLPAPER_PATH, "").orEmpty()
        override fun write(path: String, crop: WallpaperCrop) {
            val previous = read()
            val previousCrop = preference.getString(WALLPAPER_CROP, null)
            fun persist(selection: String, encoded: String?) = preference.edit()
                .putString(KEY_WALLPAPER_PATH, selection)
                .putString(WALLPAPER_CROP, encoded)
                .commit()
            if (!persist(path, crop.encode().takeIf { path.isNotEmpty() })) {
                persist(previous, previousCrop)
                error("Cannot persist wallpaper selection")
            }
        }
    })

    fun crop() = WallpaperCrop.decode(preference.getString(WALLPAPER_CROP, null))

    // Allocate before dispatching: thread scheduling cannot reverse selection order.
    fun beginChange(): Long = files.beginChange()

    suspend fun replace(request: Long, uri: Uri, crop: WallpaperCrop): WallpaperWriteResult = withContext(Dispatchers.IO) {
        files.replace(request, { context.contentResolver.openInputStream(uri) }, crop) { ensureActive() }
    }

    suspend fun remove(request: Long): WallpaperWriteResult = withContext(Dispatchers.IO) {
        ensureActive()
        files.remove(request)
    }

    suspend fun clearMissingSelection(path: String): Boolean = withContext(Dispatchers.IO) {
        files.clearMissingSelection(path)
    }
}
