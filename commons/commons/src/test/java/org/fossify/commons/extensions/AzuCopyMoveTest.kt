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
        val send = protectedDel.substringAfter("activity.azuDeleteSDK30Uris(emptyList(), beforeSend = {").substringBefore("}) { _ ->")
        assertTrue(send.indexOf("items.filter { stillSame(it.second) }") in 0 until send.indexOf("getUrisPathsFromFileDirItems(verified).second"))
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
        assertTrue(delSource.indexOf("if (!stillSame(copied)) {") in 0 until delSource.indexOf("AzuSourceDelete.first("))
        assertTrue(delSource.contains("AzuSourceDelete.Way.DELETED -> activity.deleteFromMediaStore(path)"))
        assertTrue(delSource.contains("AzuSourceDelete.Way.ASK_SYSTEM -> mFileDirItemsToDelete.add(source to copied)"))
        assertTrue(delSource.contains("activity.deleteFileBg(source, isDeletingMultipleFiles = false) { done.countDown() }"))
        assertTrue(delSource.indexOf("done.await(DELETE_WAIT_SECONDS, TimeUnit.SECONDS)") > delSource.indexOf("activity.deleteFileBg("))
        // 等完才看原檔還在不在：刪掉了才清媒體庫紀錄（刪失敗的原檔要留在相簿裡）
        assertTrue(delSource.indexOf("if (!activity.getDoesFilePathExist(path)) activity.deleteFromMediaStore(path)") > delSource.indexOf("done.await("))
        assertEquals(2, Regex("""deleteFromMediaStore\(""").findAll(delSource).count())
        // 抄好、核對好才記結果，刪原檔在記完之後（刪不掉的結算時當複製）
        val copyFile = task.substringAfter("private fun copyFile(").substringBefore("private fun updateLastModifiedValues(")
        assertTrue(copyFile.indexOf("mResults.add(source.path to destination.path)") in 0 until copyFile.indexOf("deleteSourceFile(source, "))
        // azu27 第六輪（Codex 第 18 項）：搬不成時，目的檔要嘛跟原檔逐位元組一樣（兩份都留、當複製），要嘛刪掉這次建的那份
        val caught = copyFile.substringAfter("} catch (e: Exception) {").substringBefore("\n        if (!copyOnly) {")
        assertTrue(caught.contains("if (copied && !copyOnly && azuSameNow(source.path, destination.path)) {"))
        assertTrue(caught.contains("if (created && !azuRemovePartial(destination.path)) mPartialLeft.add(destination.name)"))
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
}
