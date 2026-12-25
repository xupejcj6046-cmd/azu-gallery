package org.fossify.commons.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** azu27 第五輪（Codex 第 20 項）：記憶卡（Android 8～10 走 SAF）改名之後核對真的改成要的名字、是同一張 */
class AzuRenameCheckTest {
    @Test
    fun renamedToTheAskedName() {
        assertTrue(AzuRenameCheck.renamedAsAsked("B.jpg", "B.jpg", newExists = true, newSize = 100, sizeBefore = 100, oldGone = true, newWasFree = true))
        // 系統沒回傳網址（丟 FileNotFoundException，其實改好了）：看新舊路徑和大小
        assertTrue(AzuRenameCheck.renamedAsAsked("B.jpg", null, newExists = true, newSize = 100, sizeBefore = 100, oldGone = true, newWasFree = true))
        // 只改大小寫：呼叫端傳 oldGone = true（記憶卡不分大小寫，舊路徑一定「還在」）
        assertTrue(AzuRenameCheck.renamedAsAsked("a.JPG", "a.JPG", newExists = true, newSize = 100, sizeBefore = 100, oldGone = true, newWasFree = true))
    }

    @Test
    fun providerPickedAnotherName_orSomethingElseIsThere() {
        // 同名、不能用的字：系統自己換成別的名字
        assertFalse(AzuRenameCheck.renamedAsAsked("B.jpg", "B (1).jpg", newExists = true, newSize = 100, sizeBefore = 100, oldGone = true, newWasFree = true))
        // 新路徑是別張（大小不一樣）
        assertFalse(AzuRenameCheck.renamedAsAsked("B.jpg", null, newExists = true, newSize = 250, sizeBefore = 100, oldGone = true, newWasFree = true))
        // 沒改成：新路徑不在，或舊的還在
        assertFalse(AzuRenameCheck.renamedAsAsked("B.jpg", null, newExists = false, newSize = 0, sizeBefore = 100, oldGone = false, newWasFree = true))
        assertFalse(AzuRenameCheck.renamedAsAsked("B.jpg", null, newExists = true, newSize = 100, sizeBefore = 100, oldGone = false, newWasFree = true))
    }

    @Test
    fun unknownNameIsOnlyTrustedWhenTheNewNameWasFree() {
        // azu27 第六輪（Codex 第 19 項）：新名字原本有一張一樣大的別張，系統把這張改成「B (1).jpg」、又查不到實際名字：
        // 新路徑在、大小一樣、舊路徑不在，看起來全對，但新路徑上那張是別張，不能當成改好了
        assertFalse(AzuRenameCheck.renamedAsAsked("B.jpg", null, newExists = true, newSize = 100, sizeBefore = 100, oldGone = true, newWasFree = false))
        // 查得到名字、名字對：新路徑原本有沒有檔都不影響（系統照要的名字改了，那張就是這張）
        assertTrue(AzuRenameCheck.renamedAsAsked("B.jpg", "B.jpg", newExists = true, newSize = 100, sizeBefore = 100, oldGone = true, newWasFree = false))
        assertFalse(AzuRenameCheck.renamedAsAsked("B.jpg", "B (1).jpg", newExists = true, newSize = 100, sizeBefore = 100, oldGone = true, newWasFree = false))
    }

    private val root = listOf(File("src/main/kotlin"), File("commons/src/main/kotlin"), File("commons/commons/src/main/kotlin")).first { it.isDirectory }

    @Test
    fun safRenameChecksAndAnswersOnTheMainThread() {
        val act = File(root, "org/fossify/commons/extensions/Activity.kt").readText().replace("\r\n", "\n")
        val saf = act.substringAfter("} else if (needsStupidWritePermissions(newPath)) {").substringBefore("} else renameCasually(")
        // 核對完才登記拍攝時間、改媒體庫
        val check = saf.indexOf("org.fossify.commons.helpers.AzuRenameCheck.renamedAsAsked(")
        assertTrue(check >= 0)
        assertTrue(check < saf.indexOf("AzuTakenKeep.keepCommitted(newPath, takenBefore, source = oldPath)"))
        assertTrue(check < saf.indexOf("updateInMediaStore(oldPath, newPath)"))
        // 新名字原本就有檔案（不是只改大小寫）就不改；核對時帶著這一項
        assertTrue(saf.indexOf("if (!azuNewWasFree) {") in 0 until saf.indexOf("DocumentsContract.renameDocument(applicationContext.contentResolver, document.uri, azuNewName)"))
        assertTrue(saf.contains("azuSizeBefore, azuOldGone, azuNewWasFree)"))
        // 系統換成別的名字的改回原名
        assertTrue(saf.contains("DocumentsContract.renameDocument(applicationContext.contentResolver, azuRenamed, oldPath.getFilenameFromPath())"))
        // 背景執行緒裡的回呼都回主執行緒（原本失敗的在背景執行緒叫）
        val bg = saf.substringAfter("ensureBackgroundThread {").substringBefore("rescanPaths(arrayListOf(oldPath, newPath)) {")
        assertFalse(Regex("""\n\s*callback\?\.invoke\(""").containsMatchIn(bg))
        // 失敗的路（查不到拍攝時間、新名字原本有檔、改名出錯、核對不過）每一條都在主執行緒回 false
        assertEquals(4, Regex("""runOnUiThread \{ callback\?\.invoke\(false, Android30RenameFormat\.NONE\) \}""").findAll(bg).count())
    }
}
