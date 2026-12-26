package org.fossify.commons.helpers

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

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

    // ───────────────────────── azu27 第七輪（原則 3、7；Codex 第 5 項） ─────────────────────────
    // 用真的暫存檔跑：排他建立、這次到底寫了什麼（Trace）、清掉沒抄好的那一份之前先證明是自己寫的。
    // 對應 Codex 第八節的 P0：「搬移目的檔被其他 App 替換 → 不刪替換後的照片」。

    @get:Rule
    val tmp = TemporaryFolder()

    /** 寫超過 [limit] 個位元組就出錯的輸出（空間滿了）；出錯的那一塊先寫進 [partial] 個位元組才丟錯誤 */
    private class Failing(private val out: OutputStream, private val limit: Long, private val partial: Int) : OutputStream() {
        private var written = 0L
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (written + len > limit) {
                if (partial > 0) out.write(b, off, minOf(partial, len))
                out.flush()
                throw IOException("No space left on device")
            }
            out.write(b, off, len)
            written += len
        }

        override fun flush() = out.flush()
        override fun close() = out.close()
    }

    /** 照 CopyMoveTask／還原的做法清掉沒抄好的目的檔（真的檔案） */
    private fun cleanup(trace: AzuTransfer.Trace, source: File, dest: File, delete: () -> Boolean = { dest.delete(); !dest.exists() }): AzuTransfer.Cleanup =
        AzuTransfer.cleanup(
            trace,
            exists = { dest.exists() },
            stat = {
                var size = -1L
                val now = AzuHash.sha256({ dest.inputStream() }) { size = it }
                if (now == null) null else size to now
            },
            isSourcePrefix = { n -> AzuTransfer.samePrefix({ source.inputStream() }, { dest.inputStream() }, n) },
            delete = delete,
        )

    @Test fun copy_returnsTheHashOfWhatWasWritten_andTracesIt() {
        val out = ByteArrayOutputStream()
        val trace = AzuTransfer.Trace()
        val sha = AzuTransfer.copy(bytes.size.toLong(), { bytes.inputStream() }, { out }, { out.toByteArray().inputStream() }, trace) {}
        assertEquals(AzuHash.sha256(bytes), sha)
        assertTrue(trace.created)
        assertTrue(trace.closed)
        assertEquals(bytes.size.toLong(), trace.written)
        assertEquals(bytes.size.toLong(), trace.attempted)
        assertEquals(sha, trace.sha)
        // 複製（不讀回）也交回同一個雜湊
        assertEquals(sha, AzuTransfer.copy(bytes.size.toLong(), { bytes.inputStream() }, { ByteArrayOutputStream() }, null) {})
        // 沒建出輸出：什麼都沒記（之後也就沒有東西可以清）
        val none = AzuTransfer.Trace()
        assertThrows(IOException::class.java) { AzuTransfer.copy(1, { null }, { error("不應建立輸出") }, null, none) {} }
        assertFalse(none.created)
        assertNull(none.sha)
        val noOutput = AzuTransfer.Trace()
        assertThrows(IOException::class.java) { AzuTransfer.copy(bytes.size.toLong(), { bytes.inputStream() }, { null }, null, noOutput) {} }
        assertFalse(noOutput.created)
    }

    @Test fun createNew_neverOpensAFileThatIsAlreadyThere() {
        val existing = tmp.newFile("azu27g_a.jpg").apply { writeBytes(bytes) }
        assertThrows(AzuTransfer.TargetExists::class.java) { AzuTransfer.createNew(existing) }
        assertArrayEquals("已經在那裡的檔一個位元組都沒動（沒有被清空）", bytes, existing.readBytes())
        // 空的也一樣不開
        val empty = tmp.newFile("azu27g_empty.jpg")
        assertThrows(AzuTransfer.TargetExists::class.java) { AzuTransfer.createNew(empty) }
        // 不存在：建新的
        val fresh = File(tmp.root, "azu27g_new.jpg")
        AzuTransfer.createNew(fresh).use { it.write(bytes, 0, 10) }
        assertEquals(10L, fresh.length())
        // 資料夾不在：建不出來是一般的錯誤，不是「已經有檔」，也不會留下東西
        val e = assertThrows(IOException::class.java) { AzuTransfer.createNew(File(tmp.root, "nowhere/azu27g_x.jpg")) }
        assertFalse(e is AzuTransfer.TargetExists)
        assertFalse(File(tmp.root, "nowhere").exists())
    }

    @Test fun nameTakenBetweenTheCheckAndTheCreate_theOtherFileIsNotTruncated() {
        // 原本：先看「不存在」→（這中間別的 App 存了一張同名的）→ 開輸出，那一張被清空再蓋掉
        val source = tmp.newFile("azu27g_src.jpg").apply { writeBytes(bytes) }
        val dest = File(tmp.root, "azu27g_dst.jpg")
        val othersPhoto = ByteArray(40_000) { (it % 7).toByte() }
        assertFalse("開始複製前看過：還沒有這個名字", dest.exists())
        val trace = AzuTransfer.Trace()
        assertThrows(AzuTransfer.TargetExists::class.java) {
            AzuTransfer.copy(bytes.size.toLong(), { source.inputStream() }, {
                dest.writeBytes(othersPhoto) // 輪到建立目的檔的前一刻，別的 App 先存了一張
                AzuTransfer.createNew(dest)
            }, { dest.inputStream() }, trace) {}
        }
        assertArrayEquals("別人的照片沒有被清空", othersPhoto, dest.readBytes())
        assertFalse("這次什麼都沒建，之後也不會去清它", trace.created)
        assertEquals(AzuTransfer.Cleanup.NOT_OURS, cleanup(trace, source, dest))
        assertTrue(dest.exists())
    }

    @Test fun failedMove_destinationReplacedByAnotherApp_isNotDeleted() {
        val source = tmp.newFile("azu27g_src.jpg").apply { writeBytes(bytes) }
        val dest = File(tmp.root, "azu27g_dst.jpg")
        // 一樣大的另一張照片
        val othersPhoto = ByteArray(bytes.size) { (it % 7).toByte() }
        val trace = AzuTransfer.Trace()
        val broken = assertThrows(AzuTransfer.Broken::class.java) {
            AzuTransfer.copy(bytes.size.toLong(), { source.inputStream() }, { AzuTransfer.createNew(dest) }, {
                // 目的檔寫完關好之後、讀回比對之前：別的 App 把它換成另一張照片
                dest.writeBytes(othersPhoto)
                dest.inputStream()
            }, trace) {}
        }
        assertEquals(AzuTransfer.Problem.TARGET_MISMATCH, broken.problem)
        // 原本：這次開過那個路徑的輸出（created）就把它當成沒抄好的殘檔刪掉
        assertTrue(trace.created)
        assertEquals(AzuTransfer.Cleanup.NOT_OURS, cleanup(trace, source, dest))
        assertArrayEquals("別人的照片一個位元組都沒少", othersPhoto, dest.readBytes())
        assertArrayEquals("原檔也還在", bytes, source.readBytes())

        // 換成大小不一樣的也一樣不刪
        val dest2 = File(tmp.root, "azu27g_dst2.jpg")
        val small = ByteArray(1234) { 5 }
        val trace2 = AzuTransfer.Trace()
        assertThrows(AzuTransfer.Broken::class.java) {
            AzuTransfer.copy(bytes.size.toLong(), { source.inputStream() }, { AzuTransfer.createNew(dest2) }, {
                dest2.writeBytes(small)
                dest2.inputStream()
            }, trace2) {}
        }
        assertEquals(AzuTransfer.Cleanup.NOT_OURS, cleanup(trace2, source, dest2))
        assertArrayEquals(small, dest2.readBytes())
    }

    @Test fun failedCopy_ourOwnHalfWrittenFile_isRemoved() {
        val source = tmp.newFile("azu27g_src.jpg").apply { writeBytes(bytes) }
        // 寫到一半空間滿了：留下的是這次寫成功的前半 → 證明得了，清掉
        val dest = File(tmp.root, "azu27g_half.jpg")
        val trace = AzuTransfer.Trace()
        assertThrows(IOException::class.java) {
            AzuTransfer.copy(bytes.size.toLong(), { source.inputStream() }, { Failing(AzuTransfer.createNew(dest), 70_000L, partial = 0) }, null, trace) {}
        }
        assertTrue(trace.created)
        assertFalse(trace.closed)
        assertEquals(dest.length(), trace.written)
        assertTrue(trace.written in 1 until bytes.size.toLong())
        assertTrue(trace.attempted > trace.written)
        assertEquals(AzuHash.sha256(bytes.copyOf(trace.written.toInt())), trace.sha)
        assertEquals(AzuTransfer.Cleanup.REMOVED, cleanup(trace, source, dest))
        assertFalse(dest.exists())

        // 出錯的那一塊已經寫進去一部分：比寫成功的多一點，是來源的前面那一段 → 也證明得了
        val dest2 = File(tmp.root, "azu27g_half2.jpg")
        val trace2 = AzuTransfer.Trace()
        assertThrows(IOException::class.java) {
            AzuTransfer.copy(bytes.size.toLong(), { source.inputStream() }, { Failing(AzuTransfer.createNew(dest2), 70_000L, partial = 1000) }, null, trace2) {}
        }
        assertEquals(trace2.written + 1000L, dest2.length())
        assertEquals(AzuTransfer.Cleanup.REMOVED, cleanup(trace2, source, dest2))
        assertFalse(dest2.exists())

        // 整份寫完、但來源途中變大了（跟預期的大小不符）：那一份還是這次寫的 → 清掉
        val dest3 = File(tmp.root, "azu27g_whole.jpg")
        val trace3 = AzuTransfer.Trace()
        assertThrows(AzuTransfer.Broken::class.java) {
            AzuTransfer.copy(bytes.size.toLong() - 5, { source.inputStream() }, { AzuTransfer.createNew(dest3) }, null, trace3) {}
        }
        assertTrue(trace3.closed)
        assertEquals(AzuTransfer.Cleanup.REMOVED, cleanup(trace3, source, dest3))
        assertFalse(dest3.exists())
        assertArrayEquals("來源從頭到尾沒動", bytes, source.readBytes())
    }

    @Test fun failedCopy_halfWrittenFileReplacedMeanwhile_isNotDeleted() {
        val source = tmp.newFile("azu27g_src.jpg").apply { writeBytes(bytes) }
        fun halfWritten(name: String, partial: Int = 0): kotlin.Pair<File, AzuTransfer.Trace> {
            val dest = File(tmp.root, name)
            val trace = AzuTransfer.Trace()
            assertThrows(IOException::class.java) {
                AzuTransfer.copy(bytes.size.toLong(), { source.inputStream() }, { Failing(AzuTransfer.createNew(dest), 70_000L, partial) }, null, trace) {}
            }
            return dest to trace
        }
        // 別的 App 換成一張剛好跟「這次寫成功的量」一樣大的照片：內容對不上，不刪
        val (a, traceA) = halfWritten("azu27g_a.jpg")
        val sameSize = ByteArray(traceA.written.toInt()) { 3 }
        a.writeBytes(sameSize)
        assertEquals(AzuTransfer.Cleanup.NOT_OURS, cleanup(traceA, source, a))
        assertArrayEquals(sameSize, a.readBytes())
        // 換成大小落在「寫成功～交出去寫」之間、但不是來源前段的：不刪
        val (b, traceB) = halfWritten("azu27g_b.jpg", partial = 1000)
        val between = ByteArray(traceB.written.toInt() + 500) { 9 }
        b.writeBytes(between)
        assertEquals(AzuTransfer.Cleanup.NOT_OURS, cleanup(traceB, source, b))
        assertArrayEquals(between, b.readBytes())
        // 換成比較大的、比較小的：都不刪
        val (c, traceC) = halfWritten("azu27g_c.jpg")
        c.writeBytes(ByteArray(bytes.size + 10) { 1 })
        assertEquals(AzuTransfer.Cleanup.NOT_OURS, cleanup(traceC, source, c))
        c.writeBytes(ByteArray(10) { 1 })
        assertEquals(AzuTransfer.Cleanup.NOT_OURS, cleanup(traceC, source, c))
        assertEquals(10L, c.length())
    }

    @Test fun cleanup_reportsWhatReallyHappened() {
        val source = tmp.newFile("azu27g_src.jpg").apply { writeBytes(bytes) }
        val dest = File(tmp.root, "azu27g_dst.jpg")
        val trace = AzuTransfer.Trace()
        assertThrows(IOException::class.java) {
            AzuTransfer.copy(bytes.size.toLong(), { source.inputStream() }, { Failing(AzuTransfer.createNew(dest), 70_000L, 0) }, null, trace) {}
        }
        // 是自己的但刪不掉：照實回報（告訴使用者可以自己刪），檔案還在
        assertEquals(AzuTransfer.Cleanup.CANT_DELETE, cleanup(trace, source, dest) { false })
        assertTrue(dest.exists())
        // 讀不到現在的內容：證明不了，不刪
        var deleted = false
        assertEquals(
            AzuTransfer.Cleanup.NOT_OURS,
            AzuTransfer.cleanup(trace, exists = { true }, stat = { null }, isSourcePrefix = { true }, delete = { deleted = true; true }),
        )
        // 核對時出錯：不刪
        assertEquals(
            AzuTransfer.Cleanup.NOT_OURS,
            AzuTransfer.cleanup(trace, exists = { throw SecurityException() }, stat = { null }, isSourcePrefix = { true }, delete = { deleted = true; true }),
        )
        assertFalse(deleted)
        // 已經不在了：沒東西要清，也不叫刪除
        dest.delete()
        assertEquals(AzuTransfer.Cleanup.GONE, cleanup(trace, source, dest) { deleted = true; true })
        assertFalse(deleted)
    }

    @Test fun partialIsOurs_onlyWhatWeProvablyWrote() {
        fun trace(written: Long, attempted: Long, sha: String?, closed: Boolean, created: Boolean = true) = AzuTransfer.Trace().also {
            it.created = created
            it.written = written
            it.attempted = attempted
            it.sha = sha
            it.closed = closed
        }
        val yes: (Long) -> Boolean = { true }
        val no: (Long) -> Boolean = { false }
        val half = trace(100, 160, "aa", closed = false)
        assertTrue("大小、雜湊都等於這次寫成功的", AzuTransfer.partialIsOurs(half, 100, "aa", no))
        assertFalse("一樣大、內容不同", AzuTransfer.partialIsOurs(half, 100, "bb", yes))
        assertFalse("讀不到雜湊", AzuTransfer.partialIsOurs(half, 100, null, yes))
        assertTrue("最後一塊寫到一半：是來源的前段", AzuTransfer.partialIsOurs(half, 130, "cc", yes))
        assertTrue(AzuTransfer.partialIsOurs(half, 160, "cc", yes))
        assertFalse("最後一塊寫到一半：不是來源的前段", AzuTransfer.partialIsOurs(half, 130, "cc", no))
        assertFalse("比交出去寫的還大", AzuTransfer.partialIsOurs(half, 161, "cc", yes))
        assertFalse("比寫成功的還小", AzuTransfer.partialIsOurs(half, 99, "cc", yes))
        assertFalse("讀不到大小", AzuTransfer.partialIsOurs(half, null, "aa", yes))
        assertFalse("核對時出錯", AzuTransfer.partialIsOurs(half, 130, "cc") { throw IOException() })
        val done = trace(100, 100, "aa", closed = true)
        assertTrue(AzuTransfer.partialIsOurs(done, 100, "aa", no))
        assertFalse(AzuTransfer.partialIsOurs(done, 100, "bb", yes))
        assertFalse("整份寫完關好了，大小卻不一樣", AzuTransfer.partialIsOurs(done, 101, "aa", yes))
        assertFalse(AzuTransfer.partialIsOurs(done, 50, "aa", yes))
        assertFalse("沒建過輸出", AzuTransfer.partialIsOurs(trace(0, 0, null, closed = false, created = false), 0, "aa", yes))
        assertFalse("沒算到雜湊", AzuTransfer.partialIsOurs(trace(100, 160, null, closed = false), 100, "aa", yes))
    }

    @Test fun samePrefix_exactlyTheFirstNBytes() {
        val n = 70_000
        assertTrue(AzuTransfer.samePrefix({ bytes.inputStream() }, { bytes.copyOf(n).inputStream() }, n.toLong()))
        assertTrue("整份也算", AzuTransfer.samePrefix({ bytes.inputStream() }, { bytes.clone().inputStream() }, bytes.size.toLong()))
        assertFalse("目的檔比說的長", AzuTransfer.samePrefix({ bytes.inputStream() }, { bytes.copyOf(n + 1).inputStream() }, n.toLong()))
        assertFalse("目的檔比說的短", AzuTransfer.samePrefix({ bytes.inputStream() }, { bytes.copyOf(n - 1).inputStream() }, n.toLong()))
        val changed = bytes.copyOf(n).apply { this[66_000] = (this[66_000] + 1).toByte() }
        assertFalse("中間一個位元組不一樣", AzuTransfer.samePrefix({ bytes.inputStream() }, { changed.inputStream() }, n.toLong()))
        assertFalse("來源比較短", AzuTransfer.samePrefix({ bytes.copyOf(100).inputStream() }, { bytes.copyOf(n).inputStream() }, n.toLong()))
        assertFalse(AzuTransfer.samePrefix({ null }, { bytes.inputStream() }, 10))
        assertFalse(AzuTransfer.samePrefix({ bytes.inputStream() }, { null }, 10))
        assertFalse(AzuTransfer.samePrefix({ throw IOException() }, { bytes.inputStream() }, 10))
        assertTrue("空檔是任何檔的前段", AzuTransfer.samePrefix({ bytes.inputStream() }, { ByteArray(0).inputStream() }, 0))
        assertFalse(AzuTransfer.samePrefix({ bytes.inputStream() }, { ByteArray(1).inputStream() }, 0))
    }

    @Test(timeout = 20_000) fun readThatNeverMoves_isAnError_notAnEndlessLoop() {
        // 讀不動（要了卻一直回 0 個位元組）：原本逐位元組比對會在這裡無限空轉
        val stalled = { object : java.io.InputStream() {
            override fun read(): Int = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int = 0
        } }
        assertFalse(AzuTransfer.sameContent(stalled, { bytes.inputStream() }))
        assertFalse(AzuTransfer.sameContent({ bytes.inputStream() }, stalled))
        assertFalse(AzuTransfer.samePrefix(stalled, { bytes.inputStream() }, 10))
        assertFalse(AzuTransfer.samePrefix({ bytes.inputStream() }, stalled, 10))
    }
}
