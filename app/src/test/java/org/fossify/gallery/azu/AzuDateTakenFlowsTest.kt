package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuTakenKeep
import org.fossify.commons.helpers.AzuTakenKeep.Action
import org.fossify.commons.helpers.AzuTakenKeep.Taken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.TimeZone

/**
 * 12/25 第二輪：除了編輯器存檔，複製、搬移、從回收桶還原、同檔名縮小、旋轉、復原成原始照片也不准跑 fixDateTaken，
 * 拍攝時間由 rescanPaths（commons 的 AzuTakenKeep）放回動作前的值。這裡讀原始碼確認每個流程都有接上。
 * 第三輪（azu27 審查）：動作前登記、寫成功才 commit；失敗 forget；複製搬移用實際目的路徑；回收桶先讀不刪、讀回確認才刪。
 * 時區算法（UTC+8、EXIF 沒寫時區、修改時間差很遠）的數字測試在 commons 的 AzuTakenKeepTest 和 AzuDateTakenKeepTest。
 */
class AzuDateTakenFlowsTest {
    private val root = listOf(File("src/main/kotlin/org/fossify/gallery"), File("app/src/main/kotlin/org/fossify/gallery")).first { it.isDirectory }

    private fun code(rel: String) = File(root, rel).readText().replace("\r\n", "\n")

    @Test
    fun fixDateTakenIsOnlyForTheManualMenu() {
        val callers = root.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { Regex("""fixDateTaken(ByUser)?\(""").containsMatchIn(it.readText().replace(Regex("""//.*"""), "")) }
            .map { it.relativeTo(root).invariantSeparatorsPath }.toSet()
        // 定義（含它自己掃描完再呼叫一次）在 extensions/Activity.kt，唯一的使用者是「修正拍攝日期」選單
        assertEquals(setOf("extensions/Activity.kt", "adapters/MediaAdapter.kt"), callers)
        val act = code("extensions/Activity.kt").replace(Regex("""//.*"""), "")
        assertFalse(act.contains("fixDateTaken("))
        assertEquals(2, Regex("""fixDateTakenByUser\(""").findAll(act).count()) // 定義＋遞迴
        // azu27 第十二輪（Codex 抽查 A4）：原本這裡釘的是「迴圈之前就把選到的全部作廢」（AzuTakenKeep.forget(paths)）——
        // 那時候一張都還沒改成，沒有日期、寫不進去的那幾張之後就放不回原本的拍攝時間。換成更嚴的：
        // 迴圈之前不准碰登記的值；整個函式只有修一張的那一段（AzuDateTaken.fixOne 的兩個入口）會動它，一次一張。
        // 為什麼之後的掃描不會把修好的值放回舊的：改成的那一張，登記的值換成修好的（行為測試在 AzuRound12Test）
        val whole = act.substringAfter("fun AppCompatActivity.fixDateTakenByUser(").substringBefore("\nfun BaseSimpleActivity.saveRotatedImageToFile(")
        val manual = whole.substringBefore("for (path in paths)")
        assertFalse(manual.contains("AzuTakenKeep.forget") || manual.contains("AzuTakenKeep.keep"))
        assertFalse(whole.contains("forget(paths)"))
        assertTrue(whole.contains("forget = { org.fossify.commons.helpers.AzuTakenKeep.forget(listOf(path)) },"))
        assertTrue(whole.contains("org.fossify.commons.helpers.AzuTakenKeep.keepCommitted(path, org.fossify.commons.helpers.AzuTakenKeep.Taken.Value(taken))"))
        assertEquals(1, Regex("""AzuTakenKeep\.forget\(""").findAll(whole).count())
        assertEquals(1, Regex("""AzuTakenKeep\.keep""").findAll(whole).count())
        val adapter = code("adapters/MediaAdapter.kt")
        assertTrue(adapter.contains("R.id.cab_fix_date_taken -> fixDateTaken()"))
        // azu27 第五輪（Claude 第 9 項）：選了哪些在畫面執行緒先取好，才到背景去修
        val fix = adapter.substringAfter("private fun fixDateTaken() {").substringBefore("private fun ")
        assertTrue(fix.indexOf("val paths = getSelectedPaths()") in 0 until fix.indexOf("ensureBackgroundThread {"))
        assertTrue(fix.contains("activity.fixDateTakenByUser(paths, true)"))
    }

    @Test
    fun batchRenameRollbackMovesTheMediaRowBack() {
        // azu27 第五輪（Claude 第 8 項）：批次改名中途失敗、從暫時名改回原名時，Android 8～10 媒體庫那筆也改回原名
        // （原本只改檔名，媒體庫還指向暫時名字，之後系統掃描原路徑會重算拍攝時間、可能差 8 小時）
        val rollback = code("azu/AzuBatchRename.kt").substringAfter("tracker.stuck().forEach { (temp, original) ->").substringBefore("stuck.add(")
        val back = rollback.indexOf("tempFile.renameTo(File(original))")
        val row = rollback.indexOf("records.execute { if (!isRPlus()) app.updateInMediaStoreSync(temp, original) }")
        assertTrue(back >= 0)
        assertTrue(row > back)
        assertTrue(row < rollback.indexOf("afterStep(temp, original, original)"))
    }

    @Test
    fun selectionIsTakenOnTheMainThread() {
        // azu27 第五輪（Claude 第 9 項）：隱藏、加入最愛也一樣，選了哪些在畫面執行緒先取好
        val adapter = code("adapters/MediaAdapter.kt")
        listOf("private fun toggleFileVisibility(hide: Boolean) {", "private fun toggleFavorites(add: Boolean) {").forEach { start ->
            val fn = adapter.substringAfter(start).substringBefore("\n    }\n")
            assertTrue(start, fn.indexOf("val selected = getSelectedItems()") in 0 until fn.indexOf("ensureBackgroundThread {"))
            assertFalse(start, fn.substringAfter("ensureBackgroundThread {").contains("getSelectedItems()"))
        }
        // 清單換掉時位置對照表放掉舊清單（Codex 第 26 項）
        assertTrue(adapter.substringAfter("fun updateMedia(").substringBefore("\n    fun ").contains("azuPositions.invalidate()"))
        val dirs = code("adapters/DirectoryAdapter.kt").substringAfter("fun updateDirs(").substringBefore("\n    fun ")
        assertTrue(dirs.contains("azuDirPositions.invalidate()"))
        assertTrue(dirs.contains("azuRowPositions.invalidate()"))
    }

    @Test
    fun copyAndMoveUseTheActualDestinations() {
        listOf("activities/ViewPagerActivity.kt", "adapters/DirectoryAdapter.kt", "adapters/MediaAdapter.kt").forEach { f ->
            val c = code(f)
            val copy = c.substringAfter("tryCopyMoveFilesTo(fileDirItems, isCopyOperation").substringBefore("\n    }\n")
            // azu27 第五輪（Codex 第 19 項）：日期表、收藏、標籤由 tryCopyMoveFilesTo 自己搬（畫面關掉了也照做），呼叫的地方不再搬一次
            assertTrue(f, copy.contains("{ _, _ ->"))
            assertFalse(f, copy.contains("afterCopyMove("))
            // 重新整理資料夾（會清掉「快取有、資料夾已沒有」的日期紀錄）要等日期表搬好才做：只能放在 afterData（afterCopyMove 的回呼）
            val firstRescan = copy.indexOf("rescanFolderMedia(")
            if (firstRescan >= 0) assertTrue(f, firstRescan in copy.indexOf("afterData = { destinationPath ->") until copy.indexOf("{ _, _ ->"))
            // 不再用「目的資料夾/原檔名」猜（保留兩者時是 A(1).jpg）
            assertFalse(f, copy.contains("/\${it.name}\""))
            assertFalse(f, copy.contains("/\${currPath.getFilenameFromPath()}\""))
            assertFalse(f, copy.contains("updateFavoritePaths("))
        }
        val act = code("extensions/Activity.kt")
        val tryCopy = act.substringAfter("fun BaseSimpleActivity.tryCopyMoveFilesTo(").substringBefore("\nfun ")
        // azu27 審查（Codex 第 12、13 項）：這次操作自己的結果；原檔沒刪掉的只算複製（日期抄一份給目的檔），真的搬走的才交給呼叫的地方
        assertTrue(tryCopy.contains("{ dest, results, keptSources ->"))
        assertTrue(tryCopy.contains("val (moved, copied) = AzuDateTakenKeep.splitKept(results, keptSources)"))
        assertTrue(tryCopy.contains("if (copied.isNotEmpty()) AzuDateTakenKeep.afterCopyMove(applicationContext, copied, isCopy = true, sourceDates)"))
        // azu27 審查（Claude 第 1 項）：用動作前讀好的來源 App 日期紀錄；azu27 第五輪（Codex 第 19 項）：畫面關掉了也搬，
        // 畫面的回呼只在畫面還在時叫、在日期表交出去之後
        assertTrue(tryCopy.contains("AzuDateTakenKeep.afterCopyMove(applicationContext, moved, isCopyOperation, sourceDates) { afterData?.invoke(dest) }"))
        assertTrue(tryCopy.contains("if (!isFinishing && !isDestroyed) callback(dest, moved)"))
        assertTrue(tryCopy.indexOf("afterCopyMove(applicationContext, moved") < tryCopy.indexOf("callback(dest, moved)"))
        assertFalse(tryCopy.contains("copyMoveResults"))
        // 來源的 App 日期紀錄在背景、動作開始之前讀
        assertTrue(tryCopy.indexOf("ensureBackgroundThread {") in 0 until tryCopy.indexOf("AzuDateTakenKeep.readAppDates("))
        assertTrue(tryCopy.indexOf("AzuDateTakenKeep.readAppDates(") < tryCopy.indexOf("copyMoveFilesTo(fileDirItems"))
        val media = code("adapters/MediaAdapter.kt").substringAfter("tryCopyMoveFilesTo(fileDirItems, isCopyOperation").substringBefore("\n    }\n")
        val callback = media.substringAfter("afterData = { destinationPath ->").substringBefore("{ _, _ ->")
        assertTrue(callback.contains("app.rescanFolderMedia(destinationPath)"))
        assertTrue(callback.contains("app.rescanFolderMedia(sourceFolder)"))
        val keep = code("azu/AzuDateTakenKeep.kt")
        val after = keep.substringAfter("fun afterCopyMove(").substringBefore("\n    private fun ")
        // App 表：來源沒有紀錄就刪掉目的路徑的舊紀錄；搬移時收藏、標籤跟著實際路徑走
        assertTrue(after.contains("appEntryFor(sourceTaken, sameFile = false)"))
        assertTrue(after.contains("val sourceTaken = if (known) sourceDates!![src] else app.dateTakensDB.getDateTakenOf(src)?.taken"))
        assertTrue(after.contains("if (known && entry is AppEntry.Put) applyAppEntry(app, dst, entry)"))
        assertTrue(after.contains("app.dateTakensDB.deletePath(dst)"))
        assertTrue(after.contains("app.updateDBMediaPath(src, dst)"))
        assertTrue(after.contains("app.rescanPaths(scan)"))
    }

    @Test
    fun deletingAPhotoClearsItsAppEntry() {
        val ctx = code("extensions/Context.kt")
        val delete = ctx.substringAfter("fun Context.deleteDBPath(path: String) {").substringBefore("\nfun ")
        assertTrue(delete.contains("dateTakensDB.deletePath(path)"))
        assertTrue(delete.contains("!java.io.File(path).exists()")) // 也用來清快取：檔案還在的不清
        val dao = File(root, "interfaces/DateTakensDao.kt").readText()
        assertTrue(dao.contains("DELETE FROM date_takens WHERE full_path = :path COLLATE NOCASE"))
    }

    @Test
    fun recycleBinPeeksAndVerifiesBeforeRemoving() {
        val act = code("extensions/Activity.kt")
        val trash = act.substringAfter("fun BaseSimpleActivity.movePathsInRecycleBin(").substringBefore("\nfun ")
        // 丟進去之前查（原檔那筆之後會被刪）
        assertTrue(trash.indexOf("AzuTakenKeep.queryRows(") in 0 until trash.indexOf("for (source in paths)"))
        // azu27 第七輪（Codex 第 13 項）換成更嚴的。原本比對幾行字：「it == …Taken.Null」（NULL 也記）、兩個分支各一個 put、各在自己的鎖後面。
        // 現在：
        // - 要記成什麼收成 AzuTrashTaken.storeToSave：有值、NULL、0、沒有這一筆都照實記，只有查詢失敗不記
        //   （行為見 AzuTrashTakenTest.whatGetsRecorded_andWhatIsPutBack）。
        // - 記的動作整個檔只有一處，接在 AzuTrashCopy.Io 的 putTaken；AzuTrashCopy.one 只在回收桶的鎖裡被叫，所以一定在鎖裡、
        //   抄好驗證過之後、處理中紀錄和資料庫之前，而且要「確實寫進去」才往下（順序、寫不進去整張撤回是真的跑的行為測試：
        //   AzuTrashCopyTest.copies_verifies_thenRecordsInOrder、takenNotSaved_isRolledBack_beforeAnyOtherRecord）。
        assertTrue(trash.contains("org.fossify.gallery.azu.AzuTrashTaken.storeToSave(takenBefore.taken(source))"))
        assertFalse(trash.contains("AzuTrashTaken.saveAll("))
        assertEquals("整個檔只有這一處記拍攝時間", 1, Regex("""AzuTrashTaken\.put\(""").findAll(act).count())
        val putTaken = trash.substringAfter("putTaken = { source, trash, op ->").substringBefore("\n        },")
        assertTrue(putTaken.trimEnd().endsWith("org.fossify.gallery.azu.AzuTrashTaken.put(this, trash.path, s)"))
        assertEquals(1, Regex("""AzuTrashLock\.withLock""").findAll(trash).count())
        assertTrue(trash.indexOf("org.fossify.gallery.azu.AzuTrashCopy.one(source, trashFile, op, io)") > trash.indexOf("org.fossify.gallery.azu.AzuTrashLock.withLock {"))
        assertEquals(1, Regex("""AzuTrashCopy\.one\(""").findAll(act).count())
        assertTrue(code("azu/AzuTrashCopy.kt").contains("""if (!io.putTaken(source, trashFile, op)) throw Stop("拍攝時間記不下來")"""))
        assertTrue(code("azu/AzuTrashTaken.kt").substringAfter("fun put(").substringBefore("\n    fun ").contains("val written = editor.commit()"))
        // azu27 審查（Claude 第 2 項）：App 日期表原路徑那筆不在丟入時刪（原檔還沒刪），原檔確定刪掉才清（見 AzuTrashSafetyTest）
        assertFalse(trash.contains("dateTakensDB.deletePath"))
        // 還原的本體在 azuRestoreRecycleBinPaths（restoreRecycleBinPaths 只是轉過去、沒放回去的跳提示）
        assertTrue(act.substringAfter("fun BaseSimpleActivity.restoreRecycleBinPaths(").substringBefore("\nfun ").contains("azuRestoreRecycleBinPaths(paths)"))
        val restore = act.substringAfter("fun BaseSimpleActivity.azuRestoreRecycleBinPaths(").substringBefore("\nfun ")
        assertFalse(restore.contains("AzuTrashTaken.take("))
        // 先讀不刪；長度一樣才登記到實際放回的路徑；掃描完讀回確認才刪
        val peek = restore.indexOf("AzuTrashTaken.peek(this, source)")
        assertTrue(peek in 0 until restore.indexOf("rescanPaths(newPaths)"))
        // 沒放完整的先離開（不登記、不改資料庫），放完整的才登記
        val incomplete = restore.indexOf("if (!azuComplete) {")
        assertTrue(incomplete in 0 until restore.indexOf("if (azuSaved != null) {"))
        assertTrue(restore.substring(incomplete).substringBefore("}").contains("return@withLock null"))
        assertTrue(incomplete in 0 until restore.indexOf("mediaDB.updateDeleted("))
        assertTrue(restore.contains("AzuTakenKeep.keepCommitted(destination, it)"))
        val after = restore.substringAfter("rescanPaths(newPaths) {")
        // azu27 第五輪（Codex 第 4 項）：掃描完在鎖裡、只刪「還是這一次記的」那筆（同一路徑後來又丟進來的另一張不碰）
        val removeAt = after.indexOf("AzuTrashTaken.removeIf(this, trashPath, saved.op)")
        assertTrue(after.indexOf("AzuTakenKeep.settled(this, destination, store)") in 0 until removeAt)
        assertTrue(after.indexOf("AzuTrashLock.withLock") in 0 until removeAt)
        assertFalse(after.contains("AzuTrashTaken.remove(this, trashPath)"))
        assertTrue(act.substringAfter("private fun BaseSimpleActivity.azuEmptyTheRecycleBin(").substringBefore("\nfun ").contains("AzuTrashTaken.clear("))
        assertTrue(act.substringAfter("private fun BaseSimpleActivity.azuKeepOlderRecycleBinCopy(").substringBefore("\nfun ").contains("AzuTrashTaken.move("))
    }

    @Test
    fun trashRecordsKeepNullApartFromUnknown() {
        val utc = 1684059630000L
        // 有效值、NULL、App 表的值都能存回來
        // （azu27 第七輪 Codex 第 13 項：0、沒有這一筆也照實記了，只有查詢失敗不記，見 AzuTrashTakenTest.whatGetsRecorded_andWhatIsPutBack）
        assertEquals(AzuTrashTaken.Saved(Taken.Value(utc), null), AzuTrashTaken.decode(AzuTrashTaken.encode(AzuTrashTaken.Saved(Taken.Value(utc), null))))
        assertEquals(AzuTrashTaken.Saved(Taken.Null, null), AzuTrashTaken.decode(AzuTrashTaken.encode(AzuTrashTaken.Saved(Taken.Null, null))))
        assertEquals(AzuTrashTaken.Saved(Taken.Null, 1684030830000L), AzuTrashTaken.decode(AzuTrashTaken.encode(AzuTrashTaken.Saved(Taken.Null, 1684030830000L))))
        assertEquals(AzuTrashTaken.Saved(null, 1684030830000L), AzuTrashTaken.decode(AzuTrashTaken.encode(AzuTrashTaken.Saved(null, 1684030830000L))))
        assertNull(AzuTrashTaken.encode(AzuTrashTaken.Saved(null, null)))
        assertNull(AzuTrashTaken.encode(AzuTrashTaken.Saved(null, 0L)))
        // 舊版存的 Long 照樣讀
        // azu27 第十輪（Codex 抽查 (c)）：讀進來的舊紀錄標成「不是第十輪起記的」（有值的照樣放回，見 AzuTrashRound10Test）
        assertEquals(AzuTrashTaken.Saved(Taken.Value(utc), null, trusted = false), AzuTrashTaken.decode(utc))
        assertNull(AzuTrashTaken.decode(0L))
        assertNull(AzuTrashTaken.decode("壞資料"))
        // 原本 NULL：還原掃描後系統補了值，寫回 NULL
        assertEquals(Action.WriteNull, AzuTakenKeep.decide(Taken.Null, Taken.Value(1684030830123L)))
    }

    @Test
    fun contentChangesRegisterBeforeWritingAndCommitAfter() {
        val act = code("extensions/Activity.kt")
        // 同檔名縮小（單張、多張都走 resizeImage）、旋轉兩條路：寫檔（AzuSafeWrite.replace）之前登記，成功才 commit
        // azu27 審查（Codex 第 7 項）：登記改用 startOrNull（Android 8～10 查不到原本的值就不做，見 AzuDateRulesTest）
        val resize = act.substringAfter("fun BaseSimpleActivity.resizeImage(").substringBefore("\nfun ")
        assertTrue(resize.indexOf("AzuTakenKeep.startOrNull(this, newPath, from = if (newPath == oldPath) newPath else oldPath)") in 0 until resize.indexOf("AzuSafeWrite.replace("))
        // 成功才 commit（另存的再換 App 日期表，Codex 第 15 項），失敗就丟掉登記；最後才回呼
        assertTrue(resize.contains("if (ok) {\n            org.fossify.commons.helpers.AzuTakenKeep.commit(newPath, takenOp)\n"))
        // azu27 第七輪（Codex 第 16 項）：失敗只拿掉這次操作自己登記的那一筆（帶操作編號）。這裡原本釘的是 forget(listOf(newPath))——
        // 不看是誰登記的，會把別的操作剛登記的也清掉；換成更嚴的（而且整個檔不能再有那種寫法，見 AzuPhotoOpTest）
        assertTrue(resize.contains("} else {\n            // azu27 第七輪（Codex 第 16 項）：只拿掉這次操作自己登記的\n            org.fossify.commons.helpers.AzuTakenKeep.forget(newPath, takenOp)\n        }\n        callback(ok)"))
        assertFalse(resize.contains("AzuTakenKeep.forget(listOf("))
        assertFalse(resize.substringAfter("val done: (Boolean) -> Unit").substringAfter("callback(ok)").contains("callback("))
        val rotate = act.substringAfter("fun BaseSimpleActivity.saveRotatedImageToFile(").substringBefore("\nfun ")
        assertTrue(rotate.indexOf("AzuTakenKeep.startOrNull(this, newPath, from = if (newPath == oldPath) newPath else oldPath)") in 0 until rotate.indexOf("AzuSafeWrite.replace("))
        assertTrue(rotate.indexOf("AzuTakenKeep.commit(newPath, takenOp)") in rotate.indexOf("if (result != AzuSafeWrite.Result.OK)") until rotate.indexOf("rescanPaths("))
        val exif = act.substringAfter("fun Activity.tryRotateByExif(").substringBefore("\nfun ")
        assertTrue(exif.indexOf("AzuTakenKeep.startOrNull(this, path) ?: return false") in 0 until exif.indexOf("AzuSafeWrite.replace("))
        assertTrue(exif.indexOf("AzuTakenKeep.commit(path, takenOp)") in 0 until exif.indexOf("rescanPaths("))
        val rescanUpdate = act.substringAfter("fun BaseSimpleActivity.rescanPathsAndUpdateLastModified(").substringBefore("\nfun ")
        // 掃完才回呼（azu27 第五輪：掃完先補媒體庫的修改時間再回呼）
        assertTrue(rescanUpdate.indexOf("rescanPaths(paths) {") in 0 until rescanUpdate.indexOf("callback()"))
        // 復原成原始照片（azu27 審查 Codex 第 3 項：登記的是備份原圖當下記的值，見 AzuDateRulesTest）。
        // azu27 第七輪：流程搬進 AzuOriginals.revert（照情境跑的行為測試在 AzuRevertProofTest，比這裡嚴）。這裡照新的位置釘住順序：
        // 登記在寫之前；寫好了（OK）才 commit——整個流程只有那一處 commit；沒寫成只拿掉自己登記的；只剩要問授權的那條時不先 commit
        val revert = code("azu/AzuOriginals.kt")
            .substringAfter("fun revert(path: String, backup: File, confirmed: Revert, io: RevertIo): Reverted = AzuPhotoOp.run(path) {")
            .substringBefore("\n    /** 復原完成後呼叫")
        assertTrue(revert.length > 200)
        // azu27 第十輪（Codex 抽查 (a)）：這裡原本釘的是 identity = { true }（現在的值一律當成這張自己的）。換成更嚴的：
        // 要身分紀錄說「App 沒把別張的內容寫進過這個路徑」才算，而且整個檔不能再有「一律成立」的寫法
        assertTrue(revert.indexOf("keepForRevert(path, dates, io.sdk, identity = { ownDate }, current = io.takenNow)") in 0 until revert.indexOf("io.write(backup, File(path), stamp, expect)"))
        assertTrue(revert.indexOf("val ownDate = marks?.own == true") in 0 until revert.indexOf("keepForRevert(path, dates, io.sdk,"))
        assertFalse(code("azu/AzuOriginals.kt").contains("identity = { true }"))
        assertEquals(1, Regex("""AzuTakenKeep\.commit\(""").findAll(revert).count())
        val afterWrite = revert.substringAfter("when (safe) {")
        assertTrue(afterWrite.indexOf("AzuTakenKeep.commit(path, takenOp)") in afterWrite.indexOf("AzuSafeWrite.Result.OK -> {") until afterWrite.indexOf("AzuSafeWrite.Result.FAILED -> {"))
        assertTrue(afterWrite.indexOf("AzuTakenKeep.forget(path, takenOp)") in afterWrite.indexOf("AzuSafeWrite.Result.FAILED -> {") until afterWrite.indexOf("AzuSafeWrite.Result.NO_DIRECT_ACCESS ->"))
        val pager = code("activities/ViewPagerActivity.kt")
        assertTrue(pager.substringAfter("private fun azuRevertConfirmed(").substringBefore("\n    private fun ").contains("AzuOriginals.revert(path, backup, confirmed, io)"))
        assertTrue(pager.substringAfter("private fun azuRevertDirect(").substringBefore("\n    override fun ").contains("AzuTakenKeep.commit(path, takenOp)"))
    }

    @Test
    fun directScansKeepTheValueToo() {
        assertFalse(code("App.kt").contains("MediaScannerConnection.scanFile("))
        assertFalse(code("azu/AzuTempFiles.kt").contains("MediaScannerConnection.scanFile("))
    }

    @Test
    fun farModifiedTimeOnAndroid9WouldHaveBeenShifted() {
        // 平板：檔案修改時間 2026-12-25 12:00（跟拍攝時間差很遠）→ 系統掃描當 UTC；fixDateTaken 當手機時區
        val system = AzuDateTaken.parse("2023:05:14 10:20:30", null, TimeZone.getTimeZone("UTC"))!!
        val fixed = AzuDateTaken.parse("2023:05:14 10:20:30", null, TimeZone.getTimeZone("Asia/Taipei"))!!
        assertEquals(8 * 3600_000L, system - fixed)
        // 複製、還原後不管掃描算出什麼，都寫回動作前（系統原本）的值
        assertEquals(Action.Write(system), AzuTakenKeep.decide(Taken.Value(system), Taken.Value(fixed)))
    }
}
