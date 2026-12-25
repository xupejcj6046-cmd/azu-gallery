package org.fossify.commons.helpers

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/** 目的檔關閉且驗證通過後才可移除來源。外部儲存也使用呼叫端提供的資料流。 */
internal object AzuTransfer {
    /** azu27 第六輪（Codex 第 21 項）：複製出錯的原因，由畫面那邊換成使用者的語言（原本例外訊息寫死中文，英文介面也照樣顯示） */
    enum class Problem { CANT_READ_SOURCE, CANT_CREATE_TARGET, READ_STOPPED, SOURCE_SIZE_CHANGED, CANT_READ_BACK, TARGET_SIZE_WRONG, TARGET_MISMATCH }

    class Broken(val problem: Problem) : IOException(problem.name)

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
        val input = source() ?: throw Broken(Problem.CANT_READ_SOURCE)
        input.use {
            val output = create() ?: throw Broken(Problem.CANT_CREATE_TARGET)
            output.use {
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (n == 0) throw Broken(Problem.READ_STOPPED)
                    output.write(buffer, 0, n)
                    hash?.update(buffer, 0, n)
                    written += n
                    progress(n)
                }
                output.flush()
            }
        }
        if (written != expected) throw Broken(Problem.SOURCE_SIZE_CHANGED)
        if (readBack == null) return
        val verify = MessageDigest.getInstance("SHA-256")
        var read = 0L
        val saved = readBack() ?: throw Broken(Problem.CANT_READ_BACK)
        saved.use {
            while (true) {
                val n = saved.read(buffer)
                if (n < 0) break
                if (n == 0 || read + n > written) throw Broken(Problem.TARGET_SIZE_WRONG)
                verify.update(buffer, 0, n)
                read += n
            }
        }
        if (read != written || !MessageDigest.isEqual(checkNotNull(hash).digest(), verify.digest())) {
            throw Broken(Problem.TARGET_MISMATCH)
        }
    }

    /**
     * azu27 第六輪（原則 3）：兩份內容逐位元組一樣（刪原檔前的最後一刻用）。任何一邊讀不到、讀到一半出錯都算不一樣
     */
    fun sameContent(a: () -> InputStream?, b: () -> InputStream?): Boolean = try {
        val x = a()
        if (x == null) {
            false
        } else {
            x.use {
                val y = b()
                if (y == null) false else y.use { sameStreams(x, y) }
            }
        }
    } catch (e: Exception) {
        false
    }

    private fun sameStreams(x: InputStream, y: InputStream): Boolean {
        val bx = ByteArray(64 * 1024)
        val by = ByteArray(64 * 1024)
        while (true) {
            val nx = readFully(x, bx)
            val ny = readFully(y, by)
            if (nx != ny) return false
            if (nx <= 0) return true
            for (i in 0 until nx) if (bx[i] != by[i]) return false
        }
    }

    /** 讀滿 [buf]（或讀到結尾）；回傳讀到的長度，0 = 結尾 */
    private fun readFully(input: InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val n = input.read(buf, total, buf.size - total)
            if (n < 0) break
            total += n
        }
        return total
    }
}
