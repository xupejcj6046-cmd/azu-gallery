package org.fossify.commons.helpers

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * 目的檔關閉且驗證通過後才可移除來源。外部儲存也使用呼叫端提供的資料流。
 * azu27 第七輪：App 那邊從回收桶還原也用同一套（原本自己抄、自己比），所以不再是模組內部的。
 */
object AzuTransfer {
    /** azu27 第六輪（Codex 第 21 項）：複製出錯的原因，由畫面那邊換成使用者的語言（原本例外訊息寫死中文，英文介面也照樣顯示） */
    enum class Problem { CANT_READ_SOURCE, CANT_CREATE_TARGET, READ_STOPPED, SOURCE_SIZE_CHANGED, CANT_READ_BACK, TARGET_SIZE_WRONG, TARGET_MISMATCH }

    class Broken(val problem: Problem) : IOException(problem.name)

    /** azu27 第七輪（Codex 第 5 項）：那個名字已經有檔了，這次沒有建任何東西、也沒有動那個檔 */
    class TargetExists : IOException("target exists")

    /**
     * azu27 第七輪（原則 3；Codex 第 5 項）：這次到底寫了什麼進目的檔。出錯要清掉沒抄好的那份之前，
     * 拿它證明「那個檔現在還是這次寫的那一份」（見 [partialIsOurs]）；證明不了就不碰。
     */
    class Trace {
        /** 目的檔是這次建立的（輸出開起來了） */
        @Volatile
        var created = false

        /** 整塊寫成功的位元組數 */
        @Volatile
        var written = 0L

        /** 交出去寫的位元組數（包含寫到一半出錯的那一塊） */
        @Volatile
        var attempted = 0L

        /** [written] 那些位元組的雜湊（抄完或出錯時算好） */
        @Volatile
        var sha: String? = null

        /** 整份寫完、輸出也關好了 */
        @Volatile
        var closed = false
    }

    /**
     * 把 [source] 抄到 [create] 開出來的輸出；[readBack] 不是 null 時（搬移）關好之後整份讀回來比雜湊。
     * 回傳抄過去的內容的雜湊（SHA-256）：之後刪來源前「還是不是那一份」都拿它比（azu27 第七輪 原則 3、7）。
     * [trace] 一路記著寫了多少（出錯時也有）。
     */
    fun copy(
        expected: Long,
        source: () -> InputStream?,
        create: () -> OutputStream?,
        readBack: (() -> InputStream?)?,
        trace: Trace = Trace(),
        progress: (Int) -> Unit,
    ): String {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var written = 0L
        val input = source() ?: throw Broken(Problem.CANT_READ_SOURCE)
        try {
            input.use {
                val output = create() ?: throw Broken(Problem.CANT_CREATE_TARGET)
                trace.created = true
                output.use {
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (n == 0) throw Broken(Problem.READ_STOPPED)
                        trace.attempted = written + n
                        output.write(buffer, 0, n)
                        hash.update(buffer, 0, n)
                        written += n
                        trace.written = written
                        progress(n)
                    }
                    output.flush()
                }
                trace.closed = true
            }
        } finally {
            // 寫成功了多少就算多少的雜湊（出錯時清半份要用）
            if (trace.created) trace.sha = AzuHash.hex(hash.digest())
        }
        val sha = checkNotNull(trace.sha)
        if (written != expected) throw Broken(Problem.SOURCE_SIZE_CHANGED)
        if (readBack == null) return sha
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
        if (read != written || AzuHash.hex(verify.digest()) != sha) {
            throw Broken(Problem.TARGET_MISMATCH)
        }
        return sha
    }

    /**
     * azu27 第七輪（原則 3；Codex 第 5 項）：建立目的檔——只建新的，絕不打開（清空）已經在那裡的檔。
     * 原本先看「不存在」再開輸出，兩步中間如果冒出同名的檔，會把它清空。
     * 那個名字已經有檔：丟 [TargetExists]（沒有建任何東西）。建好卻開不起來：把剛建的空檔收掉再丟例外。
     */
    fun createNew(target: File): OutputStream {
        if (!target.createNewFile()) throw TargetExists()
        return try {
            FileOutputStream(target)
        } catch (e: Exception) {
            // 剛剛才由這裡建出來、還是空的：收掉（不是空的就不是我們的了，不碰）
            try {
                if (target.length() == 0L) target.delete()
            } catch (ignored: Exception) {
            }
            throw e
        }
    }

    /**
     * azu27 第七輪（原則 3；Codex 第 5 項）：出錯要清掉目的檔之前，證明那個檔現在還是這次寫的那一份
     * （沒被別的程式換成別張照片、也沒被改過）。[size]／[sha] 是目的檔現在的大小和雜湊：
     * - 大小等於這次寫成功的位元組數、雜湊也一樣（寫到一半就是那一半）；或
     * - 還沒寫完、而且比寫成功的多一點（最後一塊寫到一半）、不超過交出去的量，內容就是來源的前面那一段（[isSourcePrefix]）。
     * 其他情況（整份寫完關好了內容卻對不上、比交出去的還大、比寫成功的還小…）都證明不了：不是我們的，不能刪。
     */
    fun partialIsOurs(trace: Trace, size: Long?, sha: String?, isSourcePrefix: (Long) -> Boolean): Boolean {
        if (!trace.created || size == null) return false
        val wrote = trace.sha ?: return false
        return try {
            when {
                size == trace.written -> sha != null && sha == wrote
                trace.closed -> false
                size > trace.written && size <= trace.attempted -> isSourcePrefix(size)
                else -> false
            }
        } catch (e: Exception) {
            false
        }
    }

    /** 清掉沒抄好的目的檔的結果 */
    enum class Cleanup {
        /** 已經不在了（沒東西要清） */
        GONE,

        /** 證明是這次寫的那一份，清掉了 */
        REMOVED,

        /** 證明是這次寫的那一份，但刪不掉：留在目的資料夾，告訴使用者可以自己刪 */
        CANT_DELETE,

        /** 證明不了是這次寫的那一份（可能是別的程式放的）：沒有動它，告訴使用者 */
        NOT_OURS,
    }

    /**
     * 這次建的、沒抄好的目的檔：證明得了還是這次寫的那一份才清（[partialIsOurs]）。
     * [stat] 回傳目的檔現在的（大小, 雜湊），讀不到是 null；[delete] 回傳刪完是不是不在了。
     */
    fun cleanup(
        trace: Trace,
        exists: () -> Boolean,
        stat: () -> Pair<Long, String?>?,
        isSourcePrefix: (Long) -> Boolean,
        delete: () -> Boolean,
    ): Cleanup = try {
        if (!exists()) {
            Cleanup.GONE
        } else {
            val now = stat()
            if (!partialIsOurs(trace, now?.first, now?.second, isSourcePrefix)) {
                Cleanup.NOT_OURS
            } else if (delete()) {
                Cleanup.REMOVED
            } else {
                Cleanup.CANT_DELETE
            }
        }
    } catch (e: Exception) {
        Cleanup.NOT_OURS
    }

    /**
     * [dest] 整份（剛好 [n] 個位元組）就是 [source] 的前 [n] 個位元組。讀不到、長度不對、讀到一半出錯都算不是
     */
    fun samePrefix(source: () -> InputStream?, dest: () -> InputStream?, n: Long): Boolean = try {
        val x = source()
        if (x == null) {
            false
        } else {
            x.use {
                val y = dest()
                if (y == null) false else y.use { prefixOf(x, y, n) }
            }
        }
    } catch (e: Exception) {
        false
    }

    private fun prefixOf(source: InputStream, dest: InputStream, n: Long): Boolean {
        val bs = ByteArray(64 * 1024)
        val bd = ByteArray(64 * 1024)
        var left = n
        while (left > 0L) {
            val want = minOf(left, bs.size.toLong()).toInt()
            val ns = readFully(source, bs, want)
            val nd = readFully(dest, bd, want)
            if (ns != want || nd != want) return false
            for (i in 0 until want) if (bs[i] != bd[i]) return false
            left -= want
        }
        // 目的檔不能比 n 長
        return dest.read() < 0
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
            val nx = readFully(x, bx, bx.size)
            val ny = readFully(y, by, by.size)
            if (nx != ny) return false
            if (nx <= 0) return true
            for (i in 0 until nx) if (bx[i] != by[i]) return false
        }
    }

    /**
     * 讀滿 [want] 個位元組（或讀到結尾）；回傳讀到的長度，0 = 結尾。
     * azu27 第七輪：讀不動（要了卻一直回 0 個位元組）丟例外——原本會在這裡無限空轉
     */
    private fun readFully(input: InputStream, buf: ByteArray, want: Int): Int {
        var total = 0
        while (total < want) {
            val n = input.read(buf, total, want - total)
            if (n < 0) break
            if (n == 0) throw IOException("read stalled")
            total += n
        }
        return total
    }
}
