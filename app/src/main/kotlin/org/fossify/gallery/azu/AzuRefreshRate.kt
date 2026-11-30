package org.fossify.gallery.azu

import android.app.Activity
import android.os.Build
import android.view.Display

/**
 * Azu 相簿：讓畫面用手機螢幕最高的更新率（90／120／144 Hz）。
 * 很多手機的螢幕有高更新率，但系統只對「有要求」或在白名單裡的 App 開，其他的固定跑 60 Hz，
 * 捲動、翻頁看起來就比較不順。這裡在每個畫面回到前景時，跟系統要求「同樣解析度裡更新率最高」的那個顯示模式。
 * - 只有一種更新率的螢幕（多數舊手機、模擬器）什麼都不做。
 * - 系統還是可以因為省電模式、溫度等原因不給；這只是提出要求。
 * - 設定可以關（關掉就交回給系統決定）。
 * - 影片播放畫面不套用：播放器會照影片的格數跟系統協調，硬要最高更新率反而可能不順。
 */
object AzuRefreshRate {
    fun apply(activity: Activity) {
        try {
            val window = activity.window ?: return
            val wanted = if (AzuPrefs.highRefreshRate(activity)) bestModeId(activity) else 0
            val attrs = window.attributes
            if (attrs.preferredDisplayModeId != wanted) {
                attrs.preferredDisplayModeId = wanted
                window.attributes = attrs
            }
        } catch (ignored: Exception) {
        }
    }

    /** 同樣解析度裡更新率最高的顯示模式；只有一種就回傳 0（不指定） */
    private fun bestModeId(activity: Activity): Int {
        val display: Display = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.display
        } else {
            @Suppress("DEPRECATION")
            activity.windowManager.defaultDisplay
        }) ?: return 0
        val current = display.mode
        val sameSize = display.supportedModes.filter {
            it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight
        }
        if (sameSize.size <= 1) return 0
        return sameSize.maxByOrNull { it.refreshRate }?.modeId ?: 0
    }

    /** 給紀錄、測試看的：這支手機螢幕支援哪些更新率 */
    fun describe(activity: Activity): String = try {
        val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) activity.display else {
            @Suppress("DEPRECATION")
            activity.windowManager.defaultDisplay
        }
        display?.supportedModes?.joinToString { "${it.physicalWidth}x${it.physicalHeight}@${it.refreshRate.toInt()}" }.orEmpty()
    } catch (e: Exception) {
        ""
    }
}
