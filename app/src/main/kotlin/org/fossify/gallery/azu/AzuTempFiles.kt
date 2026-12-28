package org.fossify.gallery.azu

import android.content.Context
import org.fossify.gallery.R
import org.fossify.gallery.extensions.azuDirectFailMessage
import org.fossify.gallery.helpers.TEMP_FOLDER_NAME
import java.io.File

/**
 * Azu 相簿：開 App 時清掉殘留的暫存檔，免得 App 佔的空間越來越大。
 * 這些檔案正常用完就會清，但 App 被系統中途關掉時會留下來：
 * - 編輯器「上一步」用的暫存圖（每一步一整張圖，大照片一步就十幾 MB）：全部清掉。
 *   App 剛啟動時不會有編輯到一半的畫面；就算系統幫忙還原編輯畫面，它一開始也會自己清一次重來。
 * - 編輯後「分享」做出來的圖、分享時去掉位置的複本、動態相片抽出來的影片、
 *   上傳圖床時去位置的複本（azu24，正常傳完就刪；一個檔最多傳 50 分鐘）：放超過一天的清掉
 *   （太早清的話，收檔案的那個 App 可能還沒讀完）。
 * - 看 zip／rar／7z 漫畫檔時解出來的圖：超過 7 天沒打開的清掉，總量超過約 1.5 GB 時從最久沒看的開始清。
 * 縮圖快取不動（那個有上限，而且清掉之後相簿會變慢）。
 */
object AzuTempFiles {
    private const val DAY_MS = 24L * 60 * 60 * 1000

    /** 編輯器把要存的圖先編碼好放的暫存資料夾（cacheDir 底下）。直接寫的處理中紀錄會指著裡面的檔，見 [cleanupCache] */
    const val ENCODE_DIR = "azu_encode"

    /** 放超過一天就清的暫存資料夾（cacheDir 底下） */
    internal val DAY_OLD_DIRS = listOf(TEMP_FOLDER_NAME, "azu_share", "azu_motion", "azu_upload", ENCODE_DIR)

    /**
     * [DAY_OLD_DIRS] 裡會放直接寫「這次要寫的內容」的（azu27 第十一輪，Codex 抽查 A5）：只有編輯器的編碼暫存。
     * 其他幾個（編輯後分享的圖、分享去位置的複本、動態相片抽出來的影片、上傳圖床的複本）從來不會被直接寫的紀錄指到
     */
    internal val WRITE_DIRS = setOf(ENCODE_DIR)

    /**
     * 清暫存區 [cache]（開 App 時、救回做完之後叫）。
     * azu27 第九輪（Codex 抽查第 1 項）：[DAY_OLD_DIRS] 原本放超過一天的一律整個刪，沒問直接寫的處理中紀錄還要不要用（[AzuDirectJournal.uses]）。
     * 編輯器存檔寫到一半被砍掉時，紀錄的「這次要寫的內容」就是指著 [ENCODE_DIR] 裡那個檔：那次匯不出去、隔天才再開 App，
     * 它就被清掉，使用者那次編輯的結果就沒了。現在紀錄還要用的檔不清（紀錄資料夾列不出來時一律當成還要用）；
     * 資料夾裡還有不能清的檔，那個資料夾就留著
     */
    internal fun cleanupCache(cache: File, now: Long = System.currentTimeMillis()) {
        File(cache, "azu_edit_chain").deleteRecursively()
        // 只能直接寫目標檔時先寫好的暫存檔（見 AzuSafeWrite.stageDirect）：正常抄完就刪，被砍掉才會留下
        AzuSafeWrite.cleanupDirectStage(File(cache, AzuSafeWrite.DIRECT_STAGE_DIR), now)
        for (name in DAY_OLD_DIRS) {
            // azu27 第十一輪（Codex 抽查 A5）：還有讀不懂的紀錄沒處理完、或紀錄沒讀全的期間，原本這五個資料夾全部不清。
            // 那種狀態可能拖很久（另存一直存不出去、紀錄一直讀不出來），分享、上傳留下的複本就越積越多。
            // 會被直接寫的紀錄指到的只有 [WRITE_DIRS]：只有它們照舊「不確定就不清」；其他幾個只避開讀得懂的紀錄點名的檔
            val mayHoldWrites = name in WRITE_DIRS
            File(cache, name).listFiles()?.forEach { entry ->
                if (now - entry.lastModified() > DAY_MS) removeUnlessInUse(entry, mayHoldWrites)
            }
        }
    }

    /**
     * 刪掉 [f]（資料夾連裡面一起）；直接寫的處理中紀錄還要用的檔不刪。回傳有沒有整個刪掉。
     * [mayHoldWrites]：這個資料夾會放直接寫的內容——問 [AzuDirectJournal.uses]（還有讀不懂的紀錄、紀錄沒讀全時一律當成還要用）；
     * 不會放的只問 [AzuDirectJournal.named]（讀得懂的紀錄有沒有點名它）
     */
    private fun removeUnlessInUse(f: File, mayHoldWrites: Boolean): Boolean {
        if (f.isDirectory) {
            val children = f.listFiles() ?: return false
            var all = true
            children.forEach { if (!removeUnlessInUse(it, mayHoldWrites)) all = false }
            return all && f.delete()
        }
        val inUse = if (mayHoldWrites) AzuDirectJournal.uses(f) else AzuDirectJournal.named(f)
        return !inUse && f.delete()
    }

    /**
     * 開 App 救回的結果寫成給使用者看的話，一項一行（azu27 第七輪，Codex 第 30 項：匯不出去還在等的、
     * 跟當初存的對不上的、找不到的、修改時間／拍攝日期沒保住的都要說，原本只說放回幾張、匯出幾張）
     */
    private fun recoverNotice(app: Context, done: AzuDirectRecover.Done): String {
        val to = done.exportedTo ?: AzuRescueExport.shownPath
        return AzuDirectRecover.tell(done).joinToString("\n") { line ->
            when (line.tell) {
                AzuDirectRecover.Tell.RESTORED -> app.getString(R.string.azu_direct_recovered_restored, line.count)
                AzuDirectRecover.Tell.RESTORED_NO_TIME -> app.getString(R.string.azu_direct_recovered_restored_no_time, line.count)
                AzuDirectRecover.Tell.EXPORTED -> app.getString(R.string.azu_direct_recovered_exported, line.count, to)
                AzuDirectRecover.Tell.EDITED -> app.getString(R.string.azu_direct_recovered_edited, line.count)
                AzuDirectRecover.Tell.DAMAGED -> app.getString(R.string.azu_direct_recovered_damaged, line.count, to)
                AzuDirectRecover.Tell.EDITED_DAMAGED -> app.getString(R.string.azu_direct_recovered_edited_damaged, line.count, to)
                AzuDirectRecover.Tell.LOST -> app.getString(R.string.azu_direct_recovered_lost, done.lost.joinToString("、"))
                AzuDirectRecover.Tell.WAITING -> app.getString(R.string.azu_direct_recovered_waiting, line.count, AzuRescueExport.shownPath)
                AzuDirectRecover.Tell.EDITED_WAITING -> app.getString(R.string.azu_direct_recovered_edited_waiting, line.count, AzuRescueExport.shownPath)
                AzuDirectRecover.Tell.TIME -> app.getString(R.string.azu_direct_recovered_time, line.count)
                AzuDirectRecover.Tell.EXPORT_TIME -> app.getString(R.string.azu_direct_export_time_lost, line.count)
                AzuDirectRecover.Tell.EXPORT_TAKEN -> app.getString(R.string.azu_direct_export_taken_differs, line.count)
                AzuDirectRecover.Tell.MEDIA_CHANGED -> app.getString(R.string.azu_direct_media_changed, line.count, done.mediaChanged.firstOrNull() ?: "")
            }
        }
    }

    fun cleanupInBackground(context: Context) {
        AzuSafeWrite.init(context.applicationContext.filesDir, context.applicationContext.noBackupFilesDir)
        // azu27 第六輪（原則 2）：丟回收桶「處理中」的紀錄（幾個小檔，啟動時讀進來；回收桶那幾份馬上受保護）
        // azu27 第七輪（原則 1；Codex 第 21 項）：帶回收桶資料夾（紀錄裡的路徑要在它裡面）、這次開機的次數
        // （上一次開機留下的系統刪除請求一定已經結束了；讀不懂的紀錄也要確定是上一次開機的才移到旁邊）
        // azu27 第八輪（Codex 第 6 項、Claude 小 6）：這裡出任何錯（資料夾拿不到、列不出檔案…）都算「紀錄讀不到」，
        // 整個回收桶先暫停——原本例外被吃掉之後當成「一筆紀錄都沒有」，處理中的那幾份就沒人保護了
        val a = context.applicationContext
        AzuTrashJournal.start({ File(a.noBackupFilesDir, "azu_trash_pending") }, { a.filesDir }, { AzuTrashWorld.bootCount(a) })
        // azu27 第六輪（原則 4）：直接寫進照片（打開就清空）的處理中紀錄；寫壞了放不回去時，寫入前的版本匯出到看得到的資料夾
        val app = context.applicationContext
        try {
            AzuDirectJournal.init(File(app.noBackupFilesDir, "azu_direct_pending"))
        } catch (ignored: Exception) {
        }
        AzuSafeWrite.exporter = { request -> AzuRescueExport.export(app, request) }
        // azu27 第七輪（Codex 第 30 項）：一定要讓使用者看到的通知存檔（還沒按確定的，下次開 App 再顯示）；
        // 寫壞了放不回去的當下，除了跳提示也用這個再說一次
        try {
            AzuNotice.init(File(app.noBackupFilesDir, "azu_notice.txt"))
        } catch (ignored: Exception) {
        }
        AzuSafeWrite.onRescued = { name, r -> AzuNotice.postImportant(name + "\n" + app.azuDirectFailMessage(r)) }
        // azu27 第七輪（Codex 第 17 項）：寫進既有檔那條（AzuSafeWrite.replace）現在也走直接寫的交易，處理中紀錄一樣要記
        // 寫入前媒體庫的拍攝時間（被砍掉、救回之後核對用）
        AzuSafeWrite.takenProbe = { path -> AzuDirectJournal.takenCode(org.fossify.commons.helpers.AzuTakenKeep.before(app, path)) }
        // azu27 第七輪（Codex 第 11 項）：有留原圖的照片，App 每寫一次就記「最後寫進去的是哪一份」，復原時拿來證明身分
        AzuSafeWrite.tracked = { path -> AzuOriginals.tracks(app, path) }
        AzuSafeWrite.onWritten = { path, before, wrote -> AzuOriginals.noteWritten(app, path, before, wrote) }
        // 記憶卡上「先寫好再換上」換到一半被砍掉的：照紀錄換好或放回原檔
        // azu27 第十八輪：這段現在不只開 App 時跑一次（下面的 recheck），兩次不可以同時做同一筆紀錄——一次一個，後到的重新列紀錄
        val recoverSafLock = Any()
        val recoverSafNow: () -> Unit = {
          synchronized(recoverSafLock) {
            // azu27 第八輪（Codex 第 17 項）：原本的位置後來有了別的檔——原檔和那次編輯的結果改成看得到的名字留著，要告訴使用者
            // azu27 第十一輪（Codex 抽查 A-1）：證明不了那次編輯的結果是完整的（沒換上）、或原檔已經不在了，
            // 那次編輯的結果改成看得到的名字留著——也要說
            // azu27 第十輪（Codex 抽查 A4、(b)）：不只重新掃描——換上新內容的補媒體庫的修改時間（原本的 + 1 秒），
            // 拍攝時間照紀錄裡記的對（新內容的、原檔的各一個）；舊紀錄沒記的照舊只掃描。跟直接寫救回之後的收尾走同一段。
            // azu27 第十一輪（Codex 抽查 A-4）：每一筆紀錄在它那張照片的操作鎖裡就收尾（settle）——
            // 原本全部紀錄做完、鎖都放掉之後才一起收，中間同一個路徑又被存進別張的話，舊的拍攝時間會登記到新的那一份上
            AzuSafeWrite.recoverSaf(
                app,
                // azu27 第十五輪（Codex 抽查第十四輪 B1）：收尾沒做完要讓救回知道（丟例外），紀錄才會留著、延後次數加一，下次再做
                settle = { items -> check(AzuDirectRecover.settleItems(app, items)) { "收尾沒做完" } },
                editedAside = { dir, target, edited, originalGone ->
                    val text = if (originalGone) R.string.azu_direct_saf_edited_only else R.string.azu_direct_saf_edited_aside
                    AzuNotice.postImportant(app.getString(text, target, edited, dir))
                },
            ) { dir, target, original, edited ->
                val text = app.getString(R.string.azu_direct_saf_set_aside, target, original, dir) +
                    if (edited != null) "\n" + app.getString(R.string.azu_direct_saf_set_aside_edited, edited) else ""
                AzuNotice.postImportant(text)
            }
          }
        }
        // azu27 第十八輪（Codex 抽查第十七輪 A、B1）：有照片因為上一次存檔還沒確認被擋下來（AzuSafeWrite.unconfirmed）時，在背景再跑一次
        // 上面的救回（原本只有開 App 跑一次：同一次開著期間等再久也不會放行）。一次只跑一個；擋著它的紀錄還太新就先等到救回肯碰它
        val rechecking = java.util.concurrent.atomic.AtomicBoolean(false)
        AzuSafeWrite.recheck = { wait ->
            if (rechecking.compareAndSet(false, true)) {
                Thread {
                    try {
                        if (wait > 0L) Thread.sleep(wait)
                        recoverSafNow()
                    } catch (ignored: Exception) {
                    } finally {
                        rechecking.set(false)
                    }
                }.start()
            }
        }
        val cache = app.cacheDir ?: return
        Thread {
            // azu27 第八輪（Claude 小 5）：直接寫的處理中紀錄有讀不懂的（已經改名留著，那次存檔有沒有存完沒辦法自動檢查）：
            // 告訴使用者一次——原本直接略過、什麼都不說
            try {
                val unreadable = AzuDirectJournal.takeUnreadable()
                if (unreadable > 0) AzuNotice.postImportant(app.getString(R.string.azu_direct_record_unreadable, unreadable, AzuRescueExport.shownPath))
            } catch (ignored: Exception) {
            }
            // 上次直接寫到一半被砍掉的：先照紀錄放回或匯出（要用暫存區的檔比對，所以在清暫存區之前做）
            try {
                val done = AzuDirectRecover.run(app)
                val text = recoverNotice(app, done)
                // azu27 第十三輪（Codex 抽查第十二輪 B (i)）：通知確實存進檔案之後，才把「媒體庫的日期不一樣了」那幾筆記成說過了
                if (text.isNotEmpty() && AzuNotice.postImportant(text)) AzuDirectRecover.told(done)
            } catch (ignored: Exception) {
            }
            // azu27 第十輪（Codex 抽查 A5）：直接寫的紀錄有讀不懂的——它指著的「那次要寫的內容」是哪一個檔沒有人知道。
            // 清暫存之前，把可能是的（App 暫存區、編輯器的編碼暫存、照片資料夾裡的暫存檔）另存到看得到的資料夾，存好才刪；
            // 全部處理完才收掉那筆紀錄、恢復平常的清理。還沒處理完的期間 AzuDirectJournal.uses 一律回答還要用，下面的清理都不會刪
            try {
                val swept = AzuBadRecords.sweep(
                    listOf(File(cache, AzuSafeWrite.DIRECT_STAGE_DIR), File(cache, ENCODE_DIR)),
                    File(app.filesDir, AzuSafeWrite.RESCUE_DIR),
                    AzuSafeWrite.leftoverTmps(),
                    export = { request -> AzuRescueExport.export(app, request) },
                )
                if (swept.exported > 0) {
                    AzuNotice.postImportant(app.getString(R.string.azu_direct_bad_exported, swept.exported, swept.to ?: AzuRescueExport.shownPath))
                }
            } catch (ignored: Exception) {
            }
            try {
                cleanupCache(cache)
            } catch (ignored: Exception) {
            }
            // 編輯存檔、旋轉、調整尺寸寫到一半被砍掉時，照片資料夾裡留下的隱藏暫存檔
            // 抄進原檔抄到一半被砍掉、這次補抄好的：換縮圖鍵（不然格子還是舊圖），請媒體庫重新量大小（修改時間已改回原本的）
            try {
                // azu27 第七輪（Codex 第 17 項）：舊版留下的「抄進原檔抄到一半」紀錄，證明不了照片還停在抄到一半的樣子就不碰它，
                // 那次編輯的結果另存出去，並告訴使用者
                val fixed = AzuSafeWrite.cleanupLeftovers(setAside = { name ->
                    AzuNotice.postImportant(app.getString(R.string.azu_old_save_set_aside, name, AzuRescueExport.shownPath))
                })
                if (fixed.isNotEmpty()) {
                    val app = context.applicationContext
                    fixed.forEach { AzuThumbKeys.contentChanged(it.path) }
                    val times = fixed.associate { it.path to it.mtime }
                    // 掃描前後保留媒體庫的拍攝時間（12/25，見 commons 的 AzuTakenKeep）
                    org.fossify.commons.helpers.AzuTakenKeep.scanFiles(app, fixed.map { it.path }) { path ->
                        // 檔案時間改不回去的（掃描會拿今天當修改時間），把媒體庫的日期改回原本的
                        times[path]?.let { AzuKeepDates.afterRescan(app, path, it) }
                    }
                }
            } catch (ignored: Exception) {
            }
            // 記憶卡上「先寫好再換上」換到一半被砍掉的：照紀錄換好或放回原檔（azu27 第十八輪：搬到上面的 recoverSafNow，被擋到時也會再跑）
            try {
                recoverSafNow()
            } catch (ignored: Exception) {
            }
            // 看漫畫壓縮檔時解出來的圖：沒解完的殘留、太久沒看的、佔太多的清掉
            AzuBookArchive.trim(context.applicationContext, keep = null, startup = true)
        }.start()
    }
}
