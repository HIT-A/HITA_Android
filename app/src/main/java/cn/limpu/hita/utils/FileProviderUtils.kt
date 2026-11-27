package cn.limpu.hita.utils

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/**
 * 把应用私有文件包装成可对外授权的 Uri。
 *
 * 只保留实际使用的入口：历史版本里还有一套「Uri → 文件真实路径」的转换与
 * `chmod` 调用，全仓库已无调用方；其中 `documentId.split(":")[1]`、`uri!!`
 * 在异常 Provider 上会抛下标/NPE，故一并删除。minSdk 26 下 FileProvider 恒定可用。
 */
object FileProviderUtils {
    @JvmStatic
    fun getUriForFile(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
}
