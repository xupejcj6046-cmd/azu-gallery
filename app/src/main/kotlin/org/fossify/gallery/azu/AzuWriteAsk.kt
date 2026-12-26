package org.fossify.gallery.azu

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import org.fossify.commons.extensions.getParentPath
import org.fossify.commons.extensions.hasProperStoredFirstParentUri
import org.fossify.commons.extensions.isAccessibleWithSAFSdk30

/**
 * azu27 第九輪（實測發現的舊問題①、③）：Android 11 以上，改寫照片之前要先跟系統要哪幾筆的寫入授權
 * （MediaStore.createWriteRequest，一個系統確認框）。
 *
 * ① 多選旋轉原本什麼都不問就開始：別的 App 建的照片、所在資料夾又沒給過資料夾授權時，每一張都寫不進去，
 *    卻已經先留了原圖備份、標成「編輯過」。改成動手前把現在寫不進去的挑出來一次問完，不給就整批不做。
 * ③ 另存成新檔名時，原本照樣送寫入請求——目標還不存在，媒體庫查不到，就拿編號 0 的網址去問，
 *    系統確認框問的是一筆不存在的東西。改成目標不存在不問；存在，只問媒體庫裡真的查得到的那一筆。
 *
 * 判斷（[beforeRewrite]、[beforeSaveTo]、[unique]、[collectionOf]）不碰系統，單元測試直接跑；查媒體庫、查授權在 [look]。
 *
 * azu27 第十輪（Codex 抽查 A3）：多選旋轉查不到授權對象的還是直接開始。
 * - 原本只分「要問」和「不用問」：媒體庫查不到那一筆（查詢出錯、同一個路徑不只一筆、不是圖片／影片／音樂）的沒有東西可以問，
 *   就當成不用問、照樣動手，輪到它才寫不進去。現在每一張分三種（[State]）：已可寫、需要授權、無法確認；
 *   無法確認的動手前就明確略過、告訴使用者是哪幾張，其餘照做（[plan]、[outcome]）。整個查不出來＝全部無法確認（[unknown]）。
 * - 選到的照片裡有 OTG 的，原本只問第一張那一顆的資料夾授權就直接開始：另一顆（記憶卡和 OTG 混選）沒問，
 *   Android 11 以上連其餘照片的系統寫入授權也跳過。現在要資料夾授權的磁碟一顆一顆問完（[rootSamples]、[askEach]），
 *   之後其餘照片照樣走上面那一套。
 * 整個順序寫在 [flow]（要碰的系統由 [Io] 給，單元測試給假的照情境跑），畫面那邊（azuAskWriteFirst）只接線。
 */
object AzuWriteAsk {
    /** Android 11：分區儲存開始的版本，更舊的不用這一套 */
    const val SCOPED_SDK = 30

    /** 一次查幾個路徑（SQLite 一次最多 999 個參數） */
    const val CHUNK = 500

    /**
     * 一張要改寫的照片，動手前查到的狀況。
     * [uri]：媒體庫裡路徑完全一樣、而且只有一筆的那一筆；查不到、同一個路徑不只一筆、不是圖片／影片／音樂是 null（沒有東西可以拿去問）。
     * [mine]：那一筆是這個 App 自己建的（照路徑就寫得進去，不用問）。
     * [granted]：已經有那一筆的寫入授權（這次開機問過、使用者允許了）。
     * [folderWay]：這個位置已經給過資料夾授權，App 會走資料夾那條寫。
     * [writable]（azu27 第十輪）：照路徑探過、現在就寫得進去。只有上面三種都不是、又沒有 [uri] 可以問的才探（[needsProbe]）：
     * App 自己資料夾、回收桶裡的檔不在媒體庫，照路徑就寫得進去。
     */
    data class Photo<U>(
        val path: String, val uri: U?, val mine: Boolean = false, val granted: Boolean = false, val folderWay: Boolean = false,
        val writable: Boolean = false,
    )

    /** 一張要改寫的照片現在的狀況（azu27 第十輪，Codex 抽查 A3） */
    enum class State {
        /** 已可寫：自己建的、已經允許過、有資料夾授權可走，或照路徑探過寫得進去 */
        READY,

        /** 需要授權：媒體庫查得到那一筆，可以跟系統要它的寫入授權 */
        ASK,

        /** 無法確認：現在寫不進去，也沒有東西可以拿去問（媒體庫查不到、查詢出錯、同一個路徑不只一筆、不是圖片／影片／音樂） */
        UNSURE,
    }

    /** [p] 是哪一種。有 [Photo.uri] 可以問的一律問（跟第九輪一樣），沒有的才看探到的 [Photo.writable] */
    fun <U : Any> stateOf(p: Photo<U>): State = when {
        p.mine || p.granted || p.folderWay -> State.READY
        p.uri != null -> State.ASK
        p.writable -> State.READY
        else -> State.UNSURE
    }

    /** 要不要照路徑探一次寫不寫得進去（[look] 用）：已經知道可寫的、有東西可以問的都不用探 */
    fun needsProbe(hasUri: Boolean, mine: Boolean, granted: Boolean, folderWay: Boolean): Boolean = !hasUri && !mine && !granted && !folderWay

    /**
     * 多選改寫動手之前的打算（azu27 第十輪，Codex 抽查 A3）。
     * [ask]：要跟系統一次問完的那幾筆（同一筆只問一次）；[go]：授權拿到之後可以動手的（已可寫的＋需要授權的）；
     * [unsure]：無法確認、這次明確略過的。[go]、[unsure] 都照原本的順序，每一張只會在其中一邊。
     */
    class Plan<U>(val ask: List<U>, val go: List<String>, val unsure: List<String>)

    /**
     * 原地改寫 [photos]（多選旋轉）之前的打算。Android 10 以下、有「所有檔案」權限的照路徑就寫得進去：全部可以動手、不用問。
     * 其他照 [stateOf] 一張一張分（只走一遍）。
     */
    fun <U : Any> plan(sdk: Int, allFiles: Boolean, photos: List<Photo<U>>): Plan<U> {
        if (sdk < SCOPED_SDK || allFiles) return Plan(emptyList(), photos.map { it.path }, emptyList())
        val ask = LinkedHashSet<U>()
        val go = ArrayList<String>()
        val unsure = ArrayList<String>()
        for (p in photos) {
            when (stateOf(p)) {
                State.READY -> go.add(p.path)
                State.ASK -> {
                    p.uri?.let { ask.add(it) }
                    go.add(p.path)
                }
                State.UNSURE -> unsure.add(p.path)
            }
        }
        return Plan(ask.toList(), go, unsure)
    }

    /** 整個查不出來（查媒體庫、查授權的那一段丟了例外）：每一張都是無法確認，一張都不動 */
    fun <U> unknown(paths: List<String>): Plan<U> = Plan(emptyList(), emptyList(), paths)

    /**
     * 原地改寫 [photos]（多選旋轉）之前，要一次問完的那幾筆；空的 = 不用問（[plan] 的 [Plan.ask]）。
     * Android 10 以下、有「所有檔案」權限的不用問；自己建的、已經允許過的、有資料夾授權可走的不問；
     * 媒體庫查不到的沒有東西可以問（azu27 第十輪起：探不出寫得進去的就是無法確認，動手前略過，見 [plan]）。同一筆只問一次，順序照 [photos]。
     */
    fun <U : Any> beforeRewrite(sdk: Int, allFiles: Boolean, photos: List<Photo<U>>): List<U> = plan(sdk, allFiles, photos).ask

    /**
     * 問完之後要做什麼（azu27 第十輪，Codex 抽查 A3）。[go]：動手的那幾張（空的 = 一張都不動）；
     * [skipped]：無法確認、略過的（要告訴使用者是哪幾張）；[denied]：要問的沒有拿到授權（整批不做）。
     */
    class Outcome(val go: List<String>, val skipped: List<String>, val denied: Boolean)

    /**
     * [granted]：系統寫入授權問到的答案；不用問（[Plan.ask] 是空的）傳 null。
     * 要問的沒拿到（拒絕、確認框跳不出來）：整批不做（跟第九輪一樣），什麼都還沒動。
     * 其他：[Plan.go] 動手，[Plan.unsure] 略過。
     */
    fun <U> outcome(plan: Plan<U>, granted: Boolean?): Outcome =
        if (plan.ask.isNotEmpty() && granted != true) Outcome(emptyList(), emptyList(), denied = true)
        else Outcome(plan.go, plan.unsure, denied = false)

    /** 問完之後要跟使用者說什麼（[sayOf]） */
    enum class Say {
        /** 不用說：都可以動手，或使用者自己在資料夾選擇畫面按了取消 */
        NOTHING,

        /** 沒有拿到修改這些照片的權限，一張都沒有動 */
        DENIED,

        /** 有幾張無法確認、略過了，其餘照常處理 */
        UNSURE_SOME,

        /** 選的每一張都無法確認，一張都沒有動 */
        UNSURE_ALL,
    }

    /** [o] 這個結果要跟使用者說哪一種話 */
    fun sayOf(o: Outcome): Say = when {
        o.denied -> Say.DENIED
        o.skipped.isEmpty() -> Say.NOTHING
        o.go.isEmpty() -> Say.UNSURE_ALL
        else -> Say.UNSURE_SOME
    }

    /** 記憶卡那一顆（[treeRoot]） */
    const val ROOT_SD = "sd"

    /** OTG 那一顆（[treeRoot]） */
    const val ROOT_OTG = "otg"

    /**
     * 這張在哪一顆要先拿資料夾授權的磁碟上（[rootSamples] 用）。[needsTree]：這個路徑要走資料夾授權才寫得進去
     * （Android 10 以下的記憶卡、各版本的 OTG）；[onOtg]：在 OTG 上。不用資料夾授權的是 null；
     * 記憶卡、OTG 各有各的授權，各算一顆。
     */
    fun treeRoot(needsTree: Boolean, onOtg: Boolean): String? = when {
        !needsTree -> null
        onOtg -> ROOT_OTG
        else -> ROOT_SD
    }

    /**
     * 要先拿資料夾授權的磁碟（記憶卡、OTG）各挑一張當代表，照 [paths] 的順序：一顆問一次。
     * [rootOf]：這張在哪一顆要資料夾授權的磁碟上；不用的回傳 null。
     * azu27 第十輪（Codex 抽查 A3）：原本只拿第一張要授權的去問，另一顆上的沒問就開始。
     */
    fun <R : Any> rootSamples(paths: List<String>, rootOf: (String) -> R?): List<String> {
        val seen = HashSet<R>()
        val samples = ArrayList<String>()
        for (p in paths) {
            val root = rootOf(p) ?: continue
            if (seen.add(root)) samples.add(p)
        }
        return samples
    }

    /**
     * 一個一個問（[ask] 問一個，答案交給它拿到的回呼；可能當場回、也可能之後才回）。
     * 都答應了 [done] 拿到 true；有一個沒答應就停下，後面的不再問，[done] 拿到 false。[done] 只會叫一次。
     */
    fun <T> askEach(items: List<T>, ask: (T, (Boolean) -> Unit) -> Unit, done: (Boolean) -> Unit) {
        fun from(i: Int) {
            if (i >= items.size) {
                done(true)
                return
            }
            ask(items[i]) { ok -> if (ok) from(i + 1) else done(false) }
        }
        from(0)
    }

    /** [flow] 要碰的系統：畫面給真的，單元測試給假的 */
    class Io<U : Any>(
        /** 這張在哪一顆要先拿資料夾授權的磁碟上（記憶卡、OTG）；不用的是 null */
        val rootOf: (String) -> Any?,
        /** 拿這一張去問它那一顆磁碟的資料夾授權；答案交給回呼（已經有授權的當場回 true） */
        val askRoot: (String, (Boolean) -> Unit) -> Unit,
        val sdk: Int,
        /** 有沒有「所有檔案」權限 */
        val allFiles: () -> Boolean,
        /** 查每一張現在的狀況（[look]）；[flow] 會在 [background] 裡叫 */
        val look: (List<String>) -> List<Photo<U>>,
        /** 跟系統一次問完這幾筆的寫入授權（一個確認框）；答案交給回呼 */
        val askWrite: (List<U>, (Boolean) -> Unit) -> Unit,
        /** 丟到背景執行緒做 */
        val background: (() -> Unit) -> Unit,
        /** 回到主執行緒做 */
        val main: (() -> Unit) -> Unit,
    )

    /**
     * 多選改寫（旋轉）動手之前把授權拿齊，[done] 拿到結果（[Outcome]）。順序：
     * 1. 要資料夾授權的磁碟（記憶卡、OTG）一顆一顆問（[rootSamples]、[askEach]）。有一顆沒給：一張都不動
     *    （[Outcome.denied] 是 false：使用者自己在資料夾選擇畫面按了取消，不另外提示，跟原本一樣）。
     * 2. Android 10 以下、有「所有檔案」權限：全部可以動手。
     * 3. 其他（Android 11 以上）：在背景查每一張的狀況、分三種（[plan]）；查的時候丟了例外＝全部無法確認（[unknown]）。
     *    要問的一次問完；沒給就一張都不動。無法確認的略過，其餘動手（[outcome]）。
     * 這時什麼都還沒動（沒有備份、沒有標記）。
     */
    fun <U : Any> flow(paths: List<String>, io: Io<U>, done: (Outcome) -> Unit) {
        askEach(rootSamples(paths, io.rootOf), io.askRoot) { roots ->
            if (!roots) {
                done(Outcome(emptyList(), emptyList(), denied = false))
            } else if (io.sdk < SCOPED_SDK || io.allFiles()) {
                done(Outcome(paths, emptyList(), denied = false))
            } else {
                io.background {
                    val planned = try {
                        plan(io.sdk, io.allFiles(), io.look(paths))
                    } catch (e: Exception) {
                        unknown<U>(paths)
                    }
                    io.main {
                        if (planned.ask.isEmpty()) {
                            done(outcome(planned, null))
                        } else {
                            io.askWrite(planned.ask) { granted -> done(outcome(planned, granted)) }
                        }
                    }
                }
            }
        }
    }

    /**
     * 另存到一個目標之前要問的。[targetExists]：那個檔名現在有沒有檔——沒有就是建立新檔，不問；
     * 有，只問媒體庫裡真的查得到的那一筆（[uri]），查不到（null）也不問。
     */
    fun <U : Any> beforeSaveTo(sdk: Int, allFiles: Boolean, targetExists: Boolean, uri: U?): List<U> =
        if (sdk < SCOPED_SDK || allFiles || !targetExists || uri == null) emptyList() else listOf(uri)

    /** 媒體庫的一筆：編號、媒體庫把它當成哪一種（[collectionOf]）、建立它的 App（不知道是 null） */
    data class Row(val id: Long, val mediaType: Int, val owner: String?)

    /**
     * [rows]：媒體庫查到的每一筆（路徑、那一筆）。回傳只查到一筆的那些路徑；同一個路徑查到不同的兩筆
     * （分不出哪一筆才是這個檔）不回傳。
     */
    fun unique(rows: List<Pair<String, Row>>): Map<String, Row> {
        val byPath = HashMap<String, MutableSet<Row>>()
        for ((path, row) in rows) byPath.getOrPut(path) { LinkedHashSet() }.add(row)
        val out = HashMap<String, Row>()
        for ((path, found) in byPath) if (found.size == 1) out[path] = found.first()
        return out
    }

    /** 系統只收圖片、影片、音樂這三種的寫入請求（照媒體庫自己記的種類，不看副檔名） */
    enum class Collection { IMAGES, VIDEO, AUDIO }

    /** 媒體庫的種類欄（MediaStore.Files.FileColumns.MEDIA_TYPE：1 圖片、2 音樂、3 影片）→ 哪一個集合；其他（0 不是媒體、字幕、播放清單…）是 null */
    fun collectionOf(mediaType: Int): Collection? = when (mediaType) {
        1 -> Collection.IMAGES
        2 -> Collection.AUDIO
        3 -> Collection.VIDEO
        else -> null
    }

    /**
     * 查 [paths] 每一張現在的狀況（Android 11 以上才叫；要查媒體庫，多張的在背景執行緒叫）。
     * 媒體庫一批查 [CHUNK] 個路徑，資料夾授權一個資料夾查一次，不是一張查一次。查詢出錯的那一批當成查不到
     * （azu27 第十輪：查不到、又探不出寫得進去的就是無法確認，見 [stateOf]——原本查不到的直接當成不用問）。
     */
    fun look(context: Context, paths: List<String>): List<Photo<Uri>> {
        val rows = ArrayList<Pair<String, Row>>()
        val files = MediaStore.Files.getContentUri("external")
        val columns = arrayOf(
            MediaStore.MediaColumns.DATA, MediaStore.MediaColumns._ID,
            MediaStore.Files.FileColumns.MEDIA_TYPE, MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
        )
        for (chunk in paths.distinct().chunked(CHUNK)) {
            try {
                val where = "${MediaStore.MediaColumns.DATA} IN (${chunk.joinToString(",") { "?" }})"
                context.contentResolver.query(files, columns, where, chunk.toTypedArray(), null)?.use { c ->
                    while (c.moveToNext()) {
                        val path = c.getString(0) ?: continue
                        val id = c.getLong(1)
                        if (id > 0L) rows.add(path to Row(id, c.getInt(2), c.getString(3)))
                    }
                }
            } catch (e: Exception) {
            }
        }
        val found = unique(rows)
        val me = context.packageName
        val pid = android.os.Process.myPid()
        val uid = android.os.Process.myUid()
        val folders = HashMap<String, Boolean>()
        return paths.map { path ->
            val row = found[path]
            val uri = row?.let { itemUri(it) }
            val granted = uri != null && try {
                context.checkUriPermission(uri, pid, uid, Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED
            } catch (e: Exception) {
                false
            }
            val folderWay = folders.getOrPut(path.getParentPath()) {
                try {
                    context.isAccessibleWithSAFSdk30(path) && context.hasProperStoredFirstParentUri(path)
                } catch (e: Exception) {
                    false
                }
            }
            val mine = row?.owner == me
            // azu27 第十輪（Codex 抽查 A3）：沒有東西可以問、也不是已經知道可寫的：照路徑探一次現在寫不寫得進去
            val writable = needsProbe(uri != null, mine, granted, folderWay) && canWriteNow(path)
            Photo(path, uri, mine = mine, granted = granted, folderWay = folderWay, writable = writable)
        }
    }

    /** 照路徑現在寫不寫得進去（探不出來算寫不進去） */
    private fun canWriteNow(path: String): Boolean = try {
        java.io.File(path).canWrite()
    } catch (e: Exception) {
        false
    }

    private fun itemUri(row: Row): Uri? = when (collectionOf(row.mediaType)) {
        Collection.IMAGES -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        Collection.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        Collection.AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        null -> null
    }?.let { ContentUris.withAppendedId(it, row.id) }
}
