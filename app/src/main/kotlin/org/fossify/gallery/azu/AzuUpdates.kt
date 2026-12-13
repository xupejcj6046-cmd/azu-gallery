package org.fossify.gallery.azu

import android.app.Activity
import android.content.Context
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.launchViewIntent
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.AzuAboutHooks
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
 *   按「知道了」才算看過；沒看到（例如畫面馬上換頁）下次打開會再跳。
 * - 打開 App 時到 GitHub 查有沒有新版（最多每小時一次），有的話跳出提示，可以勾「不再提示」（設定裡可以再打開）。
 *   同一個新版按「稍後」之後，一天內不再提醒。
 * - 「關於」頁可以手動「檢查新版本」、看「這版更新了什麼」。
 *   只連 api.github.com，不送任何個人資料。
 */
object AzuUpdates {
    private const val LATEST_URL = "https://api.github.com/repos/xupejcj6046-cmd/azu-gallery/releases/latest"
    /** 贊助（azu23，使用者指定先放 Ko-fi） */
    private const val KOFI_URL = "https://ko-fi.com/azucatcom"
    private const val ECPAY_URL = "https://p.ecpay.com.tw/12F3153"
    private const val RELEASES_PAGE = "https://github.com/xupejcj6046-cmd/azu-gallery/releases/latest"
    // azu11 以前是一天查一次：當天裝了舊版，新版發佈後要等到隔天才提示（2026-11-29 使用者回報）
    private const val CHECK_INTERVAL = 60L * 60 * 1000
    private const val RETRY_AFTER_FAIL = 10L * 60 * 1000
    private const val REMIND_INTERVAL = 24L * 60 * 60 * 1000

    private const val KEY_ENABLED = "check_enabled"
    private const val KEY_LAST_CHECK = "last_check"
    private const val KEY_SEEN_CODE = "seen_version_code"
    private const val KEY_PROMPTED_VERSION = "prompted_version"
    private const val KEY_PROMPTED_AT = "prompted_at"

    private var dialogShowing = false      // 同一時間只跳一個
    private var updatePromptShown = false  // 這次開 App 已經提示過新版
    private var manualCheckRunning = false

    private fun prefs(context: Context) = context.getSharedPreferences("azu_updates", Context.MODE_PRIVATE)

    /** App 啟動時呼叫：讓「關於」頁多出兩個項目（彩蛋 12/05 先拿掉） */
    fun installAboutHooks() {
        AzuAboutHooks.checkForUpdates = { activity -> checkNow(activity) }
        AzuAboutHooks.showWhatsNew = { activity -> showWhatsNew(activity, markSeen = false) }
        AzuAboutHooks.reportProblem = { activity -> AzuReport.show(activity) }
        AzuAboutHooks.donateUrl = KOFI_URL
        AzuAboutHooks.donateEcpayUrl = ECPAY_URL
        // azu24：出處標示（GPL-3.0；測試者沒認出是 Fossify 改的）
        AzuAboutHooks.basedOnName = UPSTREAM_NAME
        AzuAboutHooks.basedOnUrl = UPSTREAM_URL
        // azu24：第三方授權補上 libarchive、LiteRT、TinyCLIP、PaddleOCR 等（原本只寫在 NOTICE.txt）
        AzuAboutHooks.extraLicenses = { context -> AzuLicenses.list(AzuAi.isAvailable(context)) }
    }

    const val UPSTREAM_NAME = "Fossify Gallery"
    const val UPSTREAM_URL = "https://github.com/FossifyOrg/Gallery"

    fun isCheckEnabled(context: Context) = prefs(context).getBoolean(KEY_ENABLED, true)

    fun setCheckEnabled(context: Context, enabled: Boolean) {
        // 重新打開時，下次啟動就馬上查一次
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).putLong(KEY_LAST_CHECK, 0L).apply()
    }

    /** 主畫面（資料夾或「顯示全部」）回到前景時呼叫 */
    fun onMainScreenResumed(activity: Activity) {
        if (dialogShowing || activity.isFinishing) return
        // 上次閃退了：先問要不要把錯誤紀錄傳給開發者（每次閃退只問一次），這次就不再跳別的
        if (AzuReport.maybeAskAboutCrash(activity) { dialogShowing = false }) {
            dialogShowing = true
            return
        }
        if (shouldWarnBeta(activity)) {
            showBetaWarning(activity)
            return
        }
        if (shouldShowWhatsNew(activity)) {
            showWhatsNew(activity, markSeen = true)
            return
        }
        maybeCheckForUpdate(activity)
    }

    // ----- 測試版第一次打開：提醒先備份 -----

    private const val KEY_BETA_WARNED = "beta_warned"

    /** 版本名稱有「test／beta／試用／測試」的是給別人試的測試版 */
    fun isBetaBuild(versionName: String = BuildConfig.VERSION_NAME) =
        Regex("(?i)(test|beta|試用|測試)").containsMatchIn(versionName)

    private fun shouldWarnBeta(activity: Activity) = isBetaBuild() && !prefs(activity).getBoolean(KEY_BETA_WARNED, false)

    private fun showBetaWarning(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        dialogShowing = true
        activity.getAlertDialogBuilder()
            .setTitle(R.string.azu_beta_title)
            .setMessage(R.string.azu_beta_text)
            .setPositiveButton(R.string.azu_got_it) { _, _ ->
                prefs(activity).edit().putBoolean(KEY_BETA_WARNED, true).apply()
                // 第一次安裝不會有「這版更新了什麼」；這裡記下已看過，免得下一次打開又跳
                if (prefs(activity).getInt(KEY_SEEN_CODE, -1) == -1 && !wasUpdated(activity)) {
                    prefs(activity).edit().putInt(KEY_SEEN_CODE, BuildConfig.VERSION_CODE).apply()
                }
            }
            // 一定要按「知道了」才會關，避免一閃就被點掉
            .setCancelable(false)
            .setOnDismissListener { dialogShowing = false }
            .show()
    }

    // ----- 這版更新了什麼 -----

    private fun shouldShowWhatsNew(activity: Activity): Boolean {
        val prefs = prefs(activity)
        val seen = prefs.getInt(KEY_SEEN_CODE, -1)
        if (seen >= BuildConfig.VERSION_CODE) return false
        if (seen == -1 && !wasUpdated(activity)) {
            // 第一次安裝，不用說更新了什麼
            prefs.edit().putInt(KEY_SEEN_CODE, BuildConfig.VERSION_CODE).apply()
            return false
        }
        return true
    }

    private fun showWhatsNew(activity: Activity, markSeen: Boolean) {
        if (activity.isFinishing || activity.isDestroyed) return
        val markAsSeen = {
            if (markSeen) prefs(activity).edit().putInt(KEY_SEEN_CODE, BuildConfig.VERSION_CODE).apply()
        }
        dialogShowing = true
        activity.getAlertDialogBuilder()
            .setTitle(activity.getString(R.string.azu_whats_new_title, BuildConfig.VERSION_NAME))
            .setMessage(R.string.azu_whats_new_text)
            .setPositiveButton(R.string.azu_got_it) { _, _ -> markAsSeen() }
            // 更新後自動跳出的那次：點框外面、按返回都不會關，避免一閃就被點掉（azu9 實機回報）
            .setCancelable(!markSeen)
            .setOnDismissListener { dialogShowing = false }
            .show()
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
        if (updatePromptShown) return
        val prefs = prefs(activity)
        if (!prefs.getBoolean(KEY_ENABLED, true)) return
        val now = System.currentTimeMillis()
        val last = prefs.getLong(KEY_LAST_CHECK, 0L)
        if (now - last in 0 until CHECK_INTERVAL) return
        // 先記下時間，避免來回切換畫面時一直重查
        prefs.edit().putLong(KEY_LAST_CHECK, now).apply()

        val app = activity.applicationContext
        ensureBackgroundThread {
            val latest = fetchLatest()
            if (latest == null) {
                // 沒連上：過一會兒再試
                prefs(app).edit().putLong(KEY_LAST_CHECK, now - CHECK_INTERVAL + RETRY_AFTER_FAIL).apply()
                return@ensureBackgroundThread
            }
            if (!isNewer(latest.versionName, BuildConfig.VERSION_NAME)) return@ensureBackgroundThread
            // 同一個新版已經提示過：一天內不再提醒
            val p = prefs(app)
            if (p.getString(KEY_PROMPTED_VERSION, null) == latest.versionName &&
                now - p.getLong(KEY_PROMPTED_AT, 0L) in 0 until REMIND_INTERVAL
            ) return@ensureBackgroundThread
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed && !dialogShowing && !updatePromptShown) {
                    updatePromptShown = true
                    p.edit().putString(KEY_PROMPTED_VERSION, latest.versionName).putLong(KEY_PROMPTED_AT, now).apply()
                    showUpdateDialog(activity, latest, showDontAsk = true)
                }
            }
        }
    }

    /** 「關於」頁的「檢查新版本」 */
    fun checkNow(activity: Activity) {
        if (manualCheckRunning) return
        manualCheckRunning = true
        activity.toast(R.string.azu_update_checking)
        ensureBackgroundThread {
            val latest = fetchLatest()
            activity.runOnUiThread {
                manualCheckRunning = false
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                when {
                    latest == null -> activity.toast(R.string.azu_update_check_failed)
                    isNewer(latest.versionName, BuildConfig.VERSION_NAME) -> showUpdateDialog(activity, latest, showDontAsk = false)
                    else -> activity.toast(activity.getString(R.string.azu_update_up_to_date, BuildConfig.VERSION_NAME))
                }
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

    private fun showUpdateDialog(activity: Activity, latest: Latest, showDontAsk: Boolean) {
        val message = activity.getString(R.string.azu_update_message, latest.versionName, BuildConfig.VERSION_NAME)
        dialogShowing = true
        if (!showDontAsk) {
            // 手動檢查（「關於」頁）：用系統的訊息樣式，深色、淺色背景文字都看得清楚
            activity.getAlertDialogBuilder()
                .setTitle(R.string.azu_update_title)
                .setMessage(message)
                .setPositiveButton(R.string.azu_update_download) { _, _ -> activity.launchViewIntent(latest.downloadUrl) }
                .setNegativeButton(R.string.azu_update_later, null)
                .setOnDismissListener { dialogShowing = false }
                .show()
            return
        }
        val binding = AzuDialogUpdateBinding.inflate(activity.layoutInflater)
        binding.azuUpdateMessage.text = message
        val builder = activity.getAlertDialogBuilder()
            .setPositiveButton(R.string.azu_update_download) { _, _ -> activity.launchViewIntent(latest.downloadUrl) }
            .setNegativeButton(R.string.azu_update_later, null)
        activity.setupDialogStuff(binding.root, builder, R.string.azu_update_title) { dialog ->
            dialog.setOnDismissListener {
                dialogShowing = false
                if (binding.azuUpdateDontAsk.isChecked) {
                    prefs(activity).edit().putBoolean(KEY_ENABLED, false).apply()
                    activity.toast(R.string.azu_update_disabled_toast)
                }
            }
        }
    }
}
