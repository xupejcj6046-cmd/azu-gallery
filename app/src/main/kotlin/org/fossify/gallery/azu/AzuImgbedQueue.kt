package org.fossify.gallery.azu

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File

/**
 * Azu 相簿 azu24：圖床上傳的排隊和紀錄，存在 noBackupFilesDir/azu_imgbed.db（獨立的小資料庫，不動相簿原本的資料庫）。
 * noBackupFilesDir 不會被雲端備份、換機搬走（裡面有刪除連結），備份規則另外再明寫排除一次。
 * 每一筆記：原檔路徑和媒體庫網址（路徑讀不到時用）、加入時的大小和修改時間、狀態、失敗原因、試了幾次、結果網址、刪除連結、到期時間。
 * 整個排隊的狀態（暫停原因、暫停到什麼時候、15 分鐘那一輪送了幾個）放在 state 表。
 */
class AzuImgbedQueue private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, File(context.applicationContext.noBackupFilesDir, FILE).path, null, VERSION) {

    companion object {
        const val FILE = "azu_imgbed.db"
        private const val VERSION = 1

        const val WAITING = 0
        const val UPLOADING = 1
        const val DONE = 2
        const val FAILED = 3
        const val PAUSED = 4

        /** 檔案已經整個送完才斷線：伺服器可能存好了，等使用者決定 */
        const val UNKNOWN = 5

        @Volatile
        private var instance: AzuImgbedQueue? = null

        fun get(context: Context): AzuImgbedQueue = instance ?: synchronized(this) {
            instance ?: AzuImgbedQueue(context).also { instance = it }
        }

        // state 表的鍵
        const val S_PAUSE_KIND = "pause_kind"
        const val S_PAUSE_UNTIL = "pause_until"
        const val S_PAUSE_MSG = "pause_msg"
        const val S_PAUSE_DAY = "pause_day"
        const val S_USER_PAUSED = "user_paused"
        const val S_WIN_START = "win_start"
        const val S_WIN_COUNT = "win_count"
        const val S_HOLD_UNTIL = "hold_until"
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE items(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                path TEXT NOT NULL,
                media_uri TEXT,
                name TEXT NOT NULL,
                kind TEXT NOT NULL,
                size INTEGER NOT NULL,
                mtime INTEGER NOT NULL,
                hold TEXT NOT NULL,
                state INTEGER NOT NULL,
                reason TEXT,
                message TEXT,
                note TEXT,
                tries INTEGER NOT NULL DEFAULT 0,
                checksum_retry INTEGER NOT NULL DEFAULT 0,
                next_at INTEGER NOT NULL DEFAULT 0,
                sent_all INTEGER NOT NULL DEFAULT 0,
                url TEXT, page TEXT, bbcode TEXT, delete_url TEXT, expires INTEGER,
                sha TEXT,
                gps_warn INTEGER NOT NULL DEFAULT 0,
                auto_copy INTEGER NOT NULL DEFAULT 0,
                wifi INTEGER NOT NULL DEFAULT 0,
                batch INTEGER NOT NULL,
                added INTEGER NOT NULL,
                done_at INTEGER
            )"""
        )
        db.execSQL("CREATE INDEX items_state ON items(state, next_at)")
        db.execSQL("CREATE INDEX items_path ON items(path)")
        db.execSQL("CREATE TABLE state(k TEXT PRIMARY KEY, v TEXT)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    class Item(
        val id: Long,
        val path: String,
        val mediaUri: String?,
        val name: String,
        val kind: String,
        val size: Long,
        val mtime: Long,
        val hold: String,
        val state: Int,
        val reason: String?,
        val message: String?,
        val note: String?,
        val tries: Int,
        val checksumRetry: Boolean,
        val nextAt: Long,
        val sentAll: Boolean,
        val url: String?,
        val page: String?,
        val bbcode: String?,
        val deleteUrl: String?,
        val expires: Long?,
        val gpsWarn: Boolean,
        val autoCopy: Boolean,
        val wifi: Boolean,
        val batch: Long,
        val added: Long,
        val doneAt: Long?,
    ) {
        val isVideo get() = kind == "video"

        /** 要複製的那一個：影片一律檔案頁網址；圖片照設定（網址或巴哈語法） */
        fun copyText(bbcodePreferred: Boolean): String? = when {
            isVideo -> page ?: url
            bbcodePreferred -> bbcode ?: url
            else -> url
        }
    }

    private fun Cursor.item() = Item(
        id = getLong(getColumnIndexOrThrow("id")),
        path = getString(getColumnIndexOrThrow("path")),
        mediaUri = getString(getColumnIndexOrThrow("media_uri")),
        name = getString(getColumnIndexOrThrow("name")),
        kind = getString(getColumnIndexOrThrow("kind")),
        size = getLong(getColumnIndexOrThrow("size")),
        mtime = getLong(getColumnIndexOrThrow("mtime")),
        hold = getString(getColumnIndexOrThrow("hold")),
        state = getInt(getColumnIndexOrThrow("state")),
        reason = getString(getColumnIndexOrThrow("reason")),
        message = getString(getColumnIndexOrThrow("message")),
        note = getString(getColumnIndexOrThrow("note")),
        tries = getInt(getColumnIndexOrThrow("tries")),
        checksumRetry = getInt(getColumnIndexOrThrow("checksum_retry")) != 0,
        nextAt = getLong(getColumnIndexOrThrow("next_at")),
        sentAll = getInt(getColumnIndexOrThrow("sent_all")) != 0,
        url = getString(getColumnIndexOrThrow("url")),
        page = getString(getColumnIndexOrThrow("page")),
        bbcode = getString(getColumnIndexOrThrow("bbcode")),
        deleteUrl = getString(getColumnIndexOrThrow("delete_url")),
        expires = getColumnIndexOrThrow("expires").let { if (isNull(it)) null else getLong(it) },
        gpsWarn = getInt(getColumnIndexOrThrow("gps_warn")) != 0,
        autoCopy = getInt(getColumnIndexOrThrow("auto_copy")) != 0,
        wifi = getInt(getColumnIndexOrThrow("wifi")) != 0,
        batch = getLong(getColumnIndexOrThrow("batch")),
        added = getLong(getColumnIndexOrThrow("added")),
        doneAt = getColumnIndexOrThrow("done_at").let { if (isNull(it)) null else getLong(it) },
    )

    private fun query(where: String?, args: Array<String>?, order: String = "id", limit: String? = null): List<Item> =
        readableDatabase.query("items", null, where, args, null, null, order, limit).use { c ->
            val list = ArrayList<Item>(c.count)
            while (c.moveToNext()) list += c.item()
            list
        }

    /** 要加進排隊的一筆 */
    class NewItem(val path: String, val mediaUri: String?, val name: String, val kind: String, val size: Long, val mtime: Long, val wifi: Boolean)

    /** 一次加一批（同一個交易，500 筆也很快）；回傳新的編號 */
    fun add(items: List<NewItem>, hold: String, autoCopy: Boolean, now: Long = System.currentTimeMillis()): List<Long> {
        val db = writableDatabase
        val ids = ArrayList<Long>(items.size)
        db.beginTransaction()
        try {
            // 批次編號用加入的時間；同一毫秒加兩批的話往後推，不然兩批會被當成同一批（審查抓到）
            val lastBatch = db.rawQuery("SELECT MAX(batch) FROM items", null).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else 0L }
            val batch = maxOf(now, lastBatch + 1)
            for (n in items) {
                ids += db.insertOrThrow("items", null, ContentValues().apply {
                    put("path", n.path)
                    put("media_uri", n.mediaUri)
                    put("name", n.name)
                    put("kind", n.kind)
                    put("size", n.size)
                    put("mtime", n.mtime)
                    put("hold", hold)
                    put("state", WAITING)
                    put("auto_copy", if (autoCopy) 1 else 0)
                    put("wifi", if (n.wifi) 1 else 0)
                    put("batch", batch)
                    put("added", now)
                })
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return ids
    }

    fun all(): List<Item> = query(null, null, "id DESC")

    fun byId(id: Long): Item? = query("id=?", arrayOf(id.toString())).firstOrNull()

    fun byBatch(batch: Long): List<Item> = query("batch=?", arrayOf(batch.toString()))

    /** 同一個檔（路徑、大小、修改時間都一樣）以前傳好、網址還沒到期的那一筆 */
    fun findDone(path: String, size: Long, mtime: Long, now: Long = System.currentTimeMillis()): Item? =
        query("path=? AND size=? AND mtime=? AND state=? AND (expires IS NULL OR expires>?)", arrayOf(path, size.toString(), mtime.toString(), DONE.toString(), now.toString()), "id DESC", "1").firstOrNull()

    /** 下一個可以傳的：等待中、時間到了；needWifi＝現在是手機網路，只挑不用等 Wi-Fi 的 */
    fun nextDue(now: Long, meteredNow: Boolean): Item? {
        val where = "state=? AND next_at<=?" + if (meteredNow) " AND wifi=0" else ""
        return query(where, arrayOf(WAITING.toString(), now.toString()), "next_at, id", "1").firstOrNull()
    }

    /** 等待中的最早什麼時候可以傳（沒有等待中的回傳 null） */
    fun earliestWaiting(meteredNow: Boolean): Long? {
        val where = "state=?" + if (meteredNow) " AND wifi=0" else ""
        return readableDatabase.rawQuery("SELECT MIN(next_at) FROM items WHERE $where", arrayOf(WAITING.toString())).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }
    }

    fun count(state: Int): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM items WHERE state=?", arrayOf(state.toString())).use { c ->
        if (c.moveToFirst()) c.getInt(0) else 0
    }

    fun hasWifiOnlyWaiting(): Boolean = readableDatabase.rawQuery("SELECT 1 FROM items WHERE state=? AND wifi=1 LIMIT 1", arrayOf(WAITING.toString())).use { it.moveToFirst() }

    fun update(id: Long, values: ContentValues) {
        writableDatabase.update("items", values, "id=?", arrayOf(id.toString()))
    }

    fun setState(id: Long, state: Int, reason: String? = null, message: String? = null) = update(id, ContentValues().apply {
        put("state", state)
        put("reason", reason)
        put("message", message)
    })

    /** 「上傳中」被關掉（App 被砍、手機重開）：送完才斷的標待確認，其他回到等待重傳 */
    fun recoverInterrupted() {
        val db = writableDatabase
        db.execSQL("UPDATE items SET state=$UNKNOWN, reason='interrupted' WHERE state=$UPLOADING AND sent_all=1")
        db.execSQL("UPDATE items SET state=$WAITING, next_at=0 WHERE state=$UPLOADING")
    }

    /** 重試：回到等待、次數歸零 */
    fun retry(ids: Collection<Long>) = inTx { db ->
        for (id in ids) db.execSQL("UPDATE items SET state=$WAITING, reason=NULL, message=NULL, tries=0, checksum_retry=0, next_at=0, sent_all=0 WHERE id=? AND state<>$DONE AND state<>$UPLOADING", arrayOf(id))
    }

    fun remove(ids: Collection<Long>) = inTx { db -> for (id in ids) db.delete("items", "id=?", arrayOf(id.toString())) }

    fun clearDone() = writableDatabase.delete("items", "state=?", arrayOf(DONE.toString()))

    /**
     * 「全部取消」：還沒傳的（等待、暫停、失敗、待確認）從清單拿掉，傳好的留著。
     * 正在傳、還沒整個送出去的也拿掉（審查抓到：原本它斷線後會變回「等待」，下次打開相簿又被傳上去）；
     * 已經整個送出去的留著，等伺服器的結果（可能已經存好，要留網址和刪除連結）。
     */
    fun cancelPending() = inTx { db ->
        db.delete("items", "state IN ($WAITING,$PAUSED,$FAILED,$UNKNOWN)", null)
        db.delete("items", "state=$UPLOADING AND sent_all=0", null)
    }

    /** 長期名額滿了：剩下還沒傳的改成 30 天 */
    fun shortenPending(hold: String) = writableDatabase.execSQL("UPDATE items SET hold=? WHERE state IN ($WAITING,$PAUSED)", arrayOf(hold))

    /** 還沒傳的「等 Wi-Fi」改成現在就傳 */
    fun clearWifi(ids: Collection<Long>) = inTx { db -> for (id in ids) db.execSQL("UPDATE items SET wifi=0 WHERE id=?", arrayOf(id)) }

    private inline fun inTx(block: (SQLiteDatabase) -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            block(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    // ---- 整個排隊的狀態 ----

    fun getState(k: String): String? = readableDatabase.rawQuery("SELECT v FROM state WHERE k=?", arrayOf(k)).use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    }

    fun putState(values: Map<String, String?>) = inTx { db ->
        for ((k, v) in values) {
            if (v == null) db.delete("state", "k=?", arrayOf(k)) else db.insertWithOnConflict("state", null, ContentValues().apply { put("k", k); put("v", v) }, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    fun window() = AzuImgbedPolicy.Window(getState(S_WIN_START)?.toLongOrNull() ?: 0L, getState(S_WIN_COUNT)?.toIntOrNull() ?: 0)

    fun saveWindow(w: AzuImgbedPolicy.Window) = putState(mapOf(S_WIN_START to w.start.toString(), S_WIN_COUNT to w.count.toString()))

    /** 整個排隊暫停的原因（PauseKind 的名字，或 NO_KEY）；null＝沒暫停 */
    fun pauseKind(): String? = getState(S_PAUSE_KIND)

    fun pauseUntil(): Long? = getState(S_PAUSE_UNTIL)?.toLongOrNull()

    fun pauseMessage(): String? = getState(S_PAUSE_MSG)

    fun pauseDay(): Long? = getState(S_PAUSE_DAY)?.toLongOrNull()

    fun setPause(kind: String?, until: Long?, message: String?, day: Long? = null) = putState(
        mapOf(S_PAUSE_KIND to kind, S_PAUSE_UNTIL to until?.toString(), S_PAUSE_MSG to message, S_PAUSE_DAY to day?.toString())
    )

    fun userPaused() = getState(S_USER_PAUSED) == "1"

    fun setUserPaused(paused: Boolean) = putState(mapOf(S_USER_PAUSED to if (paused) "1" else null))

    fun holdUntil(): Long = getState(S_HOLD_UNTIL)?.toLongOrNull() ?: 0L

    fun setHoldUntil(until: Long?) = putState(mapOf(S_HOLD_UNTIL to until?.toString()))
}
