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
}
