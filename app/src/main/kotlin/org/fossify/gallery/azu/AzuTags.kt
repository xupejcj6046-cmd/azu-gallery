package org.fossify.gallery.azu

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.text.InputType
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.views.MyAppCompatCheckbox
import org.fossify.commons.views.MyEditText
import org.fossify.commons.views.MyTextView
import org.fossify.gallery.R
import org.fossify.gallery.activities.SearchActivity
import java.io.File
import kotlin.math.roundToInt

/**
 * Azu 相簿：標籤。
 * - 一張照片（或影片）可以有好幾個標籤；標籤只存在 App 裡，不會寫進照片檔案，所以不會改到檔案。
 * - 用檔案路徑記。在 App 裡改名、搬移時會跟著走（跟「我的最愛」同一個地方處理）；
 *   用別的 App 搬或改名就會掉，移除 App 也會不見。
 * - 搜尋時打標籤名稱的一部分，或打「#標籤」（要整個一樣）可以找到。
 * - 標籤不能有空白（搜尋是用空白分開關鍵字的）；大小寫不分。
 */
object AzuTags {
    private const val PREFS = "azu_tags"
    private const val SEPARATOR = "\u001F"
    const val EXTRA_QUERY = "azu_search_query"

    private val lock = Any()
    private var loaded: HashMap<String, List<String>>? = null

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun map(context: Context): HashMap<String, List<String>> = synchronized(lock) {
        loaded?.let { return it }
        val result = HashMap<String, List<String>>()
        prefs(context).all.forEach { (path, value) ->
            val tags = (value as? String)?.split(SEPARATOR)?.filter { it.isNotEmpty() }.orEmpty()
            if (tags.isNotEmpty()) result[path] = tags
        }
        loaded = result
        result
    }

    fun isEmpty(context: Context) = synchronized(lock) { map(context).isEmpty() }

    fun tagsOf(context: Context, path: String): List<String> = synchronized(lock) { map(context)[path].orEmpty() }

    /** 這張有沒有這個標籤（整個一樣，不分大小寫） */
    fun hasTag(context: Context, path: String, tag: String) = tagsOf(context, path).any { it.equals(tag, ignoreCase = true) }

    /** 這張有沒有哪個標籤包含這個詞（word 要先轉小寫） */
    fun anyTagContains(context: Context, path: String, word: String) = tagsOf(context, path).any { it.lowercase().contains(word) }

    /** 所有標籤和各有幾個檔案（只算檔案還在的），照名稱排 */
    fun allTags(context: Context): List<Pair<String, Int>> {
        val snapshot = synchronized(lock) { HashMap(map(context)) }
        val counts = LinkedHashMap<String, Pair<String, Int>>()
        snapshot.forEach { (path, tags) ->
            if (!File(path).exists()) return@forEach
            tags.forEach { tag ->
                val key = tag.lowercase()
                val old = counts[key]
                counts[key] = (old?.first ?: tag) to (old?.second ?: 0) + 1
            }
        }
        return counts.values.sortedWith { a, b -> NaturalOrder.compare(a.first, b.first) }
    }

    /** 把使用者打的字拆成標籤：用空白、逗號、頓號分開，開頭的 # 拿掉 */
    fun parseInput(text: String): List<String> =
        text.split(Regex("[\\s\\u3000,，、]+")).map { it.trim().trimStart('#', '＃') }.filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }

    /** 幫這些檔案加上／拿掉標籤 */
    fun apply(context: Context, paths: List<String>, add: Collection<String>, remove: Collection<String>) = synchronized(lock) {
        val map = map(context)
        val editor = prefs(context).edit()
        // 已經有同名（不分大小寫）的標籤就用原本的寫法
        val existing = HashMap<String, String>()
        map.values.forEach { tags -> tags.forEach { existing.putIfAbsent(it.lowercase(), it) } }
        val removeKeys = remove.map { it.lowercase() }.toSet()
        paths.forEach { path ->
            val tags = map[path].orEmpty().filter { it.lowercase() !in removeKeys }.toMutableList()
            add.forEach { raw ->
                val tag = existing.getOrPut(raw.lowercase()) { raw }
                if (tags.none { it.equals(tag, ignoreCase = true) }) tags.add(tag)
            }
            if (tags.isEmpty()) {
                map.remove(path)
                editor.remove(path)
            } else {
                map[path] = tags
                editor.putString(path, tags.joinToString(SEPARATOR))
            }
        }
        editor.apply()
    }

    /** 檔案在 App 裡改名、搬移：標籤跟著走 */
    fun move(context: Context, oldPath: String, newPath: String) = synchronized(lock) {
        if (oldPath == newPath) return@synchronized
        val map = map(context)
        val tags = map.remove(oldPath) ?: return@synchronized
        map[newPath] = tags
        prefs(context).edit().remove(oldPath).putString(newPath, tags.joinToString(SEPARATOR)).apply()
    }

    /** 資料夾改名：底下所有檔案的標籤跟著走 */
    fun moveFolder(context: Context, oldDir: String, newDir: String) = synchronized(lock) {
        val prefix = "$oldDir/"
        val map = map(context)
        val moved = map.keys.filter { it.startsWith(prefix) }
        if (moved.isEmpty()) return@synchronized
        val editor = prefs(context).edit()
        moved.forEach { oldPath ->
            val tags = map.remove(oldPath) ?: return@forEach
            val newPath = "$newDir/${oldPath.substring(prefix.length)}"
            map[newPath] = tags
            editor.remove(oldPath).putString(newPath, tags.joinToString(SEPARATOR))
        }
        editor.apply()
    }

    // ---- 畫面 ----

    private fun dp(context: Context, value: Int) = (value * context.resources.displayMetrics.density).roundToInt()

    /**
     * 幫選到的檔案加、拿掉標籤的對話框。
     * 上面打字新增（可以一次打好幾個），下面是已經有的標籤，打勾 = 選到的檔案都有。
     * 只有動過的勾才會套用，所以「有些有、有些沒有」的標籤不去碰就不會變。
     */
    fun showEditDialog(activity: Activity, paths: List<String>, onDone: () -> Unit = {}) {
        if (paths.isEmpty()) return
        ensureBackgroundThread {
            val all = allTags(activity)
            val perPath = paths.map { tagsOf(activity, it).map { tag -> tag.lowercase() }.toSet() }
            activity.runOnUiThread {
                if (activity.isDestroyed || activity.isFinishing) return@runOnUiThread
                val pad = dp(activity, 24)
                val column = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(pad, dp(activity, 8), pad, 0)
                }
                val input = MyEditText(activity).apply {
                    hint = activity.getString(R.string.azu_tags_new_hint)
                    inputType = InputType.TYPE_CLASS_TEXT
                    setSingleLine(true)
                }
                column.addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

                if (all.isEmpty()) {
                    column.addView(MyTextView(activity).apply {
                        text = activity.getString(R.string.azu_tags_none_yet)
                        setPadding(0, dp(activity, 12), 0, dp(activity, 8))
                    })
                }

                val touched = HashMap<String, Boolean>()
                all.forEach { (tag, count) ->
                    val key = tag.lowercase()
                    val have = perPath.count { key in it }
                    val box = MyAppCompatCheckbox(activity).apply {
                        text = when {
                            have == 0 || have == paths.size -> activity.getString(R.string.azu_tags_item, tag, count)
                            else -> activity.getString(R.string.azu_tags_item_partial, tag, count, have, paths.size)
                        }
                        val initial = have == paths.size
                        isChecked = initial
                        minimumHeight = dp(activity, 44)
                        // 勾回原本的樣子就當作沒動過
                        setOnCheckedChangeListener { _, checked ->
                            if (checked == initial) touched.remove(tag) else touched[tag] = checked
                        }
                    }
                    column.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                }

                val scroll = ScrollView(activity).apply { addView(column) }
                val title = if (paths.size == 1) {
                    activity.getString(R.string.azu_tags)
                } else {
                    activity.getString(R.string.azu_tags_title_many, paths.size)
                }
                activity.getAlertDialogBuilder()
                    .setPositiveButton(org.fossify.commons.R.string.ok) { _, _ ->
                        val add = parseInput(input.text.toString()) + touched.filterValues { it }.keys
                        val remove = touched.filterValues { !it }.keys
                        if (add.isEmpty() && remove.isEmpty()) return@setPositiveButton
                        ensureBackgroundThread {
                            apply(activity, paths, add, remove)
                            activity.runOnUiThread {
                                if (!activity.isDestroyed) {
                                    activity.toast(R.string.azu_tags_saved)
                                    onDone()
                                }
                            }
                        }
                    }
                    .setNegativeButton(org.fossify.commons.R.string.cancel, null)
                    .apply { activity.setupDialogStuff(scroll, this, titleText = title) }
            }
        }
    }

    /** 列出所有標籤；點一個就去搜尋畫面看有這個標籤的檔案 */
    fun showBrowseDialog(activity: Activity) {
        ensureBackgroundThread {
            val all = allTags(activity)
            activity.runOnUiThread {
                if (activity.isDestroyed || activity.isFinishing) return@runOnUiThread
                val pad = dp(activity, 24)
                val column = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(pad, dp(activity, 8), pad, 0)
                }
                var dialog: androidx.appcompat.app.AlertDialog? = null
                if (all.isEmpty()) {
                    column.addView(MyTextView(activity).apply { text = activity.getString(R.string.azu_tags_browse_empty) })
                }
                all.forEach { (tag, count) ->
                    column.addView(MyTextView(activity).apply {
                        text = activity.getString(R.string.azu_tags_item, tag, count)
                        textSize = 16f
                        minimumHeight = dp(activity, 48)
                        gravity = android.view.Gravity.CENTER_VERTICAL
                        setOnClickListener {
                            dialog?.dismiss()
                            activity.startActivity(
                                Intent(activity, SearchActivity::class.java).putExtra(EXTRA_QUERY, "#$tag")
                            )
                        }
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                }
                val scroll = ScrollView(activity).apply { addView(column) }
                activity.getAlertDialogBuilder()
                    .setPositiveButton(org.fossify.commons.R.string.ok, null)
                    .apply {
                        activity.setupDialogStuff(scroll, this, titleText = activity.getString(R.string.azu_tags)) { dialog = it }
                    }
            }
        }
    }
}
