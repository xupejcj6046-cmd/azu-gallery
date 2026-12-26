package org.fossify.commons.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * azu23：Android 11（API 30）以上改檔名直接改，不先建空白暫存檔再蓋過去。
 * 模擬器實測：舊做法（建空白 temp 檔 → 把照片改名蓋上去 → 再改成新名字）偶爾讓照片變成 0 位元組。
 */
class AzuRenameModeTest {
    @Test
    fun android11FileRenameIsDirect() {
        assertTrue(AzuRenameMode.direct(30, isFile = true, oldPath = "/s/a.jpg", newPath = "/s/b.jpg"))
        assertTrue(AzuRenameMode.direct(34, isFile = true, oldPath = "/s/a.jpg", newPath = "/s/azu_rename_1_0.jpg"))
    }

    @Test
    fun olderAndroidKeepsOldWay() {
        assertFalse(AzuRenameMode.direct(29, isFile = true, oldPath = "/s/a.jpg", newPath = "/s/b.jpg"))
    }

    @Test
    fun caseOnlyRenameAndFoldersKeepOldWay() {
        // 只改大小寫：大小寫不分的儲存空間上要先搬到別的名字；資料夾這版不動
        assertFalse(AzuRenameMode.direct(30, isFile = true, oldPath = "/s/a.jpg", newPath = "/s/A.jpg"))
        assertFalse(AzuRenameMode.direct(30, isFile = false, oldPath = "/s/dir", newPath = "/s/dir2"))
    }

    @get:org.junit.Rule
    val tmp = org.junit.rules.TemporaryFolder()

    private fun journalDir(): java.io.File {
        val files = tmp.newFolder("files")
        AzuRenameJournal.init(files)
        return java.io.File(files, "azu_rename_journal")
    }

    @Test
    fun tryDirectRenamesWithoutEmptyFile() {
        val journal = journalDir()
        val dir = tmp.newFolder("DCIM")
        val old = java.io.File(dir, "a.jpg").apply { writeText("photo") }
        val new = java.io.File(dir, "b.jpg")
        assertEquals(AzuRenameMode.Result.RENAMED, AzuRenameMode.tryDirect(30, old, new))
        assertEquals("photo", new.readText())
        assertEquals(listOf("b.jpg"), dir.list()!!.toList())
        assertTrue(journal.list().isNullOrEmpty())
    }

    @Test
    fun tryDirectFailureLeavesFileForFallback() {
        // 直接改名失敗（例如沒有全部檔案存取權、照片是別的 App 的）：照片原封不動，呼叫的人要改走系統授權那條路
        journalDir()
        val dir = tmp.newFolder("DCIM")
        val old = java.io.File(dir, "a.jpg").apply { writeText("photo") }
        val new = java.io.File(java.io.File(dir, "沒有這個資料夾"), "b.jpg")
        assertEquals(AzuRenameMode.Result.FAILED, AzuRenameMode.tryDirect(30, old, new))
        assertEquals("photo", old.readText())
        assertEquals(listOf("a.jpg"), dir.list()!!.toList())
    }

    @Test
    fun caseOnlyRenameAlsoWithoutEmptyFile() {
        // 只改大小寫：先搬到自己取的暫時名（不先建空白檔），再搬到新名字；紀錄做完就清掉
        val journal = journalDir()
        val dir = tmp.newFolder("DCIM")
        val old = java.io.File(dir, "photo.jpg").apply { writeText("photo") }
        val new = java.io.File(dir, "PHOTO.jpg")
        assertEquals(AzuRenameMode.Result.RENAMED, AzuRenameMode.tryDirect(30, old, new))
        assertEquals(listOf("PHOTO.jpg"), dir.list()!!.toList())
        assertEquals("photo", new.readText())
        assertTrue(journal.list().isNullOrEmpty())
    }

    @Test
    fun tryDirectNotForOldAndroidOrFolders() {
        journalDir()
        val dir = tmp.newFolder("DCIM")
        val old = java.io.File(dir, "a.jpg").apply { writeText("photo") }
        assertEquals(AzuRenameMode.Result.NOT_TRIED, AzuRenameMode.tryDirect(29, old, java.io.File(dir, "b.jpg")))
        val folder = tmp.newFolder("相簿")
        assertEquals(AzuRenameMode.Result.NOT_TRIED, AzuRenameMode.tryDirect(30, folder, java.io.File(tmp.root, "相簿2")))
        assertEquals("photo", old.readText())
    }

    // ───────────────────────── azu27 第九輪（Codex 抽查第 7 項）：改名紀錄建不起來就不開始 ─────────────────────────

    /**
     * 讓真的改名紀錄（AzuRenameJournal）建不起來：紀錄資料夾的位置上是一個檔案。
     * 實際會遇到的是手機儲存空間滿了、寫不進去——對呼叫的人來說一樣是 begin() 回 null
     */
    private fun blockedJournal() {
        val files = tmp.newFolder()
        java.io.File(files, "azu_rename_journal").writeText("不是資料夾")
        AzuRenameJournal.init(files)
        org.junit.Assert.assertNull("紀錄真的建不起來", AzuRenameJournal.begin("/s/a.jpg", "/s/temp1", "/s/A.jpg"))
    }

    @Test
    fun caseOnlyRename_whenTheRecordCannotBeWritten_doesNotMoveThePhoto() {
        blockedJournal()
        try {
            val dir = tmp.newFolder("DCIM")
            val old = java.io.File(dir, "photo.jpg").apply { writeText("photo") }
            // 原本：紀錄沒建成照樣搬到暫時名、再搬到新名字（回 RENAMED）；兩步中間被砍掉，照片就停在 azu_case_… 上，沒有紀錄可以修
            assertEquals(AzuRenameMode.Result.NO_RECORD, AzuRenameMode.tryDirect(30, old, java.io.File(dir, "PHOTO.jpg")))
            assertEquals("檔名沒動，也沒有留下暫時名", listOf("photo.jpg"), dir.list()!!.toList())
            assertEquals("photo", old.readText())
        } finally {
            journalDir()   // AzuRenameJournal 是整個程序共用的：換回建得起來的，免得影響後面的測試
        }
    }

    @Test
    fun plainRename_needsNoRecord_andStillWorksWithoutOne() {
        // 不是只改大小寫的：一步就改好，中間沒有暫時名，不需要紀錄——紀錄建不起來也照常改
        blockedJournal()
        try {
            val dir = tmp.newFolder("DCIM")
            val old = java.io.File(dir, "a.jpg").apply { writeText("photo") }
            assertEquals(AzuRenameMode.Result.RENAMED, AzuRenameMode.tryDirect(30, old, java.io.File(dir, "b.jpg")))
            assertEquals(listOf("b.jpg"), dir.list()!!.toList())
            assertEquals("photo", java.io.File(dir, "b.jpg").readText())
        } finally {
            journalDir()
        }
    }

    @Test
    fun dropPlaceholder_onlyRemovesWhatIsEmpty() {
        // 不開始改名時收掉的，只能是呼叫端剛建的空白佔位檔（資料夾改名的話是空資料夾）；有內容的絕不刪
        val dir = tmp.newFolder("DCIM")
        val emptyFile = java.io.File(dir, "temp1").apply { createNewFile() }
        val emptyDir = java.io.File(dir, "temp2").apply { mkdir() }
        val photo = java.io.File(dir, "temp3").apply { writeText("photo") }
        val album = java.io.File(dir, "temp4").apply { mkdir() }
        java.io.File(album, "a.jpg").writeText("photo")
        assertTrue(AzuRenameJournal.dropPlaceholder(emptyFile))
        assertTrue(AzuRenameJournal.dropPlaceholder(emptyDir))
        assertTrue("本來就不在", AzuRenameJournal.dropPlaceholder(java.io.File(dir, "沒有這個")))
        assertFalse(AzuRenameJournal.dropPlaceholder(photo))
        assertFalse(AzuRenameJournal.dropPlaceholder(album))
        assertEquals(setOf("temp3", "temp4"), dir.list()!!.toSet())
        assertEquals("photo", photo.readText())
        assertEquals("photo", java.io.File(album, "a.jpg").readText())
    }

    private fun code(rel: String): String =
        listOf(java.io.File("src/main/kotlin/$rel"), java.io.File("commons/src/main/kotlin/$rel"), java.io.File("commons/commons/src/main/kotlin/$rel"))
            .first { it.isFile }.readText().replace("\r\n", "\n")

    private fun res(dir: String): String =
        listOf(java.io.File("src/main/res"), java.io.File("commons/src/main/res"), java.io.File("commons/commons/src/main/res")).first { it.isDirectory }
            .let { java.io.File(it, "$dir/azu_commons.xml").readText() }

    /** 去掉註解行，剩下的程式一行一行比（縮排不管） */
    private fun statements(text: String): List<String> = text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("//") }

    @Test
    fun realCode_renameStopsBeforeMovingAnythingWhenTheRecordCannotBeWritten() {
        // renameCasually 要 Activity 才跑得起來：這裡釘住它有照上面測過的結果停下
        val act = code("org/fossify/commons/extensions/Activity.kt")
        val rename = act.substringAfter("private fun BaseSimpleActivity.azuRenameCasually(").substringBefore("\nprivate fun BaseSimpleActivity.azuRenameByCopy(")
        val stop = listOf(
            "toast(R.string.azu_rename_no_record, Toast.LENGTH_LONG)",
            "callback?.invoke(false, Android30RenameFormat.NONE)",
            "return",
            "}",
        )
        // 1. 只改大小寫的直接改名：NO_RECORD → 說一聲、回報沒改、停下；排在「改好了」和舊做法（建暫存檔）之前
        val noRecord = "if (azuDirect == org.fossify.commons.helpers.AzuRenameMode.Result.NO_RECORD) {"
        assertEquals(stop, statements(rename.substringAfter(noRecord, "")).take(4))
        assertTrue(rename.indexOf(noRecord) in 0 until rename.indexOf("if (azuDirect == org.fossify.commons.helpers.AzuRenameMode.Result.RENAMED) {"))
        assertTrue(rename.indexOf(noRecord) in 0 until rename.indexOf("createTempFile(oldFile)"))
        // 2. 舊做法的兩步：紀錄一建完就看有沒有建成；沒建成收掉空白暫存檔、說一聲、回報沒改、停下——之後才是第一步的搬移
        val begin = "val azuJournal = org.fossify.commons.helpers.AzuRenameJournal.begin(oldPath, tempFile.absolutePath, newPath)"
        val move = "val oldToTempSucceeds = oldFile.renameTo(tempFile)"
        assertTrue(rename.contains(begin) && rename.contains(move))
        assertEquals(
            listOf("if (azuJournal == null) {", "org.fossify.commons.helpers.AzuRenameJournal.dropPlaceholder(tempFile)") + stop,
            statements(rename.substringAfter(begin, "").substringBefore(move)),
        )
        // 這個函式裡搬動原檔的只有那一處（在檢查後面），建紀錄的也只有那一處
        assertEquals(1, Regex(Regex.escape("oldFile.renameTo(")).findAll(rename).count())
        assertEquals(1, Regex(Regex.escape("AzuRenameJournal.begin(")).findAll(rename).count())
        // 說的那一句中英文都有
        listOf("values", "values-zh-rTW").forEach { assertTrue(it, res(it).contains("name=\"azu_rename_no_record\">")) }
    }
}
