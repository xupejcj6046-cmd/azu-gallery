package org.fossify.gallery.azu

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Azu 相簿：用圖片上的字搜尋——App 關著的時候，系統排程在「充電中」叫起來讀字（AzuOcr.scheduleJob）。
 * 一次最多跑約 9 分鐘（系統上限 10 分鐘），讀不完就請系統下次充電時再叫。
 * 系統要停（拔掉充電線、時間到）時會呼叫 onStopJob，讀完手上那張就停下、已經讀好的都存起來了。
 */
class AzuOcrJob : JobService() {
    @Volatile
    private var stop: AtomicBoolean? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (!AzuOcr.isEnabled(this)) return false
        val flag = AtomicBoolean(false)
        stop = flag
        Thread {
            var done = false
            try {
                done = AzuOcr.runForJob(applicationContext, SystemClock.elapsedRealtime() + AzuOcr.JOB_BUDGET_MS, flag)
            } catch (ignored: Throwable) {
            } finally {
                // 被系統叫停的話，系統會自己再排（onStopJob 回傳 true），這裡不要再報一次
                if (!flag.get()) jobFinished(params, !done && AzuOcr.isEnabled(applicationContext))
            }
        }.apply {
            name = "AzuOcrJob"
            priority = Thread.MIN_PRIORITY
            start()
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stop?.set(true)
        return AzuOcr.isEnabled(this)
    }
}
