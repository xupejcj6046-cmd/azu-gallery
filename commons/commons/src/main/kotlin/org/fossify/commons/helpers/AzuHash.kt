package org.fossify.commons.helpers

import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * azu27 第七輪（原則 1、3、7；Claude 建議 5、Codex 第 24 項）：內容雜湊（SHA-256）。
 *
 * 抄檔的時候邊抄邊算一次、記下來；之後要確認「還是那一份」都拿現在的檔算一次雜湊跟記下的比，
 * 不再把兩份檔整份讀出來逐位元組比（大檔每比一次要讀兩份）。一塊一塊讀，整份不進記憶體；一律在背景執行緒叫。
 * 算很久的時候每隔一段回報一次「還在做事」（[AzuSystemAsk.beat]），排隊中的系統確認不會被當成卡住。
 */
object AzuHash {
    private const val CHUNK = 64 * 1024
    private const val BEAT_EVERY = 8L * 1024 * 1024

    /** 邊讀（或邊寫）邊算的雜湊 */
    class Running {
        private val digest = MessageDigest.getInstance("SHA-256")
        private var sinceBeat = 0L
        var size = 0L
            private set

        fun update(buf: ByteArray, off: Int, len: Int) {
            digest.update(buf, off, len)
            size += len
            sinceBeat += len
            if (sinceBeat >= BEAT_EVERY) {
                sinceBeat = 0L
                AzuSystemAsk.beat()
            }
        }

        /** 算完（只能叫一次） */
        fun hex(): String = hex(digest.digest())
    }

    fun hex(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2)
        bytes.forEach {
            val v = it.toInt() and 0xff
            out.append(DIGITS[v ushr 4]).append(DIGITS[v and 0x0f])
        }
        return out.toString()
    }

    private const val DIGITS = "0123456789abcdef"

    fun sha256(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    /**
     * 這個檔現在的內容雜湊。打不開、讀到一半出錯、讀不動（讀到 0 個位元組）都回傳 null——呼叫的地方要當成「對不上」。
     * [sizeOut] 順便拿到讀了多少位元組。
     */
    fun sha256(open: () -> InputStream?, sizeOut: ((Long) -> Unit)? = null): String? = try {
        val input = open()
        if (input == null) {
            null
        } else {
            input.use {
                val running = Running()
                val buf = ByteArray(CHUNK)
                var stuck = false
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n == 0) {
                        stuck = true
                        break
                    }
                    running.update(buf, 0, n)
                }
                if (stuck) {
                    null
                } else {
                    sizeOut?.invoke(running.size)
                    running.hex()
                }
            }
        }
    } catch (e: Exception) {
        null
    }

    /** 抄的結果：抄了多少、內容雜湊（兩個都一樣才算同一份內容，可以直接用 == 比） */
    data class Copied(val size: Long, val sha: String)

    /**
     * 把 [input] 抄到 [output]，邊抄邊算雜湊（兩邊都不在這裡關）。讀不動（讀到 0 個位元組）、讀寫出錯丟例外。
     * 回傳的雜湊是「讀到的內容」的：寫出去的那份之後要另外讀回來算一次，跟這個值一樣才算抄對了。
     */
    fun copy(input: InputStream, output: OutputStream): Copied {
        val running = Running()
        val buf = ByteArray(CHUNK)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (n == 0) throw java.io.IOException("read stalled")
            output.write(buf, 0, n)
            running.update(buf, 0, n)
        }
        output.flush()
        return Copied(running.size, running.hex())
    }
}
