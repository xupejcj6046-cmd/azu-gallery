package org.fossify.commons.helpers

import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class AzuTransferTest {
    private val bytes = ByteArray(131073) { (it % 251).toByte() }

    @Test fun checksOnlyAfterClose() {
        var closed = false
        var count = 0
        val out = object : ByteArrayOutputStream() { override fun close() { closed = true } }
        AzuTransfer.copy(bytes.size.toLong(), { bytes.inputStream() }, { out }, {
            assertTrue(closed)
            out.toByteArray().inputStream()
        }) { count += it }
        assertEquals(bytes.size, count)
    }

    @Test fun corruptSameLengthFails() = rejected(bytes.clone().apply { this[lastIndex] = 99 })
    @Test fun truncatedFails() = rejected(bytes.copyOf(15))
    @Test fun extraBytesFail() = rejected(bytes.copyOf(bytes.size + 1))
    @Test fun missingDestinationFails() = rejected(null)
    private fun rejected(actual: ByteArray?) {
        assertThrows(IOException::class.java) {
            AzuTransfer.copy(bytes.size.toLong(), { bytes.inputStream() }, { ByteArrayOutputStream() }, { actual?.inputStream() }) {}
        }
    }

    @Test fun closeFailureNeverReachesVerification() {
        assertThrows(IOException::class.java) {
            AzuTransfer.copy(bytes.size.toLong(), { bytes.inputStream() }, {
                object : ByteArrayOutputStream() { override fun close() { throw IOException() } }
            }, { error("不應進入驗證") }) {}
        }
    }
    @Test fun missingInputDoesNotCreateOutput() {
        assertThrows(IOException::class.java) { AzuTransfer.copy(1, { null }, { error("不應建立輸出") }, null) {} }
    }
    @Test fun missingOutputEvenForEmptyFile() {
        assertThrows(IOException::class.java) { AzuTransfer.copy(0, { byteArrayOf().inputStream() }, { null }, null) {} }
    }
    @Test fun sizeChangeFails() {
        assertThrows(IOException::class.java) { AzuTransfer.copy(1, { bytes.inputStream() }, { ByteArrayOutputStream() }, null) {} }
    }
    @Test fun regularCopy() {
        val output = ByteArrayOutputStream()
        AzuTransfer.copy(bytes.size.toLong(), { bytes.inputStream() }, { output }, null) {}
        assertArrayEquals(bytes, output.toByteArray())
    }

    @Test fun failuresSayWhyWithoutHardCodedText() {
        // azu27 第六輪（Codex 第 21 項）：出錯的原因用種類回報（畫面那邊換成使用者的語言），訊息裡不能有寫死的中文
        fun why(block: () -> Unit): AzuTransfer.Problem = (assertThrows(AzuTransfer.Broken::class.java) { block() } as AzuTransfer.Broken).problem
            .also { p -> assertFalse(Regex("[\\u4e00-\\u9fff]").containsMatchIn(AzuTransfer.Broken(p).message.orEmpty())) }
        val n = bytes.size.toLong()
        assertEquals(AzuTransfer.Problem.CANT_READ_SOURCE, why { AzuTransfer.copy(n, { null }, { ByteArrayOutputStream() }, null) {} })
        assertEquals(AzuTransfer.Problem.CANT_CREATE_TARGET, why { AzuTransfer.copy(n, { bytes.inputStream() }, { null }, null) {} })
        assertEquals(AzuTransfer.Problem.SOURCE_SIZE_CHANGED, why { AzuTransfer.copy(n + 5, { bytes.inputStream() }, { ByteArrayOutputStream() }, null) {} })
        assertEquals(AzuTransfer.Problem.CANT_READ_BACK, why { AzuTransfer.copy(n, { bytes.inputStream() }, { ByteArrayOutputStream() }, { null }) {} })
        assertEquals(AzuTransfer.Problem.TARGET_SIZE_WRONG, why { AzuTransfer.copy(n, { bytes.inputStream() }, { ByteArrayOutputStream() }, { bytes.copyOf(bytes.size + 1).inputStream() }) {} })
        assertEquals(AzuTransfer.Problem.TARGET_MISMATCH, why { AzuTransfer.copy(n, { bytes.inputStream() }, { ByteArrayOutputStream() }, { bytes.clone().apply { this[3] = 9 }.inputStream() }) {} })
        assertEquals(AzuTransfer.Problem.TARGET_MISMATCH, why { AzuTransfer.copy(n, { bytes.inputStream() }, { ByteArrayOutputStream() }, { bytes.copyOf(15).inputStream() }) {} })
    }

    // azu27 第六輪（原則 3）：刪原檔前的最後一刻逐位元組比對（不只比長度）

    @Test fun sameContent_sameBytes() {
        assertTrue(AzuTransfer.sameContent({ bytes.inputStream() }, { bytes.clone().inputStream() }))
        // 一次只給幾個位元組的資料流（記憶卡、網路磁碟常見）也要比得對
        val trickle = { object : java.io.InputStream() {
            var i = 0
            override fun read(): Int = if (i < bytes.size) bytes[i++].toInt() and 0xff else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (i >= bytes.size) return -1
                val n = minOf(len, 7, bytes.size - i)
                System.arraycopy(bytes, i, b, off, n)
                i += n
                return n
            }
        } }
        assertTrue(AzuTransfer.sameContent(trickle, { bytes.inputStream() }))
        assertTrue(AzuTransfer.sameContent({ ByteArray(0).inputStream() }, { ByteArray(0).inputStream() }))
    }

    @Test fun sameContent_sameLengthDifferentBytes_isNotSame() {
        val changed = bytes.clone().apply { this[70000] = (this[70000] + 1).toByte() }
        assertFalse("長度一樣、中間一個位元組不同", AzuTransfer.sameContent({ bytes.inputStream() }, { changed.inputStream() }))
        assertFalse(AzuTransfer.sameContent({ bytes.inputStream() }, { bytes.copyOf(bytes.size - 1).inputStream() }))
        assertFalse(AzuTransfer.sameContent({ bytes.inputStream() }, { bytes.copyOf(bytes.size + 1).inputStream() }))
    }

    @Test fun sameContent_unreadable_isNotSame() {
        assertFalse(AzuTransfer.sameContent({ null }, { bytes.inputStream() }))
        assertFalse(AzuTransfer.sameContent({ bytes.inputStream() }, { null }))
        assertFalse(AzuTransfer.sameContent({ throw IOException("記憶卡被拔掉") }, { bytes.inputStream() }))
        val breaks = { object : java.io.InputStream() {
            var i = 0
            override fun read(): Int = if (i++ < 100) 1 else throw IOException("讀到一半斷掉")
        } }
        assertFalse(AzuTransfer.sameContent(breaks, { ByteArray(200) { 1 }.inputStream() }))
    }
}
