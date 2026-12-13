package org.fossify.gallery.azu

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ClipData
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.toast
import org.fossify.gallery.BuildConfig
import org.fossify.gallery.R
import java.io.File
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Azu 相簿：「回報問題」。
 * 把手機型號、系統版本、App 版本、上次閃退的錯誤訊息整理成一段文字，讓試用的人複製或分享給開發的人。
 * - App 本身不連網，也不會自動送出：按「傳送」開瀏覽器到回報表單（Google 表單，內容先填好）。
 *   注意：預填的內容放在網址裡，瀏覽器一打開表單，內容就已經交給 Google、也會留在瀏覽器紀錄；
 *   在表單上按「提交」才會進到回報清單。所以「傳送」前一定先讓使用者看過、改過。不接 Firebase、Crashlytics 這類追蹤。
 * - 閃退紀錄：App 閃退時把錯誤訊息存在 App 自己的資料夾（files/azu_last_crash.txt），只留最後一次。
 *   各品牌手機上的問題沒辦法在模擬器重現，只能靠這個知道是哪一行出錯。
 * - 閃退後下次打開，問一次「要不要把錯誤紀錄傳給開發者」，預設不傳。
 */
object AzuReport {
    private const val CRASH_FILE = "azu_last_crash.txt"
    private const val MAX_CRASH_CHARS = 6000

    private val MASK_KEY = Regex("(?i)azk_[A-Za-z0-9]*")
    private val MASK_BEARER = Regex("(?i)\\b(Bearer)\\s+\\S+")
    private val MASK_AUTH_LINE = Regex("(?im)^.*Authorization\\s*[:=].*$")

    /**
     * azu24：圖床金鑰不能出現在閃退紀錄和回報裡。存檔前和送出前都過一次：
     * azk_ 開頭的字串、Bearer 後面的值、有 Authorization: 的那一行，一律換成 ***（就算以後哪裡不小心印了也送不出去）。
     */
    internal fun mask(text: String): String =
        text.replace(MASK_AUTH_LINE, "***").replace(MASK_BEARER, "$1 ***").replace(MASK_KEY, "***")

    /** App 啟動時呼叫：之後閃退會先把錯誤訊息存下來，再照系統原本的方式處理 */
    fun installCrashRecorder(context: Context) {
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                val text = "$time  ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})  thread=${thread.name}\n" +
                    Log.getStackTraceString(error).take(MAX_CRASH_CHARS)
                File(appContext.filesDir, CRASH_FILE).writeText(mask(text)) // azu24：存檔前先遮掉金鑰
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
                val detail = info.description?.take(60)?.let { " — $it" }.orEmpty()
                "${format.format(Date(info.timestamp))}  $name$detail"
            }.take(3)
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * 閃退紀錄的重點：開頭幾行（時間、例外、最上面兩層）＋每個「Caused by」和它下面兩行。
     * 根因（最後一個 Caused by）在紀錄最後面，回報表單的網址太長被截掉時剛好會切掉它，所以重點放在前面。
     */
    internal fun crashSummary(crash: String): String {
        val lines = crash.lines()
        val keep = sortedSetOf<Int>()
        for (i in 0 until minOf(4, lines.size)) keep += i
        lines.forEachIndexed { i, line ->
            if (line.trimStart().startsWith("Caused by:")) for (j in i..minOf(i + 2, lines.lastIndex)) keep += j
        }
        val out = ArrayList<String>()
        var last = -1
        for (i in keep) {
            if (last >= 0 && i != last + 1) out += "\t..."
            out += lines[i]
            last = i
        }
        if (last < lines.lastIndex) out += "\t..."
        return out.joinToString("\n")
    }

    /**
     * 給開發的人看的那一段（固定用英文欄位名，貼到哪裡都不會亂碼，也方便搜尋）。
     * 閃退重點排在手機資訊前面，完整紀錄放最後：網址太長從尾巴截掉時，最重要的根因還留著。
     */
    fun deviceInfo(activity: Activity): String {
        val lines = ArrayList<String>()
        val crash = try {
            File(activity.filesDir, CRASH_FILE).takeIf { it.exists() }?.readText()?.trim()
        } catch (e: Exception) {
            null
        }
        val summary = crash?.takeIf { it.isNotEmpty() }?.let { crashSummary(it) }
        lines += "App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
        lines += "Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.BRAND}/${Build.DEVICE})"
        lines += "Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})"
        lines += if (summary == null) "Last crash: none recorded" else "Last crash:\n$summary"
        lines += ""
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
        if (summary != null && summary != crash) {
            lines += ""
            lines += "Full crash log:\n$crash"
        }
        return lines.joinToString("\n")
    }

    /**
     * 「回報問題」（設定、「關於」頁、閃退後的詢問都用這個）。
     * 整段內容放在可以改的文字框裡：使用者看得到要送什麼，也可以刪掉不想給的（例如閃退紀錄裡的檔名）。
     * 按「傳送」才開瀏覽器到回報表單（內容放在網址裡，一打開就交給 Google）；App 本身不連網、不自動送。
     * heading：第一段的提示（閃退詢問進來時用「閃退回報」）。
     */
    fun show(activity: Activity, heading: String = activity.getString(R.string.azu_report_template)) {
        if (activity.isFinishing || activity.isDestroyed) return
        val report = mask(heading + "\n\n" + deviceInfo(activity))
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
            setSelection(heading.indexOf('\n').let { if (it < 0) heading.length else it + 1 })
        }
        val box = FrameLayout(activity).apply {
            setPadding(padding, padding / 2, padding, 0)
            addView(input)
        }
        activity.getAlertDialogBuilder()
            .setTitle(R.string.azu_report_title)
            .setMessage(R.string.azu_report_intro)
            .setView(box)
            .setPositiveButton(R.string.azu_report_send) { _, _ -> openForm(activity, input.text.toString()) }
            .setNeutralButton(R.string.azu_report_copy) { _, _ ->
                try {
                    val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Azu", mask(input.text.toString())))
                    activity.toast(R.string.azu_report_copied)
                } catch (e: Exception) {
                    activity.toast(org.fossify.commons.R.string.unknown_error_occurred)
                }
            }
            .setNegativeButton(org.fossify.commons.R.string.cancel, null)
            .show()
    }

    // 回報表單（相簿、阿梓音樂、鏡花水月共用）：只有一題「問題內容」，第一行寫是哪個 App 送的
    private const val FORM_PREFILL_URL =
        "https://docs.google.com/forms/d/e/1FAIpQLSdI_ZicJGQrbLIsnigq_tB9jCK4y2tdcmHyxwm9f0l2nHnLvg/viewform?usp=pp_url&entry.1063932174="
    private const val MAX_URL_CHARS = 2000
    private const val TRUNCATED_MARK = "\n...(truncated)"

    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8").replace("+", "%20")

    /**
     * 開瀏覽器到回報表單，內容先填好；使用者在表單上還能再看、再改，按表單的「提交」才真的送出。
     * 網址太長有些瀏覽器會打不開，所以超過 2,000 字元就把後面截掉，完整內容另外複製起來，可以自己貼進表單。
     * 回傳是不是有截掉（測試用）。
     */
    internal fun formUrl(text: String): Pair<String, Boolean> {
        val budget = MAX_URL_CHARS - FORM_PREFILL_URL.length
        val full = encode(text)
        if (full.length <= budget) return FORM_PREFILL_URL + full to false
        // 找最長、加上「截掉了」還放得下的開頭（中文編碼後一個字變 9 個字元，所以用二分搜尋）
        var low = 0
        var high = text.length
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (encode(text.take(mid) + TRUNCATED_MARK).length <= budget) low = mid else high = mid - 1
        }
        var cut = low
        if (cut > 0 && Character.isHighSurrogate(text[cut - 1])) cut--  // 不要切在表情符號中間
        return FORM_PREFILL_URL + encode(text.take(cut) + TRUNCATED_MARK) to true
    }

    private fun openForm(activity: Activity, text: String) {
        val body = mask("App: Azu 相簿 ${BuildConfig.VERSION_NAME}\n" + text.trim())
        val (url, truncated) = formUrl(body)
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: ActivityNotFoundException) {
            // 手機上沒有瀏覽器：退回分享畫面
            share(activity, body)
            return
        }
        if (truncated) {
            try {
                val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Azu", body))
                activity.toast(R.string.azu_report_form_truncated, Toast.LENGTH_LONG)
            } catch (ignored: Exception) {
            }
        }
    }

    private fun share(activity: Activity, text: String) {
        try {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, activity.getString(R.string.azu_report_subject, BuildConfig.VERSION_NAME))
                .putExtra(Intent.EXTRA_TEXT, mask(text))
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
            // 不直接送：先打開回報框讓使用者看過、刪掉不想給的（例如檔名），在那裡按「傳送」才開表單
            .setPositiveButton(R.string.azu_crash_ask_view) { _, _ -> show(activity, activity.getString(R.string.azu_crash_report_heading)) }
            .setNegativeButton(R.string.azu_crash_ask_no, null)
            .setOnDismissListener { onDismiss() }
            .show()
        return true
    }
}
