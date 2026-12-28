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
 * azu27 第十七輪（Codex 抽查第十六輪）：
 * - A1：救回收尾只看「修改時間等於存檔前的值」就當成沒換過的原檔——內容確定不同的新圖，修改時間剛好一樣時日期收尾被跳過。
 * - A2：收留著的暫存檔之前沒有重讀現在這個檔，只比以前記住的雜湊——檔名一樣、內容被換掉的檔會被刪。
 * - 盲點 3：待確認之後還沒重開 App 就再寫同一張——第二次會拿「第一次寫檔當下的時間」當原本的修改時間。
 * - B1、B2：縮圖的待確認被當成失敗再說一次、批次算進失敗數（畫面的程式單元測試跑不到，只能釘程式文字）。
 * 存檔的結果一律比名字，跟 [AzuSafRound16CasesTest] 一樣。
 */
class AzuSafRound17Test {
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

    // ---------------------------------------------------------------- A1：內容不同，修改時間剛好一樣

    @Test
    fun pendingSave_whoseNewFileHasTheOldModifiedTime_stillGetsItsDates() {
        val (docs, f) = pendingSave()
        // 新圖的修改時間剛好等於原圖的（檔案系統的時間精度粗、時鐘被調過…）。內容確定不同（紀錄記著兩邊的雜湊）：
        // 它是換上去的新內容，不是「沒換過的原檔」，日期收尾不可以跳過
        f.setLastModified(t0)
        restart()
        assertFinishedAsNewContent(launch(docs), f)
        assertTrue("再開一次：什麼都不動", launch(docs).items.isEmpty())
        assertEquals(t0 + 1000L, f.lastModified())
    }

    @Test
    fun pendingSave_sameSizeButDifferentBytes_andTheOldModifiedTime_stillGetsItsDates() {
        // 大小一樣、內容不同（只轉方向、只改幾個畫素的無損格式…）：要比雜湊，不能只比大小
        val sameSize = ByteArray(orig.size) { (it * 3 + 2).toByte() }
        val (docs, f) = pendingSave(sameSize)
        f.setLastModified(t0)
        restart()
        assertFinishedAsNewContent(launch(docs), f, sameSize)
    }

    @Test
    fun killedRightAfterTheSwap_withTheOldModifiedTime_stillGetsItsDates() {
        val f = original()
        val docs = Folder(card).apply { killAfterRenames = 2 }
        assertNull("新內容剛換上就被砍掉", save(docs, f))
        assertArrayEquals(new, f.readBytes())
        f.setLastModified(t0)
        docs.dead = false
        restart()
        assertFinishedAsNewContent(launch(docs), f)
    }

    @Test
    fun untouchedOriginal_withTheSameBytesAsTheEdit_isStillLeftAlone() {
        // 反過來的那一邊不能修壞（第十六輪）：原圖和編輯成果位元組相同、沒換上、暫存檔又不見了——內容分不出來，
        // 修改時間還是存檔前的值＝沒換過的原檔，什麼日期都不寫
        val f = File(card, name).apply { writeBytes(new); setLastModified(t0) }
        AzuSafeWrite.takenProbe = { takenOfB }
        AzuTakenKeep.keep(f.absolutePath, valueA, AzuTakenKeep.newOp())
        val docs = Folder(card).apply { refuse = true }
        assertEquals("NO_DIRECT_ACCESS", save(docs, f))
        docs.refuse = false
        File(card, tmpFiles().single()).delete()
        restart()
        val r = launch(docs)
        assertTrue("沒換過的原檔不收尾", r.items.isEmpty())
        assertEquals(t0, f.lastModified())
        assertArrayEquals(new, f.readBytes())
    }

    // ---------------------------------------------------------------- A2：收暫存檔之前要重讀現在這個檔

    /** 另存成新檔名、準備期間別人放了同名的檔：沒存成，驗證過的暫存檔和紀錄留著（已經登記「同樣內容寫成了就收」） */
    private fun failedSaveLeavingATemp(): Triple<Folder, File, File> {
        val f = File(card, name)
        val docs = Folder(card)
        assertEquals("FAILED", save(docs, f) { f.writeBytes(other) })
        val left = File(card, tmpFiles().single())
        assertArrayEquals(new, left.readBytes())
        assertEquals(1, journals().size)
        return Triple(docs, f, left)
    }

    @Test
    fun leftoverTemp_replacedByAnotherFile_isNotDeletedWhenTheSameContentIsSavedAgain() {
        val (docs, f, left) = failedSaveLeavingATemp()
        // App 還開著，別的程式（同步工具…）把那個暫存檔換成另一個檔，檔名一樣
        // 大小跟原本那一份一樣、內容不同：要比雜湊
        val foreign = ByteArray(new.size) { (it * 13 + 5).toByte() }
        left.writeBytes(foreign)
        // 使用者再存一次同樣的內容，存成了
        assertEquals("OK", save(docs, f))
        assertArrayEquals(new, f.readBytes())
        assertTrue("現在這個檔不是當初驗證過的那一份：不刪", left.isFile)
        assertArrayEquals(foreign, left.readBytes())
        assertEquals("紀錄也留著（下次開 App 由救回改成看得到的名字）", 1, journals().size)
        restart()
        launch(docs)
        assertTrue("救回之後那個檔的內容還在", card.listFiles()!!.any { it.readBytes().contentEquals(foreign) })
        assertArrayEquals(new, f.readBytes())
    }

    @Test
    fun leftoverTemp_thatCannotBeReadNow_isNotDeleted() {
        val (docs, f, left) = failedSaveLeavingATemp()
        docs.blind = left.name
        assertEquals("OK", save(docs, f))
        assertTrue("讀不到、核對不了：不刪", left.isFile)
        assertArrayEquals(new, left.readBytes())
        assertEquals(1, journals().size)
    }

    @Test
    fun leftoverTemp_stillTheVerifiedContent_isCollected() {
        // 對得上的照舊收掉（第十六輪的行為不變）
        val (docs, f, left) = failedSaveLeavingATemp()
        assertEquals("OK", save(docs, f))
        assertFalse(left.exists())
        assertEquals(listOf(name), card.list()!!.toList())
        assertTrue(journals().isEmpty())
    }

    // ---------------------------------------------------------------- 盲點 3：待確認之後還沒重開 App 就再寫同一張

    @Test
    fun pendingSave_thenAnotherSaveBeforeRestart_doesNotStart() {
        val (docs, f) = pendingSave()
        val before = snapshot()
        val mutations = docs.mutations
        // 目標現在的修改時間是第一次寫檔當下的時間，第一次該有的日期還沒補；這時再存一次會拿它當「原本的修改時間」，
        // 第一次的紀錄之後也對不上目標。所以不開始，照樣回待確認
        assertEquals("PENDING", save(docs, f, other))
        assertEquals("資料夾完全沒動", before, snapshot())
        assertEquals(mutations, docs.mutations)
        assertEquals("沒有多一筆紀錄", 1, journals().size)
    }

    @Test
    fun pendingSave_blocksTheOtherWaysOfWritingTheSamePhotoToo() {
        val (_, f) = pendingSave()
        val before = snapshot()
        // 改名一次換上的那條
        assertEquals("PENDING", AzuSafeWrite.replace(f, verify = { true }, allowCopyFallback = false) { out ->
            out.write(other)
            true
        }.name)
        assertEquals(before, snapshot())
        // 打開目標直接寫的那條
        val direct = AzuSafeWrite.writeDirect(
            tmp.newFolder(), tmp.newFolder(), f.name, targetExists = true,
            open = { FileOutputStream(f) }, read = { f.inputStream() }, verify = { true }, target = f,
        ) { out ->
            out.write(other)
            true
        }
        assertNotEquals("OK", direct.name)
        assertEquals(before, snapshot())
    }

    @Test
    fun pendingSave_doesNotBlockOtherPhotos() {
        val (docs, _) = pendingSave()
        val g = File(card, "丙.jpg").apply { writeBytes(orig); setLastModified(t0) }
        assertEquals("OK", save(docs, g, other))
        assertArrayEquals(other, g.readBytes())
        assertEquals(t0 + 1000L, g.lastModified())
    }

    @Test
    fun pendingSave_afterRestartIsFinishedFirst_thenTheNextSaveCountsFromTheRightTime() {
        val (docs, f) = pendingSave()
        restart()
        assertFinishedAsNewContent(launch(docs), f)
        // 第一次的日期補好了，第二次編輯照補好的值再加 1 秒；舊紀錄已經收掉，不會回頭蓋第二次的日期
        val stamp = AzuSafeWrite.Stamp()
        assertEquals("OK", save(docs, f, other, stamp))
        assertEquals(t0 + 2000L, stamp.time)
        assertEquals(t0 + 2000L, f.lastModified())
        assertArrayEquals(other, f.readBytes())
        assertTrue(journals().isEmpty())
        assertTrue(launch(docs).items.isEmpty())
        assertEquals(t0 + 2000L, f.lastModified())
    }

    @Test
    fun pendingSave_settledByRecoveryInTheSameRun_canBeSavedAgain() {
        val (docs, f) = pendingSave()
        // 救回在同一次開著期間跑過、那筆紀錄收掉了：這張可以再寫
        assertFinishedAsNewContent(launch(docs), f)
        val stamp = AzuSafeWrite.Stamp()
        assertEquals("OK", save(docs, f, other, stamp))
        assertEquals(t0 + 2000L, stamp.time)
    }

    @Test
    fun pendingSave_whoseRecordIsNotSettledYet_staysBlocked() {
        val (docs, f) = pendingSave()
        // 救回跑了但目標還是讀不到：延後，紀錄還在——這張還是不能寫
        docs.blind = name
        assertTrue(launch(docs).items.isEmpty())
        assertEquals(1, journals().size)
        docs.blind = null
        assertEquals("PENDING", save(docs, f, other))
        assertArrayEquals(new, f.readBytes())
    }

    // ---------------------------------------------------------------- B1、B2：縮圖的待確認不是失敗（釘程式文字）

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
    fun resize_pendingIsToldOnce_andIsNotCountedAsAFailure() {
        val act = code("extensions/Activity.kt")
        val resize = act.substringAfter("fun BaseSimpleActivity.resizeImage(").substringBefore("\nfun ")
        assertTrue(resize.contains("val pending: () -> Unit = {"))
        val pending = resize.substringAfter("val pending: () -> Unit = {").substringBefore("\n    }\n")
        assertTrue("待確認記在 stamp 上，上層才分得出來", pending.contains("stamp?.pending = true"))
        assertTrue("批次（quiet）不一張一張跳", pending.contains("if (!quiet) toast(R.string.azu_save_pending"))
        // 單張縮圖：待確認已經說過，不再跳「編輯失敗」
        assertTrue(act.contains("fun BaseSimpleActivity.resizeImage("))
        val single = act.substringBefore("fun BaseSimpleActivity.resizeImage(")
        assertTrue(single.contains("} else if (stamp.direct == null && !stamp.pending) {"))
        // 批次縮圖：待確認另外數，不算進失敗數，最後說一次
        val dialog = code("dialogs/ResizeMultipleImagesDialog.kt")
        assertTrue(dialog.contains("if (stamp.pending) pendingCount++"))
        assertTrue(dialog.contains("val failureCount = imagePaths.size - pathsToRescan.size - pendingCount"))
        // azu27 第十八輪：批次的提示改成說出幾張、第一張的檔名（原本用單張那一句，只說「這張」）
        assertTrue(dialog.contains("if (pendingCount > 0) toast(getString(R.string.azu_resize_pending_some, pendingCount, firstPending ?: \"\")"))
    }
}
