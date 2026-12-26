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

    /**
     * azu27 第七輪換成更嚴的版本。原本比對的是 movePathsInRecycleBin 裡的幾行字（copyRecursively(internalFile, false)、
     * 兩個分支各一個 if (!room(、兩行刪半份的程式）：只能證明那幾行字還在。現在「抄一張」收成 AzuTrashCopy.one 一個入口
     * （一般路徑和 USB 同一套），不蓋舊檔、半份刪掉、出錯整張撤回都改成真的跑一次的行為測試
     * （AzuTrashCopyTest：neverOverwritesWhatIsAlreadyThere、readBreaksOrStallsHalfway_theHalfCopyIsRemoved、
     * databaseFailsAfterTheJournal_everythingIsRolledBack…）。這裡留下接線的檢查，而且比原本嚴：
     * 整個檔只能有這一個抄的入口、它前面一定先把位置空出來、函式裡不准再有任何自己寫檔的程式。
     */
    @Test
    fun dropIn_neverOverwritesAndKeepsOldOnFailure() {
        val act = code("extensions/Activity.kt")
        val move = act.substringAfter("fun BaseSimpleActivity.movePathsInRecycleBin(").substringBefore("\n}\n")
        // 不准用覆蓋模式抄進回收桶：現在連 copyRecursively 都不准出現，抄只走 AzuTrashCopy.one（它一定新建，已經有檔就失敗）
        assertFalse(move.contains("copyRecursively("))
        assertFalse(move.contains("OutputStream"))
        assertFalse(move.contains(".copyTo("))
        assertFalse(move.contains("renameTo("))
        assertEquals("抄的入口只有一個", 1, Regex("""AzuTrashCopy\.one\(""").findAll(act).count())
        val copyAt = move.indexOf("org.fossify.gallery.azu.AzuTrashCopy.one(source, trashFile, op, io)")
        assertTrue(copyAt >= 0)
        // azu27 第六輪（Codex 第 2 項）：上一份還在處理中也不放（Busy，行為見 AzuTrashBatchTest.sameNameTrashedAgainWhilePending_isBusyAndTheFirstCopyStaysPut）
        // 原本兩個分支（OTG、一般）各一個 if (!room(；現在只有一條路，那一個一定在抄之前、同一把鎖裡
        assertEquals(1, Regex("""if \(!room\(""").findAll(move).count())
        val roomAt = move.indexOf("if (!room(trashFile)) return@withLock null")
        assertTrue(roomAt in move.indexOf("org.fossify.gallery.azu.AzuTrashLock.withLock {") until copyAt)
        assertTrue(act.contains("private fun BaseSimpleActivity.azuKeepOlderRecycleBinCopy(trashFile: File): org.fossify.gallery.azu.AzuTrashLock.Room"))
        assertTrue(move.contains("org.fossify.gallery.azu.AzuTrashLock.Room.Busy -> {"))
        assertTrue(move.contains("org.fossify.gallery.azu.AzuTrashLock.Room.Blocked -> {"))
        // Claude 第 5 項：抄到一半失敗的半份刪掉——只刪這一次自己新建的那個檔（位置上原本就有的不能刪）
        val copy = code("azu/AzuTrashCopy.kt")
        val createdAt = copy.indexOf("if (!trashFile.createNewFile()) throw FileAlreadyExistsException(trashFile)\n            created = true")
        assertTrue(createdAt >= 0)
        assertTrue(createdAt < copy.indexOf("FileOutputStream(trashFile)"))
        assertTrue(copy.contains("if (created) quiet { trashFile.delete() }"))
        assertEquals("刪回收桶那份只有撤回這一處", 1, Regex("""trashFile\.delete\(\)""").findAll(copy).count())
        assertFalse("不准用附加的方式打開", copy.contains("FileOutputStream(trashFile, true)"))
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
        // azu27 第七輪（原則 1）：還在處理中的（原檔還沒確定刪掉、回收桶那份對不上、紀錄讀不懂）不自動清：在鎖裡、刪之前判斷
        val pendingAt = clean.indexOf("if (org.fossify.gallery.azu.AzuTrashLock.isPending(file.path)) return@withLock")
        assertTrue(pendingAt in lockAt until clean.indexOf("file.delete()"))
    }

    @Test
    fun everyTrashWriterUsesTheSameLock() {
        val act = code("extensions/Activity.kt")
        fun body(sig: String) = act.substringAfter(sig).substringBefore("\n}\n")
        // azu27 第七輪換成更嚴的：原本 OTG、一般兩個分支各鎖一次（數 2 個）；現在抄只有 AzuTrashCopy.one 一條路（行為見 AzuTrashCopyTest），
        // 鎖剛好一個、唯一的抄和「先把位置空出來」都在它裡面（鎖的大括號收起來之前）
        val move = body("fun BaseSimpleActivity.movePathsInRecycleBin(")
        assertEquals("丟入只有一條路、一把鎖", 1, Regex("""AzuTrashLock\.withLock""").findAll(move).count())
        val inLock = move.substring(move.indexOf("org.fossify.gallery.azu.AzuTrashLock.withLock {")).substringBefore("\n        }\n")
        assertTrue(inLock.contains("org.fossify.gallery.azu.AzuTrashCopy.one(source, trashFile, op, io)"))
        assertTrue(inLock.contains("if (!room(trashFile)) return@withLock null"))
        assertEquals(1, Regex("""AzuTrashCopy\.one\(""").findAll(act).count())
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
        // azu27 第七輪（Codex 第 27 項）換成更嚴的：canClearAll 的結果先收進 cleared，「能不能整個清掉紀錄」和「回報還留著幾個」
        // 用同一個值（原本回報只看數得到的檔：處理中的紀錄還在卻回報 0，畫面說清空了、還把回收桶關掉）。
        // 規則的行為測試見 AzuTrashAdoptTest.leftAfterEmpty_isZeroOnlyWhenEverythingWasCleared
        val clearedAt = empty.indexOf("val cleared = org.fossify.gallery.azu.AzuTrashAdopt.canClearAll(left, org.fossify.gallery.azu.AzuTrashLock.pendingCount(), rowFiles)")
        val ifAll = empty.indexOf("if (cleared) {")
        assertTrue(clearedAt >= 0)
        assertTrue(ifAll > clearedAt)
        assertEquals(1, Regex("""canClearAll\(""").findAll(empty).count())
        val reportAt = empty.indexOf("org.fossify.gallery.azu.AzuTrashAdopt.leftAfterEmpty(cleared, left.size + skipped.size)")
        assertTrue("回報的數字在兩種清法之後、用同一個 cleared", reportAt > empty.indexOf("AzuTrashTaken.removeMissing(this)"))
        // azu27 第七輪（Codex 第 21 項）：有讀不懂的處理中紀錄時一份都不刪、紀錄都不清，回報至少 1
        assertTrue(empty.indexOf("val paused = org.fossify.gallery.azu.AzuTrashJournal.brokenCount() > 0") in 0 until empty.indexOf("val left = if (paused) {"))
        val pausedBranch = empty.substring(empty.indexOf("val left = if (paused) {"), empty.indexOf("} else {"))
        assertTrue(pausedBranch.contains("maxOf(1, mediaDB.getDeletedMediaCount().toInt())"))
        assertFalse(pausedBranch.contains("emptyBin("))
        assertFalse(pausedBranch.contains("clearRecycleBin"))
        assertFalse(pausedBranch.contains("deleteMediumPath"))
        assertTrue(empty.indexOf("AzuTrashAdopt.emptyBin(") > empty.indexOf("} else {"))
        // azu27 第八輪（Codex 第 28 項）換成更嚴的：原本釘的是「暫停就用一閃而過的提示說『重新開機後會恢復』」——
        // 三種暫停不是都重新開機就好，長提示在 Android 12 以上還會被截短。現在照實際原因、用對話框講；
        // 沒暫停、但有幾份被跳過的，也照每一份實際的原因講；清之前先再試讀一次紀錄資料夾（先前讀不到的話）
        assertTrue(empty.contains("paused -> org.fossify.gallery.azu.AzuNotice.postDialog(org.fossify.gallery.azu.AzuTrashWhy.pausedText(this))"))
        assertTrue(empty.contains("if (!paused && azuSkipped.isNotEmpty()) org.fossify.gallery.azu.AzuTrashWhy.tell(this, azuSkipped)"))
        assertTrue(empty.contains("azuSkipped.addAll(skipped.map { it.path })"))
        assertTrue(empty.indexOf("org.fossify.gallery.azu.AzuTrashJournal.retry()") in 0 until empty.indexOf("val paused = "))
        // 整個 App 不再有「一律說處理中、請稍後再試」「一律說重新開機會好」的一閃而過的提示
        val everything = src.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }
            .joinToString("\n") { it.readText().replace(Regex("""//.*"""), "") }
        assertFalse(everything.contains("azu_bin_item_busy"))
        assertFalse(Regex("""toast\([^\n]*azu_bin_paused_broken""").containsMatchIn(everything))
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
        // azu27 第七輪（原則 3；Codex 第 5 項同一類）：這一行換成更嚴的。原本只檢查「有呼叫 azuDeletePartialRestore(destination)」
        // ——那個函式只憑路徑就刪（中間被別的程式換成另一張照片的話，會把那張刪掉）。
        // 現在要帶著這次寫了什麼（trace）和回收桶那份（source）去證明；放回去只建新的（排他建立）、整份讀回來比。
        // 行為見 commons 的 AzuTransferTest：failedMove_destinationReplacedByAnotherApp_isNotDeleted、failedCopy_*、createNew_*、nameTakenBetween*
        assertEquals("沒放完整的半份：證明得了是這次寫的才刪（兩個出口都要）", 2, Regex("""azuDeletePartialRestore\(source, destination, trace\)""").findAll(restore).count())
        assertFalse("不能再只憑路徑就刪", act.contains("azuDeletePartialRestore(destination)"))
        assertTrue(restore.contains("create = { azuCreateNewFileOutputStreamSync(destination, source.getMimeType()) },"))
        assertTrue(restore.contains("readBack = { getFileInputStreamSync(destination) },"))
        assertFalse("放回去不能用會清空既有檔案的開法", restore.contains("azuNewFileOutputStreamSync(destination"))
        assertFalse(restore.contains("getFileOutputStreamSync("))
        // 冒出同名的檔：不動它，這一張算還沒放回去
        assertTrue(restore.contains("} catch (e: org.fossify.commons.helpers.AzuTransfer.TargetExists) {"))
        val partial = act.substringAfter("private fun BaseSimpleActivity.azuDeletePartialRestore(").substringBefore("\n}\n")
        assertTrue(partial.contains("if (!trace.created) return false"))
        assertTrue(partial.contains("org.fossify.commons.helpers.AzuTransfer.cleanup("))
        assertTrue(partial.contains("return result == org.fossify.commons.helpers.AzuTransfer.Cleanup.NOT_OURS"))
        assertTrue(
            "證明不了的留著並告訴使用者",
            restore.contains("if (unsure.isNotEmpty()) toast(getString(org.fossify.commons.R.string.azu_copy_target_unsure, unsure.size, unsure.first()), android.widget.Toast.LENGTH_LONG)"),
        )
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
        // azu27 第七輪（Claude 小問題 5）換成更嚴的：原本只要求「處理中就 return」（使用者看起來像按了沒反應）；
        // 現在要先講原因（處理中，或紀錄讀不懂、整個回收桶暫停）再 return，而且這段一定在要權限、真的去刪之前（handle 只取到那之前）
        val guardAt = handle.indexOf("if (org.fossify.gallery.azu.AzuTrashLock.isPending(fileDirItem.path)) {")
        assertTrue(guardAt >= 0)
        val guard = handle.substring(guardAt).substringBefore("\n        }")
        // azu27 第八輪（Codex 第 28 項、Claude 建議修 1）換成更嚴的：原本釘的是兩句固定的提示（「處理中，請稍後再試」
        // 或「紀錄讀不懂」）——不管實際原因是什麼都叫人等，可是有的要重新開機、有的要給權限、等多久都不會好。
        // 現在照這一份實際的原因講（AzuTrashWhy；每一種原因的行為測試見 AzuTrashWhyTest），用對話框、不用一閃而過的提示
        assertTrue(guard.contains("val azuPath = fileDirItem.path"))
        assertTrue(guard.contains("ensureBackgroundThread { org.fossify.gallery.azu.AzuTrashWhy.tell(applicationContext, listOf(azuPath)) }"))
        assertFalse(guard.contains("toast("))
        assertTrue("講完一定要離開，不能往下刪", guard.trimEnd().endsWith("return"))
    }

    /** azu27 第七輪：回收桶畫面多選「永久刪除」——處理中的那幾份先濾掉才刪，而且被跳過的要講一聲 */
    @Test
    fun binScreenNeverForeverDeletesWhatIsStillPending() {
        val media = code("activities/MediaActivity.kt")
        // azu27 第八輪（Codex 第 28 項、Claude 建議修 1）換成更嚴的：原本只數被跳過的有幾份、講固定的一句（或「紀錄讀不懂」）；
        // 現在把被跳過的那幾份交給 AzuTrashWhy，照每一份實際的原因講
        val tellAt = media.indexOf("val azuBusy = filtered.filter { org.fossify.gallery.azu.AzuTrashLock.isPending(it.path) }.map { it.path }")
        val deleteAt = media.indexOf("deleteFilteredFiles(filtered.filter { !org.fossify.gallery.azu.AzuTrashLock.isPending(it.path) } as ArrayList<FileDirItem>)")
        assertTrue(tellAt in 0 until deleteAt)
        val tell = media.substring(tellAt, deleteAt)
        assertTrue(tell.contains("if (azuBusy.isNotEmpty()) ensureBackgroundThread { org.fossify.gallery.azu.AzuTrashWhy.tell(applicationContext, azuBusy) }"))
        assertFalse(tell.contains("toast("))
        // 這個畫面叫 deleteFilteredFiles 的只有這一處（另一個是它自己的定義）：沒有別的路可以繞過這個過濾
        assertEquals(2, Regex("""deleteFilteredFiles\(""").findAll(media).count())
        assertTrue(media.contains("private fun deleteFilteredFiles(filtered: ArrayList<FileDirItem>) {"))
        // 搜尋畫面列的是「全部」，不含回收桶（所以那邊的永久刪除碰不到處理中的那幾份）
        assertTrue(code("asynctasks/GetMediaAsynctask.kt").contains("mediaFetcher.getFoldersToScan().filter { it != RECYCLE_BIN && "))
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
