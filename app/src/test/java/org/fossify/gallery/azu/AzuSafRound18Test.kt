package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuTakenKeep
import org.fossify.commons.helpers.AzuTakenKeep.Taken
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * azu27 第十八輪（Codex 抽查第十七輪）：「待確認的照片先不再寫」只記在記憶體裡，App 重開就忘了——
 * 60 秒內重開（救回不碰剛寫的紀錄）、超過 60 秒但救回還沒輪到、救回失敗（記憶卡授權失效），都能再寫同一張。
 * 交換紀錄本來就在磁碟上：開 App 時照紀錄重建「先不再寫」的清單，紀錄收掉才放行。
 * 另外：同一張照片用文件網址（content://…externalstorage…）表示時要對回同一個鍵。
 */
class AzuSafRound18Test {
    @get:Rule
    val tmp = TemporaryFolder()

    private val t0 = 1684030830000L
    private val name = "乙.jpg"
    private val orig = ByteArray(3000) { (it * 7 + 1).toByte() }
    private val new = ByteArray(5000) { (it * 11 + 3).toByte() }
    private val other = ByteArray(4000) { (it * 5 + 9).toByte() }
    private val takenOfB = "v:1500000000000"
    private val valueA = Taken.Value(t0)

    private lateinit var card: File
    private lateinit var app: File
    private lateinit var safDir: File

    @Before
    fun setUp() {
        AzuSafeWrite.resetDirectForTest()
        AzuTakenKeep.clearForTest()
        card = tmp.newFolder("card")
        app = tmp.newFolder("app")
        AzuSafeWrite.init(app)
        AzuDirectJournal.resetForTest(tmp.newFolder("direct"))
        safDir = File(app, "azu_safe_write_saf")
    }

    @After
    fun tearDown() {
        AzuDirectJournal.resetForTest(null)
        AzuSafeWrite.resetDirectForTest()
        AzuTakenKeep.clearForTest()
    }

    private class Killed : Error()

    /**
     * 拿 [dir] 當記憶卡的資料夾。[killAfterRenames]：第幾次改名做完就被砍掉；[blindAfterSwap]：新內容換上目標的名字之後，
     * 目標就讀不回來（存檔的讀回核對會失敗＝待確認）；[blind]：現在讀不到的檔名
     */
    private class Folder(val dir: File) : AzuDocSwap.Docs {
        var refuse = false
        var killAfterRenames = -1
        var blindAfterSwap = false
        var blind: String? = null
        var renames = 0
        var mutations = 0
        var dead = false
        private fun alive() {
            if (dead) throw Killed()
        }

        override fun exists(name: String): Boolean {
            alive()
            return File(dir, name).isFile
        }

        override fun create(name: String): OutputStream? {
            alive()
            mutations++
            return File(dir, name).takeIf { !it.exists() }?.let { FileOutputStream(it) }
        }

        override fun open(name: String): InputStream? {
            alive()
            if (name == blind) return null
            return File(dir, name).takeIf { it.isFile }?.inputStream()
        }

        override fun rename(from: String, to: String): Boolean {
            alive()
            mutations++
            renames++
            if (refuse || File(dir, to).exists()) return false
            val ok = File(dir, from).renameTo(File(dir, to))
            if (ok && blindAfterSwap && from.endsWith(".azusave.tmp")) blind = to
            if (renames == killAfterRenames) dead = true
            return ok
        }

        override fun delete(name: String): Boolean {
            alive()
            mutations++
            return File(dir, name).delete()
        }
    }

    private fun journals() = safDir.listFiles()?.filter { it.isFile } ?: emptyList()
    private fun tmpFiles() = card.list()!!.filter { it.endsWith(".azusave.tmp") }
    private fun oldFiles() = card.list()!!.filter { it.endsWith(".azuold.tmp") }

    /** 資料夾現在的樣子：每個檔的名字、大小、修改時間、內容 */
    private fun snapshot() = card.listFiles()!!.sortedBy { it.name }.map { listOf(it.name, it.length(), it.lastModified(), it.readBytes().contentHashCode()) }

    private fun save(docs: AzuDocSwap.Docs, target: File, bytes: ByteArray = new, stamp: AzuSafeWrite.Stamp? = null, wrote: () -> Unit = {}): String? = try {
        AzuSafeWrite.replaceInDocs(docs, target, verify = { d, n -> (d.open(n)?.use { it.readBytes() }?.size ?: 0) == bytes.size }, newFileTime = 0L, stamp = stamp) { out ->
            wrote()
            out.write(bytes)
            true
        }.name
    } catch (_: Killed) {
        null
    }

    private class Recovered(val items: List<AzuDirectRecover.Item>, val told: List<String>)

    private fun launch(docs: AzuDocSwap.Docs): Recovered {
        safDir.listFiles()?.forEach { it.setLastModified(System.currentTimeMillis() - 120_000L) }
        val told = ArrayList<String>()
        val items = AzuSafeWrite.recoverSafIn(
            { docs }, true,
            editedAside = { _, _, edited, _ -> told.add(edited) },
            setAside = { _, _, original, edited ->
                told.add(original)
                if (edited != null) told.add(edited)
            },
        )
        return Recovered(items, told)
    }

    /** App 整個關掉再開（這次開著期間記在記憶體裡的都沒了） */
    private fun restart() {
        AzuSafeWrite.resetDirectForTest()
        AzuSafeWrite.init(app)
    }

    /** 原圖（拍攝時間 B）照它自己編輯（登記拍攝時間 A） */
    private fun original(): File {
        val f = File(card, name).apply { writeBytes(orig); setLastModified(t0) }
        AzuSafeWrite.takenProbe = { takenOfB }
        AzuTakenKeep.keep(f.absolutePath, valueA, AzuTakenKeep.newOp())
        return f
    }

    /** 存檔換上了新內容、卻讀不回來核對：待確認。目標是新圖，換下來的原圖還在，紀錄留著 */
    private fun pendingSave(bytes: ByteArray = new): Pair<Folder, File> {
        val f = original()
        val docs = Folder(card).apply { blindAfterSwap = true }
        assertEquals("PENDING", save(docs, f, bytes))
        assertArrayEquals(bytes, f.readBytes())
        assertArrayEquals("換下來的原圖還在", orig, File(card, oldFiles().single()).readBytes())
        assertEquals(1, journals().size)
        docs.blindAfterSwap = false
        docs.blind = null
        AzuSafeWrite.takenProbe = null
        AzuTakenKeep.clearForTest()
        return docs to f
    }

    private fun assertFinishedAsNewContent(r: Recovered, f: File, bytes: ByteArray = new) {
        val item = r.items.single()
        assertEquals(f, File(item.path))
        assertEquals("修改時間＝原本＋1 秒", t0 + 1000L, item.time)
        assertEquals("照那次編輯登記的拍攝時間", valueA, item.plan.keep)
        assertEquals(t0 + 1000L, f.lastModified())
        assertArrayEquals(bytes, f.readBytes())
        assertEquals("換下來的原圖核對過新內容才刪", listOf(name), card.list()!!.toList())
        assertTrue(journals().isEmpty())
    }

    private fun age() = safDir.listFiles()?.forEach { it.setLastModified(System.currentTimeMillis() - 120_000L) }

    private fun assertBlocked(docs: Folder, f: File) {
        val before = snapshot()
        val mutations = docs.mutations
        assertEquals("記憶卡交換", "PENDING", save(docs, f, other))
        assertEquals("改名換上", "PENDING", AzuSafeWrite.replace(f, verify = { true }, allowCopyFallback = false) { out ->
            out.write(other)
            true
        }.name)
        val direct = AzuSafeWrite.writeDirect(
            tmp.newFolder(), tmp.newFolder(), f.name, targetExists = true,
            open = { FileOutputStream(f) }, read = { f.inputStream() }, verify = { true }, target = f,
        ) { out ->
            out.write(other)
            true
        }
        assertNotEquals("打開目標寫", "OK", direct.name)
        assertEquals("資料夾完全沒動", before, snapshot())
        assertEquals(mutations, docs.mutations)
        assertEquals("沒有多一筆紀錄", 1, journals().size)
    }

    private fun assertSavesNormallyAfterRecovery(docs: Folder, f: File) {
        assertFinishedAsNewContent(launch(docs), f)
        val stamp = AzuSafeWrite.Stamp()
        assertEquals("OK", save(docs, f, other, stamp))
        assertEquals("照補好的值再加 1 秒，不是寫檔當下的時間", t0 + 2000L, stamp.time)
        assertEquals(t0 + 2000L, f.lastModified())
    }

    // ---------------------------------------------------------------- 重開 App 之後還是要擋

    @Test
    fun pendingSave_restartWithinAMinute_isStillBlocked() {
        val (docs, f) = pendingSave()
        // 照提示把相簿完全關掉、馬上再開：紀錄才剛寫，救回不碰它（當成可能正在存）。這時再存同一張，
        // 會拿寫檔當下的時間當原本的修改時間、拿可能被系統重掃洗掉的拍攝時間當原本的值——所以要照磁碟上的紀錄繼續擋
        restart()
        assertBlocked(docs, f)
        // 救回還是不碰剛寫的紀錄
        assertTrue(AzuSafeWrite.recoverSafIn({ docs }, true).isEmpty())
        assertBlocked(docs, f)
    }

    @Test
    fun pendingSave_restartLater_butRecoveryHasNotRunYet_isStillBlocked() {
        val (docs, f) = pendingSave()
        age()
        restart()
        // 開 App 的救回在背景跑，還沒輪到這一筆
        assertBlocked(docs, f)
        assertSavesNormallyAfterRecovery(docs, f)
    }

    @Test
    fun pendingSave_restart_recoveryCannotGetTheFolder_isStillBlocked() {
        val (docs, f) = pendingSave()
        age()
        restart()
        // 記憶卡的授權失效了：救回拿不到資料夾，紀錄留著
        assertTrue(AzuSafeWrite.recoverSafIn({ null }, true).isEmpty())
        assertEquals(1, journals().size)
        assertBlocked(docs, f)
        // 授權回來、救回做完才放行
        assertSavesNormallyAfterRecovery(docs, f)
    }

    @Test
    fun pendingSave_restart_recoveryCannotReadTheTarget_isStillBlocked() {
        val (docs, f) = pendingSave()
        age()
        restart()
        docs.blind = name
        assertTrue(launch(docs).items.isEmpty())
        docs.blind = null
        assertBlocked(docs, f)
        assertSavesNormallyAfterRecovery(docs, f)
    }

    @Test
    fun killedRightAfterTheSwap_restartWithinAMinute_isBlockedToo() {
        // 沒有回「待確認」就被砍掉的也一樣：目標已經是新內容、日期還沒補，紀錄在磁碟上
        val f = original()
        val docs = Folder(card).apply { killAfterRenames = 2 }
        assertNull(save(docs, f))
        docs.dead = false
        AzuSafeWrite.takenProbe = null
        AzuTakenKeep.clearForTest()
        restart()
        assertBlocked(docs, f)
        assertSavesNormallyAfterRecovery(docs, f)
    }

    @Test
    fun restart_doesNotBlockPhotosWithoutARecord() {
        val (docs, _) = pendingSave()
        restart()
        val g = File(card, "丙.jpg").apply { writeBytes(orig); setLastModified(t0) }
        assertEquals("OK", save(docs, g, other))
        assertEquals(t0 + 1000L, g.lastModified())
    }

    @Test
    fun restart_withARecordThatCannotBeRead_doesNotBreakAnything() {
        val (docs, _) = pendingSave()
        File(safDir, "deadbeef.txt").writeText("看不懂的內容")
        File(safDir, "0.txt.part").writeText("")
        restart()
        val g = File(card, "丙.jpg").apply { writeBytes(orig); setLastModified(t0) }
        assertEquals("OK", save(docs, g, other))
    }

    // ---------------------------------------------------------------- 同一張照片的另一種寫法：文件網址

    @Test
    fun documentUriOfACardPhoto_usesTheSameKeyAsItsPath() {
        // 記憶卡上的檔用文件網址開（編輯器收到 content://com.android.externalstorage.documents/…），對不回實際路徑時原本用網址當鍵：
        // 跟用路徑寫同一張的不是同一把寫入鎖，「先不再寫」也擋不到
        val uri = "content://com.android.externalstorage.documents/document/1234-5678%3ADCIM%2FCamera%2F%E4%B9%99.jpg"
        assertEquals(AzuSafeWrite.directKey("/storage/1234-5678/DCIM/Camera/乙.jpg", null), AzuSafeWrite.directKey(null, uri))
        val tree = "content://com.android.externalstorage.documents/tree/1234-5678%3ADCIM/document/1234-5678%3ADCIM%2FA%20B.jpg"
        assertEquals(AzuSafeWrite.directKey("/storage/1234-5678/DCIM/A B.jpg", null), AzuSafeWrite.directKey(null, tree))
    }

    @Test
    fun documentUri_isOnlyMappedWhenItIsExactlyACardDocument() {
        fun p(u: String) = AzuSafeWrite.pathOfDocumentUri(u)
        val base = "content://com.android.externalstorage.documents"
        assertEquals("/storage/1234-5678/DCIM/A.jpg", p("$base/document/1234-5678%3ADCIM%2FA.jpg"))
        assertEquals("/storage/1234-5678/a+b.jpg", p("$base/document/1234-5678%3Aa+b.jpg"))
        // 內部儲存空間交給 getRealPathFromURI（它知道實際的掛載點），這裡不猜
        assertNull(p("$base/document/primary%3ADCIM%2FA.jpg"))
        // 別家的網址、資料夾網址、想往上跳的、沒有相對路徑的：不對
        assertNull(p("content://media/external/images/media/12"))
        assertNull(p("content://com.android.providers.media.documents/document/image%3A12"))
        assertNull(p("$base/tree/1234-5678%3ADCIM"))
        assertNull(p("$base/document/1234-5678%3A..%2F..%2Fdata%2Fx.jpg"))
        assertNull(p("$base/document/1234-5678%3ADCIM%2F%2FA.jpg"))
        assertNull(p("$base/document/1234-5678%3A"))
        assertNull(p("$base/document/DCIM%2FA.jpg"))
        assertNull(p("$base/document/12%2F34%3AA.jpg"))
    }

    @Test
    fun cardPhotoOpenedByDocumentUri_isBlockedLikeItsPath() {
        val (_, f) = pendingSave()
        restart()
        // 這個測試的資料夾不在 /storage 底下：直接驗「網址對回來的鍵」被擋——同一個鍵就是同一把鎖、同一份清單
        val before = snapshot()
        val r = AzuSafeWrite.direct(
            AzuSafeWrite.DirectTarget(
                file = null, uri = "content://example/doc", name = f.name,
                presence = { AzuSafeWrite.Presence.HAS },
                open = { FileOutputStream(f) }, read = { f.inputStream() },
                timeOf = { f.lastModified() }, setTime = { true },
                lockPath = f.absolutePath,
            ),
            tmp.newFolder(), tmp.newFolder(), verify = { true },
        ) { out ->
            out.write(other)
            true
        }
        assertFalse(r.ok)
        assertEquals(AzuSafeWrite.Why.BLOCKED, r.why)
        assertEquals(before, snapshot())
    }

    // ---------------------------------------------------------------- 被擋到時請外面再跑一次救回

    @Test
    fun blockedSave_asksForAnotherRecovery_afterTheRecordIsOldEnough() {
        val asked = ArrayList<Long>()
        val f = original()
        val docs = Folder(card).apply { blindAfterSwap = true }
        AzuSafeWrite.recheck = { asked.add(it) }
        // 剛存到待確認：馬上排一次（等紀錄滿 60 秒，救回才肯碰）
        assertEquals("PENDING", save(docs, f))
        assertEquals(1, asked.size)
        assertTrue("等到救回肯碰這筆紀錄：${asked[0]}", asked[0] in 50_000L..61_000L)
        docs.blindAfterSwap = false
        docs.blind = null
        // 被擋到：再請一次
        assertEquals("PENDING", save(docs, f, other))
        assertEquals(2, asked.size)
        // 紀錄已經夠舊：不用等
        age()
        assertEquals("PENDING", save(docs, f, other))
        assertEquals(listOf(0L), asked.drop(2))
        // 沒被擋的照片不會去請
        val g = File(card, "丙.jpg").apply { writeBytes(orig); setLastModified(t0) }
        assertEquals("OK", save(docs, g, other))
        assertEquals(3, asked.size)
    }

    @Test
    fun blockedSave_whoseRecheckThrows_isStillJustBlocked() {
        val (docs, f) = pendingSave()
        AzuSafeWrite.recheck = { throw IllegalStateException("沒辦法跑") }
        assertEquals("PENDING", save(docs, f, other))
    }

    // ---------------------------------------------------------------- 救回現在會在 App 開著時再跑：紀錄讀完到拿到鎖之間變了就不做

    @Test
    fun recovery_whoseRecordWasCollectedWhileItWaitedForTheLock_doesNothing() {
        val (docs, _) = pendingSave()
        age()
        val before = snapshot()
        val mutations = docs.mutations
        // 救回讀完紀錄、還在等這張的鎖；拿著鎖的那次存檔做完了、把自己的紀錄收掉（這裡用「拿資料夾」那一步模擬這段空檔）
        val items = AzuSafeWrite.recoverSafIn({ journals().forEach { it.delete() }; docs }, true)
        assertTrue("照舊的紀錄去動檔、補日期都不對", items.isEmpty())
        assertEquals(before, snapshot())
        assertEquals(mutations, docs.mutations)
    }

    @Test
    fun recovery_whoseRecordWasRewrittenWhileItWaitedForTheLock_leavesItForNextTime() {
        val (docs, _) = pendingSave()
        age()
        val before = snapshot()
        val mutations = docs.mutations
        val items = AzuSafeWrite.recoverSafIn({ journals().forEach { it.appendText("\n") }; docs }, true)
        assertTrue(items.isEmpty())
        assertEquals(before, snapshot())
        assertEquals(mutations, docs.mutations)
        assertEquals(1, journals().size)
    }

    // ---------------------------------------------------------------- 接線（釘程式文字）

    private fun code(rel: String): String {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            for (base in listOf("app/src/main/kotlin/org/fossify/gallery", "src/main/kotlin/org/fossify/gallery")) {
                val f = File(dir, "$base/$rel")
                if (f.isFile) return f.readText().replace("\r\n", "\n")
            }
            dir = dir.parentFile
        }
        throw AssertionError("找不到 $rel")
    }

    @Test
    fun startup_rebuildsTheListBeforeAnythingCanWrite_andRecoveryCanRunAgain() {
        val safe = code("azu/AzuSafeWrite.kt")
        val init = safe.substringAfter("    fun init(filesDir: File, noBackupDir: File = filesDir) {").substringBefore("\n    }\n")
        assertTrue("開 App 的 init 裡就重建（不是背景執行緒）", init.contains("rebuildUnconfirmed()"))
        val temp = code("azu/AzuTempFiles.kt")
        val start = temp.substringAfter("fun cleanupInBackground(context: Context) {")
        assertTrue(start.contains("AzuSafeWrite.init(") && start.contains("AzuSafeWrite.recheck = { wait ->") && start.contains("Thread {"))
        assertTrue("init 在開背景執行緒之前", start.indexOf("AzuSafeWrite.init(") < start.indexOf("Thread {"))
        val hook = start.substringAfter("AzuSafeWrite.recheck = { wait ->").substringBefore("val cache = ")
        assertTrue("不在叫的那條執行緒上做（那時拿著寫入鎖）、一次只跑一個、等夠久才跑",
            hook.contains("rechecking.compareAndSet(false, true)") && hook.contains("Thread {") && hook.contains("Thread.sleep(wait)") &&
                hook.contains("recoverSafNow()") && hook.contains("rechecking.set(false)"))
        assertTrue("兩次救回不同時做", start.substringAfter("val recoverSafNow: () -> Unit = {").trimStart().startsWith("synchronized(recoverSafLock) {"))
        val app = code("App.kt")
        assertTrue(app.contains("AzuTempFiles.cleanupInBackground(this)"))
        // 編輯器用網址存檔：鎖的鍵要先試著對回記憶卡的實際路徑
        val edit = code("activities/EditActivity.kt")
        assertTrue(edit.contains("} ?: org.fossify.gallery.azu.AzuSafeWrite.pathOfDocumentUri(uri.toString())\n            val opKey = listOf(lockPath ?: uri.toString())"))
    }
}
