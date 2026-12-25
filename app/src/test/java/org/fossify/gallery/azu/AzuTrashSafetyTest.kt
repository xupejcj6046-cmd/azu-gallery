package org.fossify.gallery.azu

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * azu27 審查：回收桶不能弄丟照片。
 * - Codex 第 9 項：同名舊檔移不開時不准蓋掉它。
 * - Codex 第 10 項：自動清理刪之前重新核對（同一路徑換成剛丟進來的新照片就不刪），跟丟入、還原、補建共用一把鎖。
 * - Codex 第 11 項：清空有刪不掉的，只清刪掉的那些的紀錄。
 * - Codex 第 21 項：還原有沒放回去的要回報。
 * - Claude 第 2 項：App 日期表那筆等原檔確定刪掉才清。Claude 第 5 項：補建紀錄不會碰到丟到一半的半份檔。
 */
class AzuTrashSafetyTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val src = listOf(File("src/main/kotlin/org/fossify/gallery"), File("app/src/main/kotlin/org/fossify/gallery")).first { it.isDirectory }
    private fun code(rel: String) = File(src, rel).readText().replace("\r\n", "\n").replace(Regex("""//.*"""), "")

    private fun alt(f: File) = File(f.parentFile, f.nameWithoutExtension + "(1)." + f.extension)

    // ---------------- 第 9 項：同名舊檔 ----------------

    @Test
    fun makeRoom_freeWhenNothingThere() {
        assertTrue(AzuTrashLock.makeRoom(File(tmp.root, "a.jpg"), ::alt) is AzuTrashLock.Room.Free)
    }

    @Test
    fun makeRoom_movesOlderCopyAside() {
        val old = tmp.newFile("a.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val r = AzuTrashLock.makeRoom(old, ::alt)
        assertTrue(r is AzuTrashLock.Room.Moved)
        assertFalse("原位置空出來了", old.exists())
        assertArrayEquals("舊照片完整留在新名字", byteArrayOf(1, 2, 3), (r as AzuTrashLock.Room.Moved).to.readBytes())
    }

    @Test
    fun makeRoom_renameFails_blockedAndOldKept() {
        // 檔名太長之類改名失敗：不能放新照片進來（原本會用覆蓋模式蓋掉舊的）
        val old = tmp.newFile("a.jpg").apply { writeBytes(byteArrayOf(9, 9)) }
        assertTrue(AzuTrashLock.makeRoom(old, ::alt) { _, _ -> false } is AzuTrashLock.Room.Blocked)
        assertTrue(AzuTrashLock.makeRoom(old, ::alt) { _, _ -> throw SecurityException() } is AzuTrashLock.Room.Blocked)
        assertTrue(AzuTrashLock.makeRoom(old, { throw IllegalStateException("名字太長") }) is AzuTrashLock.Room.Blocked)
        assertArrayEquals(byteArrayOf(9, 9), old.readBytes())
    }

    @Test
    fun makeRoom_alternativeTaken_blocked() {
        val old = tmp.newFile("a.jpg").apply { writeBytes(byteArrayOf(1)) }
        val taken = tmp.newFile("a(1).jpg").apply { writeBytes(byteArrayOf(2)) }
        assertTrue(AzuTrashLock.makeRoom(old, ::alt) is AzuTrashLock.Room.Blocked)
        assertArrayEquals(byteArrayOf(1), old.readBytes())
        assertArrayEquals("也不能蓋掉另一張", byteArrayOf(2), taken.readBytes())
    }

    @Test
    fun dropIn_neverOverwritesAndKeepsOldOnFailure() {
        val act = code("extensions/Activity.kt")
        val move = act.substringAfter("fun BaseSimpleActivity.movePathsInRecycleBin(").substringBefore("\n}\n")
        assertFalse("不准用覆蓋模式抄進回收桶", move.contains("copyRecursively(internalFile, true)"))
        assertTrue(move.contains("copyRecursively(internalFile, false)"))
        assertEquals("兩個分支（OTG、一般）都要先確定舊檔移開了", 2, Regex("""if \(!azuKeepOlderRecycleBinCopy\(""").findAll(move).count())
        assertTrue(act.contains("private fun BaseSimpleActivity.azuKeepOlderRecycleBinCopy(trashFile: File): Boolean"))
        // Claude 第 5 項：抄到一半失敗的半份刪掉
        assertTrue(move.contains("internalFile.takeIf { it.isFile }?.delete()"))
        assertTrue(move.contains("if (created && !recorded) File(destination).delete()"))
    }

    // ---------------- 第 10 項：自動清理 ----------------

    @Test
    fun stillExpired_onlyTheSameExpiredRow() {
        val threshold = 1_000_000L
        assertTrue(AzuTrashLock.stillExpired(500L, 500L, threshold))
        assertFalse("同一路徑換成剛丟進來的新照片", AzuTrashLock.stillExpired(2_000_000L, 500L, threshold))
        assertFalse("刪除時間變了（又丟了一次）就不是清單上那張", AzuTrashLock.stillExpired(600L, 500L, threshold))
        assertFalse("已經還原（刪除時間 0）", AzuTrashLock.stillExpired(0L, 500L, threshold))
        assertFalse("那一筆已經不在", AzuTrashLock.stillExpired(null, 500L, threshold))
        assertFalse("還沒過期", AzuTrashLock.stillExpired(threshold, threshold, threshold))
    }

    @Test
    fun autoCleanRechecksInsideTheLock() {
        val main = code("activities/MainActivity.kt")
        val clean = main.substringAfter("private fun checkRecycleBinItems() {").substringBefore("\n    private fun ")
        val lockAt = clean.indexOf("AzuTrashLock.withLock")
        assertTrue(lockAt >= 0)
        assertTrue("鎖裡面重新查現在那一筆", clean.indexOf("mediaDB.azuDeletedTsOf(listed.path)") > lockAt)
        assertTrue(clean.indexOf("AzuTrashLock.stillExpired(") in clean.indexOf("mediaDB.azuDeletedTsOf(listed.path)") until clean.indexOf(".delete()"))
    }

    @Test
    fun everyTrashWriterUsesTheSameLock() {
        val act = code("extensions/Activity.kt")
        fun body(sig: String) = act.substringAfter(sig).substringBefore("\n}\n")
        assertEquals("丟入兩個分支", 2, Regex("""AzuTrashLock\.withLock""").findAll(body("fun BaseSimpleActivity.movePathsInRecycleBin(")).count())
        assertTrue("還原", body("fun BaseSimpleActivity.azuRestoreRecycleBinPaths(").contains("AzuTrashLock.withLock"))
        assertTrue("清空", body("private fun BaseSimpleActivity.azuEmptyTheRecycleBin(").contains("AzuTrashLock.withLock"))
        assertTrue("補建", code("azu/AzuTrashAdopt.kt").substringAfter("fun adopt(").substringBefore("\n    fun ").contains("AzuTrashLock.withLock"))
    }

    @Test
    fun lockReallyExcludes() {
        // 一邊拿著鎖的時候，另一條執行緒進不來（補建等丟入做完才看）
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        val overlapped = AtomicBoolean(false)
        val busy = AtomicBoolean(false)
        val a = Thread {
            AzuTrashLock.withLock {
                busy.set(true)
                inside.countDown()
                release.await(5, TimeUnit.SECONDS)
                busy.set(false)
            }
        }
        a.start()
        assertTrue(inside.await(5, TimeUnit.SECONDS))
        val b = Thread { AzuTrashLock.withLock { if (busy.get()) overlapped.set(true) } }
        b.start()
        Thread.sleep(100)
        release.countDown()
        a.join(5000)
        b.join(5000)
        assertFalse(overlapped.get())
    }

    // ---------------- 第 11 項：清空部分失敗 ----------------

    @Test
    fun emptyBin_reportsFilesThatCouldNotBeDeleted() {
        val bin = tmp.newFolder("files")
        val stuck = File(bin, "storage/emulated/0/DCIM/stuck.jpg").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(5)) }
        val gone = File(bin, "storage/emulated/0/DCIM/gone.jpg").apply { writeBytes(ByteArray(5)) }
        val other = File(bin, "storage/emulated/0/Movies/v.mp4").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(5)) }
        val own = File(bin, "azu_originals/keep.jpg").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(5)) }
        val left = AzuTrashAdopt.emptyBin(bin, AzuTrashAdopt.roots(emptyList())) { f -> if (f.name == "stuck.jpg") false else f.delete() }
        assertEquals(listOf(stuck.path), left.map { it.path })
        assertTrue("刪不掉的還在", stuck.isFile)
        assertFalse(gone.exists())
        assertFalse(other.exists())
        assertFalse("空掉的資料夾順手刪", File(bin, "storage/emulated/0/Movies").exists())
        assertTrue("App 自己的原圖備份不碰", own.isFile)
    }

    @Test
    fun emptyOnlyForgetsWhatWasDeleted() {
        val act = code("extensions/Activity.kt")
        val empty = act.substringAfter("private fun BaseSimpleActivity.azuEmptyTheRecycleBin(").substringBefore("\n}\n")
        val ifAll = empty.indexOf("if (left.isEmpty()) {")
        assertTrue(ifAll >= 0)
        // 全部清掉紀錄只在全部刪乾淨的時候
        assertTrue(empty.indexOf("mediaDB.clearRecycleBin()") > ifAll)
        assertTrue(empty.indexOf("AzuTrashTaken.clear(this)") > ifAll)
        assertTrue(empty.indexOf("} else {", ifAll) in ifAll until empty.indexOf("AzuTrashTaken.removeMissing(this)"))
        assertTrue(empty.contains("R.string.azu_empty_bin_partial"))
        val disable = act.substringAfter("fun BaseSimpleActivity.emptyAndDisableTheRecycleBin(").substringBefore("\n}\n")
        assertTrue("有刪不掉的就先不關回收桶", disable.contains("if (left == 0) config.useRecycleBin = false"))
    }

    // ---------------- 第 21 項：還原結果 ----------------

    @Test
    fun restoreReportsFailures() {
        val act = code("extensions/Activity.kt")
        val restore = act.substringAfter("fun BaseSimpleActivity.azuRestoreRecycleBinPaths(").substringBefore("\n}\n")
        assertTrue(restore.contains("callback(failedCount)"))
        assertTrue("沒放完整的半份刪掉", restore.contains("azuDeletePartialRestore(destination)"))
        val undo = code("azu/AzuUndoBin.kt")
        assertTrue(undo.contains("if (failed == 0) activity.toast(R.string.azu_undo_delete_done)"))
        val media = code("activities/MediaActivity.kt").substringAfter("private fun restoreAllFiles() {").substringBefore("\n    private fun ")
        assertTrue("有沒放回去的，回收桶資料夾不能拿掉", media.indexOf("directoryDB.deleteDirPath(RECYCLE_BIN)") > media.indexOf("if (failed > 0) {"))
        val pager = code("activities/ViewPagerActivity.kt")
        assertTrue("看圖頁刪除失敗不能當成刪掉了", pager.contains("if (!deleted) {"))
    }

    // ---------------- Claude 第 2 項：App 日期表 ----------------

    @Test
    fun appDateForgottenOnlyAfterOriginalIsGone() {
        val act = code("extensions/Activity.kt")
        val move = act.substringAfter("fun BaseSimpleActivity.movePathsInRecycleBin(").substringBefore("\n}\n")
        assertFalse("丟進回收桶時原檔還在，不能先刪 App 日期表那筆", move.contains("dateTakensDB.deletePath"))
        val forget = act.substringAfter("fun android.content.Context.azuForgetAppDatesOfGone(").substringBefore("\n}\n")
        assertTrue(forget.contains("AzuTrashLock.shouldForgetAppDate(p, bin)"))
        // 每個「丟進回收桶再刪原檔」的畫面，刪完都要叫
        for (rel in listOf("activities/MediaActivity.kt", "activities/SearchActivity.kt", "activities/MainActivity.kt", "activities/ViewPagerActivity.kt", "azu/AzuTidyActivity.kt")) {
            assertTrue(rel, code(rel).contains("azuForgetAppDatesOfGone("))
        }
    }

    @Test
    fun forgetLogic_keepsEntriesWhileFileExists() {
        // 在回收桶裡的不管，原檔還在的（系統刪除確認按取消）不清，原檔確定不在才清
        val bin = tmp.newFolder("files").path
        val kept = tmp.newFile("still-here.jpg").path
        val gone = File(tmp.root, "deleted.jpg").path
        assertFalse(AzuTrashLock.shouldForgetAppDate(kept, bin))
        assertTrue(AzuTrashLock.shouldForgetAppDate(gone, bin))
        assertFalse(AzuTrashLock.shouldForgetAppDate("$bin/storage/emulated/0/a.jpg", bin) { false })
    }
}
