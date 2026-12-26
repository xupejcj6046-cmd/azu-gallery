package org.fossify.commons.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * azu27 第五輪（Codex 第 20 項）：記憶卡（Android 8～10 走 SAF）改名之後核對真的改成要的名字、是同一張。
 *
 * azu27 第七輪（Codex 第 29 項）：核對多看檔案身分和資料夾實際列出來的名字。原本的斷言都留著、只有更嚴：
 * - 「系統沒回報名字（null）、新路徑原本是空的 → 收」換成「還要證明是同一個檔才收」
 *   （見 renamedToTheAskedName、unknownName_needsProofItIsTheSameFile）。理由：新路徑原本是空的、現在有一張一樣大的、
 *   舊路徑不在了，證明不了那就是這張；原本會把這張的拍攝時間登記到別張、把媒體庫的路徑改到別張。
 * - 原本就該擋的（系統換了名字、大小不一樣、沒改成、新路徑原本有檔），這一輪每一條都改成帶著最有利的證據
 *   （身分一樣、名字列得出來）去試，照樣要擋。
 */
class AzuRenameCheckTest {
    /** 沒寫到的證據都給「看不出來」（null）、不是只改大小寫 */
    private fun check(
        expected: String, actual: String?, newExists: Boolean = true, newSize: Long = 100, sizeBefore: Long = 100, oldGone: Boolean = true,
        newWasFree: Boolean = true, sameFile: Boolean? = null, exactName: Boolean? = null, caseOnly: Boolean = false,
    ) = AzuRenameCheck.renamedAsAsked(expected, actual, newExists, newSize, sizeBefore, oldGone, newWasFree, sameFile, exactName, caseOnly)

    @Test
    fun renamedToTheAskedName() {
        // 系統回報的名字就是要的：照舊收（身分、列出來的名字看不出來也收）
        assertTrue(check("B.jpg", "B.jpg"))
        assertTrue(check("B.jpg", "B.jpg", sameFile = true, exactName = true))
        // 系統沒回傳網址（丟 FileNotFoundException，其實改好了）：新路徑上的就是原本那個檔才收
        // （第七輪換掉的那一條：原本只看新舊路徑和大小就收）
        assertTrue(check("B.jpg", null, sameFile = true))
        assertFalse("看不出是不是同一個檔：不收", check("B.jpg", null, sameFile = null))
        // 只改大小寫：呼叫端傳 oldGone = true（記憶卡不分大小寫，舊路徑一定「還在」）
        assertTrue(check("a.JPG", "a.JPG", caseOnly = true))
        assertTrue(check("a.JPG", "a.JPG", caseOnly = true, exactName = true, sameFile = true))
    }

    @Test
    fun providerPickedAnotherName_orSomethingElseIsThere() {
        // 每一條都帶著最有利的證據（身分一樣、名字列得出來）：照樣不算改好
        // 同名、不能用的字：系統自己換成別的名字
        assertFalse(check("B.jpg", "B (1).jpg", sameFile = true, exactName = true))
        // 新路徑是別張（大小不一樣）
        assertFalse(check("B.jpg", null, newSize = 250, sameFile = true, exactName = true))
        assertFalse(check("B.jpg", "B.jpg", newSize = 250, sameFile = true, exactName = true))
        // 沒改成：新路徑不在，或舊的還在
        assertFalse(check("B.jpg", null, newExists = false, newSize = 0, oldGone = false, sameFile = true, exactName = true))
        assertFalse(check("B.jpg", null, oldGone = false, sameFile = true, exactName = true))
        assertFalse(check("B.jpg", "B.jpg", oldGone = false, sameFile = true, exactName = true))
        assertFalse(check("B.jpg", "B.jpg", newExists = false, newSize = 0, sameFile = true, exactName = true))
    }

    @Test
    fun unknownNameIsOnlyTrustedWhenTheNewNameWasFree() {
        // azu27 第六輪（Codex 第 19 項）：新名字原本有一張一樣大的別張，系統把這張改成「B (1).jpg」、又查不到實際名字：
        // 新路徑在、大小一樣、舊路徑不在，看起來全對，但新路徑上那張是別張，不能當成改好了（身分看起來一樣也不收）
        assertFalse(check("B.jpg", null, newWasFree = false))
        assertFalse(check("B.jpg", null, newWasFree = false, sameFile = true, exactName = true))
        // 查得到名字、名字對：新路徑原本有沒有檔都不影響（系統照要的名字改了，那張就是這張）
        assertTrue(check("B.jpg", "B.jpg", newWasFree = false))
        assertFalse(check("B.jpg", "B (1).jpg", newWasFree = false))
    }

    @Test
    fun unknownName_needsProofItIsTheSameFile() {
        // Codex 第 29 項的情境：系統把這張改成別的名字（或根本沒改成、之後被搬走），同一時間新路徑上出現一張一樣大的別張。
        // 新路徑原本是空的、現在有檔、大小一樣、舊路徑不在——原本這樣就收，會把這張的拍攝時間登記到那張別的照片
        assertFalse("新路徑上的不是原本那個檔", check("B.jpg", null, sameFile = false))
        assertFalse("名字列得出來也一樣：那是別張", check("B.jpg", null, sameFile = false, exactName = true))
        // 拿不到身分：證明不了，不收（名字列得出來也不夠——別張也叫這個名字）
        assertFalse(check("B.jpg", null, sameFile = null, exactName = true))
        // 是原本那個檔：收（資料夾列不出來不影響）
        assertTrue(check("B.jpg", null, sameFile = true))
        assertTrue(check("B.jpg", null, sameFile = true, exactName = true))
        // 是原本那個檔，可是資料夾裡實際的名字不是要的（大小寫不一樣…）：不收
        assertFalse(check("B.jpg", null, sameFile = true, exactName = false))
    }

    @Test
    fun caseOnly_unknownName_needsTheExactNameInTheFolder() {
        // 只改大小寫、系統沒回報名字：新路徑在、一樣大（記憶卡不分大小寫，就是原本那張）、oldGone 和 newWasFree 是呼叫端直接給 true，
        // 身分也一定一樣——全部成立，可是完全沒改成也是這樣。原本這樣就收
        assertFalse("什麼證據都沒有", check("a.JPG", null, caseOnly = true))
        assertFalse("身分一樣證明不了有改成", check("a.JPG", null, caseOnly = true, sameFile = true))
        assertFalse("資料夾裡還是舊的名字", check("a.JPG", null, caseOnly = true, sameFile = true, exactName = false))
        // 資料夾裡列得出大小寫完全一樣的新名字、舊名字不在了：收
        assertTrue(check("a.JPG", null, caseOnly = true, exactName = true))
        assertTrue(check("a.JPG", null, caseOnly = true, exactName = true, sameFile = true))
        // 系統說改好了，可是資料夾裡實際的名字對不上：不收
        assertFalse(check("a.JPG", "a.JPG", caseOnly = true, exactName = false))
        // 系統換成別的名字（記憶卡上「a.JPG」已經有了——就是它自己——系統會改成「a (1).JPG」）
        assertFalse(check("a.JPG", "a (1).JPG", caseOnly = true, exactName = true, sameFile = true))
    }

    @Test
    fun everyCombination_acceptedOnlyWithProof() {
        // 全部的組合掃一遍：收下來的每一種，都要說得出憑什麼
        val names = listOf<String?>("B.jpg", "B (1).jpg", null)
        val flags = listOf(true, false)
        val maybe = listOf<Boolean?>(true, false, null)
        var accepted = 0
        var total = 0
        for (actual in names) for (newExists in flags) for (sameSize in flags) for (oldGone in flags) for (newWasFree in flags)
            for (sameFile in maybe) for (exactName in maybe) for (caseOnly in flags) {
                total++
                val ok = check("B.jpg", actual, newExists, if (sameSize) 100 else 250, 100, oldGone, newWasFree, sameFile, exactName, caseOnly)
                if (!ok) continue
                accepted++
                val case = "actual=$actual sameFile=$sameFile exactName=$exactName caseOnly=$caseOnly newWasFree=$newWasFree"
                assertTrue(case, newExists && sameSize && oldGone)
                assertTrue(case, actual == null || actual == "B.jpg")
                assertTrue(case, exactName != false)
                if (actual == null) {
                    if (caseOnly) assertTrue(case, exactName == true) else assertTrue(case, newWasFree && sameFile == true)
                }
            }
        assertEquals(3 * 2 * 2 * 2 * 2 * 3 * 3 * 2, total)
        // 系統回報名字對：newWasFree 2 × sameFile 3 × exactName（不是 false）2 × caseOnly 2 = 24
        // 系統沒回報、只改大小寫：newWasFree 2 × sameFile 3 × exactName 只有 true = 6
        // 系統沒回報、一般改名：newWasFree 只有 true × sameFile 只有 true × exactName（不是 false）2 = 2
        assertEquals(24 + 6 + 2, accepted)
    }

    @Test
    fun sameFile_comparesDeviceAndFileNumber() {
        val a = AzuTakenKeep.FileId(dev = 7, ino = 1234, size = 100)
        assertEquals(true, AzuRenameCheck.sameFile(a, AzuTakenKeep.FileId(7, 1234, 100)))
        // 大小不在這裡比（呼叫端另外比 newSize == sizeBefore）
        assertEquals(true, AzuRenameCheck.sameFile(a, AzuTakenKeep.FileId(7, 1234, 999)))
        assertEquals(false, AzuRenameCheck.sameFile(a, AzuTakenKeep.FileId(7, 1235, 100)))
        assertEquals(false, AzuRenameCheck.sameFile(a, AzuTakenKeep.FileId(8, 1234, 100)))
        // 任何一邊拿不到：看不出來（不是「不一樣」，也不是「一樣」）
        assertNull(AzuRenameCheck.sameFile(null, a))
        assertNull(AzuRenameCheck.sameFile(a, null))
        assertNull(AzuRenameCheck.sameFile(null, null))
    }

    @Test
    fun listedExactly_isCaseSensitive_andTheOldNameMustBeGone() {
        assertNull("列不出來：看不出來", AzuRenameCheck.listedExactly(null, "B.jpg"))
        assertEquals(true, AzuRenameCheck.listedExactly(arrayOf("A.jpg", "B.jpg"), "B.jpg"))
        assertEquals(false, AzuRenameCheck.listedExactly(arrayOf("A.jpg", "b.JPG"), "B.jpg"))
        assertEquals(false, AzuRenameCheck.listedExactly(emptyArray(), "B.jpg"))
        // 只改大小寫：新名字在、舊名字不在了才算
        assertEquals(true, AzuRenameCheck.listedExactly(arrayOf("x.png", "a.JPG"), "a.JPG", goneName = "a.jpg"))
        assertEquals("沒改成：資料夾裡還是舊名字", false, AzuRenameCheck.listedExactly(arrayOf("x.png", "a.jpg"), "a.JPG", goneName = "a.jpg"))
        // 分大小寫的記憶卡：新名字是原本就有的別張，這張沒改成、舊名字還在
        assertEquals(false, AzuRenameCheck.listedExactly(arrayOf("a.jpg", "a.JPG"), "a.JPG", goneName = "a.jpg"))
        // 新舊名字一模一樣（沒有要改）：不用看舊名字
        assertEquals(true, AzuRenameCheck.listedExactly(arrayOf("a.jpg"), "a.jpg", goneName = "a.jpg"))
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
        val rename = saf.indexOf("DocumentsContract.renameDocument(applicationContext.contentResolver, document.uri, azuNewName)")
        assertTrue(saf.indexOf("if (!azuNewWasFree) {") in 0 until rename)
        // 第七輪（Codex 第 29 項）：核對帶著檔案身分、實際列出來的名字、是不是只改大小寫
        // （原本釘的是「azuSizeBefore, azuOldGone, azuNewWasFree)」結尾：現在後面多三項，前面那幾項一個都沒少）
        assertTrue(saf.contains("renamedAsAsked(azuNewName, azuActualName, azuNewExists, azuNewSize, azuSizeBefore, azuOldGone, azuNewWasFree, azuSameFile, azuExactName, azuCaseOnly)"))
        assertEquals("核對只有這一處", 1, Regex("""AzuRenameCheck\.renamedAsAsked\(""").findAll(saf).count())
        // 身分要在改名「之前」記（改完才記就永遠一樣）；改名之後再看新路徑
        val idBefore = saf.indexOf("val azuIdBefore = if (azuIsFile) org.fossify.commons.helpers.AzuTakenKeep.fileId(oldPath) else null")
        assertTrue(idBefore in 0 until rename)
        val same = saf.indexOf("val azuSameFile = org.fossify.commons.helpers.AzuRenameCheck.sameFile(azuIdBefore, org.fossify.commons.helpers.AzuTakenKeep.fileId(newPath))")
        assertTrue(same in rename until check)
        // 只改大小寫：新舊路徑不一樣、忽略大小寫才一樣
        assertTrue(saf.contains("val azuCaseOnly = oldPath != newPath && oldPath.equals(newPath, ignoreCase = true)"))
        // 資料夾實際列出來的名字：系統沒回報名字、或只改大小寫時才列；只改大小寫的舊名字要不在了
        val listed = saf.indexOf("File(newPath).parentFile?.list()")
        assertTrue(listed in rename until check)
        assertTrue(saf.indexOf("val azuExactName = if (azuActualName == null || azuCaseOnly) {") in rename until listed)
        assertTrue(saf.contains("AzuRenameCheck.listedExactly(azuListed, azuNewName, if (azuCaseOnly) oldPath.getFilenameFromPath() else null)"))
        // 系統換成別的名字的改回原名
        assertTrue(saf.contains("DocumentsContract.renameDocument(applicationContext.contentResolver, azuRenamed, oldPath.getFilenameFromPath())"))
        // 背景執行緒裡的回呼都回主執行緒（原本失敗的在背景執行緒叫）
        val bg = saf.substringAfter("ensureBackgroundThread {").substringBefore("rescanPaths(arrayListOf(oldPath, newPath)) {")
        assertFalse(Regex("""\n\s*callback\?\.invoke\(""").containsMatchIn(bg))
        // 失敗的路（查不到拍攝時間、新名字原本有檔、改名出錯、核對不過）每一條都在主執行緒回 false
        assertEquals(4, Regex("""runOnUiThread \{ callback\?\.invoke\(false, Android30RenameFormat\.NONE\) \}""").findAll(bg).count())
    }
}
