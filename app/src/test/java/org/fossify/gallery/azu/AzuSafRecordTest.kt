package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * azu27 第八輪（Codex 第 17 項）：記憶卡（系統文件介面）上「先寫好再換上」的紀錄。
 * 原本寫紀錄不看結果（寫不進去照樣交換）：換到一半被砍掉，原檔就停在看不到的暫存檔名上，沒有紀錄可以救。
 * 現在紀錄確定寫到儲存裝置上才開始（[AzuSafeWrite.writeSafRecord] ＋ [AzuDocSwap.replace] 的 record，後者在 AzuDocSwapTest 跑）。
 */
class AzuSafRecordTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val text = "/storage/1234-5678/DCIM/Camera\na.jpg\n.a.jpg.1.azusave.tmp\n.a.jpg.1.azuold.tmp"

    @Test
    fun written_readsBackExactly_andLeavesNoHalfWrittenFile() {
        // 放紀錄的資料夾還不存在：自己建
        val f = File(tmp.root, "azu_safe_write_saf/1a.txt")
        assertTrue(AzuSafeWrite.writeSafRecord(f, text))
        assertEquals(text, f.readText())
        // 開 App 修復的時候就是這樣讀回來的（第一行是資料夾，後面三行是檔名）
        assertEquals("/storage/1234-5678/DCIM/Camera", f.readText().substringBefore('\n'))
        assertEquals(AzuDocSwap.Names("a.jpg", ".a.jpg.1.azusave.tmp", ".a.jpg.1.azuold.tmp"), AzuDocSwap.Names.decode(f.readText().substringAfter('\n')))
        assertEquals(listOf("1a.txt"), f.parentFile!!.list()!!.toList())
        // 同名的舊紀錄：一步換成新的
        assertTrue(AzuSafeWrite.writeSafRecord(f, "second"))
        assertEquals("second", f.readText())
        assertEquals(listOf("1a.txt"), f.parentFile!!.list()!!.toList())
    }

    @Test
    fun cannotBeWritten_isFalse_andLeavesNothingBehind() {
        // 放紀錄的位置建不出資料夾（那個名字是一個檔）
        val blocker = tmp.newFile("blocked")
        val f = File(blocker, "1a.txt")
        assertFalse(AzuSafeWrite.writeSafRecord(f, text))
        assertFalse(f.exists())
        assertTrue(blocker.isFile)
        // 紀錄的檔名被佔著、換不上去：寫到一半的那份要收掉
        val dir = tmp.newFolder("saf")
        val taken = File(dir, "2b.txt").apply {
            mkdirs()
            File(this, "inner").writeText("x")
        }
        assertFalse(AzuSafeWrite.writeSafRecord(taken, text))
        assertTrue(taken.isDirectory)
        assertEquals(listOf("2b.txt"), dir.list()!!.toList())
    }

    @Test
    fun app_startsTheSwapOnlyAfterTheRecordIsWritten_andKeepsHalfWrittenRecordsOutOfRecovery() {
        val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
        fun code(rel: String) = File(root, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n")
        val safe = code("azu/AzuSafeWrite.kt")
        val replace = safe.substringAfter("fun replaceViaSaf(").substringBefore("internal fun writeSafRecord(")
        assertTrue(replace.contains("record = { journal != null && writeSafRecord(journal, parentPath + \"\\n\" + names.encode()) },"))
        assertFalse("不能再有不看結果的寫法", replace.contains("journal?.writeText("))
        assertEquals("紀錄只在這一處寫", 1, Regex("""writeSafRecord\(""").findAll(replace).count())
        val recover = safe.substringAfter("fun recoverSaf(").substringBefore("/** 解得出寬高（從串流讀） */")
        // 寫到一半的紀錄（.part）不是紀錄：不照它動檔案
        val part = recover.indexOf("if (entry.name.endsWith(PART_SUFFIX)) {")
        val read = recover.indexOf("val lines = entry.readText()")
        assertTrue(part in 0 until read)
        // 原本的位置有了別的檔：改了名字的那兩份要重新掃描、要告訴使用者
        assertTrue(recover.contains("val did = AzuDocSwap.recover(docs, names) { original, edited ->"))
        assertTrue(recover.contains("out.add(\"\$parentPath/\$original\")"))
        assertTrue(recover.contains("setAside(parentPath, names.target, original, edited)"))
        val temp = code("azu/AzuTempFiles.kt")
        val told = temp.substringAfter("AzuSafeWrite.recoverSaf(context.applicationContext) { dir, target, original, edited ->").substringBefore("if (fixed.isNotEmpty())")
        assertTrue(told.contains("app.getString(R.string.azu_direct_saf_set_aside, target, original, dir)"))
        assertTrue(told.contains("app.getString(R.string.azu_direct_saf_set_aside_edited, edited)"))
        assertTrue(told.contains("AzuNotice.postImportant(text)"))
    }
}
