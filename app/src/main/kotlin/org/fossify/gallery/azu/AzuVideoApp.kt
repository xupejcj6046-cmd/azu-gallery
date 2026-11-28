package org.fossify.gallery.azu

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import org.fossify.commons.dialogs.RadioGroupDialog
import org.fossify.commons.extensions.getFinalUriFromPath
import org.fossify.commons.extensions.getSharedPrefs
import org.fossify.commons.extensions.getUriMimeType
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.models.RadioItem
import org.fossify.gallery.BuildConfig
import org.fossify.gallery.R
import org.fossify.gallery.extensions.openPath

/**
 * Azu 相簿：「點影片時」可以指定用哪個 App 開啟，不用每次跳「選擇 App」。
 * 設定值存在 videoPlayerType = VIDEO_PLAYER_AZU_APP，App 存成「套件名稱/元件名稱」。
 */
const val VIDEO_PLAYER_AZU_APP = 2
private const val AZU_VIDEO_APP = "azu_video_app"

var Context.azuVideoApp: String
    get() = getSharedPrefs().getString(AZU_VIDEO_APP, "") ?: ""
    set(value) = getSharedPrefs().edit().putString(AZU_VIDEO_APP, value).apply()

/** 手機上能開影片的 App（不含自己），依名稱排序：(元件, 顯示名稱) */
fun Context.azuVideoApps(): List<Pair<ComponentName, String>> {
    val probe = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("content://azu/probe.mp4"), "video/*")
    return packageManager.queryIntentActivities(probe, 0)
        .map { it.activityInfo }
        .filter { it.packageName != packageName }
        .map { ComponentName(it.packageName, it.name) to it.loadLabel(packageManager).toString() }
        .distinctBy { it.first }
        .sortedBy { it.second.lowercase() }
}

/** 目前指定的影片 App 名稱；沒指定或已經解除安裝就回傳 null */
fun Context.azuVideoAppLabel(): String? {
    val component = ComponentName.unflattenFromString(azuVideoApp) ?: return null
    return try {
        packageManager.getActivityInfo(component, 0).loadLabel(packageManager).toString()
    } catch (e: Exception) {
        null
    }
}

/** 跳出清單讓使用者挑一個影片 App；挑好才呼叫 callback */
fun Activity.azuPickVideoApp(callback: () -> Unit) {
    val apps = azuVideoApps()
    if (apps.isEmpty()) {
        toast(R.string.azu_no_video_apps)
        return
    }
    val current = ComponentName.unflattenFromString(azuVideoApp)
    val items = ArrayList(apps.mapIndexed { index, (_, label) -> RadioItem(index, label) })
    val checked = apps.indexOfFirst { it.first == current }
    RadioGroupDialog(this, items, checked, R.string.azu_pick_video_app) {
        azuVideoApp = apps[it as Int].first.flattenToString()
        callback()
    }
}

/** 用指定的 App 開影片；App 不見了就退回系統的「選擇 App」 */
fun Activity.azuOpenVideoWithApp(path: String, extras: Map<String, Boolean> = emptyMap()) {
    val component = ComponentName.unflattenFromString(azuVideoApp)
    if (component == null || azuVideoAppLabel() == null) {
        toast(R.string.azu_video_app_missing)
        openPath(path, forceChooser = true, extras = HashMap(extras))
        return
    }

    ensureBackgroundThread {
        val uri = getFinalUriFromPath(path, BuildConfig.APPLICATION_ID) ?: return@ensureBackgroundThread
        val mimeType = getUriMimeType(path, uri)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            this.component = component
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            for ((key, value) in extras) putExtra(key, value)
        }
        runOnUiThread {
            try {
                startActivity(intent)
            } catch (e: ActivityNotFoundException) {
                toast(R.string.azu_video_app_missing)
                openPath(path, forceChooser = true, extras = HashMap(extras))
            } catch (e: SecurityException) {
                toast(R.string.azu_video_app_missing)
                openPath(path, forceChooser = true, extras = HashMap(extras))
            }
        }
    }
}
