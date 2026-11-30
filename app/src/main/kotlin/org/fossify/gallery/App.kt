package org.fossify.gallery

import com.github.ajalt.reprint.core.Reprint
import com.squareup.picasso.Downloader
import com.squareup.picasso.Picasso
import okhttp3.Request
import okhttp3.Response
import org.fossify.commons.FossifyApp

class App : FossifyApp() {

    override val isAppLockFeatureAvailable = true

    override fun onCreate() {
        super.onCreate()
        org.fossify.gallery.azu.AzuReport.installCrashRecorder(this) // Azu 相簿：閃退時把錯誤訊息存下來（給「回報問題」用，不連網）
        Reprint.initialize(this)
        org.fossify.gallery.azu.AzuUpdates.installAboutHooks()
        // Azu 相簿：整理編輯時保留的原圖紀錄（背景）
        org.fossify.gallery.azu.AzuOriginals.cleanupInBackground(this)
        org.fossify.gallery.azu.AzuTempFiles.cleanupInBackground(this)
        Picasso.setSingletonInstance(Picasso.Builder(this).downloader(object : Downloader {
            override fun load(request: Request) = Response.Builder().build()

            override fun shutdown() {}
        }).build())
    }
}
