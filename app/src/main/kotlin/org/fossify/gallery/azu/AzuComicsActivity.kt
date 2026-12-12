package org.fossify.gallery.azu

import android.content.res.Configuration
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.fossify.commons.extensions.getProperBackgroundColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.gallery.R
import org.fossify.gallery.activities.SimpleActivity
import java.io.File

/**
 * Azu 相簿：「漫畫檔」畫面（主畫面那一格點進來）。手機裡的漫畫壓縮檔照資料夾分組，點一本用看本打開。
 * 封面還沒做好的先放書本圖示，背景做好再換上去。
 */
class AzuComicsActivity : SimpleActivity() {

    private sealed class Item {
        class Header(val folder: String) : Item()
        class Entry(val file: File, var cover: File?, var pending: Boolean) : Item()
    }

    private lateinit var list: RecyclerView
    private lateinit var message: LinearLayout
    private lateinit var messageText: TextView
    private lateinit var messageButton: Button
    private var items: List<Item> = emptyList()
    private var recent: Map<String, AzuRecentBooks.Book> = emptyMap()
    private var cellWidth = 0
    private var loading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val textColor = getProperTextColor()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getProperBackgroundColor())
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
        }
        top.addView(ImageView(this).apply {
            setImageResource(org.fossify.commons.R.drawable.ic_arrow_left_vector)
            setColorFilter(textColor)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            contentDescription = getString(org.fossify.commons.R.string.back)
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(56), dp(56)))
        top.addView(TextView(this).apply {
            setText(R.string.azu_comics)
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val span = span()
        cellWidth = (resources.displayMetrics.widthPixels - dp(16)) / span - dp(8)
        list = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@AzuComicsActivity, span).apply {
                spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(position: Int) = if (items.getOrNull(position) is Item.Header) span else 1
                }
            }
            setPadding(dp(8), 0, dp(8), dp(16))
            clipToPadding = false
            adapter = Adapter()
        }
        messageText = TextView(this).apply {
            setTextColor(textColor)
            textSize = 15f
            gravity = Gravity.CENTER
        }
        messageButton = Button(this).apply {
            setText(R.string.azu_comics_grant)
            setOnClickListener { AzuComics.openAccessSettings(this@AzuComicsActivity) }
        }
        message = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(32), dp(24), dp(24))
            addView(messageText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(messageButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
            visibility = View.GONE
        }
        root.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(message, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        setupEdgeToEdge(padTopSystem = listOf(top), padBottomSystem = listOf(list))
    }

    override fun onResume() {
        super.onResume()
        load() // 看完回來：自訂封面、看到第幾頁可能變了
    }

    private fun span() = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) 6 else 3

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun load() {
        if (loading) return
        loading = true
        val app = applicationContext
        ensureBackgroundThread {
            val canSee = AzuComics.canSeeArchives(app)
            val books = if (canSee) AzuComics.books(app, AzuComics.scan(app)) else emptyList()
            val recentBooks = AzuRecentBooks.load(app).associateBy { it.target }
            val grouped = books.groupBy { it.file.parent.orEmpty() }
                .toSortedMap { a, b -> NaturalOrder.compare(a.substringAfterLast('/'), b.substringAfterLast('/')).let { if (it != 0) it else a.compareTo(b) } }
            val newItems = ArrayList<Item>()
            grouped.forEach { (folder, inFolder) ->
                newItems.add(Item.Header(folder))
                inFolder.sortedWith { a, b -> NaturalOrder.compare(a.file.name, b.file.name) }
                    .forEach { newItems.add(Item.Entry(it.file, it.cover, it.pending)) }
            }
            runOnUiThread {
                loading = false
                if (isDestroyed || isFinishing) return@runOnUiThread
                recent = recentBooks
                items = newItems
                list.adapter?.notifyDataSetChanged()
                when {
                    !canSee -> showMessage(getString(R.string.azu_comics_need_access), true)
                    newItems.isEmpty() -> showMessage(getString(R.string.azu_comics_empty), false)
                    else -> message.visibility = View.GONE
                }
                makePendingCovers()
            }
        }
    }

    private fun showMessage(text: String, withButton: Boolean) {
        messageText.text = text
        messageButton.visibility = if (withButton) View.VISIBLE else View.GONE
        message.visibility = View.VISIBLE
    }

    /** 還沒有封面的，背景一本一本做，做好就換上去 */
    private fun makePendingCovers() {
        val pending = items.withIndex().filter { (it.value as? Item.Entry)?.pending == true }
        if (pending.isEmpty()) return
        val app = applicationContext
        ensureBackgroundThread {
            for ((index, item) in pending) {
                if (isDestroyed || isFinishing) break
                val entry = item as Item.Entry
                val result = AzuBookCovers.autoForArchive(app, entry.file)
                runOnUiThread {
                    if (isDestroyed || isFinishing || items.getOrNull(index) !== entry) return@runOnUiThread
                    entry.pending = false
                    entry.cover = AzuBookCovers.customCover(app, entry.file.path) ?: (result as? AzuBookCovers.Auto.Ready)?.file
                    list.adapter?.notifyItemChanged(index)
                }
            }
        }
    }

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = items.size

        override fun getItemViewType(position: Int) = if (items[position] is Item.Header) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            if (viewType == 0) {
                val header = TextView(parent.context).apply {
                    setTextColor(getProperTextColor())
                    textSize = 15f
                    setPadding(dp(8), dp(16), dp(8), dp(6))
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                return object : RecyclerView.ViewHolder(header) {}
            }
            val cell = AzuComics.makeCell(parent.context, cellWidth)
            cell.root.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            cell.root.tag = cell
            return object : RecyclerView.ViewHolder(cell.root) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val item = items[position]) {
                is Item.Header -> (holder.itemView as TextView).text = item.folder.substringAfterLast('/')
                is Item.Entry -> {
                    val cell = holder.itemView.tag as AzuComics.Cell
                    cell.title.text = item.file.nameWithoutExtension
                    val progress = AzuComics.progressText(this@AzuComicsActivity, recent, item.file)
                    cell.progress.text = progress
                    cell.progress.visibility = if (progress.isEmpty()) View.GONE else View.VISIBLE
                    AzuComics.bindCover(cell.cover, item.cover, cellWidth)
                    cell.root.contentDescription = item.file.nameWithoutExtension
                    cell.root.setOnClickListener { AzuComics.open(this@AzuComicsActivity, item.file) }
                }
            }
        }
    }
}
