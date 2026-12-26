package org.fossify.gallery

import com.github.ajalt.reprint.core.Reprint
import com.squareup.picasso.Downloader
import com.squareup.picasso.Picasso
import okhttp3.Request
import okhttp3.Response
import org.fossify.commons.FossifyApp
import org.fossify.gallery.extensions.config
import org.fossify.gallery.extensions.updateDBMediaPath

class App : FossifyApp() {

    override val isAppLockFeatureAvailable = true

    override fun onCreate() {
        super.onCreate()
        org.fossify.gallery.azu.AzuReport.installCrashRecorder(this) // Azu 相簿：閃退時把錯誤訊息存下來（給「回報問題」用，不連網）
        Reprint.initialize(this)
        org.fossify.gallery.azu.AzuThumbKeys.init(this) // Azu 相簿：互換名字後要重做的縮圖（平常是空的）
        org.fossify.gallery.azu.AzuUpdates.installAboutHooks()
        // Azu 相簿：批量改名的「標籤」欄位用 App 存的標籤
        org.fossify.commons.helpers.AzuRenameHooks.tagsOf = { ctx, path -> org.fossify.gallery.azu.AzuTags.tagsOf(ctx, path) }
        // 批量改名每改好一個檔：標籤、我的最愛、資料庫的路徑跟著換（以前只有單檔改名會換）
        org.fossify.commons.helpers.AzuRenameHooks.onRenamed = { ctx, oldPath, newPath ->
            val appContext = ctx.applicationContext
            org.fossify.commons.helpers.ensureBackgroundThread { appContext.updateDBMediaPath(oldPath, newPath) }
        }
        // Azu 相簿：看圖頁下排的「標籤」鈕是 12/05 加的，舊使用者也打開一次（之後可以在「管理下排按鈕」關掉）
        getSharedPreferences("azu_settings", MODE_PRIVATE).let { prefs ->
            if (!prefs.getBoolean("tags_bottom_added", false)) {
                config.visibleBottomActions = config.visibleBottomActions or org.fossify.gallery.helpers.BOTTOM_ACTION_AZU_TAGS
                prefs.edit().putBoolean("tags_bottom_added", true).apply()
            }
        }
        // Azu 相簿：硬規則「絕對不能破壞照片原日期」——複製、搬移、改名、旋轉、還原一律保留原本的檔案日期（設定裡的開關已拿掉）
        config.keepLastModified = true
        // Azu 相簿：整理編輯時保留的原圖紀錄（背景）
        org.fossify.gallery.azu.AzuOriginals.cleanupInBackground(this)
        org.fossify.gallery.azu.AzuTempFiles.cleanupInBackground(this)
        // azu27 第七輪（原則 1、2）：丟回收桶送出的系統刪除確認，照編號記在檔案裡——
        // 還掛著的編號不給新的系統確認用；那個編號晚到的結果進來，才知道那個請求真的結束了、可以照實際狀態結算。
        // 另外記著每個畫面在哪個工作裡（之後才看得出「那個工作裡還有沒有系統畫面」）。要在任何畫面建立之前接好
        org.fossify.gallery.azu.AzuTaskWatch.register(this)
        org.fossify.commons.helpers.AzuSystemAsk.reserved = { org.fossify.gallery.azu.AzuTrashJournal.reservedRequest(it) }
        org.fossify.commons.helpers.AzuSystemAsk.onLate = { id, answer -> org.fossify.gallery.azu.AzuTrashReconcile.lateResult(this, id, answer) }
        // azu27 第八輪（Codex 第 20、21 項）：刪除確認以外的系統畫面（寫入授權、資料夾授權）晚到的結果——送出它的畫面被系統重建（轉螢幕）、
        // 或 App 被系統收掉之後才回來的。原本要接著做的事已經不會做了：使用者按了允許的話跟他說一聲，請他再做一次
        org.fossify.commons.helpers.AzuSystemAsk.onLateOther = { screen, answer -> org.fossify.gallery.azu.AzuLateAsk.tell(this, screen, answer) }
        // Azu 相簿：改名改到一半被關掉的檔案（停在 temp… 暫時檔名）修好，做了什麼記在 azu_rename_recovery.log。
        // 紀錄裡有檔名，放在不會被系統雲端備份帶走的地方
        org.fossify.commons.helpers.AzuRenameJournal.init(noBackupFilesDir)
        org.fossify.commons.helpers.ensureBackgroundThread {
            var recovered = false
            try {
                val actions = org.fossify.commons.helpers.AzuRenameJournal.recover()
                val rescan = ArrayList<String>()
                actions.forEach { a ->
                    val finalPath = a.finalPath
                    if (a.done == org.fossify.commons.helpers.AzuRenameJournal.Done.FINISHED && finalPath != null) {
                        // 原本要改成新名字：標籤、我的最愛、資料庫的路徑跟著換。
                        // 批次改名互換名字的那一步，紀錄已經跟到暫時名了（原名現在是另一張的紀錄），要從暫時名搬
                        updateDBMediaPath(if (a.swap) a.tempPath else a.oldPath, finalPath)
                        rescan.add(if (a.swap) a.tempPath else a.oldPath)
                    } else if (a.swap && a.done == org.fossify.commons.helpers.AzuRenameJournal.Done.REVERTED) {
                        // 互換名字只做了第一步就被砍：檔案改回原名，紀錄也從暫時名搬回來
                        updateDBMediaPath(a.tempPath, a.oldPath)
                        rescan.add(a.tempPath)
                    }
                    a.finalPath?.let { rescan.add(it) }
                }
                // Azu 相簿（12/25）：掃描前後保留媒體庫的拍攝時間（見 AzuTakenKeep）
                if (rescan.isNotEmpty()) org.fossify.commons.helpers.AzuTakenKeep.scanFiles(this, rescan.toList())
                recovered = true
            } catch (e: Exception) {
                android.util.Log.w("AzuRename", "rename recovery failed", e)
            } finally {
                // 資料庫路徑也跟上了，「檔案不見就刪紀錄」的清理才可以跑（見 AzuRecoveryGate）；修復出錯就這次都不清
                if (recovered) org.fossify.gallery.azu.AzuRecoveryGate.renameRecovery.open()
                else org.fossify.gallery.azu.AzuRecoveryGate.renameRecovery.fail()
            }
        }
        Picasso.setSingletonInstance(Picasso.Builder(this).downloader(object : Downloader {
            override fun load(request: Request) = Response.Builder().build()

            override fun shutdown() {}
        }).build())
    }
}
