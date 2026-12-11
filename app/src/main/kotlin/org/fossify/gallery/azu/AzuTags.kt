package org.fossify.gallery.azu

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.text.InputType
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.recycleBinPath
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.views.MyAppCompatCheckbox
import org.fossify.commons.views.MyEditText
import org.fossify.commons.views.MyTextView
import org.fossify.gallery.R
import org.fossify.gallery.activities.SearchActivity
import org.fossify.gallery.extensions.config
import java.io.File
import kotlin.math.roundToInt

/**
 * Azu 相簿：標籤。
 * - 一張照片（或影片）可以有好幾個標籤；標籤只存在 App 裡，不會寫進照片檔案，所以不會改到檔案。
 * - 用檔案路徑記。在 App 裡改名、搬移時會跟著走（跟「我的最愛」同一個地方處理）。
 * - 另外替每個有標籤的檔記「身分」（MediaStore ID＋大小＋修改時間，見 AzuTagLink）：用別的 App 搬或改名後，
 *   App 回到前景時會到 MediaStore 找回來、標籤跟過去（relinkInBackground）。舊版本留下的標籤第一次跑時自動補上身分。
 *   移除 App 一樣會不見。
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

    // 每個有標籤的檔的身分：路徑 → "MediaStore ID|大小|修改時間（秒）"（AzuTagLink.Ident.encode）
    private const val IDENT_PREFS = "azu_tags_ident"
    private fun identPrefs(context: Context) = context.applicationContext.getSharedPreferences(IDENT_PREFS, Context.MODE_PRIVATE)

    /** 從檔案本身讀大小和修改時間（還沒有 MediaStore ID 的話先記 0，下次 relink 時補） */
    private fun fileIdent(path: String, mediaStoreId: Long = 0L): AzuTagLink.Ident? {
        val f = File(path)
        if (!f.isFile) return null
        return AzuTagLink.Ident(mediaStoreId, f.length(), f.lastModified() / 1000L)
    }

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

    /** 有標籤的檔案路徑（給「標籤」虛擬資料夾用） */
    fun taggedPaths(context: Context): List<String> = synchronized(lock) { map(context).keys.toList() }

    // ---- 匯出／匯入（標籤只存在 App 裡，換手機、重裝前可以先匯出） ----

    private const val EXPORT_FORMAT = "azu-gallery-tags"
    private const val MAX_IMPORT_BYTES = 20L * 1024 * 1024
    private const val MAX_IMPORT_FILES = 200_000
    private const val MAX_IMPORT_TAGS_PER_FILE = 100
    private const val MAX_TAG_LENGTH = 100

    /** 這張照片在上鎖的資料夾裡（上鎖是一個資料夾一個資料夾設的，看它所在的資料夾） */
    private fun isInLockedFolder(context: Context, path: String) =
        context.config.isFolderProtected(path.substringBeforeLast('/'))

    /**
     * 寫成 JSON：{"format":…, "version":1, "tags":{"路徑":["標籤",…]}}。回傳寫了幾個檔案的標籤。
     * includeLocked = false 時，上鎖資料夾裡照片的標籤不寫進去（匯出的檔案放在「下載」，別的 App 也看得到）。
     */
    fun exportTo(context: Context, out: java.io.OutputStream, includeLocked: Boolean): Int {
        val (bytes, count) = buildExport(context, includeLocked)
        out.write(bytes)
        out.flush()
        return count
    }

    /** 先在記憶體裡做好 JSON，回傳（內容, 幾個檔案）；這樣沒東西可匯出時可以完全不建檔案 */
    private fun buildExport(context: Context, includeLocked: Boolean): Pair<ByteArray, Int> {
        val snapshot = synchronized(lock) { HashMap(map(context)) }
        if (!includeLocked) snapshot.keys.removeAll { isInLockedFolder(context, it) }
        val tags = org.json.JSONObject()
        snapshot.toSortedMap().forEach { (path, list) -> tags.put(path, org.json.JSONArray(list)) }
        val root = org.json.JSONObject()
            .put("format", EXPORT_FORMAT)
            .put("version", 1)
            .put("tags", tags)
        return root.toString(1).toByteArray(Charsets.UTF_8) to snapshot.size
    }

    /**
     * 讀匯出的 JSON，只加不刪：檔案還在的把標籤加上去，找不到的檔案略過。
     * 回傳 (加了幾個檔案, 略過幾個)；格式不對就丟例外。
     */
    fun importFrom(context: Context, file: File): Pair<Int, Int> {
        require(file.length() in 1..MAX_IMPORT_BYTES)
        val root = org.json.JSONObject(file.readText(Charsets.UTF_8))
        require(root.optString("format") == EXPORT_FORMAT)
        val tags = root.getJSONObject("tags")
        var skipped = 0
        val entries = LinkedHashMap<String, List<String>>()
        val keys = tags.keys()
        while (keys.hasNext()) {
            val path = keys.next()
            val array = tags.optJSONArray(path) ?: continue
            val list = (0 until minOf(array.length(), MAX_IMPORT_TAGS_PER_FILE)).map { array.optString(it).take(MAX_TAG_LENGTH) }
                .flatMap { parseInput(it) }   // 跟手打一樣的規則（不能有空白、拿掉開頭的 #）
            if (list.isEmpty()) continue
            // 只收一般的絕對路徑、而且檔案現在還在（換手機後路徑對不上的就略過）
            if (!path.startsWith("/") || "/../" in "$path/" || entries.size >= MAX_IMPORT_FILES || !File(path).isFile) {
                skipped++
                continue
            }
            entries[path] = list
        }
        // 一次寫進去（一個一個加的話，每加一個都要把全部標籤掃一遍、存一次，幾千張會很慢）
        addEach(context, entries)
        return entries.size to skipped
    }

    /**
     * 匯出到「下載」資料夾，回傳給使用者看的位置；失敗回傳 null。
     * 過濾後一筆都沒有時回傳 ""，而且不建檔案（例如對話框開著的時候資料夾剛好被上鎖）。
     */
    private fun exportToDownloads(context: Context, includeLocked: Boolean): String? {
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
        val name = "azu-tags-$stamp.json"
        return try {
            val (bytes, count) = buildExport(context, includeLocked)
            if (count == 0) return ""
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/json")
                    put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
                try {
                    resolver.openOutputStream(uri)?.use { it.write(bytes); it.flush() } ?: throw java.io.IOException()
                } catch (e: Exception) {
                    resolver.delete(uri, null, null)
                    throw e
                }
            } else {
                val dir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
                dir.mkdirs()
                File(dir, name).outputStream().use { it.write(bytes); it.flush() }
            }
            "${android.os.Environment.DIRECTORY_DOWNLOADS}/$name"
        } catch (e: Exception) {
            null
        }
    }

    /**
     * 匯出前先問：要不要包含上鎖資料夾裡照片的標籤（預設不勾）。
     * 匯出的檔案在「下載」資料夾，別的 App 讀得到，所以上鎖的預設不放進去。
     */
    private fun confirmExport(activity: Activity) {
        ensureBackgroundThread {
            val paths = taggedPaths(activity)
            val lockedCount = paths.count { isInLockedFolder(activity, it) }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                if (paths.isEmpty()) {
                    activity.toast(R.string.azu_tags_browse_empty)
                    return@runOnUiThread
                }
                val pad = dp(activity, 24)
                val holder = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(pad, dp(activity, 8), pad, 0)
                }
                holder.addView(MyTextView(activity).apply {
                    text = activity.getString(R.string.azu_tags_export_message, paths.size)
                })
                val checkbox = MyAppCompatCheckbox(activity).apply {
                    text = activity.getString(R.string.azu_tags_export_include_locked, lockedCount)
                    isChecked = false
                    isEnabled = lockedCount > 0
                    alpha = if (lockedCount > 0) 1f else 0.5f
                    minimumHeight = dp(activity, 44)
                }
                holder.addView(checkbox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(activity, 12)
                })
                activity.getAlertDialogBuilder()
                    .setPositiveButton(R.string.azu_tags_export_button) { _, _ ->
                        val includeLocked = checkbox.isChecked
                        // 全部都在上鎖資料夾又沒勾：不要寫一個空檔案還說「已匯出」
                        if (!includeLocked && lockedCount == paths.size) {
                            activity.toast(R.string.azu_tags_export_nothing, android.widget.Toast.LENGTH_LONG)
                            return@setPositiveButton
                        }
                        ensureBackgroundThread {
                            val where = exportToDownloads(activity, includeLocked)
                            activity.runOnUiThread {
                                if (where == null) {
                                    activity.toast(R.string.azu_tags_export_failed)
                                } else if (where.isEmpty()) {
                                    activity.toast(R.string.azu_tags_export_nothing, android.widget.Toast.LENGTH_LONG)
                                } else {
                                    activity.toast(activity.getString(R.string.azu_tags_exported, where), android.widget.Toast.LENGTH_LONG)
                                }
                            }
                        }
                    }
                    .setNegativeButton(org.fossify.commons.R.string.cancel, null)
                    .apply { activity.setupDialogStuff(holder, this, titleText = activity.getString(R.string.azu_tags_export)) }
            }
        }
    }

    private fun showExportImport(activity: Activity, onImported: () -> Unit) {
        val items = arrayOf(activity.getString(R.string.azu_tags_export), activity.getString(R.string.azu_tags_import))
        activity.getAlertDialogBuilder()
            .setTitle(R.string.azu_tags_export_import)
            .setItems(items) { _, which ->
                if (which == 0) {
                    confirmExport(activity)
                } else {
                    val base = activity as? org.fossify.commons.activities.BaseSimpleActivity ?: return@setItems
                    val start = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS).absolutePath
                    org.fossify.commons.dialogs.FilePickerDialog(base, start, pickFile = true) { path ->
                        ensureBackgroundThread {
                            val result = try {
                                importFrom(activity, File(path))
                            } catch (e: Exception) {
                                null
                            }
                            activity.runOnUiThread {
                                if (result == null) {
                                    activity.toast(R.string.azu_tags_import_failed)
                                } else {
                                    activity.toast(activity.getString(R.string.azu_tags_imported, result.first, result.second), android.widget.Toast.LENGTH_LONG)
                                    onImported()
                                }
                            }
                        }
                    }
                }
            }
            .setNegativeButton(org.fossify.commons.R.string.cancel, null)
            .show()
    }

    /**
     * 所有標籤和各有幾個檔案（只算檔案還在的），照名稱排。
     * includeLocked = false：上鎖資料夾裡的照片不算（「標籤」清單用，別人拿到手機也看不出上鎖的照片有什麼標籤）；
     * 編輯標籤的對話框要算進去，不然解鎖後打開那張照片，看不到也拿不掉它自己的標籤。
     */
    fun allTags(context: Context, includeLocked: Boolean = true): List<Pair<String, Int>> {
        val snapshot = synchronized(lock) { HashMap(map(context)) }
        val counts = LinkedHashMap<String, Pair<String, Int>>()
        snapshot.forEach { (path, tags) ->
            if (!File(path).exists()) return@forEach
            if (!includeLocked && isInLockedFolder(context, path)) return@forEach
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
    fun apply(context: Context, paths: List<String>, add: Collection<String>, remove: Collection<String>) =
        change(context, paths.associateWith { add }, remove)

    /** 匯入用：每個檔案加各自的標籤，整批只掃一次、存一次 */
    private fun addEach(context: Context, entries: Map<String, Collection<String>>) = change(context, entries, emptyList())

    private fun change(context: Context, adds: Map<String, Collection<String>>, remove: Collection<String>) = synchronized(lock) {
        val map = map(context)
        val editor = prefs(context).edit()
        val idents = identPrefs(context)
        val identEditor = idents.edit()
        // 已經有同名（不分大小寫）的標籤就用原本的寫法
        val existing = HashMap<String, String>()
        map.values.forEach { tags -> tags.forEach { existing.putIfAbsent(it.lowercase(), it) } }
        val removeKeys = remove.map { it.lowercase() }.toSet()
        adds.forEach { (path, add) ->
            val tags = map[path].orEmpty().filter { it.lowercase() !in removeKeys }.toMutableList()
            add.forEach { raw ->
                val tag = existing.getOrPut(raw.lowercase()) { raw }
                if (tags.none { it.equals(tag, ignoreCase = true) }) tags.add(tag)
            }
            if (tags.isEmpty()) {
                map.remove(path)
                editor.remove(path)
                identEditor.remove(path)
            } else {
                map[path] = tags
                editor.putString(path, tags.joinToString(SEPARATOR))
                if (!idents.contains(path)) fileIdent(path)?.let { identEditor.putString(path, it.encode()) }
            }
        }
        editor.apply()
        identEditor.apply()
    }

    /** 檔案在 App 裡改名、搬移：標籤跟著走 */
    fun move(context: Context, oldPath: String, newPath: String) = synchronized(lock) {
        if (oldPath == newPath) return@synchronized
        val map = map(context)
        val tags = map.remove(oldPath) ?: return@synchronized
        map[newPath] = tags
        prefs(context).edit().remove(oldPath).putString(newPath, tags.joinToString(SEPARATOR)).apply()
        val idents = identPrefs(context)
        val ident = idents.getString(oldPath, null)
        idents.edit().remove(oldPath).apply { if (ident != null) putString(newPath, ident) }.apply()
    }

    /** 資料夾改名：底下所有檔案的標籤跟著走 */
    fun moveFolder(context: Context, oldDir: String, newDir: String) = synchronized(lock) {
        val prefix = "$oldDir/"
        val map = map(context)
        val moved = map.keys.filter { it.startsWith(prefix) }
        if (moved.isEmpty()) return@synchronized
        val editor = prefs(context).edit()
        val idents = identPrefs(context)
        val identEditor = idents.edit()
        moved.forEach { oldPath ->
            val tags = map.remove(oldPath) ?: return@forEach
            val newPath = "$newDir/${oldPath.substring(prefix.length)}"
            map[newPath] = tags
            editor.remove(oldPath).putString(newPath, tags.joinToString(SEPARATOR))
            val ident = idents.getString(oldPath, null)
            identEditor.remove(oldPath)
            if (ident != null) identEditor.putString(newPath, ident)
        }
        editor.apply()
        identEditor.apply()
    }

    // ---- 別的 App 搬檔、改名後認回來 ----

    @Volatile
    private var lastRelink = 0L
    private val relinkRunning = java.util.concurrent.atomic.AtomicBoolean(false)

    /** App 回到前景時呼叫：最多一分鐘一次，在背景跑 */
    fun relinkInBackground(context: Context) {
        val app = context.applicationContext
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastRelink < 60_000L || isEmpty(app) || !relinkRunning.compareAndSet(false, true)) return
        lastRelink = now
        ensureBackgroundThread {
            try {
                relink(app)
            } catch (ignored: Exception) {
            } finally {
                relinkRunning.set(false)
            }
        }
    }

    /**
     * 1. 還在原位的：補上／更新身分（舊版本的標籤沒有身分，這一步就是自動遷移；在 App 裡編輯過的大小會變，也在這裡更新）
     * 2. 不在原位的：到 MediaStore 找身分一樣的，標籤搬過去。回傳搬了幾個。
     */
    fun relink(context: Context): Int {
        val app = context.applicationContext
        val tagged: Set<String>
        val saved = HashMap<String, AzuTagLink.Ident>()
        synchronized(lock) {
            tagged = map(app).keys.toSet()
            identPrefs(app).all.forEach { (k, v) -> AzuTagLink.Ident.decode(v as? String)?.let { saved[k] = it } }
        }
        if (tagged.isEmpty()) return 0
        val current = queryMediaStore(app)
        val byPath = current.associateBy { it.path }
        val orphans = HashMap<String, AzuTagLink.Ident>()
        val refreshed = HashMap<String, AzuTagLink.Ident>()
        val recycleBin = app.recycleBinPath
        for (path in tagged) {
            val old = saved[path]
            if (File(path).exists()) {
                val fresh = byPath[path]?.ident ?: fileIdent(path, old?.mediaStoreId ?: 0L) ?: continue
                if (fresh != old) refreshed[path] = fresh
            } else if (old != null && !temporarilyGone(path, recycleBin)) {
                orphans[path] = old
            }
        }
        val moves = AzuTagLink.relink(orphans, current, tagged)
        synchronized(lock) {
            val editor = identPrefs(app).edit()
            val stillTagged = map(app).keys
            refreshed.forEach { (path, ident) -> if (path in stillTagged) editor.putString(path, ident.encode()) }
            editor.apply()
        }
        moves.forEach { (oldPath, newPath) ->
            move(app, oldPath, newPath)
            byPath[newPath]?.let { identPrefs(app).edit().putString(newPath, it.ident.encode()).apply() }
        }
        return moves.size
    }

    /**
     * 檔案不在原位，但不是被別的 App 搬走：丟進回收桶（標籤留著等還原）、所在的記憶卡沒掛上。
     * 這些不拿去認別的檔，不然標籤會接到長得一樣的複本上。
     */
    private fun temporarilyGone(path: String, recycleBin: String): Boolean {
        if (File(recycleBin + path).exists()) return true
        val root = AzuTagLink.volumeRoot(path) ?: return false
        return !File(root).isDirectory
    }

    /** MediaStore 現在有的圖片、影片：路徑、ID、大小、修改時間（秒） */
    private fun queryMediaStore(context: Context): List<AzuTagLink.Item> {
        val out = ArrayList<AzuTagLink.Item>()
        val uri = android.provider.MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            android.provider.MediaStore.Files.FileColumns._ID,
            android.provider.MediaStore.Files.FileColumns.DATA,
            android.provider.MediaStore.Files.FileColumns.SIZE,
            android.provider.MediaStore.Files.FileColumns.DATE_MODIFIED,
        )
        val selection = "${android.provider.MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?)"
        val args = arrayOf(
            android.provider.MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
            android.provider.MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString(),
        )
        try {
            context.contentResolver.query(uri, projection, selection, args, null)?.use { c ->
                while (c.moveToNext()) {
                    val path = c.getString(1) ?: continue
                    out.add(AzuTagLink.Item(path, AzuTagLink.Ident(c.getLong(0), c.getLong(2), c.getLong(3))))
                }
            }
        } catch (ignored: Exception) {
        }
        return out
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
            val perPath = paths.map { tagsOf(activity, it).map { tag -> tag.lowercase() }.toSet() }
            // 學 Aves：這幾張已經有的標籤排最上面，其他照常用程度（張數多的）排
            val all = allTags(activity).sortedWith(
                compareByDescending<Pair<String, Int>> { (tag, _) -> perPath.count { tag.lowercase() in it } }
                    .thenByDescending { it.second }
            )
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
            val all = allTags(activity, includeLocked = false)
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
                    // 標籤只存在 App 裡：換手機、重裝前可以先匯出
                    .setNeutralButton(R.string.azu_tags_export_import) { _, _ ->
                        showExportImport(activity) { showBrowseDialog(activity) }
                    }
                    .apply {
                        activity.setupDialogStuff(scroll, this, titleText = activity.getString(R.string.azu_tags)) { dialog = it }
                    }
            }
        }
    }
}
