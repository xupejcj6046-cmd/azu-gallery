package org.fossify.gallery.azu

import android.content.Context
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.isPathOnOTG
import org.fossify.commons.extensions.isPathOnSD
import org.fossify.commons.helpers.FAVORITES
import org.fossify.gallery.R
import org.fossify.gallery.helpers.RECYCLE_BIN
import org.fossify.gallery.models.Directory

/**
 * Azu 相簿：資料夾清單分區（學 Aves 的相簿頁）。
 * - 不分區（預設，跟以前一樣）
 * - 照類型：釘選與特殊／相機與截圖／App 存的／其他
 * - 照儲存位置：釘選與特殊／手機／記憶卡／USB
 * 每區有標題，點標題可以收合。分區只改「怎麼排在畫面上」，不動任何檔案。
 * 拖曳排序、搜尋中、橫向捲動時不分區（DirectoryAdapter 會自己退回原本的一整排）。
 */
object AzuFolderSections {
    const val NONE = 0
    const val BY_TYPE = 1
    const val BY_STORAGE = 2

    private const val PREFS = "azu_settings"
    private const val MODE = "folder_sections"
    private const val COLLAPSED = "folder_sections_collapsed"

    /** 分區標題那一列 */
    data class Header(val key: String, val title: String, val count: Int, val collapsed: Boolean)

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun mode(context: Context) = prefs(context).getInt(MODE, NONE)

    private fun collapsed(context: Context): Set<String> = prefs(context).getStringSet(COLLAPSED, null).orEmpty()

    fun toggleCollapsed(context: Context, key: String) {
        val set = collapsed(context).toHashSet()
        if (!set.remove(key)) set.add(key)
        prefs(context).edit().putStringSet(COLLAPSED, set).apply()
    }

    /** 選分區方式的對話框（主畫面「⋮」→「資料夾分區」） */
    fun showChooser(activity: android.app.Activity, onChanged: () -> Unit) {
        val items = arrayOf(
            activity.getString(R.string.azu_sections_none),
            activity.getString(R.string.azu_sections_type),
            activity.getString(R.string.azu_sections_storage),
        )
        activity.getAlertDialogBuilder()
            .setTitle(R.string.azu_sections)
            .setSingleChoiceItems(items, mode(activity).coerceIn(NONE, BY_STORAGE)) { dialog, which ->
                dialog.dismiss()
                if (which != mode(activity)) {
                    prefs(activity).edit().putInt(MODE, which).apply()
                    onChanged()
                }
            }
            .setNegativeButton(org.fossify.commons.R.string.cancel, null)
            .show()
    }

    /**
     * 把排好的資料夾切成「標題、資料夾、資料夾…、標題、…」。
     * 每區裡面照原本的順序；空的區不顯示；收起來的區只留標題。
     */
    fun build(context: Context, dirs: List<Directory>, mode: Int, pinned: Set<String>): List<Any> {
        val keys = if (mode == BY_STORAGE) STORAGE_KEYS else TYPE_KEYS
        val buckets = keys.associateWith { ArrayList<Directory>() }
        dirs.forEach { dir ->
            val key = if (mode == BY_STORAGE) storageKey(context, dir, pinned) else typeKey(dir, pinned)
            buckets.getValue(key).add(dir)
        }

        val collapsed = collapsed(context)
        val rows = ArrayList<Any>(dirs.size + keys.size)
        keys.forEach { key ->
            val list = buckets.getValue(key)
            if (list.isEmpty()) return@forEach
            val isCollapsed = key in collapsed
            rows.add(Header(key, context.getString(titleOf(key)), list.size, isCollapsed))
            if (!isCollapsed) rows.addAll(list)
        }
        return rows
    }

    private val TYPE_KEYS = listOf("pinned", "camera", "apps", "other")
    private val STORAGE_KEYS = listOf("pinned", "phone", "sd", "usb")

    private fun titleOf(key: String) = when (key) {
        "pinned" -> R.string.azu_section_pinned
        "camera" -> R.string.azu_section_camera
        "apps" -> R.string.azu_section_apps
        "phone" -> R.string.azu_section_phone
        "sd" -> R.string.azu_section_sd
        "usb" -> R.string.azu_section_usb
        else -> R.string.azu_section_other
    }

    private fun isSpecial(path: String) =
        path == FAVORITES || path == RECYCLE_BIN || AzuVirtualFolders.isVirtual(path)

    private fun storageKey(context: Context, dir: Directory, pinned: Set<String>) = when {
        dir.path in pinned || isSpecial(dir.path) -> "pinned"
        context.isPathOnSD(dir.path) -> "sd"
        context.isPathOnOTG(dir.path) -> "usb"
        else -> "phone"
    }

    /** 照類型分：只看路徑和資料夾名稱（不查手機裝了哪些 App，不需要多的權限） */
    internal fun typeKey(dir: Directory, pinned: Set<String>): String {
        val path = dir.path
        if (path in pinned || isSpecial(path)) return "pinned"
        val lower = path.lowercase()
        val name = lower.substringAfterLast('/')
        return when {
            "/dcim/" in "$lower/" && !lower.contains("/dcim/.") -> "camera"
            name in CAMERA_NAMES || SCREEN_HINTS.any { it in name } -> "camera"
            "/android/media/" in lower || name in APP_NAMES || APP_PATH_HINTS.any { it in "$lower/" } -> "apps"
            else -> "other"
        }
    }

    private val CAMERA_NAMES = setOf("camera", "dcim", "相機", "open camera", "gcam")
    private val SCREEN_HINTS = listOf("screenshot", "screen record", "screenrecord", "screen_record", "截圖", "螢幕截圖", "螢幕錄影")

    /** 常見會自己存圖的 App（資料夾名稱，小寫） */
    private val APP_NAMES = setOf(
        "telegram", "telegram images", "telegram video", "whatsapp", "whatsapp images", "whatsapp video",
        "line", "instagram", "facebook", "messenger", "twitter", "x", "discord", "pixiv", "snapseed",
        "picsart", "lightroom", "vsco", "canva", "capcut", "tiktok", "douyin", "weixin", "wechat",
        "qq", "qqbrowser", "weibo", "bilibili", "reddit", "threads", "pinterest", "tumblr", "signal",
        "viber", "kakaotalk", "snapchat", "download", "downloads", "bluetooth", "azu", "fossify",
    )
    private val APP_PATH_HINTS = listOf("/whatsapp/", "/telegram/", "/download/", "/bluetooth/", "/tencent/")
}
