package org.fossify.gallery.azu

import org.fossify.gallery.helpers.RECYCLE_BIN
import org.fossify.gallery.helpers.TYPE_IMAGES
import org.fossify.gallery.helpers.TYPE_VIDEOS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 12/25：資料夾沒在相簿打開過就丟進回收桶，資料庫沒有那一筆，回收桶畫面看不到（使用者會以為照片不見了）。
 * 回收桶畫面要列出回收桶資料夾裡實際存在的檔；清空回收桶不能刪到 App 自己放在同一個資料夾（filesDir）的原圖備份。
 */
class AzuTrashAdoptTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val src = listOf(File("src/main/kotlin/org/fossify/gallery"), File("app/src/main/kotlin/org/fossify/gallery")).first { it.isDirectory }
    private fun code(rel: String) = File(src, rel).readText().replace("\r\n", "\n")

    /** 模擬 filesDir：回收桶的檔照原本完整路徑放，旁邊還有 App 自己的資料夾 */
    private fun bin(): File {
        val bin = tmp.newFolder("files")
        File(bin, "storage/emulated/0/Pictures/新資料夾/q2.jpg").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(1234)); setLastModified(1684030830000L) }
        File(bin, "storage/emulated/0/Pictures/舊/a.JPG").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(10)) }
        File(bin, "storage/emulated/0/Movies/v.mp4").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(20)) }
        File(bin, "storage/emulated/0/Pictures/新資料夾/說明.txt").writeText("不是媒體檔")
        File(bin, "azu_originals/c3ecd347.jpg").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(30)) }
        File(bin, "azu_safe_write/journal").apply { parentFile!!.mkdirs(); writeText("x") }
        return bin
    }

    @Test
    fun originalLocationComesFromTheTrashPath() {
        assertEquals("/storage/emulated/0/Pictures/x/q2.jpg", AzuTrashAdopt.originalPathOf("/data/user/0/app/files/storage/emulated/0/Pictures/x/q2.jpg", "/data/user/0/app/files"))
        assertEquals("/storage/emulated/0/a.jpg", AzuTrashAdopt.originalPathOf("/data/files/storage/emulated/0/a.jpg", "/data/files/"))
        // 不在回收桶裡的、或就是回收桶本身：不算
        assertNull(AzuTrashAdopt.originalPathOf("/data/other/storage/a.jpg", "/data/files"))
        assertNull(AzuTrashAdopt.originalPathOf("/data/files", "/data/files"))
        assertNull(AzuTrashAdopt.originalPathOf("/data/filesX/storage/a.jpg", "/data/files"))
    }

    @Test
    fun onlyTrashRootsAreLookedAtNotTheAppsOwnFolders() {
        val roots = AzuTrashAdopt.roots(listOf("${RECYCLE_BIN}/storage/emulated/0/a.jpg", "${RECYCLE_BIN}/mnt/media_rw/X/b.jpg", "${RECYCLE_BIN}/otgroot/c.jpg"))
        assertTrue(roots.containsAll(listOf("storage", "mnt", "sdcard", "otgroot")))
        assertFalse(roots.contains("azu_originals"))
        val files = AzuTrashAdopt.trashFiles(bin(), roots).map { it.name }.toSet()
        // 媒體檔都找到，App 的原圖備份、文字檔不算
        assertEquals(setOf("q2.jpg", "a.JPG", "v.mp4"), files)
    }

    @Test
    fun filesWithoutARowAreFoundAndCaseDoesNotMatter() {
        val bin = bin()
        val rows = listOf("${RECYCLE_BIN}/storage/emulated/0/pictures/舊/a.jpg") // 大小寫不同，資料庫查詢不分大小寫
        val lost = AzuTrashAdopt.missing(AzuTrashAdopt.trashFiles(bin, AzuTrashAdopt.roots(rows)), bin, rows).map { it.name }.toSet()
        assertEquals(setOf("q2.jpg", "v.mp4"), lost)
    }

    @Test
    fun rebuiltRowKeepsTheOriginalFolderAndUsesNowForTheBinClock() {
        val bin = bin()
        val f = File(bin, "storage/emulated/0/Pictures/新資料夾/q2.jpg")
        val original = AzuTrashAdopt.originalPathOf(f.invariantSeparatorsPath, bin.invariantSeparatorsPath)!!
        assertEquals("/storage/emulated/0/Pictures/新資料夾/q2.jpg", original)
        val now = 1798198088149L
        val row = AzuTrashAdopt.rowFor(f, original, now, null)
        assertEquals("${RECYCLE_BIN}/storage/emulated/0/Pictures/新資料夾/q2.jpg", row.path)
        assertEquals("/storage/emulated/0/Pictures/新資料夾", row.parentPath) // 還原放回原資料夾
        assertEquals("q2.jpg", row.name)
        assertEquals(1234L, row.size)
        assertEquals(1684030830000L, row.modified)
        // 丟進回收桶的時間用現在：用照片的修改時間（2023 年）會被 30 天自動清理馬上刪掉
        assertEquals(now, row.deletedTS)
        assertEquals(1684030830000L, row.taken) // 沒記拍攝時間就用修改時間排
        assertEquals(TYPE_IMAGES, row.type)
        assertEquals(1684059630000L, AzuTrashAdopt.rowFor(f, original, now, 1684059630000L).taken)
        assertEquals(TYPE_VIDEOS, AzuTrashAdopt.rowFor(File(bin, "storage/emulated/0/Movies/v.mp4"), "/storage/emulated/0/Movies/v.mp4", now, null).type)
    }

    @Test
    fun emptyingTheBinKeepsTheAppsOwnFiles() {
        val bin = bin()
        assertTrue("全部刪乾淨：沒有刪不掉的", AzuTrashAdopt.emptyBin(bin, AzuTrashAdopt.roots(emptyList())).isEmpty())
        assertFalse(File(bin, "storage").exists())
        // 「復原成原始照片」的原圖備份、安全寫入的紀錄都還在
        assertTrue(File(bin, "azu_originals/c3ecd347.jpg").isFile)
        assertTrue(File(bin, "azu_safe_write/journal").isFile)
    }

    @Test
    fun everyBinEntryPointAdoptsFirst() {
        val ctx = code("extensions/Context.kt")
        val deleted = ctx.substringAfter("fun Context.getUpdatedDeletedMedia(): ArrayList<Medium> {").substringBefore("\n}\n")
        assertTrue(deleted.indexOf("AzuTrashAdopt.adopt(this)") in 0 until deleted.indexOf("mediaDB.getDeletedMedia()"))
        val main = code("activities/MainActivity.kt")
        assertTrue(main.indexOf("AzuTrashAdopt.adopt(applicationContext)") in 0 until main.indexOf("mediaDB.getDeletedMediaCount()"))
        val settings = code("activities/SettingsActivity.kt").substringAfter("private fun setupEmptyRecycleBin() {")
        assertTrue(settings.indexOf("AzuTrashAdopt.adopt(applicationContext)") in 0 until settings.indexOf("mediaDB.getDeletedMedia()"))
        val act = code("extensions/Activity.kt")
        // azu27 第七輪換成更嚴的：原本 OTG、一般兩個分支各補建一次（數 2 個）；現在抄只有 AzuTrashCopy.one 一條路，
        // 補建接在它的 moveRow（抄好的每一張都會走到；資料庫出錯整張撤回的行為見 AzuTrashCopyTest.databaseFailsAfterTheJournal_everythingIsRolledBack）
        val move = act.substringAfter("fun BaseSimpleActivity.movePathsInRecycleBin(").substringBefore("\n}\n")
        assertEquals(1, Regex("""azuEnsureTrashRow\(""").findAll(move).count())
        val moveRow = move.substringAfter("moveRow = { source, trash, op ->").substringBefore("\n        },")
        assertTrue(moveRow.indexOf("mediaDB.updateDeleted(") in 0 until moveRow.indexOf("azuEnsureTrashRow(trash, source, deletedTs, savedByOp[op])"))
        assertEquals(1, Regex("""AzuTrashCopy\.one\(""").findAll(act).count())
        assertTrue(code("azu/AzuTrashCopy.kt").contains("io.moveRow(source, trashFile, op)\n            return One.Done(done)"))
        // 清空不再整個 filesDir 刪掉（實際做事的是 azuEmptyTheRecycleBin，emptyTheRecycleBin 只是轉過去）
        assertTrue(act.substringAfter("fun BaseSimpleActivity.emptyTheRecycleBin(").substringBefore("\n}\n").contains("azuEmptyTheRecycleBin"))
        val empty = act.substringAfter("private fun BaseSimpleActivity.azuEmptyTheRecycleBin(").substringBefore("\n}\n")
        assertFalse(empty.contains("recycleBin.deleteRecursively()"))
        assertTrue(empty.contains("AzuTrashAdopt.emptyBin("))
    }

    /** azu27 第七輪（Codex 第 27 項）：清空之後回報「還留著幾個」——不能整個清掉紀錄就一定不是 0 */
    @Test
    fun leftAfterEmpty_isZeroOnlyWhenEverythingWasCleared() {
        assertEquals(0, AzuTrashAdopt.leftAfterEmpty(cleared = true, counted = 0))
        // 處理中的紀錄還在、但它的檔剛好列不到（數得到的是 0）：不能回報 0（畫面會說清空了、「清空並停用」會把回收桶關掉）
        assertEquals(1, AzuTrashAdopt.leftAfterEmpty(cleared = false, counted = 0))
        assertEquals(3, AzuTrashAdopt.leftAfterEmpty(cleared = false, counted = 3))
        // 不該發生（能整個清、卻數到還有檔）：照數到的報，不能報 0
        assertEquals(2, AzuTrashAdopt.leftAfterEmpty(cleared = true, counted = 2))
        assertEquals(1, AzuTrashAdopt.leftAfterEmpty(cleared = false, counted = -5))
    }
}
