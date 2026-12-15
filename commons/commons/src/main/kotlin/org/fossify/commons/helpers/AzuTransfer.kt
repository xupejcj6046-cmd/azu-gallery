package org.fossify.commons.helpers

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/** 目的檔關閉且驗證通過後才可移除來源。外部儲存也使用呼叫端提供的資料流。 */
internal object AzuTransfer {
    fun copy(
        expected: Long,
        source: () -> InputStream?,
        create: () -> OutputStream?,
        readBack: (() -> InputStream?)?,
        progress: (Int) -> Unit,
    ) {
        val hash = readBack?.let { MessageDigest.getInstance("SHA-256") }
        val buffer = ByteArray(64 * 1024)
        var written = 0L
        val input = source() ?: throw IOException("無法讀取來源檔案")
        input.use {
            val output = create() ?: throw IOException("無法建立目的檔案")
            output.use {
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (n == 0) throw IOException("讀取來源時中斷")
                    output.write(buffer, 0, n)
                    hash?.update(buffer, 0, n)
                    written += n
                    progress(n)
                }
                output.flush()
            }
        }
        if (written != expected) throw IOException("來源檔案大小已變更，已保留原檔")
        if (readBack == null) return
        val verify = MessageDigest.getInstance("SHA-256")
        var read = 0L
        val saved = readBack() ?: throw IOException("無法讀回目的檔案，已保留原檔")
        saved.use {
            while (true) {
                val n = saved.read(buffer)
                if (n < 0) break
                if (n == 0 || read + n > written) throw IOException("目的檔案大小異常，已保留原檔")
                verify.update(buffer, 0, n)
                read += n
            }
        }
        if (read != written || !MessageDigest.isEqual(checkNotNull(hash).digest(), verify.digest())) {
            throw IOException("目的檔案內容不符，已保留原檔")
        }
    }
}
