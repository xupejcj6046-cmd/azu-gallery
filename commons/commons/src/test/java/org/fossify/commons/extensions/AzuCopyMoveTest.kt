package org.fossify.commons.extensions

import org.fossify.commons.asynctasks.CopyMoveTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * azu27 審查（12/25 第四輪）複製／搬移：
 * - Codex 第 12 項：Android 11 以上搬移要等系統刪除確認的結果，原檔還在的只算複製。
 * - Codex 第 13 項：每次複製／搬移各有自己的回呼，兩批同時做不會互相套錯。
 * - Codex 第 18 項：查媒體庫網址只查選到的路徑、在背景查。
 */
class AzuCopyMoveTest {
    private val root = listOf(File("src/main/kotlin"), File("commons/src/main/kotlin"), File("commons/commons/src/main/kotlin")).first { it.isDirectory }

    private fun src(rel: String) = File(root, rel).readText().replace("\r\n", "\n")

    // ---------------- Codex 第 12 項 ----------------

    @Test
    fun keptSources_onlyMovesWhoseOriginalIsStillThere() {
        val results = listOf("/sdcard/Download/a.jpg" to "/sdcard/DCIM/a.jpg", "/sdcard/Download/b.jpg" to "/sdcard/DCIM/b(1).jpg", "/sdcard/Download/c.jpg" to "/sdcard/DCIM/c.jpg")
        val stillThere = setOf("/sdcard/Download/b.jpg")
        assertEquals(stillThere, CopyMoveTask.keptSourcesOf(copyOnly = false, results) { it in stillThere })
        // 全部按取消
        assertEquals(results.map { it.first }.toSet(), CopyMoveTask.keptSourcesOf(copyOnly = false, results) { true })
        // 全部刪掉了
        assertTrue(CopyMoveTask.keptSourcesOf(copyOnly = false, results) { false }.isEmpty())
        // 複製本來就留著原檔，不算
        var asked = false
        assertTrue(CopyMoveTask.keptSourcesOf(copyOnly = true, results) { asked = true; true }.isEmpty())
        assertFalse(asked)
    }

    @Test
    fun protectedMovesWaitForTheSystemAnswer() {
        val task = src("org/fossify/commons/asynctasks/CopyMoveTask.kt")
        // 做完（onPostExecute，萬一被取消也一樣）都走 finishTask
        assertTrue(task.substringAfter("override fun onPostExecute(success: Boolean) {").substringBefore("\n    }\n").contains("finishTask(success)"))
        assertTrue(task.substringAfter("override fun onCancelled(result: Boolean?) {").substringBefore("\n    }\n").contains("finishTask(result == true)"))
        val post = task.substringAfter("private fun finishTask(success: Boolean) {").substringBefore("\n    }\n")
        // 先等受保護原檔的刪除結果，才回報（原本先叫系統確認框、馬上就回報搬移成功）
        assertTrue(post.contains("deleteProtectedFiles { report(success) }"))
        assertFalse(post.contains("copySucceededWithResults("))
        assertFalse(post.contains("copyFailed("))
        // azu27 第五輪（Codex 第 19 項）：畫面關掉了也結算（原本直接 return），只是不跳系統確認框；進度跑滿不再取消工作
        assertTrue(post.contains("if (activity.isFinishing || activity.isDestroyed) {\n            report(success)\n        } else {"))
        assertFalse(task.contains("cancel(true)"))
        val protectedDel = task.substringAfter("private fun deleteProtectedFiles(done: () -> Unit) {").substringBefore("\n    companion object")
        // 沒有要問的、畫面關掉了：不問，照樣往下結算（原本畫面關掉就停在這裡，永遠不回報）
        assertTrue(protectedDel.contains("if (mFileDirItemsToDelete.isEmpty() || activity.isFinishing || activity.isDestroyed) {\n            done()\n            return\n        }"))
        // azu27 第六輪（原則 1、3；Codex 第 1、5 項）：排進系統確認的佇列；送出前的最後一刻（背景）逐張再核對，網址照現在的路徑查，
        // 只送核對過的（原本整批抄完才照當初的路徑送，中間被改過、目的檔被刪掉也照刪）
        assertFalse(protectedDel.contains("getFileUrisFromFileDirItems("))
        assertFalse("不再用不排隊、不核對的寫法", protectedDel.contains("activity.deleteSDK30Uris("))
        // azu27 第七輪（原則 3；Codex 第 4 項）：這一行換成更嚴的。原本只要求「先 filter（核對）再查網址」；
        // 現在送出前的計畫是 AzuDeletePlan：只認媒體庫裡路徑完全一樣、只有一筆的（原本的查法查不到會退回不分大小寫比對，
        // 還可能一次加進好幾筆）、逐張核對、整批核對完每一張再看最後一眼。
        // 行為在 AzuDeleteWatchTest（假的磁碟、假的媒體庫、真的系統確認佇列，照情境順序跑）
        val send = protectedDel.substringAfter("activity.azuDeleteSDK30Uris(emptyList(), beforeSend = {").substringBefore("}) { _ ->")
        assertTrue(send.contains("AzuDeletePlan.plan("))
        assertTrue(send.contains("ids = { paths -> queryExactMediaStoreIds(activity, paths) },"))
        assertTrue(send.indexOf("stillSame(it.second)") in 0 until send.indexOf("glance = { looksSame(it.second) },"))
        assertFalse("不再用會退回不分大小寫比對的查法", task.contains("getUrisPathsFromFileDirItems("))
        assertFalse(task.contains("queryMediaStoreIds("))
        // 系統回覆之後（允許、取消、收不到都一樣）：照原檔現在還在不在結算，只清真的刪掉的媒體庫紀錄，再往下走
        val answer = protectedDel.substringAfter("}) { _ ->")
        assertTrue(answer.contains("if (!activity.getDoesFilePathExist(it.first.path)) activity.deleteFromMediaStore(it.first.path)"))
        assertTrue(answer.indexOf("deleteFromMediaStore(") < answer.indexOf("done()"))
        // 回報：在背景逐一確認原檔還在不在，回主執行緒交出去；中途出錯但已經搬好的也交出去
        val report = task.substringAfter("private fun report(success: Boolean) {").substringBefore("\n    }\n")
        assertTrue(report.indexOf("ensureBackgroundThread {") in 0 until report.indexOf("keptSourcesOf(copyOnly, results) { activity.getDoesFilePathExist(it) }"))
        assertTrue(report.contains("if (success || results.isNotEmpty()) {"))
        assertTrue(report.contains("mListener.copySucceededWithResults(copyOnly, copiedAll, mDestinationPath, oneFile, results, kept)"))
        assertTrue(report.contains("val copiedAll = success && !transferFailed && mTransferredFiles.size >= mFileCountToCopy"))
        assertFalse("畫面關掉了也要交回去（Codex 第 19 項）", report.contains("return@runOnUiThread"))
        // azu27 第五輪（Codex 第 11 項）：每一條刪原檔的路都有結果：已經刪掉、排隊一次問系統、或等 deleteFileBg 回報（行為見 AzuSourceDeleteTest）
        val delSource = task.substringAfter("private fun deleteSourceFile(source: FileDirItem, copied: AzuSourceDelete.Copied) {").substringBefore("\n    }\n")
        // azu27 第六輪（原則 3）：每一條刪原檔的路，刪之前的最後一刻都先核對（行為見 AzuSourceDeleteTest.stillSame_*）
        // azu27 第七輪（原則 3、7；Codex 第 3 項）：下面這幾行換成更嚴的。
        // 原本：函式開頭核對一次，然後交給 deleteFileBg（沒帶核對——等授權的期間原檔被改、目的檔被刪，回來照刪），
        // 最多等 60 秒（逾時只是不等了，授權和刪除照樣繼續，工作回報完原檔才被刪掉）。
        // 現在：核對放在第一個真的會刪的動作前面（verify）；要等授權的帶著核對交出去，授權回來之後、真的刪之前才核對；
        // 等太久就把這次刪除作廢（之後才按的授權不會再刪）。
        // 行為見 AzuSourceDeleteTest：first_verifiesRightBeforeTheFirstRealDelete、waitingForTheGrant_*、grantComesAfterTheWaitRanOut_*
        assertTrue(delSource.contains("verify = { stillSame(copied) },"))
        assertFalse("刪原檔不能有不帶核對的 deleteFileBg", Regex("""deleteFileBg\(source, isDeletingMultipleFiles = false\) \{""").containsMatchIn(task))
        assertTrue(delSource.contains("AzuSourceDelete.Way.DELETED -> activity.deleteFromMediaStore(path)"))
        assertTrue("核對不過：兩份都留", delSource.contains("AzuSourceDelete.Way.KEEP -> "))
        assertTrue(delSource.contains("AzuSourceDelete.Way.ASK_SYSTEM -> mFileDirItemsToDelete.add(source to copied)"))
        val wait = delSource.substringAfter("AzuSourceDelete.Way.WAIT -> {")
        assertTrue(wait.contains("val watch = AzuDeleteWatch(check = { stillSame(copied) }, directTried = true)"))
        assertTrue(wait.contains("AzuSourceDelete.waitFor(watch, DELETE_WAIT_SECONDS * 1000L, DELETE_CLOSE_WAIT_MS) { done ->"))
        assertTrue(wait.contains("activity.deleteFileBg(source, isDeletingMultipleFiles = false, watch = watch) { done() }"))
        assertEquals("整個檔只有這一處交給 deleteFileBg", 1, Regex("""deleteFileBg\(""").findAll(task).count())
        // 等完（或作廢）才看原檔還在不在：刪掉了才清媒體庫紀錄（刪失敗的原檔要留在相簿裡）
        assertTrue(wait.indexOf("if (!activity.getDoesFilePathExist(path)) activity.deleteFromMediaStore(path)") > wait.indexOf("AzuSourceDelete.waitFor("))
        assertEquals(2, Regex("""deleteFromMediaStore\(""").findAll(delSource).count())
        // 核對比的是抄的時候記下的雜湊（不是兩邊互相比）
        val same = task.substringAfter("private fun stillSame(c: AzuSourceDelete.Copied): Boolean = AzuSourceDelete.stillSame(").substringBefore("\n    )\n")
        assertTrue(same.contains("shaOf = { p -> AzuHash.sha256({ activity.getFileInputStreamSync(p) }) },"))
        // 抄好、核對好才記結果，刪原檔在記完之後（刪不掉的結算時當複製）
        val copyFile = task.substringAfter("private fun copyFile(").substringBefore("private fun updateLastModifiedValues(")
        assertTrue(copyFile.indexOf("mResults.add(source.path to destination.path)") in 0 until copyFile.indexOf("deleteSourceFile(source, "))
        // azu27 第七輪（原則 3、7）：抄的時候邊抄邊算的雜湊一路帶到刪原檔的核對
        assertTrue(copyFile.contains("sha = AzuTransfer.copy("))
        assertTrue(copyFile.contains("val copiedInfo = AzuSourceDelete.Copied(source.path, destination.path, source.size, before, sha, File(destination.path).lastModified())"))
        // azu27 第七輪（Codex 第 5 項）：目的檔只建新的（排他建立），不能再用「先看不存在、再開輸出」的建法
        assertTrue(copyFile.contains("activity.azuCreateNewFileOutputStreamSync(destination.path, source.path.getMimeType(), mDocuments[directory])"))
        assertFalse(task.contains("azuNewFileOutputStreamSync("))
        assertFalse(task.contains("getFileOutputStreamSync("))
        // azu27 第六輪（Codex 第 18 項）：搬不成時，目的檔要嘛跟原檔逐位元組一樣（兩份都留、當複製），要嘛刪掉這次建的那份
        val caught = copyFile.substringAfter("} catch (e: Exception) {").substringBefore("\n        if (!copyOnly) {")
        assertTrue(caught.contains("if (copied && !copyOnly && azuSameNow(source.path, destination.path)) {"))
        // azu27 第七輪（原則 3；Codex 第 5 項）：這一行換成更嚴的。原本只憑「這次開過那個路徑的輸出」（created）就刪；
        // 現在要拿這次寫了什麼（trace）證明那個檔還是這次寫的那一份，證明不了的不刪、另外告訴使用者。
        // 行為見 AzuTransferTest：failedMove_destinationReplacedByAnotherApp_isNotDeleted、failedCopy_*
        assertTrue(caught.contains("if (trace.created) {"))
        assertTrue(caught.contains("when (azuRemovePartial(source.path, destination.path, trace)) {"))
        assertTrue(caught.contains("AzuTransfer.Cleanup.CANT_DELETE -> mPartialLeft.add(destination.name)"))
        assertTrue(caught.contains("AzuTransfer.Cleanup.NOT_OURS -> mTargetUnsure.add(destination.name)"))
        assertFalse("不能再只憑路徑就刪", task.contains("azuRemovePartial(destination.path)"))
        assertTrue(task.contains("activity.azuRemoveOwnPartial(source, path, trace)"))
        assertEquals("兩條路都照實算進沒搬成的", 2, Regex("""failed\(reason, e\)""").findAll(caught).count())
    }

    @Test
    fun systemDeleteCallbackIsAlwaysAnsweredOnce() {
        // azu27 第六輪（原則 1）：共用的回呼格子拿掉了，刪除確認、授權一律排隊（AzuSystemAsk）。
        // 「只回一次」「送不出去＝沒做」「畫面關掉＝結果不明」「兩個確認框不疊在一起」的行為見 AzuSystemAskTest（假的畫面、假的系統回呼）
        val base = src("org/fossify/commons/activities/BaseSimpleActivity.kt")
        listOf("funAfterSdk30Action", "funAfterSAFPermission", "funAfterTrash30File", "funAfterUpdate30File", "funRecoverableSecurity", "AzuCallbackSlot")
            .forEach { assertFalse("不能再有共用的回呼格子：$it", base.contains(it)) }
        val listener = src("org/fossify/commons/interfaces/CopyMoveListener.kt")
        assertTrue(listener.contains("keptSources: Set<String> = emptySet()"))
    }

    @Test
    fun failuresAreSummedUpInOneLocalizedMessage() {
        // azu27 第五輪（Claude 第 11 項）：沒做成的不再一張跳一個寫死的中文提示，最後合成一句（字串資源，英文介面也看得懂）
        val task = src("org/fossify/commons/asynctasks/CopyMoveTask.kt")
        val copyFile = task.substringAfter("private fun copyFile(").substringBefore("private fun updateLastModifiedValues(")
        assertFalse(copyFile.contains("showErrorToast("))
        assertFalse(Regex("""IOException\("[^"]*[\u4e00-\u9fff]""").containsMatchIn(task))
        assertEquals(4, Regex("""throw Failure\(R\.string\.azu_""").findAll(task).count())
        val report = task.substringAfter("private fun report(success: Boolean) {").substringBefore("\n    }\n")
        assertTrue(report.contains("activity.toast(activity.getString(R.string.azu_taken_unknown_skipped, unknownTaken), Toast.LENGTH_LONG)"))
        assertTrue(report.contains("val text = if (copyOnly) R.string.azu_copy_some_failed else R.string.azu_move_some_failed"))
        val res = listOf(File("src/main/res"), File("commons/src/main/res"), File("commons/commons/src/main/res")).first { it.isDirectory }
        listOf("values", "values-zh-rTW").forEach { dir ->
            val xml = File(res, "$dir/azu_commons.xml").readText()
            listOf("azu_copy_some_failed", "azu_move_some_failed", "azu_copy_target_exists", "azu_copy_target_missing", "azu_move_source_changed", "azu_move_date_not_kept")
                .forEach { assertTrue("$dir $it", xml.contains("name=\"$it\"")) }
        }
    }

    // ---------------- Codex 第 13 項 ----------------

    @Test
    fun everyCopyMoveHasItsOwnListener() {
        val base = src("org/fossify/commons/activities/BaseSimpleActivity.kt")
        // Activity 共用的回呼和結果拿掉了
        assertFalse(base.contains("var copyMoveCallback"))
        assertFalse(base.contains("copyMoveResults"))
        assertFalse(base.contains("val copyMoveListener = object"))
        val copyMove = base.substringAfter("fun copyMoveFilesTo(").substringBefore("\n    @SuppressLint(\"DefaultLocale\")")
        assertTrue(copyMove.contains("callback: (destinationPath: String, results: List<kotlin.Pair<String, String>>, keptSources: Set<String>) -> Unit,\n    ) {\n        val copyMoveListener = azuCopyMoveListener(callback)"))
        // 每一個 startCopyMove 都帶這次的 listener
        val starts = Regex("""startCopyMove\(""").findAll(copyMove).count()
        assertEquals(4, starts)
        assertEquals(starts, Regex("""listener = copyMoveListener""").findAll(copyMove).count())
        // 快速搬移（同一個儲存空間改路徑）也用這次的 listener
        assertEquals(2, Regex("""copyMoveListener\.copySucceededWithResults\(""").findAll(copyMove).count())
        val start = base.substringAfter("private fun startCopyMove(").substringBefore("\n    fun checkConflicts(")
        assertTrue(start.contains("listener: CopyMoveListener,"))
        assertTrue(start.contains("listener = listener,"))
        // listener 不能是弱參照（只有工作本身拿著，會被回收）
        val task = src("org/fossify/commons/asynctasks/CopyMoveTask.kt")
        assertFalse(task.contains("WeakReference"))
        assertTrue(task.contains("private val mListener: CopyMoveListener = listener"))
        // listener 直接把這次的結果交給這次的回呼
        val own = base.substringAfter("private fun azuCopyMoveListener(").substringBefore("\n    private fun toastCopyMoveDone(")
        assertTrue(own.contains("callback(destinationPath, results, keptSources)"))
        assertTrue(own.contains("R.string.azu_move_kept_sources"))
    }

    // ---------------- Codex 第 18 項 ----------------

    @Test
    fun uriLookupQueriesOnlyTheSelectedPaths() {
        val storage = src("org/fossify/commons/extensions/Context-storage.kt")
        val fn = storage.substringAfter("fun Context.getUrisPathsFromFileDirItems(").substringBefore("\n}\n")
        assertTrue(fn.indexOf("queryMediaStoreIds(this, filePaths)") in 0 until fn.indexOf("getMediaStoreIds(this)"))
        assertTrue(fn.contains("if (missing.isEmpty()) emptyMap() else matchMediaStoreIdsIgnoringCase(getMediaStoreIds(this), missing)"))
        assertFalse(fn.contains("for ((filePath, mediaStoreId) in allIds)"))
        val query = storage.substringAfter("internal fun queryMediaStoreIds(").substringBefore("\n}\n")
        assertTrue(query.contains(".chunked(MEDIA_STORE_ID_CHUNK)"))
        assertTrue(query.contains("\"\${Images.Media.DATA} IN (\${chunk.joinToString(\",\") { \"?\" }})\""))
        assertTrue(query.contains("chunk.toTypedArray()"))
        assertTrue(MEDIA_STORE_ID_CHUNK in 1..999)
        // 複製／搬移前查網址改在背景
        val base = src("org/fossify/commons/activities/BaseSimpleActivity.kt")
        val copyMove = base.substringAfter("fun copyMoveFilesTo(").substringBefore("\n    @SuppressLint(\"DefaultLocale\")")
        val lookups = Regex("""val fileUris = getFileUrisFromFileDirItems\(fileDirItems\)""").findAll(copyMove).map { it.range.first }.toList()
        assertEquals(2, lookups.size)
        lookups.forEach { at -> assertTrue(copyMove.substring(maxOf(0, at - 120), at).contains("ensureBackgroundThread {")) }
    }

    @Test
    fun ignoringCaseMatch_findsEveryVariant() {
        val all = mapOf(
            "/storage/emulated/0/DCIM/A.jpg" to 1L,
            "/storage/emulated/0/dcim/a.JPG" to 2L,
            "/storage/emulated/0/Pictures/b.png" to 3L,
        )
        val got = matchMediaStoreIdsIgnoringCase(all, listOf("/storage/emulated/0/Dcim/a.jpg", "/storage/emulated/0/none.jpg"))
        assertEquals(1, got.size)
        assertEquals(setOf("/storage/emulated/0/DCIM/A.jpg" to 1L, "/storage/emulated/0/dcim/a.JPG" to 2L), got["/storage/emulated/0/dcim/a.jpg"]!!.toSet())
        assertTrue(matchMediaStoreIdsIgnoringCase(all, emptyList()).isEmpty())
    }

    @Test
    fun ignoringCaseMatch_largeLibraryIsLinear() {
        // 接近真實的量：媒體庫 10 萬筆、選 2,000 張（原本的比法要比 2 億次）
        val all = HashMap<String, Long>()
        for (i in 1..100_000) all["/storage/emulated/0/DCIM/Camera/IMG_${i}.jpg"] = i.toLong()
        val wanted = (1..2_000).map { "/storage/emulated/0/dcim/camera/img_${it * 50}.JPG" }
        val t = System.nanoTime()
        val got = matchMediaStoreIdsIgnoringCase(all, wanted)
        val ms = (System.nanoTime() - t) / 1_000_000
        assertEquals(2_000, got.size)
        assertEquals(listOf("/storage/emulated/0/DCIM/Camera/IMG_100000.jpg" to 100_000L), got["/storage/emulated/0/dcim/camera/img_100000.jpg"])
        println("10 萬筆媒體庫、選 2,000 張：$ms ms")
        assertTrue("太慢：$ms ms", ms < 3_000)
    }

    // ---------------- azu27 第七輪（原則 3；Codex 第 4、5 項） ----------------

    @Test
    fun uniqueExactIds_onlyExactPathsWithExactlyOneRow() {
        val a = "/storage/emulated/0/DCIM/Camera/azu27g_a.jpg"
        val b = "/storage/emulated/0/DCIM/Camera/azu27g_b.jpg"
        val c = "/storage/emulated/0/DCIM/Camera/azu27g_c.jpg"
        val d = "/storage/emulated/0/DCIM/Camera/azu27g_d.jpg"
        val rows = listOf(
            a to 1L,
            // b：同一個路徑兩筆不同的編號
            b to 2L, b to 22L,
            // c：完全一樣的一筆，另外還有只差大小寫的一筆（不分大小寫的儲存空間上是同一個檔，分不出哪一筆才對）
            c to 3L, c.uppercase() to 33L,
            // 沒有人要的
            "/storage/emulated/0/Pictures/other.jpg" to 9L,
        )
        assertEquals(mapOf(a to 1L), uniqueExactIds(rows, listOf(a, b, c, d)))
        // 只有大小寫不同的一筆：不算（原本搬移會退回不分大小寫比對，拿它去刪）
        assertTrue(uniqueExactIds(listOf(a.lowercase() to 5L), listOf(a)).isEmpty())
        // 同一筆被查到兩次（分批查詢重疊）不算重複
        assertEquals(mapOf(a to 1L), uniqueExactIds(listOf(a to 1L, a to 1L), listOf(a)))
        assertTrue(uniqueExactIds(emptyList(), listOf(a)).isEmpty())
        assertTrue(uniqueExactIds(rows, emptyList()).isEmpty())
        // 真的程式：破壞性操作用這個查法；查的時候每一筆都留著（同一個路徑查到幾筆才數得出來）
        val storage = src("org/fossify/commons/extensions/Context-storage.kt")
        val exact = storage.substringAfter("internal fun queryExactMediaStoreIds(").substringBefore("\n}\n")
        assertTrue(exact.contains("queryMediaStoreIds(context, paths) { path, id -> rows.add(path to id) }"))
        assertTrue(exact.contains("return uniqueExactIds(rows, paths)"))
        assertFalse(exact.contains("IgnoringCase"))
    }

    @Test
    fun uniqueExactIds_largeBatchIsLinear() {
        // 接近真實的量：一次搬 5,000 張
        val wanted = (1..5_000).map { "/storage/emulated/0/DCIM/Camera/IMG_$it.jpg" }
        val rows = wanted.mapIndexed { i, p -> p to (i + 1).toLong() } + wanted.take(10).map { it.uppercase() to 99_999L }
        val t = System.nanoTime()
        val got = uniqueExactIds(rows, wanted)
        val ms = (System.nanoTime() - t) / 1_000_000
        assertEquals(4_990, got.size)
        assertTrue("太慢：$ms ms", ms < 3_000)
    }

    @Test
    fun newFilesAreCreatedExclusively_neverByOpeningAnExistingPath() {
        val storage = src("org/fossify/commons/extensions/Context-storage.kt")
        val create = storage.substringAfter("fun Context.azuCreateNewFileOutputStreamSync(").substringBefore("\n/** 同 [createAndroidSAFFile]")
        // 直接建：只用排他建立
        assertEquals(2, Regex("""AzuTransfer\.createNew\(target\)""").findAll(create).count())
        assertFalse("不能用會清空既有檔案的開法", create.contains("FileOutputStream(target)"))
        assertFalse(create.contains("createCasualFileOutputStream("))
        assertFalse(create.contains("getFileOutputStreamSync("))
        assertFalse("不能照路徑打開並清空（wt）", create.contains("\"wt\""))
        // 走系統文件介面的三條路：建之前都先看那個名字有沒有檔
        assertEquals(3, Regex("""if \(getDoesFilePathExist\(path\)\) throw AzuTransfer\.TargetExists\(\)""").findAll(create.substringBefore("private fun Context.azuCreateNewCasual(")).count())
        // 輸出開在「剛建出來的那一份文件」上；名字被系統改掉（撞名）就把剛建的空文件收掉，不寫進去
        val open = create.substringAfter("private fun Context.azuOpenCreatedDocument(").substringBefore("\n}\n")
        assertTrue(open.indexOf("if (info.first != path.getFilenameFromPath()) {") in 0 until open.indexOf("applicationContext.contentResolver.openOutputStream(created, \"w\")"))
        assertTrue(open.contains("azuDropCreatedDocument(created, info.second)"))
        val drop = create.substringAfter("private fun Context.azuDropCreatedDocument(").substringBefore("\n}\n")
        assertTrue("只收空的", drop.contains("if (size != 0L) return"))
        // 用到的地方：搬移／複製、Android 11 以上用複製改名
        // azu27 第八輪（Codex 第 3、4 項）：下面這一段換成更嚴的。原本釘的是 copySingleFileSdk30（回傳抄好了沒，呼叫的地方自己接著刪原檔）：
        //   - 「已經有內容的同名檔不碰」只擋有內容的；任何長度 0 的同名檔（val emptyTemp = target.isFile && target.length() == 0L）
        //     都當成自己的暫存檔寫進去——別的 App 正在建立、暫時還是空的照片也算。現在要呼叫端明說才算（AzuRenameCopy.mayWriteInto）。
        //   - 那個函式整個拿掉了：抄好之後的刪原檔、改名字統一走 azuRenameCopyThenDelete（每一步都看結果，見 AzuRenameCopyTest）。
        val sdk30 = src("org/fossify/commons/extensions/Activity-sdk30.kt")
        val single = sdk30.substringAfter("internal fun BaseSimpleActivity.azuCopyForRename(").substringBefore("\n/**\n * azu27 第八輪（Codex 第 3、4 項）：Android 11 以上「改名改用複製」整段")
        assertTrue(single.contains("azuCreateNewFileOutputStreamSync(destination.path, source.path.getMimeType())"))
        assertTrue("已經在那裡的檔不碰（回報沒抄）", single.contains("if (!emptyTemp && getDoesFilePathExist(destination.path)) return null"))
        assertTrue(single.contains("val emptyTemp = AzuRenameCopy.mayWriteInto(ownTemp, target.isFile, target.length())"))
        assertFalse("不能再把任何空檔都當成自己的暫存檔", single.contains("val emptyTemp = target.isFile && target.length() == 0L"))
        assertEquals("會打開既有檔案的開法只在「自己的暫存檔」那一條", 1, Regex("""azuNewFileOutputStreamSync\(""").findAll(sdk30).count())
        assertTrue(single.indexOf("if (emptyTemp) {") in 0 until single.indexOf("azuNewFileOutputStreamSync(destination.path, source.path.getMimeType())"))
        // 抄完整份讀回來比，再看一次原檔沒被改過，才算抄好了；回傳抄的時候原檔的大小、修改時間和內容雜湊（刪原檔之前再比一次）
        assertTrue(single.contains("readBack = { getFileInputStreamSync(destination.path) },"))
        assertTrue(single.contains("if (getDoesFilePathExist(destination.path) && (original.length() to original.lastModified()) == before) copiedSha else null"))
        assertTrue(single.contains("return AzuRenameCopy.Copied(before.first, before.second, sha)"))
        assertTrue(single.contains("azuRemoveOwnPartial(source.path, destination.path, trace)"))
        // 「抄好就回 true、刪原檔交給呼叫的地方」的舊函式不能再出現在任何地方
        listOf("org/fossify/commons/extensions/Activity-sdk30.kt", "org/fossify/commons/extensions/Activity.kt",
            "org/fossify/commons/views/RenamePatternTab.kt", "org/fossify/commons/views/RenameSimpleTab.kt").forEach {
            assertFalse(it, src(it).contains("copySingleFileSdk30"))
        }
    }

    @Test
    fun renameByCopy_runsInTheBackground() {
        // azu27 第七輪（原則 7）：抄檔、整份讀回比對在背景做（原本在主執行緒抄）
        val act = src("org/fossify/commons/extensions/Activity.kt")
        val rename = act.substringAfter("private fun BaseSimpleActivity.azuRenameCasually(").substringBefore("\nprivate fun BaseSimpleActivity.azuRenameByCopy(")
        assertTrue(rename.contains("org.fossify.commons.helpers.ensureBackgroundThread {\n                        azuRenameByCopy(oldPath, newPath, fileUris) { ok ->\n                            runOnUiThread { callback?.invoke(ok, Android30RenameFormat.NONE) }"))
        assertFalse("抄檔不能留在授權回呼（主執行緒）裡", rename.contains("copySingleFileSdk30("))
        // 只有「兩步改名改不動、要用授權抄檔」那一處改成背景抄檔；函式裡另外三條路要原封不動
        // （這一輪改的時候曾經把中間整段換掉，舊測試只是碰巧抓到，這裡直接釘住）：
        // 1. 建不出暫存檔（Android 11 以上別的 App 的照片）：授權後用媒體庫改顯示名稱，不抄檔
        assertEquals(1, Regex(Regex.escape("contentResolver.update(fileUris.first(), values, null, null)")).findAll(rename).count())
        assertTrue(rename.contains("put(MediaStore.Images.Media.DISPLAY_NAME, newPath.getFilenameFromPath())"))
        assertTrue(rename.contains("callback?.invoke(false, Android30RenameFormat.CONTENT_RESOLVER)"))
        // 2. 兩步改名（原檔 → 暫存名 → 新名字）和它的紀錄
        assertTrue(rename.contains("val azuJournal = org.fossify.commons.helpers.AzuRenameJournal.begin(oldPath, tempFile.absolutePath, newPath)"))
        assertTrue(rename.contains("val oldToTempSucceeds = oldFile.renameTo(tempFile)"))
        assertTrue(rename.contains("val tempToNewSucceeds = oldToTempSucceeds && tempFile.renameTo(newFile)"))
        // 3. 暫存名搬不回原名時絕不刪
        val failed = rename.substringAfter("// Azu 相簿：原本這裡是 tempFile.delete() + newFile.delete()。", "")
        assertTrue(failed.contains("if (!tempFile.renameTo(oldFile)) {"))
        // 背景抄檔只有一處，而且在兩步改名失敗的那一段（批次交給外面的 SAF 那一行之後）
        assertEquals(1, Regex("""azuRenameByCopy\(""").findAll(rename).count())
        assertTrue(failed.indexOf("callback?.invoke(false, Android30RenameFormat.SAF)") in 0 until failed.indexOf("azuRenameByCopy("))
        val byCopy = act.substringAfter("private fun BaseSimpleActivity.azuRenameByCopy(").substringBefore("\nfun Activity.createTempFile(")
        // azu27 第八輪（Codex 第 3 項）：下面換成更嚴的。原本釘的是「抄好了（if (copyTempSuccess)／if (copySuccessful)）才叫
        // contentResolver.delete(sourceUri, null)」——只管先後，不管刪除前原檔有沒有被改、刪除有沒有成功、暫存名有沒有改成新名字。
        // 現在兩條路（只改大小寫、一般）都整段交給 azuRenameCopyThenDelete，呼叫端自己不刪原檔；行為在 AzuRenameCopyTest（假的磁碟直接跑）。
        assertEquals(2, Regex("""azuRenameCopyThenDelete\(""").findAll(byCopy).count())
        assertFalse("呼叫端不能自己刪原檔", byCopy.contains("contentResolver.delete("))
        // 改好了（DONE）才更新媒體庫、回報成功；其他結果一律回報沒成功
        val finish = byCopy.substringAfter("fun finish(result: org.fossify.commons.helpers.AzuRenameCopy.Result) {").substringBefore("\n        }\n")
        assertTrue(finish.indexOf("if (result == org.fossify.commons.helpers.AzuRenameCopy.Result.DONE) {") in 0 until finish.indexOf("updateInMediaStore(oldPath, newPath)"))
        assertTrue(finish.indexOf("updateInMediaStore(oldPath, newPath)") in 0 until finish.indexOf("scanPathsRecursively(arrayListOf(newPath)) { done(true) }"))
        assertTrue(finish.indexOf("} else {") in 0 until finish.indexOf("done(false)"))
        assertEquals("回報成功只有這一處", 1, Regex("""done\(true\)""").findAll(byCopy).count())
        listOf("org/fossify/commons/views/RenamePatternTab.kt", "org/fossify/commons/views/RenameSimpleTab.kt").forEach { rel ->
            val tab = src(rel).substringAfter("private fun renameAllFiles(")
            // 這一行多了一句（記每一張的結果）；背景執行這件事沒變
            assertTrue(rel, tab.contains("if (success) ensureBackgroundThread {\n                // azu27 第八輪（Codex 第 3 項）：改用複製的每一張的結果；沒改成的最後照實際情況合成一句提示\n                val copyResults = ArrayList<AzuRenameCopy.Result>()\n                try {\n                    uris.forEachIndexed { index, uri ->"))
            assertFalse("$rel 不能自己刪原檔", tab.contains("contentResolver.delete("))
            val saf = tab.substringAfter("Android30RenameFormat.SAF -> {").substringBefore("Android30RenameFormat.CONTENT_RESOLVER -> {")
            assertTrue(rel, saf.contains("val result = activity.azuRenameCopyThenDelete(sourceFile, destinationFile, uri)\n                                copyResults.add(result)\n                                if (result == AzuRenameCopy.Result.DONE) {"))
            // 改好了才更新媒體庫、才通知改名（標籤、收藏跟著搬）
            val done = saf.substringAfter("if (result == AzuRenameCopy.Result.DONE) {")
            assertTrue(rel, done.contains("activity.updateInMediaStore(path, newPath)"))
            assertTrue(rel, done.contains("AzuRenameHooks.renamed(context, path, newPath)"))
            assertFalse(rel, saf.substringBefore("if (result == AzuRenameCopy.Result.DONE) {").contains("AzuRenameHooks.renamed("))
        }
    }
}
