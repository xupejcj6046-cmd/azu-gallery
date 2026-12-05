package org.fossify.gallery.azu

import android.content.Context

/**
 * Azu 相簿：勾過「下次不再提醒」的操作提示，設定裡「重新顯示操作提示」可以全部找回來
 * （試用1205-4 問題 7：勾了之後沒有地方改回來）。
 * 之後新加「不再提醒」的提示，鍵也要加進 NEVER_AGAIN。
 */
object AzuHints {
    /** [偏好檔名, 鍵]：值是 true 代表使用者勾了「不再提醒」 */
    val NEVER_AGAIN: List<Pair<String, String>> = listOf(
        AzuQuickEdit.FILE to AzuQuickEdit.TOOL_OFF_HINT_OFF,   // 編輯器：畫圖工具已關
    )

    /** 依偏好檔分組，一個檔只寫一次（不碰 Android，給單元測試用） */
    fun keysByFile(): Map<String, List<String>> = NEVER_AGAIN.groupBy({ it.first }, { it.second })

    fun resetAll(context: Context) {
        val app = context.applicationContext
        keysByFile().forEach { (file, keys) ->
            val editor = app.getSharedPreferences(file, Context.MODE_PRIVATE).edit()
            keys.forEach { editor.remove(it) }
            editor.apply()
        }
    }
}
