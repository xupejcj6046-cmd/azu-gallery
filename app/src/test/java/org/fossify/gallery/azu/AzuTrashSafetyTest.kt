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
        assertTrue(AzuTrashLock.makeRoom(old, ::alt, rename = { _, _ -> false }) is AzuTrashLock.Room.Blocked)
        assertTrue(AzuTrashLock.makeRoom(old, ::alt, rename = { _, _ -> throw SecurityException() }) is AzuTrashLock.Room.Blocked)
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
        // azu27 第六輪（Codex 第 2 項）：上一份還在處理中也不放（Busy，行為見 AzuTrashBatchTest.sameNameTrashedAgainWhilePending_isBusyAndTheFirstCopyStaysPut）
        assertEquals("兩個分支（OTG、一般）都要先確定舊檔移開了", 2, Regex("""if \(!room\(""").findAll(move).count())
        assertTrue(act.contains("private fun BaseSimpleActivity.azuKeepOlderRecycleBinCopy(trashFile: File): org.fossify.gallery.azu.AzuTrashLock.Room"))
        assertTrue(move.contains("org.fossify.gallery.azu.AzuTrashLock.Room.Busy -> {"))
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
        val left = AzuTrashAdopt.emptyBin(bin, AzuTrashAdopt.roots(emptyList()), delete = { f -> if (f.name == "stuck.jpg") false else f.delete() })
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
        // azu27 第五輪（Codex 第 3、17 項）：全部刪乾淨、沒有正在處理的、每一列的檔都確定不在了，才全部清（規則見 canClearAll 的行為測試）
        val ifAll = empty.indexOf("if (org.fossify.gallery.azu.AzuTrashAdopt.canClearAll(left, org.fossify.gallery.azu.AzuTrashLock.pendingCount(), rowFiles)) {")
        assertTrue(ifAll >= 0)
        assertTrue("正在處理的不碰", empty.contains("skip = { org.fossify.gallery.azu.AzuTrashLock.isPending(it.path) }"))
        // 逐列清只清檔案不在的
        assertTrue(empty.indexOf("if (!rowFiles[i].exists()) mediaDB.deleteMediumPath(row.path)") > ifAll)
        // 出錯也要回報（-1），畫面才不會一直等
        assertTrue(empty.contains("callback(left)"))
        assertTrue(empty.contains("-1"))
        // 全部清掉紀錄只在全部刪乾淨的時候
        assertTrue(empty.indexOf("mediaDB.clearRecycleBin()") > ifAll)
        assertTrue(empty.indexOf("AzuTrashTaken.clear(this)") > ifAll)
        assertTrue(empty.indexOf("} else {", ifAll) in ifAll until empty.indexOf("AzuTrashTaken.removeMissing(this)"))
        assertTrue(empty.contains("R.string.azu_empty_bin_partial"))
        assertTrue("清空並停用有刪不掉的要講清楚回收桶沒關", empty.contains("R.string.azu_empty_bin_partial_not_disabled"))
        val disable = act.substringAfter("fun BaseSimpleActivity.emptyAndDisableTheRecycleBin(").substringBefore("\n}\n")
        assertTrue("有刪不掉的就先不關回收桶", disable.contains("if (left == 0) config.useRecycleBin = false"))
        // Codex 第 16 項、Claude 第 10 項：清完照實際結果處理畫面（不是不管結果就關掉、顯示 0 B）
        val media = code("activities/MediaActivity.kt")
        assertEquals(2, Regex("""if \(left == 0\) finish\(\) else refreshItems\(\)""").findAll(media).count())
        val settings = code("activities/SettingsActivity.kt").substringAfter("private fun setupEmptyRecycleBin() {").substringBefore("\n    private fun ")
        assertFalse("不等結果就顯示 0 B", settings.contains("mRecycleBinContentSize = 0L"))
        assertTrue(settings.contains("emptyTheRecycleBin {\n                        azuRefreshRecycleBinSize()"))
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
        // azu27 第五輪：「丟進回收桶再刪原檔」收成一個共用的 azuTrashPaths，刪完逐張核對、只對原檔確定不在的叫
        val share = act.substringAfter("fun BaseSimpleActivity.azuTrashPaths(").substringBefore("\n}\n")
        val settleAt = share.indexOf("AzuTrashBatch.settleAfterDelete(")
        assertTrue(settleAt >= 0)
        assertTrue(share.indexOf("azuForgetAppDatesOfGone(gone)") > settleAt)
        // 每個入口都走它（不能自己抄、自己猜哪些抄好了）
        for (rel in listOf("activities/MediaActivity.kt", "activities/SearchActivity.kt", "activities/MainActivity.kt", "activities/ViewPagerActivity.kt", "azu/AzuTidyActivity.kt")) {
            val c = code(rel)
            assertTrue(rel, c.contains("azuTrashPaths("))
            assertFalse(rel, c.contains("movePathsInRecycleBin("))
        }
        assertFalse("抄那一步只給 azuTrashPaths 用", act.contains("\nfun BaseSimpleActivity.movePathsInRecycleBin("))
        // 永久刪除的入口：真的刪掉了才清
        for (rel in listOf("activities/MediaActivity.kt", "activities/SearchActivity.kt", "activities/MainActivity.kt")) {
            assertTrue(rel, code(rel).contains("azuForgetAppDatesOfGone("))
        }
    }

    // ---------------- 第五輪 Codex 第 14 項：看圖頁沒丟成要放回去 ----------------

    @Test
    fun pagerPutsBackWhatWasNotTrashed() {
        val pager = code("activities/ViewPagerActivity.kt")
        val del = pager.substringAfter("private fun deleteConfirmed(").substringBefore("\n    private fun ")
        assertTrue("刪之前先記下原本的清單", del.indexOf("val before = ArrayList(mMediaFiles)") in 0 until del.indexOf("mIgnoredPaths.add(fileDirItem.path)"))
        assertTrue(del.substringAfter("if (!deleted) {").substringBefore("}").contains("azuPutBack(path, before)"))
        assertFalse("沒丟成不能只跳「發生未知錯誤」、照片一直藏著", del.contains("unknown_error_occurred"))
        val back = pager.substringAfter("private fun azuPutBack(").substringBefore("\n    private fun ")
        assertTrue(back.contains("mIgnoredPaths.remove(path)"))
        assertTrue(back.contains("refreshUI(media, false)"))
        assertTrue("停回那一張", back.contains("binding.viewPager.currentItem = index"))
        // Codex 第 3 項：回收桶裡剛抄進來、原檔還在等刪的那一份不能在這裡永久刪掉
        val handle = pager.substringAfter("private fun handleDeletion(").substringBefore("checkManageMediaOrHandleSAFDialogSdk30")
        assertTrue(handle.contains("AzuTrashLock.isPending(fileDirItem.path)) return"))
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

    @Test
    fun foreverDeleteThatFailsPutsThePhotoBack() {
        // azu27 第六輪（第五輪 Codex 第 14 項剩下的）：看圖頁永久刪除沒成功，照片放回畫面、照實說；資料庫紀錄只在檔案真的不在了才清
        // （code() 會拿掉 // 註解）
        val del = code("activities/ViewPagerActivity.kt").substringAfter("private fun handleDeletion(").substringBefore("\n    private fun ")
        assertTrue(del.indexOf("val before = ArrayList(mMediaFiles)") in 0 until del.indexOf("tryDeleteFileDirItem(fileDirItem, false, true) { ok ->"))
        val failed = del.substringAfter("if (!ok && getDoesFilePathExist(fileDirItem.path)) {").substringBefore("return@tryDeleteFileDirItem")
        assertTrue(failed.contains("azuPutBack(fileDirItem.path, before)"))
        assertTrue(failed.contains("R.string.azu_delete_forever_kept"))
        val tryDel = code("extensions/Activity.kt").substringAfter("fun BaseSimpleActivity.tryDeleteFileDirItem(").substringBefore("\n}\n")
        assertTrue(tryDel.contains("if (it || !getDoesFilePathExist(fileDirItem.path)) deleteDBPath(fileDirItem.path)"))
        assertEquals(1, Regex("""deleteDBPath\(""").findAll(tryDel).count())
    }
}
