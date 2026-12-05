package org.fossify.gallery.azu

import android.app.Activity
import android.content.Context
import android.widget.LinearLayout
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.views.MyAppCompatCheckbox
import org.fossify.commons.views.MyTextView
import org.fossify.gallery.R
import org.fossify.commons.extensions.getFilenameFromPath
import org.fossify.commons.extensions.getParentPath
import org.fossify.commons.extensions.getPicturesDirectoryPath
import org.fossify.commons.extensions.isInDownloadDir
import org.fossify.commons.extensions.isRestrictedWithSAFSdk30
import java.io.File

/**
 * Azu 相簿：編輯器「速改」用的小工具。
 * - 「傳送」不跳另存對話框，直接用對話框本來會填的資料夾和檔名（檔名_1、_2…）
 * - 記住上次用的工具（只存在這台手機的 App 資料裡，不跟著「匯出設定」走）
 */
object AzuQuickEdit {
    internal const val FILE = "azu_editor"
    private const val LAST_ACTION = "last_action"
    private const val LAST_DRAW_TOOL = "last_draw_tool"
    internal const val TOOL_OFF_HINT_OFF = "tool_off_hint_off"

    /** 跟另存對話框一樣的預設位置：受限資料夾改放「圖片」，檔名加 _1、_2… 找一個還沒用過的 */
    fun copyPath(context: Context, path: String, append: Boolean): String {
        val parent = path.getParentPath().let {
            if (context.isRestrictedWithSAFSdk30(it) && !context.isInDownloadDir(it)) context.getPicturesDirectoryPath(it) else it
        }.trimEnd('/')
        val fullName = path.getFilenameFromPath()
        val dot = fullName.lastIndexOf('.')
        val name = if (dot > 0) fullName.substring(0, dot) else fullName
        val ext = if (dot > 0) fullName.substring(dot) else ""
        if (!append && !File(parent, fullName).exists()) return "$parent/$fullName"
        var n = 1
        while (n < 1000 && File(parent, "${name}_$n$ext").exists()) n++
        return "$parent/${name}_$n$ext"
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** 上次打開的工具（濾鏡、裁切、畫圖、調整、拉直）；沒記過是 0 */
    fun lastAction(context: Context) = prefs(context).getInt(LAST_ACTION, 0)

    fun setLastAction(context: Context, action: Int) {
        if (action != 0 && action != lastAction(context)) prefs(context).edit().putInt(LAST_ACTION, action).apply()
    }

    /** 上次用的畫圖工具（手繪、文字…），記的是名字；認不得就回傳 null */
    fun lastDrawTool(context: Context): AzuMarkupView.Tool? {
        val name = prefs(context).getString(LAST_DRAW_TOOL, null) ?: return null
        return AzuMarkupView.Tool.values().firstOrNull { it.name == name }
    }

    fun setLastDrawTool(context: Context, tool: AzuMarkupView.Tool) {
        prefs(context).edit().putString(LAST_DRAW_TOOL, tool.name).apply()
    }

    /**
     * 第一次把畫圖工具關掉時說明關掉之後怎麼操作。
     * 原本是 toast，實機上會蓋住底下的編輯按鈕（12/05 使用者回報），改成對話框；
     * 勾「下次不再提醒」就永遠不再跳，沒勾的話下次進編輯器第一次關工具還會再跳一次
     */
    fun showToolOffHintIfNeeded(activity: Activity) {
        if (prefs(activity).getBoolean(TOOL_OFF_HINT_OFF, false)) return
        if (activity.isFinishing || activity.isDestroyed) return
        val pad = (20 * activity.resources.displayMetrics.density).toInt()
        val box = MyAppCompatCheckbox(activity).apply { text = activity.getString(R.string.azu_tool_off_hint_never) }
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(MyTextView(activity).apply {
                text = activity.getString(R.string.azu_tool_off_hint)
                textSize = 16f
                setPadding(0, 0, 0, pad / 2)
            })
            addView(box)
        }
        activity.getAlertDialogBuilder()
            .setPositiveButton(R.string.azu_got_it, null)
            .setOnDismissListener {
                if (box.isChecked) prefs(activity).edit().putBoolean(TOOL_OFF_HINT_OFF, true).apply()
            }
            .apply { activity.setupDialogStuff(column, this, R.string.azu_tool_off_hint_title) }
    }
}
