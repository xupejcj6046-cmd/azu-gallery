package org.fossify.gallery.azu

import android.app.Activity
import android.widget.Toast
import org.fossify.gallery.R
import java.io.File

/**
 * azu27 第六輪（原則 2；Codex 第 1、3 項，Claude 必修 1）：結算「丟回收桶結果不明」的那幾份。
 *
 * 什麼時候做：回到畫面（onResume）而且沒有排隊中、進行中的系統確認（[org.fossify.commons.helpers.AzuSystemAsk.isIdle]）。
 * 畫面在前面就表示這個畫面上沒有系統確認框開著；系統確認的結果一定在畫面回來之前送到。
 *
 * 結算哪些：別的行程留下來的（App 被砍掉、手機重開：那次的流程已經不在了），和這個行程裡已經確定「結果不明」的。
 * 這個行程裡還在等刪原檔的（正在抄、在排隊等系統確認）不碰。
 *
 * 怎麼結算（絕不刪任何一份，寧可多一份也不能少一份）：
 * - 原檔不在了：回收桶那份就是正常的回收桶項目（拿掉處理中紀錄，之後可以還原、清空）。
 * - 原檔還在：兩份都留，回收桶那份是重複的，告訴使用者（要不要刪那份由使用者自己決定）。
 * - 回收桶那份不見了：沒有要保護的東西，拿掉紀錄。
 */
object AzuTrashReconcile {
    class Done(val duplicates: List<AzuTrashJournal.Entry>, val settled: List<AzuTrashJournal.Entry>)

    /** 這次可以結算的紀錄：別的行程的，或這個行程裡結果不明的 */
    fun pick(entries: List<AzuTrashJournal.Entry>, token: String): List<AzuTrashJournal.Entry> =
        entries.filter { it.token != token || it.state == AzuTrashJournal.State.UNKNOWN }

    /**
     * 照實際檔案狀態結算 [pick] 出來的紀錄（每一筆在 [inLock] 裡看、拿掉紀錄）。
     * [sourceExists]／[trashExists] 檔案現在在不在；[remove] 拿掉紀錄。回傳哪些是重複的（原檔還在）。
     */
    fun settle(
        entries: List<AzuTrashJournal.Entry>,
        inLock: (() -> Unit) -> Unit,
        sourceExists: (String) -> Boolean,
        trashExists: (String) -> Boolean,
        remove: (AzuTrashJournal.Entry) -> Unit,
    ): Done {
        val duplicates = ArrayList<AzuTrashJournal.Entry>()
        val settled = ArrayList<AzuTrashJournal.Entry>()
        entries.forEach { e ->
            inLock {
                val trash = try {
                    trashExists(e.trash)
                } catch (ex: Exception) {
                    return@inLock // 看不出來：紀錄留著，下次再看
                }
                val source = try {
                    sourceExists(e.source)
                } catch (ex: Exception) {
                    return@inLock
                }
                if (trash && source) duplicates.add(e)
                remove(e)
                settled.add(e)
            }
        }
        return Done(duplicates, settled)
    }

    @Volatile
    private var running = false

    /** 畫面 onResume 叫（主執行緒）；沒有要結算的什麼都不做（不開執行緒） */
    fun onResume(activity: Activity, sourceExists: (String) -> Boolean) {
        if (running || !org.fossify.commons.helpers.AzuSystemAsk.isIdle()) return
        val candidates = pick(AzuTrashJournal.all(), AzuSafeWrite.processToken)
        if (candidates.isEmpty()) return
        running = true
        val app = activity.applicationContext
        Thread {
            try {
                val done = settle(
                    candidates,
                    inLock = { block -> AzuTrashLock.withLock(block) },
                    sourceExists = sourceExists,
                    trashExists = { File(it).exists() },
                    remove = { AzuTrashLock.clearPending(it.op) },
                )
                if (done.duplicates.isNotEmpty()) {
                    activity.runOnUiThread {
                        Toast.makeText(app, app.getString(R.string.azu_bin_unsure_settled, done.duplicates.size), Toast.LENGTH_LONG).show()
                    }
                }
            } catch (ignored: Exception) {
            } finally {
                running = false
            }
        }.start()
    }
}
