package org.fossify.gallery.azu

import android.app.Activity
import android.content.Context
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.launchViewIntent
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.gallery.BuildConfig
import org.fossify.gallery.R
import org.fossify.gallery.databinding.AzuDialogUpdateBinding
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Azu 相簿：
 * - 更新後第一次打開，顯示「這版更新了什麼」（內容在 azu_whats_new_text 字串，每次發佈要改）。
 * - 每天最多一次到 GitHub 查有沒有新版，有的話跳出提示，可以勾「不再提示」（設定裡可以再打開）。
 *   只連 api.github.com，不送任何個人資料。
 */
object AzuUpdates {
    private const val LATEST_URL = "https://api.github.com/repos/xupejcj6046-cmd/azu-gallery/releases/latest"
    private const val RELEASES_PAGE = "https://github.com/xupejcj6046-cmd/azu-gallery/releases/latest"
    private const val CHECK_INTERVAL = 24L * 60 * 60 * 1000

    private const val KEY_ENABLED = "check_enabled"
    private const val KEY_LAST_CHECK = "last_check"
    private const val KEY_SEEN_CODE = "seen_version_code"

    private fun prefs(context: Context) = context.getSharedPreferences("azu_updates", Context.MODE_PRIVATE)

    fun isCheckEnabled(context: Context) = prefs(context).getBoolean(KEY_ENABLED, true)

    fun setCheckEnabled(context: Context, enabled: Boolean) {
        // 重新打開時，下次啟動就馬上查一次
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).putLong(KEY_LAST_CHECK, 0L).apply()
    }

    /** 主畫面打開時呼叫 */
    fun onMainLaunch(activity: Activity) {
        if (showWhatsNewIfUpdated(activity)) return
        maybeCheckForUpdate(activity)
    }

    // ----- 這版更新了什麼 -----

    private fun showWhatsNewIfUpdated(activity: Activity): Boolean {
        val prefs = prefs(activity)
        val seen = prefs.getInt(KEY_SEEN_CODE, -1)
        val current = BuildConfig.VERSION_CODE
        if (seen >= current) return false
        prefs.edit().putInt(KEY_SEEN_CODE, current).apply()

        if (seen == -1 && !wasUpdated(activity)) return false   // 第一次安裝，不用說更新了什麼

        activity.getAlertDialogBuilder()
            .setTitle(activity.getString(R.string.azu_whats_new_title, BuildConfig.VERSION_NAME))
            .setMessage(R.string.azu_whats_new_text)
            .setPositiveButton(R.string.azu_got_it, null)
            .show()
        return true
    }

    /** 這個 App 是不是從舊版更新上來的（舊版還沒有記錄看過哪一版） */
    private fun wasUpdated(context: Context): Boolean = try {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        info.lastUpdateTime > info.firstInstallTime + 1000
    } catch (_: Exception) {
        false
    }

    // ----- 檢查新版 -----

    private class Latest(val versionName: String, val downloadUrl: String)

    private fun maybeCheckForUpdate(activity: Activity) {
        val prefs = prefs(activity)
        if (!prefs.getBoolean(KEY_ENABLED, true)) return
        val now = System.currentTimeMillis()
        val last = prefs.getLong(KEY_LAST_CHECK, 0L)
        if (now - last in 0 until CHECK_INTERVAL) return

        val app = activity.applicationContext
        ensureBackgroundThread {
            val latest = fetchLatest() ?: return@ensureBackgroundThread
            prefs(app).edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
            if (!isNewer(latest.versionName, BuildConfig.VERSION_NAME)) return@ensureBackgroundThread
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed) showUpdateDialog(activity, latest)
            }
        }
    }

    private fun fetchLatest(): Latest? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(LATEST_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "AzuGallery-UpdateCheck")
            }
            if (conn.responseCode != 200) return null
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            if (json.optBoolean("draft") || json.optBoolean("prerelease")) return null
            val tag = json.optString("tag_name").removePrefix("v")
            if (tag.isEmpty()) return null
            var url = json.optString("html_url").ifEmpty { RELEASES_PAGE }
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    if (asset.optString("name").endsWith(".apk", ignoreCase = true)) {
                        url = asset.optString("browser_download_url").ifEmpty { url }
                        break
                    }
                }
            }
            Latest(tag, url)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    /** 「1.14.3-azu9」和「1.14.3-azu8」：把數字一個個比 */
    fun isNewer(remote: String, local: String): Boolean {
        val a = Regex("\\d+").findAll(remote).map { it.value.toLongOrNull() ?: 0L }.toList()
        val b = Regex("\\d+").findAll(local).map { it.value.toLongOrNull() ?: 0L }.toList()
        if (a.isEmpty()) return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0L }
            val y = b.getOrElse(i) { 0L }
            if (x != y) return x > y
        }
        return false
    }

    private fun showUpdateDialog(activity: Activity, latest: Latest) {
        val binding = AzuDialogUpdateBinding.inflate(activity.layoutInflater)
        binding.azuUpdateMessage.text = activity.getString(R.string.azu_update_message, latest.versionName, BuildConfig.VERSION_NAME)
        val builder = activity.getAlertDialogBuilder()
            .setPositiveButton(R.string.azu_update_download) { _, _ -> activity.launchViewIntent(latest.downloadUrl) }
            .setNegativeButton(R.string.azu_update_later, null)
        activity.setupDialogStuff(binding.root, builder, R.string.azu_update_title) { dialog ->
            dialog.setOnDismissListener {
                if (binding.azuUpdateDontAsk.isChecked) {
                    prefs(activity).edit().putBoolean(KEY_ENABLED, false).apply()
                    activity.toast(R.string.azu_update_disabled_toast)
                }
            }
        }
    }
}
