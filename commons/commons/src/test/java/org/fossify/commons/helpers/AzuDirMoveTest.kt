package org.fossify.commons.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 12/30 走查（平板 Android 9）：App 裡資料夾改名後，系統媒體庫裡面照片的紀錄留在舊路徑。
 * 這裡測「哪些紀錄搬、哪些拿掉、哪些不動」的規則，和兩個 Android 8～10 的資料夾改名流程有接上。
 */
class AzuDirMoveTest {
    private val old = "/storage/emulated/0/Pictures/a"
    private val new = "/storage/emulated/0/Pictures/ax"

    @Test
    fun likePattern_escapesWildcardsInFolderNames() {
        assertEquals("/sd/a/%", AzuDirMove.likeChildren("/sd/a"))
        assertEquals("/sd/a/%", AzuDirMove.likeChildren("/sd/a/"))
        assertEquals("/sd/100\\%\\_x\\\\y/%", AzuDirMove.likeChildren("/sd/100%_x\\y"))
    }

    @Test
    fun movedPath_onlyForThingsInsideTheOldFolder() {
        assertEquals("$new/1.jpg", AzuDirMove.movedPath(old, new, "$old/1.jpg"))
        assertEquals("$new/sub/2.jpg", AzuDirMove.movedPath(old, new, "$old/sub/2.jpg"))
        // 名字開頭一樣、但是別的資料夾（a 和 ab）
        assertNull(AzuDirMove.movedPath(old, new, "/storage/emulated/0/Pictures/ab/1.jpg"))
        assertNull(AzuDirMove.movedPath(old, new, old))
    }

    @Test
    fun plan_movesDropsOrLeavesEachRow() {
        val onDisk = setOf("$new/1.jpg", "$new/2.jpg", "$new/sub/4.jpg", "$old/5.jpg", "$new/5.jpg")
        val rows = listOf(
            1L to "$old/1.jpg",      // 新路徑有檔、還沒有紀錄：搬
            2L to "$old/2.jpg",      // 新路徑已經有紀錄（掃描先跑了）：舊的拿掉
            3L to "$old/3.jpg",      // 檔案已經不在了：拿掉
            4L to "$old/sub/4.jpg",  // 子資料夾裡的也搬
            5L to "$old/5.jpg",      // 舊路徑上又有檔案：不動（交給掃描）
            6L to "/elsewhere/6.jpg" // 不在舊資料夾裡：不動
        )
        val plan = AzuDirMove.plan(rows, old, new, setOf("$new/2.jpg")) { it in onDisk }
        assertEquals(
            listOf(
                AzuDirMove.Action.Move(1L, "$new/1.jpg"),
                AzuDirMove.Action.Drop(2L),
                AzuDirMove.Action.Drop(3L),
                AzuDirMove.Action.Move(4L, "$new/sub/4.jpg"),
            ),
            plan
        )
    }

    @Test
    fun plan_sameTargetTwice_movesOnlyOne() {
        // 媒體庫本來就有重複的兩筆（同一路徑）：只搬一筆，另一筆拿掉，不會變成新路徑上兩筆
        val plan = AzuDirMove.plan(listOf(1L to "$old/1.jpg", 2L to "$old/1.jpg"), old, new, emptySet()) { it == "$new/1.jpg" }
        assertEquals(listOf(AzuDirMove.Action.Move(1L, "$new/1.jpg"), AzuDirMove.Action.Drop(2L)), plan)
    }

    @Test
    fun plan_realisticFolder_staysLinear() {
        // 改名一個 2 萬張的資料夾：每筆只看一次，不會因為比對而變慢（2 萬筆要在 1 秒內排好）
        val rows = (1..20_000).map { it.toLong() to "$old/$it.jpg" }
        val onDisk = (1..20_000).mapTo(HashSet()) { "$new/$it.jpg" }
        val start = System.nanoTime()
        val plan = AzuDirMove.plan(rows, old, new, emptySet()) { it in onDisk }
        val ms = (System.nanoTime() - start) / 1_000_000
        assertEquals(20_000, plan.count { it is AzuDirMove.Action.Move })
        assertTrue("排 2 萬筆花了 $ms ms", ms < 1000)
    }

    @Test
    fun folderRename_onAndroid8to10_movesChildrenBeforeScanning() {
        val src = listOf(File("src/main"), File("commons/src/main"), File("commons/commons/src/main")).first { it.isDirectory }
        val activity = File(src, "kotlin/org/fossify/commons/extensions/Activity.kt").readText().replace("\r\n", "\n")
        // 一般（內部儲存）改名：搬完再遞迴掃新資料夾
        val casual = activity.substringAfter("private fun BaseSimpleActivity.azuRenameCasually(").substringBefore("} else {\n            if (!baseConfig.keepLastModified)")
        val dirPart = casual.substringAfter("if (newFile.isDirectory) {")
        val move = dirPart.indexOf("azuMoveDirChildrenInMediaStore(oldPath, newPath)")
        val scan = dirPart.indexOf("scanPathRecursively(newPath)")
        assertTrue(move in 0 until scan)
        // 記憶卡（SAF）改名：資料夾也搬
        assertTrue(activity.contains("if (!azuIsFile) azuMoveDirChildrenInMediaStore(oldPath, newPath)"))
        val storage = File(src, "kotlin/org/fossify/commons/extensions/Context-storage.kt").readText().replace("\r\n", "\n")
        val fn = storage.substringAfter("fun Context.azuMoveDirChildrenInMediaStore(").substringBefore("\nfun Context.")
        // Android 11 以上系統自己會改（而且不准改路徑），不做
        assertTrue(fn.contains("if (isRPlus() || oldDir.equals(newDir, ignoreCase = true)) return"))
        assertTrue(fn.contains("AzuDirMove.plan(rows, oldDir, newDir, listed) { File(it).exists() }"))
    }
}
