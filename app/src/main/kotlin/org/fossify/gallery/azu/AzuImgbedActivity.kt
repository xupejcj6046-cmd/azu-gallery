package org.fossify.gallery.azu

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.bumptech.glide.Glide
import com.bumptech.glide.request.RequestOptions
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.getProperBackgroundColor
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.views.MyTextView
import org.fossify.gallery.R
import org.fossify.gallery.activities.SettingsActivity
import org.fossify.gallery.activities.SimpleActivity
import java.io.File
import java.text.DateFormat
import java.util.Date

/**
 * Azu 相簿 azu24：上傳清單（上傳紀錄）。
 * 每筆一列：小縮圖、檔名、狀態、網址。點一列：複製網址／複製巴哈語法／重試／從清單移除；
 * 「待確認」那筆：到我的檔案看、再傳一次。上方：全部暫停／繼續、清掉已完成的、全部取消，
 * 整個排隊為什麼停了（金鑰失效、今天滿了……）也寫在上方。畫面開著時每秒重新讀一次排隊。
 */
class AzuImgbedActivity : SimpleActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private var items: List<AzuImgbedQueue.Item> = emptyList()
    private lateinit var banner: TextView
    private lateinit var bannerAction: TextView
    private lateinit var summary: TextView
    private lateinit var pauseButton: TextView
    private lateinit var empty: TextView
    private lateinit var adapter: Adapter
    private val timeFormat = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
    private var loading = false

    private class Header(val pauseKind: String?, val pauseUntil: Long?, val pauseMsg: String?, val userPaused: Boolean, val nextAllowed: Long, val metered: Boolean)

    private var header = Header(null, null, null, false, 0, false)

    private val tick = object : Runnable {
        override fun run() {
            load()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val textColor = getProperTextColor()
        val primary = getProperPrimaryColor()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getProperBackgroundColor())
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
        }
        val back = ImageView(this).apply {
            setImageResource(org.fossify.commons.R.drawable.ic_arrow_left_vector)
            setColorFilter(textColor)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            contentDescription = getString(org.fossify.commons.R.string.back)
            setOnClickListener { finish() }
        }
        val title = TextView(this).apply {
            setText(R.string.azu_imgbed_list)
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        }
        top.addView(back, LinearLayout.LayoutParams(dp(56), dp(56)))
        top.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        // 按鈕列：全部暫停／繼續、清掉已完成的、全部取消（跟設定頁一樣的純文字按鈕，不用色塊）
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), 0, dp(8), 0)
        }
        fun button(text: Int, onClick: () -> Unit) = TextView(this).apply {
            setText(text)
            setTextColor(primary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(8), dp(10), dp(8), dp(10))
            isClickable = true
            setBackgroundResource(android.R.drawable.list_selector_background)
            setOnClickListener { onClick() }
        }
        pauseButton = button(R.string.azu_imgbed_pause_all) { togglePause() }
        buttons.addView(pauseButton)
        buttons.addView(button(R.string.azu_imgbed_clear_done) { background { AzuImgbedQueue.get(this).clearDone() } })
        buttons.addView(button(R.string.azu_imgbed_cancel_all) { confirmCancelAll() })

        summary = TextView(this).apply {
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(16), 0, dp(16), dp(4))
        }
        banner = TextView(this).apply {
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(16), dp(8), dp(16), dp(4))
            visibility = View.GONE
        }
        bannerAction = button(R.string.azu_imgbed_open_settings) {}.apply {
            setPadding(dp(16), dp(4), dp(16), dp(8))
            visibility = View.GONE
        }
        empty = TextView(this).apply {
            setText(R.string.azu_imgbed_empty)
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(16), dp(24), dp(16), dp(24))
            visibility = View.GONE
        }
        adapter = Adapter()
        val list = ListView(this).apply {
            this.adapter = this@AzuImgbedActivity.adapter
            divider = null
            clipToPadding = false
            setOnItemClickListener { _, _, position, _ -> items.getOrNull(position)?.let { actions(it) } }
        }
        root.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(buttons)
        root.addView(summary)
        root.addView(banner)
        root.addView(bannerAction)
        root.addView(empty)
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        setupEdgeToEdge(padTopSystem = listOf(top), padBottomSystem = listOf(list))
    }

    override fun onResume() {
        super.onResume()
        AzuImgbed.kickAsync(this)
        handler.post(tick)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(tick)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun background(block: () -> Unit) = ensureBackgroundThread {
        try {
            block()
        } catch (ignored: Exception) {
        }
        runOnUiThread { load() }
    }

    private fun load() {
        if (loading) return
        loading = true
        val app = applicationContext
        ensureBackgroundThread {
            try {
                val q = AzuImgbedQueue.get(app)
                val list = q.all()
                val now = System.currentTimeMillis()
                val h = Header(q.pauseKind(), q.pauseUntil(), q.pauseMessage(), q.userPaused(), maxOf(q.window().nextAllowed(now), q.holdUntil()), AzuImgbed.isMetered(app))
                runOnUiThread {
                    loading = false
                    if (isDestroyed || isFinishing) return@runOnUiThread
                    items = list
                    header = h
                    show()
                }
            } catch (e: Exception) {
                loading = false
            }
        }
    }

    private fun show() {
        val waiting = items.count { it.state == AzuImgbedQueue.WAITING || it.state == AzuImgbedQueue.UPLOADING }
        val done = items.count { it.state == AzuImgbedQueue.DONE }
        val failed = items.count { it.state == AzuImgbedQueue.FAILED || it.state == AzuImgbedQueue.UNKNOWN }
        summary.text = getString(R.string.azu_imgbed_summary, waiting, done, failed)
        pauseButton.setText(if (header.userPaused) R.string.azu_imgbed_resume_all else R.string.azu_imgbed_pause_all)
        empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE

        val lines = ArrayList<String>()
        var action: Pair<Int, () -> Unit>? = null
        if (!AzuPrefs.imgbedEnabled(this)) {
            lines += getString(R.string.azu_imgbed_disabled)
            action = R.string.azu_imgbed_open_settings to { startActivity(Intent(this, SettingsActivity::class.java)) }
        } else if (header.userPaused) {
            lines += getString(R.string.azu_imgbed_user_paused)
        }
        val kind = header.pauseKind
        AzuImgbed.pauseTitle(this, kind)?.let { lines += it }
        if (AzuImgbed.isDaily(kind)) lines += getString(R.string.azu_imgbed_pause_daily_more, waiting)
        if (!header.pauseMsg.isNullOrBlank()) lines += getString(R.string.azu_imgbed_server_says, header.pauseMsg)
        when (kind) {
            AzuImgbed.NO_KEY, AzuImgbedPolicy.PauseKind.KEY.name -> action = R.string.azu_imgbed_open_settings to { startActivity(Intent(this, SettingsActivity::class.java)) }
            AzuImgbedPolicy.PauseKind.LONG.name -> action = R.string.azu_imgbed_change_30d to {
                background {
                    val q = AzuImgbedQueue.get(this)
                    q.shortenPending("30d")
                    q.setPause(null, null, null)
                    AzuImgbed.cancelPauseNotification(this)
                    AzuImgbed.kick(this)
                }
            }

            else -> if (AzuImgbed.isDaily(kind)) action = R.string.azu_imgbed_cancel_all to { confirmCancelAll() }
        }
        banner.text = lines.joinToString("\n")
        banner.visibility = if (lines.isEmpty()) View.GONE else View.VISIBLE
        if (action != null) {
            bannerAction.setText(action.first)
            val run = action.second
            bannerAction.setOnClickListener { run() }
            bannerAction.visibility = View.VISIBLE
        } else {
            bannerAction.visibility = View.GONE
        }
        adapter.notifyDataSetChanged()
    }

    private fun togglePause() {
        if (header.userPaused) AzuImgbed.resumeAll(this) else AzuImgbed.pauseAll(this)
        background { }
    }

    private fun confirmCancelAll() {
        getAlertDialogBuilder()
            .setPositiveButton(R.string.azu_imgbed_cancel_all) { _, _ ->
                AzuImgbed.stop(this)
                background {
                    val q = AzuImgbedQueue.get(this)
                    q.cancelPending()
                    q.setPause(null, null, null)
                    AzuImgbed.cancelPauseNotification(this)
                }
            }
            .setNegativeButton(org.fossify.commons.R.string.cancel, null)
            .apply { setupDialogStuff(AzuImgbedText.messageView(this@AzuImgbedActivity, getString(R.string.azu_imgbed_cancel_all_confirm)), this) }
    }

    /** 點一列：這一筆可以做的事 */
    private fun actions(item: AzuImgbedQueue.Item) {
        val list = ArrayList<Pair<String, () -> Unit>>()
        when (item.state) {
            AzuImgbedQueue.DONE -> {
                val link = if (item.isVideo) item.page ?: item.url else item.url
                link?.let { list += getString(R.string.azu_imgbed_copy_url_action) to { AzuImgbed.copy(this, it, getString(R.string.azu_imgbed_copied_url)) } }
                item.bbcode?.let { list += getString(R.string.azu_imgbed_copy_bbcode_action) to { AzuImgbed.copy(this, it, getString(R.string.azu_imgbed_copied_bbcode)) } }
            }

            AzuImgbedQueue.UNKNOWN -> {
                list += getString(R.string.azu_imgbed_open_mine) to { openMine() }
                list += getString(R.string.azu_imgbed_upload_again) to { retry(item) }
            }

            AzuImgbedQueue.FAILED, AzuImgbedQueue.PAUSED -> list += getString(R.string.azu_imgbed_retry) to { retry(item) }
            AzuImgbedQueue.WAITING -> if (item.wifi) list += getString(R.string.azu_imgbed_upload_now) to {
                background {
                    AzuImgbedQueue.get(this).clearWifi(listOf(item.id))
                    AzuImgbed.kick(this)
                }
            }
        }
        if (item.state != AzuImgbedQueue.UPLOADING) list += getString(R.string.azu_imgbed_remove) to { background { AzuImgbedQueue.get(this).remove(listOf(item.id)) } }
        if (list.isEmpty()) return
        val pad = dp(24)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        var dialog: AlertDialog? = null
        list.forEach { (label, run) ->
            column.addView(MyTextView(this).apply {
                text = label
                textSize = 16f
                setPadding(pad, dp(14), pad, dp(14))
                setBackgroundResource(android.R.drawable.list_selector_background)
                setOnClickListener {
                    dialog?.dismiss()
                    run()
                }
            })
        }
        getAlertDialogBuilder()
            .setNegativeButton(org.fossify.commons.R.string.cancel, null)
            .apply { setupDialogStuff(column, this, titleText = item.name) { dialog = it } }
    }

    private fun retry(item: AzuImgbedQueue.Item) = background {
        AzuImgbedQueue.get(this).retry(listOf(item.id))
        AzuImgbed.kick(this)
    }

    private fun openMine() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://azu-cat.com/me")))
        } catch (ignored: Exception) {
        }
    }

    // ---------------- 每一列 ----------------

    private fun statusText(item: AzuImgbedQueue.Item): String {
        val now = System.currentTimeMillis()
        val parts = ArrayList<String>()
        when (item.state) {
            AzuImgbedQueue.WAITING -> {
                val due = maxOf(item.nextAt, header.nextAllowed, header.pauseUntil ?: 0L)
                parts += when {
                    item.wifi && header.metered -> getString(R.string.azu_imgbed_s_wifi)
                    header.userPaused || header.pauseKind != null && header.pauseUntil == null -> getString(R.string.azu_imgbed_s_paused)
                    item.nextAt > now -> getString(R.string.azu_imgbed_s_retry_at, timeFormat.format(Date(item.nextAt)))
                    due > now && header.pauseKind != null -> getString(R.string.azu_imgbed_s_wait_quota) + "，" + getString(R.string.azu_imgbed_s_next, timeFormat.format(Date(due)))
                    due > now -> getString(R.string.azu_imgbed_s_next, timeFormat.format(Date(due)))
                    !AzuImgbed.running.get() -> getString(R.string.azu_imgbed_s_waiting) + "，" + getString(R.string.azu_imgbed_s_system)
                    else -> getString(R.string.azu_imgbed_s_waiting)
                }
                if (item.tries > 0 && item.reason != null) parts += AzuImgbedText.reason(this, item.reason)
            }

            AzuImgbedQueue.UPLOADING -> parts += getString(R.string.azu_imgbed_s_uploading)
            AzuImgbedQueue.DONE -> {
                parts += getString(R.string.azu_imgbed_s_done) + "，" + (item.expires?.let { getString(R.string.azu_imgbed_expires, timeFormat.format(Date(it))) } ?: AzuImgbedText.hold(this, "keep"))
            }

            AzuImgbedQueue.FAILED -> parts += getString(R.string.azu_imgbed_s_failed) + "：" + AzuImgbedText.reason(this, item.reason)
            AzuImgbedQueue.UNKNOWN -> parts += getString(R.string.azu_imgbed_s_unknown) + "：" + AzuImgbedText.reason(this, "unknown")
            AzuImgbedQueue.PAUSED -> parts += getString(R.string.azu_imgbed_s_paused)
        }
        if (!item.message.isNullOrBlank() && item.state != AzuImgbedQueue.DONE) parts += getString(R.string.azu_imgbed_server_says, item.message)
        item.note?.split(',')?.forEach {
            when (it) {
                "changed" -> parts += getString(R.string.azu_imgbed_note_changed)
                "trimmed" -> parts += getString(R.string.azu_imgbed_note_trimmed)
            }
        }
        if (item.gpsWarn) parts += getString(R.string.azu_imgbed_note_gps)
        return parts.joinToString("\n")
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = items[position].id

        private inner class Holder(val thumb: ImageView, val name: TextView, val status: TextView, val link: TextView)

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = convertView ?: LinearLayout(this@AzuImgbedActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(16), dp(10), dp(16), dp(10))
                val thumb = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
                addView(thumb, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(12) })
                val texts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                val textColor = getProperTextColor()
                val name = TextView(context).apply {
                    setTextColor(textColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    isSingleLine = true
                    ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                }
                val status = TextView(context).apply {
                    setTextColor(textColor)
                    alpha = 0.75f
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                }
                val link = TextView(context).apply {
                    setTextColor(getProperPrimaryColor())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    isSingleLine = true
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                texts.addView(name)
                texts.addView(status)
                texts.addView(link)
                addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                tag = Holder(thumb, name, status, link)
            }
            val h = row.tag as Holder
            val item = items[position]
            h.name.text = item.name
            h.status.text = statusText(item)
            val link = if (item.isVideo) item.page ?: item.url else item.url
            h.link.text = link ?: ""
            h.link.visibility = if (link == null) View.GONE else View.VISIBLE
            val file = File(item.path)
            if (h.thumb.getTag(R.id.azu_imgbed_thumb_path) == item.path) return row // 每秒重新整理時不重載縮圖
            h.thumb.setTag(R.id.azu_imgbed_thumb_path, item.path)
            if (file.exists()) {
                Glide.with(this@AzuImgbedActivity).load(file).apply(RequestOptions().centerCrop().override(dp(48))).into(h.thumb)
            } else {
                Glide.with(this@AzuImgbedActivity).clear(h.thumb)
                h.thumb.setImageDrawable(null)
            }
            return row
        }
    }
}
