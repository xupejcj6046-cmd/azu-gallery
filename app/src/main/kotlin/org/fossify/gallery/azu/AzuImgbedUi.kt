package org.fossify.gallery.azu

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.MediaStore
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.commons.dialogs.RadioGroupDialog
import org.fossify.commons.extensions.formatSize
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.models.RadioItem
import org.fossify.commons.views.MyMaterialSwitch
import org.fossify.commons.views.MyTextView
import org.fossify.gallery.R
import java.io.File

/** Azu 相簿 azu24：圖床上傳的共用文字（原因、保存時間） */
object AzuImgbedText {
    fun hold(context: Context, hold: String): String = context.getString(
        when (hold) {
            "1d" -> R.string.azu_imgbed_hold_1d
            "7d" -> R.string.azu_imgbed_hold_7d
            "30d" -> R.string.azu_imgbed_hold_30d
            "90d" -> R.string.azu_imgbed_hold_90d
            "365d" -> R.string.azu_imgbed_hold_365d
            else -> R.string.azu_imgbed_hold_keep
        }
    )

    fun reason(context: Context, code: String?): String = when (code) {
        AzuImgbedPrepare.Reject.HEIC -> context.getString(R.string.azu_imgbed_r_heic)
        AzuImgbedPrepare.Reject.MOV -> context.getString(R.string.azu_imgbed_r_mov)
        AzuImgbedPrepare.Reject.MKV -> context.getString(R.string.azu_imgbed_r_mkv)
        AzuImgbedPrepare.Reject.TYPE -> context.getString(R.string.azu_imgbed_r_type)
        AzuImgbedPrepare.Reject.IMAGE_SIZE -> context.getString(R.string.azu_imgbed_r_image_size)
        AzuImgbedPrepare.Reject.VIDEO_SIZE -> context.getString(R.string.azu_imgbed_r_video_size)
        AzuImgbedPrepare.Reject.EMPTY -> context.getString(R.string.azu_imgbed_r_empty)
        AzuImgbedPrepare.Reject.LOCATION -> context.getString(R.string.azu_imgbed_r_location)
        AzuImgbedPrepare.Reject.BROKEN -> context.getString(R.string.azu_imgbed_r_broken)
        AzuImgbedPrepare.Reject.SPACE -> context.getString(R.string.azu_imgbed_r_space)
        AzuImgbedPrepare.Reject.UNREADABLE -> context.getString(R.string.azu_imgbed_r_unreadable)
        "missing" -> context.getString(R.string.azu_imgbed_r_missing)
        "permission" -> context.getString(R.string.azu_imgbed_r_permission)
        "network" -> context.getString(R.string.azu_imgbed_r_network)
        "background" -> context.getString(R.string.azu_imgbed_r_background)
        "redirect" -> context.getString(R.string.azu_imgbed_r_redirect)
        "blocked" -> context.getString(R.string.azu_imgbed_r_blocked)
        "forbidden" -> context.getString(R.string.azu_imgbed_r_forbidden)
        "size" -> context.getString(R.string.azu_imgbed_r_size)
        "type" -> context.getString(R.string.azu_imgbed_r_server_type)
        "checksum" -> context.getString(R.string.azu_imgbed_r_checksum)
        "bad_request", "empty" -> context.getString(R.string.azu_imgbed_r_bad_request)
        "unknown", "interrupted" -> context.getString(R.string.azu_imgbed_r_unknown)
        null -> ""
        else -> context.getString(R.string.azu_imgbed_r_http, code)
    }

    fun messageView(activity: Activity, text: String) = MyTextView(activity).apply {
        val pad = (24 * activity.resources.displayMetrics.density).toInt()
        setPadding(pad, pad / 2, pad, 0)
        textSize = 15f
        this.text = text
    }
}

/** Azu 相簿 azu24：設定頁「圖床上傳」那一區 */
object AzuImgbedSettings {
    fun bind(
        activity: BaseSimpleActivity,
        enabled: MyMaterialSwitch, enabledHolder: View,
        options: View,
        linkValue: TextView, linkHolder: View,
        keyValue: TextView, keyHolder: View,
        holdValue: TextView, holdHolder: View,
        copyValue: TextView, copyHolder: View,
        wifi: MyMaterialSwitch, wifiHolder: View,
        listValue: TextView, listHolder: View,
    ) {
        fun refresh() {
            val on = AzuPrefs.imgbedEnabled(activity)
            enabled.isChecked = on
            options.visibility = if (on) View.VISIBLE else View.GONE
            keyValue.text = keyText(activity)
            linkValue.text = linkText(activity)
            holdValue.text = AzuImgbedText.hold(activity, AzuPrefs.imgbedHold(activity))
            copyValue.text = activity.getString(if (AzuPrefs.imgbedCopyBbcode(activity)) R.string.azu_imgbed_copy_bbcode else R.string.azu_imgbed_copy_url)
            wifi.isChecked = AzuPrefs.imgbedWifiOnly(activity)
            ensureBackgroundThread {
                val q = AzuImgbedQueue.get(activity)
                val text = activity.getString(
                    R.string.azu_imgbed_summary,
                    q.count(AzuImgbedQueue.WAITING) + q.count(AzuImgbedQueue.UPLOADING), q.count(AzuImgbedQueue.DONE),
                    q.count(AzuImgbedQueue.FAILED) + q.count(AzuImgbedQueue.UNKNOWN),
                )
                activity.runOnUiThread { listValue.text = text }
            }
        }
        refresh()
        enabledHolder.setOnClickListener {
            enabled.toggle()
            AzuPrefs.setImgbedEnabled(activity, enabled.isChecked)
            if (enabled.isChecked) AzuImgbed.kickAsync(activity) else AzuImgbed.stop(activity)
            refresh()
        }
        keyHolder.setOnClickListener { keyDialog(activity) { refresh() } }
        linkHolder.setOnClickListener {
            if (AzuImgbedLink.store(activity).linkedAccount() != null && AzuImgbedKey.store(activity).state() == AzuImgbedKey.State.OK) {
                // 已連結：取消連結（網站上那把一起作廢）或重新連結
                activity.getAlertDialogBuilder()
                    .setPositiveButton(R.string.azu_imgbed_unlink) { _, _ -> AzuImgbedLink.unlink(activity) { refresh() } }
                    .setNeutralButton(R.string.azu_imgbed_relink) { _, _ -> AzuImgbedLink.start(activity) }
                    .setNegativeButton(org.fossify.commons.R.string.cancel, null)
                    .apply { activity.setupDialogStuff(AzuImgbedText.messageView(activity, activity.getString(R.string.azu_imgbed_unlink_confirm)), this) }
            } else {
                AzuImgbedLink.start(activity)
            }
        }
        holdHolder.setOnClickListener {
            val items = AzuImgbedPolicy.holdItems { AzuImgbedText.hold(activity, it) }
            RadioGroupDialog(activity, items, AzuImgbedPolicy.HOLDS.indexOf(AzuPrefs.imgbedHold(activity))) {
                AzuImgbedPolicy.holdFromChoice(it)?.let { hold -> AzuPrefs.setImgbedHold(activity, hold) }
                refresh()
            }
        }
        copyHolder.setOnClickListener {
            val items = arrayListOf(RadioItem(0, activity.getString(R.string.azu_imgbed_copy_url)), RadioItem(1, activity.getString(R.string.azu_imgbed_copy_bbcode)))
            RadioGroupDialog(activity, items, if (AzuPrefs.imgbedCopyBbcode(activity)) 1 else 0) {
                AzuPrefs.setImgbedCopyBbcode(activity, it == 1)
                refresh()
            }
        }
        wifiHolder.setOnClickListener {
            wifi.toggle()
            AzuPrefs.setImgbedWifiOnly(activity, wifi.isChecked)
            AzuImgbed.kickAsync(activity) // 網路條件變了：重新排
        }
        listHolder.setOnClickListener { activity.startActivity(Intent(activity, AzuImgbedActivity::class.java)) }
    }

    fun keyText(context: Context): String {
        val store = AzuImgbedKey.store(context)
        return when (store.state()) {
            AzuImgbedKey.State.OK -> (store.shortName() ?: "azk_") + "…"
            AzuImgbedKey.State.BROKEN -> context.getString(R.string.azu_imgbed_key_broken)
            AzuImgbedKey.State.NONE -> context.getString(R.string.azu_imgbed_key_none)
        }
    }

    fun linkText(context: Context): String {
        val account = AzuImgbedLink.store(context).linkedAccount()
        val key = AzuImgbedKey.store(context)
        return if (account != null && key.state() == AzuImgbedKey.State.OK) context.getString(R.string.azu_imgbed_link_on, account, (key.shortName() ?: "azk_") + "…")
        else context.getString(R.string.azu_imgbed_link_off)
    }

    /** 貼上金鑰 → 檢查格式 → 送空本文測一次（不吃名額）→ 通過才加密存起來 */
    fun keyDialog(activity: BaseSimpleActivity, onChanged: () -> Unit) {
        val store = AzuImgbedKey.store(activity)
        val pad = (24 * activity.resources.displayMetrics.density).toInt()
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val desc = MyTextView(activity).apply {
            textSize = 14f
            text = activity.getString(R.string.azu_imgbed_key_desc)
        }
        val input = EditText(activity).apply {
            hint = activity.getString(R.string.azu_imgbed_key_hint)
            // 先設單行再設密碼型（反過來的話單行會把「顯示成圓點」蓋掉，模擬器上實測抓到）：鍵盤不記、不建議字、畫面不顯示金鑰
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            transformationMethod = android.text.method.PasswordTransformationMethod.getInstance()
            imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            setTextColor(activity.getProperTextColor())
        }
        val status = MyTextView(activity).apply {
            textSize = 14f
            visibility = View.GONE
        }
        column.addView(desc)
        column.addView(input)
        column.addView(status)
        val builder = activity.getAlertDialogBuilder()
            .setPositiveButton(R.string.azu_imgbed_save, null)
            .setNegativeButton(org.fossify.commons.R.string.cancel, null)
        if (store.hasFile()) builder.setNeutralButton(R.string.azu_imgbed_key_clear, null)
        builder.apply {
            activity.setupDialogStuff(column, this, titleText = activity.getString(if (store.hasFile()) R.string.azu_imgbed_key_change else R.string.azu_imgbed_key)) { dialog ->
                fun say(text: String) {
                    status.text = text
                    status.visibility = View.VISIBLE
                }
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
                    activity.getAlertDialogBuilder()
                        .setPositiveButton(R.string.azu_imgbed_key_clear) { _, _ ->
                            ensureBackgroundThread {
                                store.clear()
                                AzuImgbedLink.store(activity).setLinked(null)
                                val q = AzuImgbedQueue.get(activity)
                                AzuImgbed.stop(activity)
                                if (q.count(AzuImgbedQueue.WAITING) > 0 || q.count(AzuImgbedQueue.UPLOADING) > 0) q.setPause(AzuImgbed.NO_KEY, null, null)
                                activity.runOnUiThread { onChanged() }
                            }
                            dialog.dismiss()
                        }
                        .setNegativeButton(org.fossify.commons.R.string.cancel, null)
                        .apply { activity.setupDialogStuff(AzuImgbedText.messageView(activity, activity.getString(R.string.azu_imgbed_key_clear_confirm)), this) }
                }
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { button ->
                    val key = AzuImgbedKey.normalize(input.text.toString())
                    val problem = AzuImgbedKey.problem(key)
                    if (problem != null) {
                        say(
                            when (problem) {
                                AzuImgbedKey.Problem.EMPTY -> activity.getString(R.string.azu_imgbed_key_empty)
                                AzuImgbedKey.Problem.NO_PREFIX -> activity.getString(R.string.azu_imgbed_key_bad_format)
                                AzuImgbedKey.Problem.BAD_CHAR -> activity.getString(R.string.azu_imgbed_key_bad_char)
                                AzuImgbedKey.Problem.WRONG_LENGTH -> activity.getString(R.string.azu_imgbed_key_bad_length, AzuImgbedKey.bodyLength(key))
                            }
                        )
                        return@setOnClickListener
                    }
                    button.isEnabled = false
                    say(activity.getString(R.string.azu_imgbed_key_checking))
                    ensureBackgroundThread {
                        val endpoint = AzuImgbedClient.endpoint(AzuImgbedEndpoint.override(activity))
                        val (result, message) = AzuImgbedClient.testKey(endpoint, AzuImgbedEndpoint.DEBUG_ALLOWED, key)
                        var saved = false
                        if (result == AzuImgbedClient.KeyCheck.OK) {
                            saved = try {
                                store.save(key)
                                AzuImgbedLink.store(activity).setLinked(null) // 手動貼的：不算「已連結」（取消連結時網站不知道是哪一把）
                                true
                            } catch (e: Exception) {
                                false
                            }
                            if (saved) {
                                val q = AzuImgbedQueue.get(activity)
                                val kind = q.pauseKind()
                                if (kind == AzuImgbed.NO_KEY || kind == AzuImgbedPolicy.PauseKind.KEY.name || kind == AzuImgbedPolicy.PauseKind.BANNED.name) {
                                    q.setPause(null, null, null)
                                    AzuImgbed.cancelPauseNotification(activity)
                                }
                                AzuImgbed.kick(activity)
                            }
                        }
                        activity.runOnUiThread {
                            if (activity.isDestroyed) return@runOnUiThread
                            button.isEnabled = true
                            when {
                                saved -> {
                                    input.setText("")
                                    clearClipboardIfKey(activity, key)
                                    dialog.dismiss()
                                    onChanged()
                                }

                                result == AzuImgbedClient.KeyCheck.OK -> say(activity.getString(R.string.azu_imgbed_key_save_failed))
                                result == AzuImgbedClient.KeyCheck.BAD_KEY -> say(activity.getString(R.string.azu_imgbed_key_bad))
                                result == AzuImgbedClient.KeyCheck.BANNED -> say(activity.getString(R.string.azu_imgbed_key_banned) + (message?.let { "\n" + activity.getString(R.string.azu_imgbed_server_says, it) } ?: ""))
                                result == AzuImgbedClient.KeyCheck.NETWORK -> say(activity.getString(R.string.azu_imgbed_key_network))
                                else -> say(activity.getString(R.string.azu_imgbed_key_other, message ?: "?"))
                            }
                        }
                    }
                }
            }
        }
    }

    /** 剪貼簿裡還是這把金鑰的話，試著清掉（有些鍵盤、剪貼簿 App 自己會留紀錄，清不到） */
    private fun clearClipboardIfKey(activity: Activity, key: String) {
        var cleared = false
        try {
            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = cm.primaryClip
            val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(activity)?.toString() else null
            if (text != null && AzuImgbedKey.normalize(text) == key) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) cm.clearPrimaryClip() else cm.setPrimaryClip(ClipData.newPlainText("", ""))
                cleared = true
            }
        } catch (ignored: Exception) {
        }
        activity.toast(if (cleared) R.string.azu_imgbed_key_clipboard else R.string.azu_imgbed_key_saved)
    }
}

/**
 * Azu 相簿 azu24：把檔案加進上傳排隊（看圖畫面的單張一鍵、格子多選的批次）。
 * 先在背景檢查（格式看檔頭、大小、位置去不去得掉、以前傳過沒），不能傳的列出原因、只排能傳的。
 */
object AzuImgbedAdd {
    private class Entry(val path: String, val name: String, val size: Long, val mtime: Long, val format: AzuImgbedPrepare.Format?, val bad: String?, var done: AzuImgbedQueue.Item? = null, var uri: String? = null)

    fun isAvailable(context: Context) = AzuPrefs.imgbedEnabled(context)

    fun start(activity: BaseSimpleActivity, paths: List<String>, single: Boolean) {
        if (!AzuPrefs.imgbedEnabled(activity)) return
        val unique = paths.distinct()
        if (unique.isEmpty()) return
        if (unique.size > AzuImgbedPolicy.MAX_BATCH) {
            activity.toast(activity.getString(R.string.azu_imgbed_too_many, AzuImgbedPolicy.MAX_BATCH))
            return
        }
        if (unique.size > 20) activity.toast(R.string.azu_imgbed_checking)
        ensureBackgroundThread {
            if (AzuImgbedKey.store(activity).state() != AzuImgbedKey.State.OK) {
                activity.runOnUiThread { activity.toast(R.string.azu_imgbed_need_key) }
                return@ensureBackgroundThread
            }
            val started = System.currentTimeMillis()
            val entries = check(activity, unique)
            android.util.Log.i("AzuImgbed", "checked ${entries.size} files in ${System.currentTimeMillis() - started} ms")
            activity.runOnUiThread {
                if (activity.isDestroyed || activity.isFinishing) return@runOnUiThread
                if (single) single(activity, entries.first()) else batch(activity, entries)
            }
        }
    }

    private fun check(context: Context, paths: List<String>): List<Entry> {
        val q = AzuImgbedQueue.get(context)
        val uris = mediaUris(context, paths)
        return paths.map { path ->
            val f = File(path)
            val c = AzuImgbedPrepare.check(f)
            val e = when (c) {
                is AzuImgbedPrepare.Check.Ok -> Entry(path, f.name, c.size, f.lastModified(), c.format, null)
                is AzuImgbedPrepare.Check.Bad -> Entry(path, f.name, f.length(), f.lastModified(), null, if (!f.exists()) "missing" else c.reason)
            }
            e.uri = uris[path]
            if (e.bad == null) e.done = q.findDone(path, e.size, e.mtime)
            e
        }
    }

    /** 路徑在系統媒體庫的 content:// 網址（路徑讀不到時改用它讀），一次查 200 個 */
    private fun mediaUris(context: Context, paths: List<String>): Map<String, String> {
        val out = HashMap<String, String>()
        try {
            val base = MediaStore.Files.getContentUri("external")
            for (chunk in paths.chunked(200)) {
                val sel = MediaStore.MediaColumns.DATA + " IN (" + chunk.joinToString(",") { "?" } + ")"
                context.contentResolver.query(base, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATA, MediaStore.Files.FileColumns.MEDIA_TYPE), sel, chunk.toTypedArray(), null)?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        val data = c.getString(1) ?: continue
                        val table = when (c.getInt(2)) {
                            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                            else -> base
                        }
                        out[data] = ContentUris.withAppendedId(table, id).toString()
                    }
                }
            }
        } catch (ignored: Exception) {
        }
        return out
    }

    private fun dialog(activity: BaseSimpleActivity, text: String, positive: Int, onPositive: () -> Unit, negative: Int = org.fossify.commons.R.string.cancel, onNegative: (() -> Unit)? = null, title: String? = null) {
        activity.getAlertDialogBuilder()
            .setPositiveButton(positive) { _, _ -> onPositive() }
            .setNegativeButton(negative) { _, _ -> onNegative?.invoke() }
            .apply { activity.setupDialogStuff(AzuImgbedText.messageView(activity, text), this, titleText = title ?: activity.getString(R.string.azu_imgbed_upload)) }
    }

    private fun single(activity: BaseSimpleActivity, e: Entry) {
        if (e.bad != null) {
            activity.getAlertDialogBuilder()
                .setPositiveButton(org.fossify.commons.R.string.ok, null)
                .apply { activity.setupDialogStuff(AzuImgbedText.messageView(activity, e.name + "\n" + AzuImgbedText.reason(activity, e.bad)), this, titleText = activity.getString(R.string.azu_imgbed_upload)) }
            return
        }
        fun go() = askVideo(activity, listOf(e)) { wifi -> enqueue(activity, listOf(e), wifi, autoCopy = true) }
        val done = e.done
        if (done != null) {
            dialog(activity, activity.getString(R.string.azu_imgbed_dup_one), R.string.azu_imgbed_use_old, {
                done.copyText(AzuPrefs.imgbedCopyBbcode(activity))?.let { AzuImgbed.copy(activity, it, activity.getString(R.string.azu_imgbed_copied_url)) }
            }, R.string.azu_imgbed_upload_again, { go() })
            return
        }
        go()
    }

    private fun batch(activity: BaseSimpleActivity, all: List<Entry>) {
        val ok = all.filter { it.bad == null }
        val bad = all.filter { it.bad != null }
        val badText = if (bad.isEmpty()) "" else "\n\n" + activity.getString(R.string.azu_imgbed_cannot, bad.size) + "\n" +
            bad.take(30).joinToString("\n") { "• ${it.name}：${AzuImgbedText.reason(activity, it.bad)}" } + if (bad.size > 30) "\n…" else ""
        if (ok.isEmpty()) {
            activity.getAlertDialogBuilder()
                .setPositiveButton(org.fossify.commons.R.string.ok, null)
                .apply { activity.setupDialogStuff(AzuImgbedText.messageView(activity, activity.getString(R.string.azu_imgbed_none_ok) + badText), this, titleText = activity.getString(R.string.azu_imgbed_upload)) }
            return
        }
        fun confirm(list: List<Entry>) {
            if (list.isEmpty()) return
            val bytes = list.sumOf { it.size }
            val hold = AzuPrefs.imgbedHold(activity)
            var text = activity.getString(R.string.azu_imgbed_confirm_body, list.size, bytes.formatSize(), AzuImgbedText.hold(activity, hold), AzuImgbedPolicy.estimateMinutes(list.size).toInt())
            if (AzuImgbedPolicy.exceedsOneDay(list.size, bytes)) text += "\n\n" + activity.getString(R.string.azu_imgbed_confirm_oneday)
            text += badText
            dialog(activity, text, R.string.azu_imgbed_upload, {
                askVideo(activity, list) { wifi -> enqueue(activity, list, wifi, autoCopy = false) }
            })
        }
        val dups = ok.count { it.done != null }
        if (dups > 0) {
            dialog(activity, activity.getString(R.string.azu_imgbed_dup_many, dups), R.string.azu_imgbed_skip_done, {
                confirm(ok.filter { it.done == null })
            }, R.string.azu_imgbed_upload_all_again, { confirm(ok) })
        } else {
            confirm(ok)
        }
    }

    /** 手機網路下有影片：問一次要不要等 Wi-Fi（設定了「只用 Wi-Fi」就不用問） */
    private fun askVideo(activity: BaseSimpleActivity, list: List<Entry>, then: (wifiVideos: Boolean) -> Unit) {
        val videos = list.filter { it.format?.video == true }
        if (videos.isEmpty() || AzuPrefs.imgbedWifiOnly(activity) || !AzuImgbed.isMetered(activity)) {
            then(false)
            return
        }
        dialog(activity, activity.getString(R.string.azu_imgbed_video_metered, videos.sumOf { it.size }.formatSize()), R.string.azu_imgbed_wait_wifi, { then(true) }, R.string.azu_imgbed_upload_now, { then(false) })
    }

    private fun enqueue(activity: BaseSimpleActivity, list: List<Entry>, wifiVideos: Boolean, autoCopy: Boolean) {
        val app = activity.applicationContext
        val hold = AzuPrefs.imgbedHold(app)
        ensureBackgroundThread {
            val started = System.currentTimeMillis()
            AzuImgbedQueue.get(app).add(list.map {
                AzuImgbedQueue.NewItem(it.path, it.uri, it.name, if (it.format?.video == true) "video" else "image", it.size, it.mtime, wifiVideos && it.format?.video == true)
            }, hold, autoCopy)
            android.util.Log.i("AzuImgbed", "queued ${list.size} files in ${System.currentTimeMillis() - started} ms")
            AzuImgbed.kick(app)
            activity.runOnUiThread {
                activity.toast(if (list.size == 1) app.getString(R.string.azu_imgbed_added) else app.getString(R.string.azu_imgbed_added_n, list.size))
            }
        }
    }
}
