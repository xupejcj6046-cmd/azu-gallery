package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuHash
import org.fossify.commons.helpers.AzuTakenKeep
import org.fossify.commons.helpers.AzuTakenKeep.Taken
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * azu27 第十六輪（Codex 抽查第十五輪 4 個 A）：每個 A 一個照情境走的測試，加上窮舉測試（[AzuSafRound16Test]）的模型做不到的兩件事——
 * 記憶卡（SAF）和檔案路徑看到不同的結果、退回別的寫法之後暫存檔怎麼收。存檔的結果一律比名字（PENDING 是這輪才有的，
 * 這個檔要在第十五輪的程式上也編得過、跑得出失敗）。
 */
class AzuSafRound16CasesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val t0 = 1684030830000L
    private val name = "乙.jpg"
    private val orig = ByteArray(3000) { (it * 7 + 1).toByte() }
    private val new = ByteArray(5000) { (it * 11 + 3).toByte() }
    private val other = ByteArray(4000) { (it * 5 + 9).toByte() }
    private val takenOfB = "v:1500000000000"
    private val valueA = Taken.Value(t0)
    private val valueB = Taken.Value(1500000000000L)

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

    /** 拿 [dir] 當記憶卡的資料夾。[refuse]：改名都被拒絕；[killAfterRenames]：第幾次改名做完就被砍掉 */
    private class Folder(val dir: File) : AzuDocSwap.Docs {
        var refuse = false
        var killAfterRenames = -1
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
            return File(dir, name).takeIf { it.isFile }?.inputStream()
        }

        override fun rename(from: String, to: String): Boolean {
            alive()
            mutations++
            renames++
            if (refuse || File(dir, to).exists()) return false
            val ok = File(dir, from).renameTo(File(dir, to))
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

    // ---------------------------------------------------------------- A3：檔案路徑和 SAF 看到的不一樣

    @Test
    fun pathSaysNoFile_butTheFolderHasOne_theSwapDoesNotStart() {
        // 檔案路徑看不到原圖（路徑存取受限），資料夾（SAF）查得到：時間、原圖雜湊是照「沒有檔」準備的，不可以照「有檔」換掉它
        val seenByPath = tmp.newFolder("path-view")
        val original = File(card, name).apply { writeBytes(orig); setLastModified(t0) }
        val docs = Folder(card)
        val stamp = AzuSafeWrite.Stamp()
        var wrote = false
        val result = save(docs, File(seenByPath, name), stamp = stamp) { wrote = true }
        assertEquals("兩邊看到的不一樣：不交換，也不改走別的寫法", "FAILED", result)
        assertFalse("還沒開始就停：不建暫存檔", wrote)
        assertEquals("資料夾裡一個檔都沒動", 0, docs.mutations)
        assertArrayEquals("原圖還在原位、內容沒變", orig, original.readBytes())
        assertEquals("原圖的修改時間沒變", t0, original.lastModified())
        assertEquals(listOf(name), card.list()!!.toList())
        assertEquals("沒有寫任何時間", 0L, stamp.time)
        assertTrue("沒開始就不留紀錄", journals().isEmpty())
    }

    @Test
    fun pathSaysFile_butTheFolderHasNone_fallsBackWithoutTouchingAnything() {
        // 反過來：檔案路徑有、資料夾查不到。這條路換不了；上層是照「有檔」準備的（備份過了），退回原本的寫法
        val seenByPath = tmp.newFolder("path-view")
        val f = File(seenByPath, name).apply { writeBytes(orig); setLastModified(t0) }
        val docs = Folder(card)
        val stamp = AzuSafeWrite.Stamp()
        val result = save(docs, f, stamp = stamp)
        assertEquals("NO_DIRECT_ACCESS", result)
        assertEquals("資料夾裡一個檔都沒建", 0, docs.mutations)
        assertTrue(card.list()!!.isEmpty())
        assertArrayEquals(orig, f.readBytes())
        assertEquals("沒有因為「存好了」去改它的修改時間", t0, f.lastModified())
        assertEquals(0L, stamp.time)
        assertTrue(journals().isEmpty())
    }

    // ---------------------------------------------------------------- A2：驗證過的暫存檔不在失敗分支刪掉

    private fun refusedSave(): Pair<Folder, File> {
        val f = File(card, name).apply { writeBytes(orig); setLastModified(t0) }
        AzuSafeWrite.takenProbe = { takenOfB }
        AzuTakenKeep.keep(f.absolutePath, valueA, AzuTakenKeep.newOp())
        val docs = Folder(card).apply { refuse = true }
        assertEquals("改名被拒絕、原圖確定還在原位：退回原本的寫法", "NO_DIRECT_ACCESS", save(docs, f))
        docs.refuse = false
        AzuSafeWrite.takenProbe = null
        AzuTakenKeep.clearForTest()
        return docs to f
    }

    private fun tmpFiles() = card.list()!!.filter { it.endsWith(".azusave.tmp") }

    private fun direct(f: File, bytes: ByteArray) = AzuSafeWrite.writeDirect(
        tmp.newFolder(), tmp.newFolder(), f.name, targetExists = true,
        open = { FileOutputStream(f) }, read = { f.inputStream() }, verify = { true }, target = f,
    ) { out ->
        out.write(bytes)
        true
    }

    @Test
    fun fallbackAfterAVerifiedTemp_keepsItUntilTheOtherWriteIsProven() {
        val (_, f) = refusedSave()
        // 退回別的寫法的那一刻：驗證過的暫存檔（那次編輯唯一確認過的一份）還在，紀錄也在
        assertEquals("暫存檔留著", 1, tmpFiles().size)
        assertArrayEquals(new, File(card, tmpFiles().single()).readBytes())
        assertEquals("紀錄留著（別的寫法沒寫成、App 被砍掉時，下次開 App 靠它救回）", 1, journals().size)
        assertArrayEquals("原圖沒動", orig, f.readBytes())

        // 別的寫法寫成了、寫進去的就是同一份內容（讀回比對過）：暫存檔、紀錄才收掉
        assertEquals(AzuSafeWrite.Direct.OK, direct(f, new))
        assertArrayEquals(new, f.readBytes())
        assertTrue("同一份內容已經在目標上：暫存檔收掉", tmpFiles().isEmpty())
        assertTrue("紀錄收掉，下次開 App 不會多一份「-編輯後」", journals().isEmpty())
    }

    @Test
    fun fallbackWroteSomethingElse_theTempIsKeptForRecovery() {
        val (docs, f) = refusedSave()
        // 別的寫法寫進去的不是同一份內容（沒辦法證明那次編輯已經有另一份）：暫存檔不刪
        assertEquals(AzuSafeWrite.Direct.OK, direct(f, other))
        assertEquals(1, tmpFiles().size)
        assertEquals(1, journals().size)
        // 下次開 App：那次編輯的結果改名留著、告訴使用者；目標（別的寫法寫的）不碰、不收尾
        val time = f.lastModified()
        val r = launch(docs)
        val edited = AzuRescueCopy.editedName(name)
        assertArrayEquals(new, File(card, edited).readBytes())
        assertEquals(listOf(edited), r.told)
        assertArrayEquals(other, f.readBytes())
        assertEquals(time, f.lastModified())
        assertEquals("只有那次編輯的結果收尾", listOf(edited), r.items.map { File(it.path).name })
    }

    @Test
    fun fallbackThatCannotTellWhatItWrote_leavesTheTempAlone() {
        // 另存成新檔名，記憶卡不讓改名：退回別的寫法，驗證過的暫存檔和紀錄留著
        val f = File(card, name)
        val docs = Folder(card).apply { refuse = true }
        assertEquals("NO_DIRECT_ACCESS", save(docs, f))
        assertFalse(f.exists())
        assertEquals(1, tmpFiles().size)
        // 用改名一次換上的那條路寫成了，可是它沒有讀回、不知道自己寫進去的是哪一份（通知「寫好了」時內容是 null）：
        // 證明不了那次編輯已經有另一份，暫存檔和紀錄都不碰（留給下次開 App 的救回）。
        // 打開目標寫的那條有讀回比對，內容一樣就會收，見上面兩個測試
        assertEquals(AzuSafeWrite.Result.OK, AzuSafeWrite.replace(f, verify = { true }, allowCopyFallback = false) { out ->
            out.write(new)
            true
        })
        assertArrayEquals(new, f.readBytes())
        assertEquals(1, tmpFiles().size)
        assertArrayEquals(new, File(card, tmpFiles().single()).readBytes())
        assertEquals(1, journals().size)
    }

    @Test
    fun fallbackNeverHappened_theVerifiedEditSurvivesAsAVisibleCopy() {
        val (docs, f) = refusedSave()
        // 退回別的寫法之後 App 就被砍掉（或別的寫法沒寫成）：那次編輯的結果不能憑空消失
        AzuSafeWrite.resetDirectForTest()
        AzuSafeWrite.init(app)
        val r = launch(docs)
        val edited = AzuRescueCopy.editedName(name)
        assertArrayEquals("那次編輯的結果改名留著", new, File(card, edited).readBytes())
        assertEquals(listOf(edited), r.told)
        assertArrayEquals("原圖沒動", orig, f.readBytes())
        assertEquals(t0, f.lastModified())
        val item = r.items.single()
        assertEquals(edited, File(item.path).name)
        assertEquals("照那次編輯該有的拍攝時間", valueA, item.plan.keep)
        assertEquals("修改時間＝原本＋1 秒", t0 + 1000L, item.time)
        assertTrue(journals().isEmpty())
        // 再開一次：什麼都不動
        assertTrue(launch(docs).items.isEmpty())
    }

    @Test
    fun failedSaveWithAVerifiedTemp_isCollectedWhenTheSameContentIsSavedAgain() {
        // 另存成新檔名，準備期間別人放了同名的檔：沒存成（FAILED），別人的檔沒動，驗證過的暫存檔和紀錄留著
        val f = File(card, name)
        val docs = Folder(card)
        assertEquals("FAILED", save(docs, f) { f.writeBytes(other) })
        assertArrayEquals(other, f.readBytes())
        assertEquals(1, tmpFiles().size)
        assertArrayEquals(new, File(card, tmpFiles().single()).readBytes())
        assertEquals(1, journals().size)
        // 使用者看到提示之後再存一次（這次是蓋過那個檔），同樣的內容存成了、讀回核對過：上一次留著的暫存檔和紀錄一起收掉，
        // 下次開 App 不會多一份「-編輯後」
        assertEquals("OK", save(docs, f))
        assertArrayEquals(new, f.readBytes())
        assertEquals(listOf(name), card.list()!!.toList())
        assertTrue(journals().isEmpty())
    }

    // ---------------------------------------------------------------- A4：放回去的原圖，不可以因為內容跟編輯成果一樣就照新內容收尾

    @Test
    fun originalPutBack_withTheSameBytesAsTheEdit_keepsTheOriginalDates() {
        // 另存蓋過內容一樣、拍攝日期不同的另一張：原圖和編輯成果位元組相同。原圖改成舊檔名之後被砍掉，暫存檔又被別的程式清掉
        val f = File(card, name).apply { writeBytes(new); setLastModified(t0) }
        AzuSafeWrite.takenProbe = { takenOfB }
        AzuTakenKeep.keep(f.absolutePath, valueA, AzuTakenKeep.newOp())
        val docs = Folder(card).apply { killAfterRenames = 1 }
        assertNull("存到一半被砍掉", save(docs, f))
        AzuSafeWrite.takenProbe = null
        AzuTakenKeep.clearForTest()
        assertFalse(f.exists())
        tmpFiles().forEach { File(card, it).delete() }
        assertEquals("只剩換下來的原圖", 1, card.list()!!.size)

        val after = Folder(card)
        val r = launch(after)
        assertArrayEquals("原圖放回原位", new, f.readBytes())
        val item = r.items.single()
        assertEquals(f, File(item.path))
        assertEquals("拍攝時間照原圖的，不是編輯後的", valueB, item.plan.keep)
        assertEquals(valueB, item.plan.check)
        assertEquals("修改時間照原圖的，沒有＋1 秒", t0, item.time)
        assertEquals("檔案的修改時間沒被改", t0, f.lastModified())
        assertTrue("沒有留「只差修改時間」的紀錄（那是新內容才有的）", AzuDirectJournal.timeOnly(f.absolutePath).isEmpty())
        assertTrue(journals().isEmpty())
    }

    // ---------------------------------------------------------------- 正常存檔的成本（不能因為多了核對就變慢太多）

    /** 數每個名字被整份讀了幾次（讀到結尾才算） */
    private class Counting(val inner: AzuDocSwap.Docs) : AzuDocSwap.Docs by inner {
        val reads = ArrayList<String>()
        override fun open(name: String): InputStream? {
            val real = inner.open(name) ?: return null
            return object : java.io.FilterInputStream(real) {
                private var done = false
                private fun end(n: Int): Int {
                    if (n < 0 && !done) {
                        done = true
                        reads.add(name)
                    }
                    return n
                }

                override fun read(): Int = end(super.read())
                override fun read(b: ByteArray, off: Int, len: Int): Int = end(super.read(b, off, len))
            }
        }

        override fun seen(name: String): AzuDocSwap.Seen = inner.seen(name)
    }

    @Test
    fun ordinarySave_readsEachFileOnlyAsOftenAsTheRulesNeed() {
        // 8 MB 的檔各存 5 次，數「整份讀回」的次數、量時間（數字印出來，寫進決策紀錄）。verify 這裡不讀內容（正式的是解碼圖片，沒變）
        val big = ByteArray(8 * 1024 * 1024) { (it * 31 + 7).toByte() }
        val bigOld = ByteArray(8 * 1024 * 1024) { (it * 17 + 5).toByte() }
        fun once(existed: Boolean, i: Int): Pair<List<String>, Long> {
            val f = File(card, "大$i-$existed.jpg")
            if (existed) f.writeBytes(bigOld)
            val docs = Counting(Folder(card))
            val began = System.nanoTime()
            val r = AzuSafeWrite.replaceInDocs(docs, f, verify = { _, _ -> true }, newFileTime = 0L) { out ->
                out.write(big)
                true
            }
            val ms = (System.nanoTime() - began) / 1_000_000
            assertEquals("OK", r.name)
            assertArrayEquals(big, f.readBytes())
            return docs.reads.map { if (it == f.name) "目標" else "暫存檔" } to ms
        }
        for (existed in listOf(true, false)) {
            val runs = (1..5).map { once(existed, it) }
            val reads = runs.first().first
            println("正常存檔成本 ${if (existed) "蓋過原檔" else "另存新檔"}：整份讀回 ${reads.size} 次 $reads，5 次耗時（毫秒）${runs.map { it.second }.sorted()}")
            assertTrue("每次讀的次數都一樣", runs.all { it.first == reads })
            // 規則需要的：暫存檔量一次（補記雜湊）、換上之後目標讀回一次；蓋過原檔的多一次量原圖（寫入前沒核對過的才要）
            assertEquals(if (existed) listOf("暫存檔", "目標", "目標") else listOf("暫存檔", "目標"), reads)
        }
    }

    // ---------------------------------------------------------------- A1：呼叫點——待確認不可以照成功收尾，也不可以改走別的寫法

    private val root = listOf(File("src/main/kotlin/org/fossify/gallery"), File("app/src/main/kotlin/org/fossify/gallery")).first { it.isDirectory }

    private fun code(rel: String) = File(root, rel).readText().replace("\r\n", "\n").replace(Regex("""//.*"""), "")

    /** 一段「待確認」的處理裡不可以出現的字：成功才做的收尾、撤掉原圖備份、改走直接寫 */
    private fun assertNoSuccessWork(what: String, block: String) {
        for (word in listOf("commit(", "restamp(", "rescanPaths(", "scanFinalPath(", "azuAfterBitmapSaved(", "fileRotatedSuccessfully(", "dropFresh(", "azuDirectWrite(", "AzuSafeWrite.direct(", "forgetBackup(", "AzuOriginals.forget(", "azuAfterReverted(")) {
            assertFalse("$what 不可以做 $word", block.contains(word))
        }
    }

    @Test
    fun everyCaller_treatsPendingAsNeitherSuccessNorFallback() {
        val edit = code("activities/EditActivity.kt")
        val save = edit.substringAfter("private fun saveBitmapToPath(").substringBefore("\n    private fun azuSaveFailed(")
        assertEquals("編輯器：兩層結果都要處理待確認", 2, save.split("AzuSafeWrite.Result.PENDING -> azuSavePending(file, job)").size - 1)
        assertTrue(edit.contains("private fun azuSavePending("))
        val pending = edit.substringAfter("private fun azuSavePending(").substringBefore("\n    private fun ")
        assertTrue(pending.contains("AzuTakenKeep.forget(file.absolutePath, job.takenOp)") && pending.contains("R.string.azu_save_pending"))
        assertNoSuccessWork("編輯器的待確認", pending)

        val act = code("extensions/Activity.kt")
        val rotate = act.substringAfter("fun BaseSimpleActivity.saveRotatedImageToFile(").substringBefore("\nfun ")
        val rotatePending = rotate.substringAfter("if (result == AzuSafeWrite.Result.PENDING) {").substringBefore("if (result != AzuSafeWrite.Result.OK) {")
        assertTrue("旋轉：待確認要在「不是成功」之前先分出來", rotatePending.contains("return") && rotatePending.contains("onFailure()") && rotatePending.contains("R.string.azu_save_pending"))
        assertNoSuccessWork("旋轉的待確認", rotatePending)
        // 原地改方向：待確認回 null，外面看到 null 就停（不可以接著用一般流程再轉一次）
        val byExif = act.substringAfter("fun Activity.tryRotateByExif(").substringBefore("\nfun ")
        // 先確認兩個標記都在（substringAfter 找不到標記會整段回傳，下面的檢查就等於沒查）
        assertTrue(rotate.contains("if (result == AzuSafeWrite.Result.PENDING) {") && rotate.contains("if (result != AzuSafeWrite.Result.OK) {"))
        assertTrue(byExif.contains("if (safe == AzuSafeWrite.Result.PENDING) {") && byExif.contains("if (safe != AzuSafeWrite.Result.OK) return false"))
        assertTrue("待確認要在「不是成功」之前先分出來", byExif.indexOf("if (safe == AzuSafeWrite.Result.PENDING) {") < byExif.indexOf("if (safe != AzuSafeWrite.Result.OK) return false"))
        val exifPending = byExif.substringAfter("if (safe == AzuSafeWrite.Result.PENDING) {").substringBefore("if (safe != AzuSafeWrite.Result.OK) return false")
        assertTrue(exifPending.contains("return null") && exifPending.contains("AzuTakenKeep.forget(path, takenOp)"))
        assertNoSuccessWork("原地改方向的待確認", exifPending)
        val stop = rotate.substringAfter("when (tryRotateByExif(oldPath, newDegrees, showToasts, callback)) {").substringBefore("false -> Unit")
        assertTrue(stop.contains("null -> {") && stop.substringAfter("null -> {").contains("return"))
        val resize = act.substringAfter("fun BaseSimpleActivity.resizeImage(").substringBefore("\nfun ")
        assertEquals("縮小：兩層結果都要處理待確認", 2, resize.split("AzuSafeWrite.Result.PENDING -> pending()").size - 1)
        assertTrue(resize.contains("val pending: () -> Unit = {"))
        val resizePending = resize.substringAfter("val pending: () -> Unit = {").substringBefore("\n    }\n")
        assertTrue(resizePending.contains("callback(false)") && resizePending.contains("AzuTakenKeep.forget(newPath, takenOp)"))
        assertNoSuccessWork("縮小的待確認", resizePending)

        val pager = code("activities/ViewPagerActivity.kt")
        val line = pager.lines().single { it.contains("AzuOriginals.Reverted.WritePending ->") }
        assertTrue(line.contains("R.string.azu_save_pending"))
        assertNoSuccessWork("復原原圖的待確認", line)
    }
}
