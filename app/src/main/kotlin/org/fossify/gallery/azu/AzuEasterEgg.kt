package org.fossify.gallery.azu

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.VideoView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.gallery.R
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Azu 相簿：「關於」頁連點版本號 7 下的彩蛋。
 *
 * 從 GitHub 上的 easter-egg.json 讀清單，隨機挑一張圖（GIF 也可以）或一部影片全螢幕顯示。
 * 清單只收 https://i.azu-cat.com/ 的網址（使用者自己的圖床），其他網址會被略過。
 * 清單格式：{"items": ["https://i.azu-cat.com/xxx.jpg", "https://i.azu-cat.com/yyy.mp4"]}
 * 改清單不用更新 App（GitHub 的快取約 5 分鐘）。
 * 沒網路、清單是空的或圖讀不到時，改成 App 圖示配一句話。點一下畫面關閉。
 */
class AzuEasterEggActivity : Activity() {

    companion object {
        private const val LIST_URL = "https://raw.githubusercontent.com/xupejcj6046-cmd/azu-gallery/main/easter-egg.json"
        private const val ALLOWED_PREFIX = "https://i.azu-cat.com/"
        private val VIDEO_EXTENSIONS = setOf("mp4", "webm", "mkv", "3gp", "mov", "m4v")

        fun start(activity: Activity) {
            activity.startActivity(Intent(activity, AzuEasterEggActivity::class.java))
        }

        /** 讀清單；連不上回傳 null，清單是空的回傳空的 list */
        private fun fetchList(): List<String>? {
            var conn: HttpURLConnection? = null
            return try {
                conn = (URL(LIST_URL).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    setRequestProperty("User-Agent", "AzuGallery")
                }
                if (conn.responseCode == 404) return emptyList()
                if (conn.responseCode != 200) return null
                val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val arr = json.optJSONArray("items") ?: return emptyList()
                (0 until arr.length())
                    .mapNotNull { arr.optString(it, null)?.trim() }
                    .filter { it.startsWith(ALLOWED_PREFIX) && it.length > ALLOWED_PREFIX.length }
                    .distinct()
            } catch (_: Exception) {
                null
            } finally {
                conn?.disconnect()
            }
        }

        private fun isVideo(url: String): Boolean {
            val ext = Uri.parse(url).lastPathSegment?.substringAfterLast('.', "")?.lowercase() ?: ""
            return ext in VIDEO_EXTENSIONS
        }
    }

    private lateinit var root: FrameLayout
    private lateinit var imageView: ImageView
    private lateinit var videoView: VideoView
    private lateinit var progress: ProgressBar
    private lateinit var caption: TextView
    private lateinit var fallback: LinearLayout
    private lateinit var fallbackText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildViews()
        setContentView(root)

        val app = applicationContext
        ensureBackgroundThread {
            val list = fetchList()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when {
                    list == null -> showFallback(getString(R.string.azu_egg_offline))
                    list.isEmpty() -> showFallback(getString(R.string.azu_egg_empty))
                    else -> showItem(pickRandom(app, list))
                }
            }
        }
    }

    /** 隨機挑一個，盡量不要連續兩次一樣 */
    private fun pickRandom(context: Context, list: List<String>): String {
        val prefs = context.getSharedPreferences("azu_egg", Context.MODE_PRIVATE)
        val last = prefs.getString("last", null)
        val candidates = if (list.size > 1) list.filter { it != last } else list
        val chosen = candidates.random()
        prefs.edit().putString("last", chosen).apply()
        return chosen
    }

    private fun showItem(url: String) {
        caption.text = randomLine()
        if (isVideo(url)) {
            videoView.visibility = View.VISIBLE
            videoView.setOnPreparedListener { mp: MediaPlayer ->
                mp.isLooping = true
                progress.visibility = View.GONE
                caption.visibility = View.VISIBLE
                videoView.start()
            }
            videoView.setOnErrorListener { _, _, _ ->
                videoView.visibility = View.GONE
                showFallback(getString(R.string.azu_egg_load_failed))
                true
            }
            videoView.setVideoURI(Uri.parse(url))
        } else {
            imageView.visibility = View.VISIBLE
            // GIF 要明確用 asGif 讀，不然只會顯示第一格
            if (isGif(url)) {
                Glide.with(this).asGif().load(url).listener(imageListener()).into(imageView)
            } else {
                Glide.with(this).load(url).listener(imageListener()).into(imageView)
            }
        }
    }

    private fun isGif(url: String) = Uri.parse(url).lastPathSegment?.endsWith(".gif", ignoreCase = true) == true

    private fun <T : Drawable> imageListener() = object : RequestListener<T> {
        override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<T>, isFirstResource: Boolean): Boolean {
            runOnUiThread { showFallback(getString(R.string.azu_egg_load_failed)) }
            return false
        }

        override fun onResourceReady(resource: T, model: Any, target: Target<T>?, dataSource: DataSource, isFirstResource: Boolean): Boolean {
            progress.visibility = View.GONE
            caption.visibility = View.VISIBLE
            return false
        }
    }

    private fun showFallback(message: String) {
        if (isFinishing || isDestroyed) return
        progress.visibility = View.GONE
        imageView.visibility = View.GONE
        caption.visibility = View.GONE
        fallbackText.text = message
        fallback.visibility = View.VISIBLE
    }

    /** 隨機一句台詞，不要連續兩次一樣 */
    private fun randomLine(): String {
        val prefs = getSharedPreferences("azu_egg", Context.MODE_PRIVATE)
        val lines = resources.getStringArray(R.array.azu_egg_lines).toList()
        val last = prefs.getString("last_line", null)
        val chosen = (if (lines.size > 1) lines.filter { it != last } else lines).random()
        prefs.edit().putString("last_line", chosen).apply()
        return chosen
    }

    private fun dp(value: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun buildViews() {
        val match = FrameLayout.LayoutParams.MATCH_PARENT
        val wrap = FrameLayout.LayoutParams.WRAP_CONTENT
        root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            setOnClickListener { finish() }
        }

        imageView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
        }
        root.addView(imageView, FrameLayout.LayoutParams(match, match))

        videoView = VideoView(this).apply { visibility = View.GONE }
        root.addView(videoView, FrameLayout.LayoutParams(wrap, wrap, Gravity.CENTER))

        progress = ProgressBar(this)
        root.addView(progress, FrameLayout.LayoutParams(wrap, wrap, Gravity.CENTER))

        caption = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setShadowLayer(6f, 0f, 0f, Color.BLACK)
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        root.addView(caption, FrameLayout.LayoutParams(match, wrap, Gravity.BOTTOM).apply {
            setMargins(dp(24), 0, dp(24), dp(56))
        })

        fallback = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
        }
        val icon = ImageView(this).apply { setImageDrawable(applicationInfo.loadIcon(packageManager)) }
        fallback.addView(icon, LinearLayout.LayoutParams(dp(120), dp(120)))
        fallbackText = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            gravity = Gravity.CENTER
        }
        fallback.addView(fallbackText, LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = dp(20) })
        root.addView(fallback, FrameLayout.LayoutParams(match, wrap, Gravity.CENTER).apply {
            setMargins(dp(32), 0, dp(32), 0)
        })

        val hint = TextView(this).apply {
            text = getString(R.string.azu_egg_tap_to_close)
            setTextColor(0x99FFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
        }
        root.addView(hint, FrameLayout.LayoutParams(match, wrap, Gravity.BOTTOM).apply { bottomMargin = dp(20) })
    }
}
