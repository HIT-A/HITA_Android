package cn.limpu.hita.data.source.web.atrust

import android.content.Context
import cn.limpu.hita.BuildConfig
import java.io.File

/**
 * 真机联调用的落盘日志（仅 Debug 构建）。
 *
 * 部分厂商 ROM 会过滤应用侧 logcat，联调时只能把关键状态写到应用外部目录再 adb pull。
 * 生产构建里 [init] 直接返回，不会创建文件；日志内容不包含 cookie / ticket 原文。
 */
object ShenzhenATrustDebugLog {

    @Volatile
    private var logFile: File? = null

    fun init(context: Context) {
        if (!BuildConfig.DEBUG || logFile != null) return
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        logFile = File(dir, "atrust-debug.log")
    }

    fun write(message: String) {
        if (!BuildConfig.DEBUG) return
        val file = logFile ?: return
        val line = "${System.currentTimeMillis()} $message\n"
        synchronized(this) {
            runCatching { file.appendText(line) }
        }
    }
}
