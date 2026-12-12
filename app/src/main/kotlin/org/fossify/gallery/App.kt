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
        // Azu 相簿：改名改到一半被關掉的檔案（停在 temp… 暫時檔名）修好，做了什麼記在 azu_rename_recovery.log。
        // 紀錄裡有檔名，放在不會被系統雲端備份帶走的地方
        org.fossify.commons.helpers.AzuRenameJournal.init(noBackupFilesDir)
        org.fossify.commons.helpers.ensureBackgroundThread {
            val actions = try {
                org.fossify.commons.helpers.AzuRenameJournal.recover()
            } catch (e: Exception) {
                emptyList()
            }
            val rescan = ArrayList<String>()
            actions.forEach { a ->
                val finalPath = a.finalPath
                if (a.done == org.fossify.commons.helpers.AzuRenameJournal.Done.FINISHED && finalPath != null) {
                    // 原本要改成新名字：標籤、我的最愛、資料庫的路徑跟著換
                    updateDBMediaPath(a.oldPath, finalPath)
                    rescan.add(a.oldPath)
                }
                a.finalPath?.let { rescan.add(it) }
            }
            if (rescan.isNotEmpty()) android.media.MediaScannerConnection.scanFile(this, rescan.toTypedArray(), null, null)
        }
        Picasso.setSingletonInstance(Picasso.Builder(this).downloader(object : Downloader {
            override fun load(request: Request) = Response.Builder().build()

            override fun shutdown() {}
        }).build())
    }
}
