package org.fossify.commons.helpers

import org.fossify.commons.extensions.azuSkipDirectDelete
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * azu27 第七輪（原則 1、3、7；Claude 建議 5、Codex 第 24 項）：內容雜湊。
 * 抄的時候邊抄邊算一次，之後「還是不是那一份」都比雜湊；讀不到、讀到一半斷掉、讀不動，一律當成對不上（null），不能當成一樣。
 */
class AzuHashTest {
    /** 一次只吐幾個位元組的串流（像記憶卡、文件提供者）；[failAt] 讀到第幾個位元組丟錯誤；[stallAt] 之後一直回 0 */
    private class Slow(private val data: ByteArray, private val chunk: Int, private val failAt: Int = -1, private val stallAt: Int = -1) : InputStream() {
        private var pos = 0
        var closed = false
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (failAt in 0..pos) throw IOException("讀到一半斷掉")
            if (stallAt in 0..pos) return 0
            if (pos >= data.size) return -1
            var n = minOf(chunk, len, data.size - pos)
            if (failAt > pos) n = minOf(n, failAt - pos)
            if (stallAt > pos) n = minOf(n, stallAt - pos)
            System.arraycopy(data, pos, b, off, n)
            pos += n
            return n
        }

        override fun close() {
            closed = true
        }
    }

    private val abc = "abc".toByteArray()

    @Test
    fun knownValues() {
        // SHA-256 的公開測試值
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", AzuHash.sha256(ByteArray(0)))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", AzuHash.sha256(abc))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", AzuHash.sha256({ ByteArrayInputStream(abc) }))
        assertEquals("空檔也算得出來", AzuHash.sha256(ByteArray(0)), AzuHash.sha256({ ByteArrayInputStream(ByteArray(0)) }))
    }

    @Test
    fun streamedHashEqualsWholeHash_howeverTheStreamIsChopped() {
        val data = ByteArray(300_000) { (it * 31 + it / 7).toByte() }
        val whole = AzuHash.sha256(data)
        var size = -1L
        for (chunk in listOf(1, 7, 4096, 65_536, 1_000_000)) {
            val s = Slow(data, chunk)
            assertEquals("一次讀 $chunk 個", whole, AzuHash.sha256({ s }) { size = it })
            assertEquals(data.size.toLong(), size)
            assertTrue("讀完要關檔", s.closed)
        }
    }

    @Test
    fun oneByteDifferent_sameSize_isADifferentHash() {
        val a = ByteArray(100_000) { 3 }
        val b = a.copyOf().also { it[99_999] = 4 }
        assertNotEquals(AzuHash.sha256(a), AzuHash.sha256(b))
        assertNotEquals("少一個位元組也不一樣", AzuHash.sha256(a), AzuHash.sha256(a.copyOf(99_999)))
    }

    @Test
    fun cannotRead_isNull_neverAHashOfHalfTheFile() {
        val data = ByteArray(200_000) { 9 }
        assertNull("打不開", AzuHash.sha256({ null }))
        assertNull("打開就丟錯誤", AzuHash.sha256({ throw IOException("沒權限") }))
        val broken = Slow(data, 4096, failAt = 150_000)
        assertNull("讀到一半斷掉：不能回傳前半段的雜湊", AzuHash.sha256({ broken }))
        assertTrue(broken.closed)
        // Codex 第 24 項：串流一直回 0（讀不動）——不能無限等，也不能當成讀完了
        val stuck = Slow(data, 4096, stallAt = 100_000)
        var size = -1L
        assertNull("讀不動：不能回傳前半段的雜湊", AzuHash.sha256({ stuck }) { size = it })
        assertEquals("沒讀完就不回報大小", -1L, size)
        assertTrue(stuck.closed)
        assertNull("檔案不在", AzuHash.sha256({ File("沒有這個檔-azu27g").inputStream() }))
    }

    @Test
    fun copy_writesEveryByteAndReturnsTheHashOfWhatWasRead() {
        val data = ByteArray(250_001) { (it % 251).toByte() }
        for (chunk in listOf(1, 1000, 65_536, 400_000)) {
            val out = ByteArrayOutputStream()
            val c = AzuHash.copy(Slow(data, chunk), out)
            assertArrayEquals(data, out.toByteArray())
            assertEquals(data.size.toLong(), c.size)
            assertEquals(AzuHash.sha256(data), c.sha)
        }
        val empty = AzuHash.copy(ByteArrayInputStream(ByteArray(0)), ByteArrayOutputStream())
        assertEquals(0L, empty.size)
        assertEquals(AzuHash.sha256(ByteArray(0)), empty.sha)
    }

    @Test
    fun copy_failsLoudly_whenReadingBreaksOrStalls() {
        val data = ByteArray(100_000) { 1 }
        try {
            AzuHash.copy(Slow(data, 4096, failAt = 50_000), ByteArrayOutputStream())
            fail("讀到一半斷掉要丟錯誤，不能當成抄完")
        } catch (expected: IOException) {
        }
        try {
            AzuHash.copy(Slow(data, 4096, stallAt = 50_000), ByteArrayOutputStream())
            fail("讀不動要丟錯誤，不能無限等、也不能當成抄完")
        } catch (expected: IOException) {
        }
        // 寫不進去（空間不夠…）也要丟錯誤
        val full = object : java.io.OutputStream() {
            var written = 0
            override fun write(b: Int) = throw UnsupportedOperationException()
            override fun write(b: ByteArray, off: Int, len: Int) {
                written += len
                if (written > 30_000) throw IOException("空間不夠")
            }
        }
        try {
            AzuHash.copy(Slow(data, 4096), full)
            fail("寫不進去要丟錯誤")
        } catch (expected: IOException) {
        }
    }

    @Test
    fun longHash_reportsItIsStillWorking() {
        // 算很久的雜湊每隔一段回報一次「還在做事」，排隊中的系統確認才不會被當成卡住
        AzuSystemAsk.resetForTest()
        var now = 1_000L
        AzuSystemAsk.clock = { now }
        val owner = Any()
        var answer: AzuSystemAsk.Answer? = null
        AzuSystemAsk.submit(owner, AzuSystemAsk.Kind.DELETE, { /* 送出前的核對還在算 */ }) { answer = it }
        // 一直沒動靜：到了時間就當成卡住
        now += AzuSystemAsk.STUCK_TIMEOUT_MS - 1_000L
        AzuSystemAsk.tick()
        assertNull(answer)
        // 這時候算了 20 MB 的雜湊（每 8 MB 回報一次）
        val running = AzuHash.Running()
        val buf = ByteArray(1024 * 1024)
        repeat(20) { running.update(buf, 0, buf.size) }
        assertEquals(20L * 1024 * 1024, running.size)
        now += 2_000L
        AzuSystemAsk.tick()
        assertNull("還在做事：不算卡住", answer)
        now += AzuSystemAsk.STUCK_TIMEOUT_MS
        AzuSystemAsk.tick()
        assertEquals("真的沒動靜了才當成結果不明", AzuSystemAsk.Answer.UNKNOWN, answer)
        AzuSystemAsk.resetForTest()
    }

    // ---------------- 刪除時的核對（Claude 建議 5、Claude 小問題 7） ----------------

    @Test
    fun skipDirectDelete_onlyWhenTheDirectDeleteCannotWork() {
        // Android 11 以上、檔案在、這個 App 寫不了：直接刪一定失敗，不白白先核對一次、也不試著直接刪
        assertTrue(azuSkipDirectDelete(isRPlus = true, onOtg = false, exists = true, canWrite = false))
        // 寫得了（自己建的、有「所有檔案」權限）：照舊先核對再直接刪
        assertFalse(azuSkipDirectDelete(isRPlus = true, onOtg = false, exists = true, canWrite = true))
        // Android 10 以下：照舊
        assertFalse(azuSkipDirectDelete(isRPlus = false, onOtg = false, exists = true, canWrite = false))
        // 隨身碟：本來就不直接刪
        assertFalse(azuSkipDirectDelete(isRPlus = true, onOtg = true, exists = true, canWrite = false))
        // 檔案已經不在：照舊（當成已經刪掉）
        assertFalse(azuSkipDirectDelete(isRPlus = true, onOtg = false, exists = false, canWrite = false))
    }

    @Test
    fun skippingTheDirectDelete_stillChecksBeforeEveryRealDelete() {
        // azu27 第七輪工作包 3（原則 3；Codex 第 3 項）：這個測試的字串檢查換成更嚴的。
        // 原本檢查「直接刪之前有一行 watch.passes」「授權回來有 if (stillOk()) 才刪」——核對和刪除是分開的兩步，
        // 中間可以被插進來（等太久不等了之後授權才回來，照樣走到刪除）。
        // 現在每一個真的刪的動作都要包在「核對通過就馬上刪」裡（deleteIfPasses／guarded），作廢之後一律不刪；
        // 行為見 AzuDeleteWatchTest（closed_*、closedWhileStillVerifying_*、closeWaitsFor*）和 AzuSourceDeleteTest（waitingForTheGrant_*）
        val roots = listOf(File("src/main/kotlin"), File("commons/src/main/kotlin"), File("commons/commons/src/main/kotlin"))
        val act = File(roots.first { it.isDirectory }, "org/fossify/commons/extensions/Activity.kt").readText().replace("\r\n", "\n")
        val body = act.substringAfter("fun BaseSimpleActivity.deleteFileBg(").substringBefore("\nprivate fun BaseSimpleActivity.deleteSdk30(")
        // 跳過的時候絕不直接刪（呼叫端已經核對過、試過直接刪的也跳過）
        assertTrue(body.contains("val skipDirect = watch != null && (watch.directTried || azuSkipDirectDelete(isRPlus(), onOtg, file.exists(), file.canWrite()))"))
        assertTrue(body.contains("if (!skipDirect && !onOtg) {"))
        val direct = body.substringAfter("if (!skipDirect && !onOtg) {").substringBefore("if (fileDeleted) {")
        assertEquals("直接刪只在這一段裡", Regex("""file\.delete\(\)""").findAll(body).count(), Regex("""file\.delete\(\)""").findAll(direct).count())
        // 有核對的：核對通過就馬上刪，核對不過整個不刪（回報沒刪）；沒有核對的一般刪除才直接刪
        assertEquals(2, Regex("""file\.delete\(\)""").findAll(direct).count())
        assertTrue(direct.contains("} else if (watch == null) {\n                fileDeleted = file.delete()\n            } else {"))
        val checked = direct.substringAfter("} else {")
        assertTrue(checked.indexOf("val removed = watch.deleteIfPasses<Boolean?>(path, null) { file.delete() }") in 0 until checked.indexOf("if (removed == null) {\n                    callback?.invoke(false)\n                    return\n                }"))
        assertFalse("核對和刪除不能再是分開的兩步", body.contains("stillOk()"))
        assertFalse(body.contains("watch.passes(path)"))
        // 跳過之後會走到的每一條路，刪之前都核對：要授權的包在 guarded 裡（授權回來、在背景、核對通過才刪）
        listOf(
            "trySAFFileDelete(fileDirItem, allowDeleteFolder) { ok -> deleted = ok }",
            "deleteDocumentWithSAFSdk30(fileDirItem, allowDeleteFolder) { ok -> deleted = ok }",
        ).forEach { call ->
            val at = body.indexOf(call)
            assertTrue(call, at > 0)
            assertTrue(call, Regex("""ensureBackgroundThread \{\s+callback\?\.invoke\(guarded \{\s+var deleted = false\s+$""").containsMatchIn(body.substring(0, at)))
        }
        // 要系統確認的：送出前核對（見 azuDeleteSDK30Paths）
        assertEquals(2, Regex("""deleteSdk30\(fileDirItem, callback, watch\)""").findAll(body).count())
        val request = act.substringAfter("private fun BaseSimpleActivity.azuDeleteSDK30Paths(").substringBefore("\nprivate fun BaseSimpleActivity.deleteFilesCasual(")
        val verify = request.substringAfter("verify = {").substringBefore("},")
        assertTrue(verify.contains("watch.passes(it)"))
        assertTrue("核對每一張都回報還在做事", verify.indexOf("org.fossify.commons.helpers.AzuSystemAsk.beat()") in 0 until verify.indexOf("watch.passes(it)"))
        // Codex 第 24 項：授權框跳出來過的話回呼在主執行緒；整批刪除一律回背景才核對、才刪
        val bg = act.substringAfter("fun BaseSimpleActivity.deleteFilesBg(").substringBefore("\nprivate fun BaseSimpleActivity.azuDeleteSDK30Paths(")
        assertTrue(bg.contains("ensureBackgroundThread { deleteFilesCasual(files, allowDeleteFolder, callback, watch) }"))
    }

    @Test
    fun watch_keepsEachKindOfEvidenceApart() {
        val asked = ArrayList<Pair<Int, List<String>>>()
        val done = ArrayList<Pair<Int, Boolean>>()
        val watch = AzuDeleteWatch(
            check = { it != "/changed.jpg" },
            beforeRequest = { id, paths -> asked.add(id to paths); paths.filter { it != "/norecord.jpg" } },
            afterRequest = { id, over -> done.add(id to over) },
        )
        assertTrue(watch.passes("/a.jpg"))
        assertFalse("核對不過的不刪", watch.passes("/changed.jpg"))
        // 送系統確認之前：呼叫端記得下來的才送
        assertEquals(listOf("/a.jpg", "/b.jpg"), watch.requesting(7, listOf("/a.jpg", "/norecord.jpg", "/b.jpg")))
        assertEquals(listOf(7 to listOf("/a.jpg", "/norecord.jpg", "/b.jpg")), asked)
        assertEquals("核對不過、記不下來的都算跳過", setOf("/changed.jpg", "/norecord.jpg"), watch.skipped.toSet())
        // 系統回了允許、自己刪成功、結果不明：三種分開記，互不相干
        watch.markAllowed(listOf("/a.jpg"))
        watch.markDeleted("/c.jpg")
        watch.markUnknown(listOf("/b.jpg"))
        assertEquals(setOf("/a.jpg"), watch.allowed.toSet())
        assertEquals(setOf("/c.jpg"), watch.deleted.toSet())
        assertEquals(setOf("/b.jpg"), watch.unknown.toSet())
        watch.requestDone(7, false)
        assertEquals(listOf(7 to false), done)
        // 呼叫端的回呼出錯：送出前出錯＝一張都不送；結果回來時出錯不能影響結算
        val bad = AzuDeleteWatch(beforeRequest = { _, _ -> throw IllegalStateException("記不下來") }, afterRequest = { _, _ -> throw IllegalStateException() })
        assertTrue(bad.requesting(1, listOf("/x.jpg")).isEmpty())
        assertEquals(setOf("/x.jpg"), bad.skipped.toSet())
        bad.requestDone(1, true)
    }
}
