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
}
