package org.fossify.gallery.azu

import java.io.File
import java.io.InputStream

/**
 * azu27 第五輪：兩份檔案「內容一模一樣」的共用比對（回收桶撤回、還原、直接寫入的讀回確認都用這個，不各寫一份）。
 * 兩邊各自開一次、一塊一塊比到底；任何一邊打不開、讀到一半出錯、長度不一樣，都算「不一樣」（寧可當成沒成功）。
 */
object AzuSameBytes {
    private const val CHUNK = 64 * 1024

    fun same(a: () -> InputStream?, b: () -> InputStream?): Boolean = try {
        val x = a() ?: return false
        x.use {
            val y = b() ?: return false
            y.use { sameStreams(x, y) }
        }
    } catch (_: Exception) {
        false
    }

    fun same(a: File, b: File): Boolean =
        a.isFile && b.isFile && a.length() == b.length() && same({ a.inputStream() }, { b.inputStream() })

    private fun sameStreams(x: InputStream, y: InputStream): Boolean {
        val bx = ByteArray(CHUNK)
        val by = ByteArray(CHUNK)
        while (true) {
            val nx = fill(x, bx)
            val ny = fill(y, by)
            if (nx != ny) return false
            if (nx <= 0) return true
            for (i in 0 until nx) if (bx[i] != by[i]) return false
        }
    }

    /**
     * 讀滿一塊（串流一次可能只給幾個位元組）；回傳讀到幾個，到底了回傳 0。
     * azu27 第七輪：讀不動（要了卻一直回 0 個位元組）丟例外，[same] 當成「不一樣」——原本會在這裡無限空轉
     */
    private fun fill(input: InputStream, buf: ByteArray): Int {
        var n = 0
        while (n < buf.size) {
            val r = input.read(buf, n, buf.size - n)
            if (r < 0) break
            if (r == 0) throw java.io.IOException("read stalled")
            n += r
        }
        return n
    }
}
