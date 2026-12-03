package org.fossify.gallery.azu

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.widget.EditText
import android.widget.FrameLayout
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.toast
import org.fossify.gallery.BuildConfig
import org.fossify.gallery.R
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Azu 相簿：「回報問題」。
 * 把手機型號、系統版本、App 版本、上次閃退的錯誤訊息整理成一段文字，讓試用的人複製或分享給開發的人。
 * - 完全不連網，也不會自動送出；要不要送、送給誰都是使用者自己按。不接 Firebase、Crashlytics 這類追蹤。
 * - 閃退紀錄：App 閃退時把錯誤訊息存在 App 自己的資料夾（files/azu_last_crash.txt），只留最後一次。
 *   各品牌手機上的問題沒辦法在模擬器重現，只能靠這個知道是哪一行出錯。
 * - 閃退後下次打開，問一次「要不要把錯誤紀錄傳給開發者」，預設不傳。
 */
object AzuReport {
    private const val CRASH_FILE = "azu_last_crash.txt"
    private const val MAX_CRASH_CHARS = 6000

    /** App 啟動時呼叫：之後閃退會先把錯誤訊息存下來，再照系統原本的方式處理 */
    fun installCrashRecorder(context: Context) {
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                val text = "$time  ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})  thread=${thread.name}\n" +
                    Log.getStackTraceString(error).take(MAX_CRASH_CHARS)
                File(appContext.filesDir, CRASH_FILE).writeText(text)
            } catch (ignored: Throwable) {
            }
            if (previous != null) previous.uncaughtException(thread, error) else android.os.Process.killProcess(android.os.Process.myPid())
        }
    }

    private fun gb(bytes: Long) = String.format(Locale.US, "%.1f GB", bytes / 1073741824.0)

    private fun storageAccess(context: Context): String {
        fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        return when {
            Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager() -> "all files"
            Build.VERSION.SDK_INT >= 33 && granted(Manifest.permission.READ_MEDIA_IMAGES) -> "photos and videos"
            Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> "selected photos only"
            Build.VERSION.SDK_INT < 33 && granted(Manifest.permission.READ_EXTERNAL_STORAGE) ->
                if (Build.VERSION.SDK_INT < 30 && granted(Manifest.permission.WRITE_EXTERNAL_STORAGE)) "read + write" else "read"

            else -> "none"
        }
    }

    private fun exitReasonName(reason: Int) = when (reason) {
        ApplicationExitInfo.REASON_CRASH -> "crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
        ApplicationExitInfo.REASON_ANR -> "not responding (ANR)"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "excessive resource usage"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "initialization failure"
        else -> null
    }

    /** 系統記的「最近幾次不正常結束」（Android 11 以上才有）：閃退、沒有回應、記憶體不足被關掉 */
    private fun recentExits(context: Context): List<String> {
        if (Build.VERSION.SDK_INT < 30) return emptyList()
        return try {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val format = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
            manager.getHistoricalProcessExitReasons(context.packageName, 0, 10).mapNotNull { info ->
                val name = exitReasonName(info.reason) ?: return@mapNotNull null
                val detail = info.description?.take(120)?.let { " — $it" }.orEmpty()
                "${format.format(Date(info.timestamp))}  $name$detail"
            }.take(5)
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** 給開發的人看的那一段（固定用英文欄位名，貼到哪裡都不會亂碼，也方便搜尋） */
    fun deviceInfo(activity: Activity): String {
        val lines = ArrayList<String>()
        lines += "App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
        lines += "Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.BRAND}/${Build.DEVICE})"
        lines += "Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})"
        Build.DISPLAY?.let { lines += "Build: $it" }
        val screen = activity.resources.configuration
        val metrics = activity.resources.displayMetrics
        lines += "Screen: ${screen.screenWidthDp}x${screen.screenHeightDp} dp, ${metrics.widthPixels}x${metrics.heightPixels} px, " +
            "density ${metrics.density}, font scale ${screen.fontScale}"
        try {
            @Suppress("DEPRECATION")
            val display = if (Build.VERSION.SDK_INT >= 30) activity.display else activity.windowManager.defaultDisplay
            if (display != null) {
                val rates = display.supportedModes.map { Math.round(it.refreshRate) }.distinct().sorted().joinToString("/")
                lines += "Refresh rate: ${Math.round(display.refreshRate)} Hz (supported: $rates)"
            }
        } catch (ignored: Exception) {
        }
        lines += "CPU: ${Build.SUPPORTED_ABIS.joinToString(", ")}"
        lines += "Language: ${Locale.getDefault().toLanguageTag()}"
        lines += "Storage access: ${storageAccess(activity)}"
        try {
            val stat = StatFs(Environment.getExternalStorageDirectory().path)
            lines += "Free space: ${gb(stat.availableBytes)} of ${gb(stat.totalBytes)}"
        } catch (ignored: Exception) {
        }
        try {
            val manager = activity.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val info = ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }
            lines += "RAM: ${gb(info.totalMem)} (app limit ${manager.memoryClass} MB / ${manager.largeMemoryClass} MB)"
        } catch (ignored: Exception) {
        }
        val exits = recentExits(activity)
        if (exits.isNotEmpty()) {
            lines += ""
            lines += "Recent abnormal exits:"
            lines += exits
        }
        val crash = try {
            File(activity.filesDir, CRASH_FILE).takeIf { it.exists() }?.readText()?.trim()
        } catch (e: Exception) {
            null
        }
        lines += ""
        lines += if (crash.isNullOrEmpty()) "Last crash: none recorded" else "Last crash:\n$crash"
        return lines.joinToString("\n")
    }

    /**
     * 「回報問題」（設定、「關於」頁、閃退後的詢問都用這個）。
     * 整段內容放在可以改的文字框裡：使用者看得到要送什麼，也可以刪掉不想給的（例如閃退紀錄裡的檔名）。
     * 按「傳送」才開分享畫面，由使用者自己選要傳到哪個 App；App 本身不連網、不自動送。
     */
    fun show(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        val report = activity.getString(R.string.azu_report_template) + "\n\n" + deviceInfo(activity)
        val padding = (20 * activity.resources.displayMetrics.density).toInt()
        val input = EditText(activity).apply {
            setText(report)
            textSize = 13f
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            isSingleLine = false
            maxLines = 12
            isVerticalScrollBarEnabled = true
            // 游標放在「發生了什麼事」下面那行，打開就能直接寫
            setSelection(activity.getString(R.string.azu_report_template).indexOf('\n').let { if (it < 0) 0 else it + 1 })
        }
        val box = FrameLayout(activity).apply {
            setPadding(padding, padding / 2, padding, 0)
            addView(input)
        }
        activity.getAlertDialogBuilder()
            .setTitle(R.string.azu_report_title)
            .setMessage(R.string.azu_report_intro)
            .setView(box)
            .setPositiveButton(R.string.azu_report_send) { _, _ -> share(activity, input.text.toString()) }
            .setNeutralButton(R.string.azu_report_copy) { _, _ ->
                try {
                    val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Azu", input.text.toString()))
                    activity.toast(R.string.azu_report_copied)
                } catch (e: Exception) {
                    activity.toast(org.fossify.commons.R.string.unknown_error_occurred)
                }
            }
            .setNegativeButton(org.fossify.commons.R.string.cancel, null)
            .show()
    }

    private fun share(activity: Activity, text: String) {
        try {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, activity.getString(R.string.azu_report_subject, BuildConfig.VERSION_NAME))
                .putExtra(Intent.EXTRA_TEXT, text)
            activity.startActivity(Intent.createChooser(send, activity.getString(R.string.azu_report_send)))
        } catch (e: Exception) {
            activity.toast(org.fossify.commons.R.string.unknown_error_occurred)
        }
    }

    // ----- 上次閃退了，要不要傳給開發者 -----

    private const val KEY_ASKED_CRASH = "asked_crash_time"
    private const val ASK_WITHIN_MS = 7L * 24 * 60 * 60 * 1000

    private fun prefs(context: Context) = context.getSharedPreferences("azu_report", Context.MODE_PRIVATE)

    /**
     * 主畫面回到前景時呼叫：有還沒問過的閃退紀錄（7 天內）就問一次「要不要傳給開發者」。
     * 預設不傳：按「不要」、按返回、點框外面都當作不傳；每次閃退只問一次，不會一直跳。
     * 有跳出來就回傳 true（呼叫的地方這次就不要再跳別的視窗）。
     */
    fun maybeAskAboutCrash(activity: Activity, onDismiss: () -> Unit): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return false
        val crash = File(activity.filesDir, CRASH_FILE)
        val time = try {
            if (crash.isFile) crash.lastModified() else 0L
        } catch (e: Exception) {
            0L
        }
        if (time <= 0L) return false
        val prefs = prefs(activity)
        if (prefs.getLong(KEY_ASKED_CRASH, 0L) == time) return false
        // 先記下來：不管使用者怎麼關掉，同一次閃退都不再問
        prefs.edit().putLong(KEY_ASKED_CRASH, time).apply()
        if (System.currentTimeMillis() - time !in 0..ASK_WITHIN_MS) return false

        activity.getAlertDialogBuilder()
            .setTitle(R.string.azu_crash_ask_title)
            .setMessage(R.string.azu_crash_ask_message)
            .setPositiveButton(R.string.azu_report_send) { _, _ ->
                share(activity, activity.getString(R.string.azu_crash_report_heading) + "\n\n" + deviceInfo(activity))
            }
            .setNeutralButton(R.string.azu_crash_ask_view) { _, _ -> show(activity) }
            .setNegativeButton(R.string.azu_crash_ask_no, null)
            .setOnDismissListener { onDismiss() }
            .show()
        return true
    }
}
