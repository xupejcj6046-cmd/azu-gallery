package org.fossify.gallery.azu

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.CRC32

/**
 * azu27 第六輪（原則 2；Codex 第 1、2、3 項，Claude 必修 1）：「抄進回收桶了、原檔還沒確定刪掉」的那幾份，記在檔案裡（不只記憶體）。
 *
 * - [State.WAITING]：抄好了，正在等刪原檔（可能在排隊等系統刪除確認）。
 * - [State.UNKNOWN]：這次丟的流程結束了，但還不能結算（系統刪除確認送出去了、結果收不到；或原檔現在看不出在不在）。
 * - [State.DAMAGED]：原檔確定不在了，但回收桶那份跟抄進去時記下的雜湊不一樣（azu27 第七輪）。
 *
 * 紀錄還在的期間，回收桶那份受保護：清空、自動清理、永久刪除、同名照片再丟進來都不碰它；還原也不行
 * （[State.DAMAGED] 例外：可以還原，讓使用者把那份拿出來看）。不會因為時間到就解除。
 *
 * azu27 第七輪（原則 1；Codex 第 1、21、22、23 項，Claude 建議 1）：
 * - 每筆紀錄多記抄進去時的內容雜湊（[Entry.sha]）：之後核對、結算都比雜湊。
 * - **系統刪除請求另外記一個檔**（[Request]：編號、開機次數、畫面所在的工作、管哪幾張）。送出之前先寫好（寫不進去就不送），
 *   確定那個請求結束了才刪（收到那個編號的結果、根本沒送出、重新開過機、確認系統畫面已經不在）。
 *   請求檔還在＝那個請求可能還沒結束：它管的那幾張一律繼續保護，不結算、不提示重複——畫面重建、App 被砍掉再開都一樣。
 * - 檔案有格式版本和檢查碼；紀錄的內容也要合理（回收桶路徑在回收桶裡…）。**讀不懂的正式紀錄不再當成沒有**：
 *   只要有一筆讀不懂、又不能確定是上一次開機留下的，整個回收桶都當成受保護（[brokenCount]；清空、還原、永久刪除、
 *   自動清理、同名再丟全部暫停），並告訴使用者。確定是上一次開機留下的（那時的系統確認框不可能還開著）才移到旁邊（.bad，留著不刪）。
 *
 * 一筆一個小檔，先寫 .part、fsync、再改名，寫到一半被砍掉也不會留下讀不懂的紀錄。
 * 放在不會被雲端備份帶走的資料夾（裡面有照片路徑；還原到別台手機不該照著動檔案）。
 */
object AzuTrashJournal {
    enum class State { WAITING, UNKNOWN, DAMAGED }

    data class Entry(
        val op: String,
        val source: String,
        val trash: String,
        val size: Long,
        val modified: Long,
        val state: State,
        /** 記的那個行程（[AzuSafeWrite.processToken]）：別的行程留下來的，那次的流程已經不在了 */
        val token: String,
        val at: Long,
        /** 抄進回收桶時記下的內容雜湊（SHA-256，十六進位小寫）。第六輪測試版留下的舊紀錄沒有＝空字串 */
        val sha: String = "",
        /**
         * 系統自己說這一張刪了（它的系統刪除確認晚到的結果是「允許」）。之後就算看不出原檔在不在
         * （只允許存取部分相片、沒有完整的讀取權），也照「原檔不在了」結算。記在檔案裡：App 剛好在這時被砍掉也不會忘。
         */
        val gone: Boolean = false,
    ) {
        fun encode(): String {
            val body = listOf(op, source, trash, size.toString(), modified.toString(), state.name, token, at.toString(), sha, if (gone) "1" else "0")
                .joinToString("\n") { escape(it) }
            return "$MAGIC\n${crcOf(body)}\n$body"
        }

        companion object {
            /** 一欄一行：欄位裡的反斜線、換行轉成 \\、\n（路徑幾乎不會有，但不能因此讀錯） */
            internal fun escape(v: String): String = buildString {
                v.forEach { c ->
                    when (c) {
                        '\\' -> append("\\\\")
                        '\n' -> append("\\n")
                        else -> append(c)
                    }
                }
            }

            internal fun unescape(v: String): String = buildString {
                var i = 0
                while (i < v.length) {
                    val c = v[i]
                    if (c == '\\' && i + 1 < v.length) {
                        append(if (v[i + 1] == 'n') '\n' else v[i + 1])
                        i += 2
                    } else {
                        append(c)
                        i++
                    }
                }
            }

            /** 讀不懂（檢查碼不對、欄位不夠、值不合理）回傳 null */
            fun decode(text: String): Entry? = try {
                val body = bodyOf(text)
                if (body != null) {
                    val l = body.split("\n").map { unescape(it) }
                    if (l.size < 9) {
                        null
                    } else {
                        Entry(l[0], l[1], l[2], l[3].toLong(), l[4].toLong(), State.valueOf(l[5]), l[6], l[7].toLong(), l[8], l.getOrNull(9) == "1")
                    }
                } else if (text.startsWith("$MAGIC\n")) {
                    null
                } else {
                    // 第六輪測試版的舊格式（8 欄、沒有檢查碼、沒有雜湊）
                    val l = text.split("\n").map { unescape(it) }
                    if (l.size < 8) null else Entry(l[0], l[1], l[2], l[3].toLong(), l[4].toLong(), State.valueOf(l[5]), l[6], l[7].toLong())
                }
            } catch (e: Exception) {
                null
            }
        }
    }

    /**
     * 一個送給系統的刪除請求：[id] 系統確認的編號（[org.fossify.commons.helpers.AzuSystemAsk.Ask.id]）、
     * [boot] 送出時的開機次數（讀不到 −1）、[task] 送出的畫面所在的工作（不是這個 App 自己的工作、不知道 −1）、
     * [ops] 管哪幾張、[goneAt] 第一次確認「那個工作裡已經沒有系統畫面」的時間（開機後經過的毫秒；0＝還沒確認過）、[at] 記的時間。
     */
    data class Request(val id: Int, val boot: Int, val task: Int, val ops: List<String>, val goneAt: Long, val at: Long) {
        fun encode(): String {
            val body = (listOf(id.toString(), boot.toString(), task.toString(), goneAt.toString(), at.toString()) + ops)
                .joinToString("\n") { Entry.escape(it) }
            return "$REQUEST_MAGIC\n${crcOf(body)}\n$body"
        }

        companion object {
            fun decode(text: String): Request? = try {
                val body = bodyOf(text, REQUEST_MAGIC)
                if (body == null) {
                    null
                } else {
                    val l = body.split("\n").map { Entry.unescape(it) }
                    if (l.size < 5) null else Request(l[0].toInt(), l[1].toInt(), l[2].toInt(), l.drop(5).filter { it.isNotEmpty() }, l[3].toLong(), l[4].toLong())
                }
            } catch (e: Exception) {
                null
            }
        }
    }

    private const val MAGIC = "AZU2"
    private const val REQUEST_MAGIC = "AZUR1"
    private const val SUFFIX = ".rec"
    private const val REQUEST_SUFFIX = ".rq"
    private const val BAD_SUFFIX = ".bad"

    /** 時間上的保險距離：開機前這麼久以前寫的才算「上一次開機留下的」（時鐘會被調）；也是確認系統畫面不在之後要再等的時間 */
    const val MARGIN_MS = 10 * 60_000L

    private val OP_OK = Regex("[A-Za-z0-9_-]{1,80}")
    private val SHA_OK = Regex("[0-9a-f]{64}")

    internal fun crcOf(body: String): String = CRC32().apply { update(body.toByteArray(Charsets.UTF_8)) }.value.toString(16)

    /** 檢查格式版本和檢查碼，回傳內容那一段；不是這個版本、檢查碼不對回傳 null */
    internal fun bodyOf(text: String, magic: String = MAGIC): String? {
        if (!text.startsWith("$magic\n")) return null
        val rest = text.substring(magic.length + 1)
        val nl = rest.indexOf('\n')
        if (nl < 0) return null
        val body = rest.substring(nl + 1)
        return if (crcOf(body) == rest.substring(0, nl)) body else null
    }

    @Volatile
    private var dir: File? = null

    /** 回收桶資料夾（紀錄裡的回收桶路徑一定要在它裡面）；單元測試沒給就不檢查 */
    private var binRoot: String? = null

    /** 這次開機的次數（讀不到 −1），和這次開機的時間（牆上時鐘，毫秒） */
    private var bootNow = -1
    private var bootWallTime = 0L

    /** op → 紀錄（記憶體裡的一份，跟資料夾裡的檔案同步） */
    private val entries = LinkedHashMap<String, Entry>()

    /** op → 那一筆的檔案、回收桶那份的正規路徑（比對用） */
    private val files = HashMap<String, File>()
    private val keys = HashMap<String, String>()

    /** 請求編號 → 還掛著的系統請求 */
    private val requests = LinkedHashMap<Int, Request>()
    private val requestFiles = HashMap<Int, File>()

    /** 讀不懂、又不能確定是上一次開機留下的正式紀錄 */
    private val broken = ArrayList<File>()

    /** 路徑的正規寫法（同一個檔的不同寫法：多的斜線、「.」「..」、/data/data 和 /data/user/0）；算不出來就用整理過的絕對路徑 */
    fun keyOf(path: String): String = try {
        File(path).canonicalPath
    } catch (e: Exception) {
        File(path).absoluteFile.normalize().path
    }

    private fun valid(e: Entry): Boolean {
        if (!OP_OK.matches(e.op) || e.size < 0L) return false
        if (!absolute(e.source) || !absolute(e.trash)) return false
        if (e.sha.isNotEmpty() && !SHA_OK.matches(e.sha)) return false
        val root = binRoot ?: return true
        return keyOf(e.trash).startsWith(root + File.separator)
    }

    /** 完整路徑（手機上就是「/」開頭；單元測試在電腦上跑，「/」開頭的假路徑也要認得） */
    private fun absolute(path: String): Boolean = path.startsWith("/") || File(path).isAbsolute

    private fun valid(r: Request): Boolean = r.id > 0 && r.ops.isNotEmpty() && r.ops.all { OP_OK.matches(it) }

    /** 檔名裡記的開機次數（「名稱~次數.rec」）；沒有回傳 null */
    private fun bootOfName(name: String): Int? =
        name.substringBeforeLast('.').substringAfterLast('~', "").takeIf { it.isNotEmpty() }?.toIntOrNull()

    /** 這個檔確定是上一次開機（或更早）寫的嗎：照檔名裡的開機次數；沒有就看檔案時間比這次開機早 [MARGIN_MS] 以上 */
    private fun fromEarlierBoot(f: File): Boolean {
        val named = bootOfName(f.name)
        if (named != null && named >= 0 && bootNow >= 0) return named != bootNow
        val time = f.lastModified()
        return time > 0L && bootWallTime > 0L && time < bootWallTime - MARGIN_MS
    }

    /**
     * App 啟動時設定一次（[dir] 不存在會建立）；讀進上次留下的紀錄。
     * [binRoot] 回收桶資料夾；[bootCount] 這次開機的次數（讀不到給 −1）；[bootWallTime] 這次開機的時間（現在的時間減掉開機後經過的時間）。
     */
    fun init(dir: File, binRoot: File? = null, bootCount: Int = -1, bootWallTime: Long = 0L) {
        synchronized(entries) {
            if (this.dir?.absolutePath == dir.absolutePath) return
            this.dir = dir
            this.binRoot = binRoot?.let { keyOf(it.path) }
            this.bootNow = bootCount
            this.bootWallTime = bootWallTime
            entries.clear()
            files.clear()
            keys.clear()
            requests.clear()
            requestFiles.clear()
            broken.clear()
            dir.mkdirs()
            val list = dir.listFiles() ?: return
            list.forEach { f ->
                when {
                    // 寫到一半的新紀錄：那一筆還沒生效（寫紀錄在抄完之後、動原檔之前，這時原檔一定還在；請求檔在送出之前寫）
                    f.name.endsWith(".part") -> f.delete()
                    f.name.endsWith(SUFFIX) -> {
                        val e = try {
                            Entry.decode(f.readText(Charsets.UTF_8))
                        } catch (ex: Exception) {
                            null
                        }
                        if (e != null && valid(e)) {
                            entries[e.op] = e
                            files[e.op] = f
                            keys[e.op] = keyOf(e.trash)
                        } else {
                            unreadable(f)
                        }
                    }
                }
            }
            list.forEach { f ->
                if (!f.name.endsWith(REQUEST_SUFFIX) || !f.isFile) return@forEach
                val r = try {
                    Request.decode(f.readText(Charsets.UTF_8))
                } catch (ex: Exception) {
                    null
                }
                when {
                    r == null || !valid(r) -> unreadable(f)
                    // 重新開過機：那時候的系統確認框不可能還開著，這個請求確定結束了
                    fromEarlierBoot(f) -> f.delete()
                    // 管的那幾張都已經沒有紀錄：沒有要保護的東西（有讀不懂的紀錄時不能這樣判斷——它管的可能就是那一筆）
                    broken.isEmpty() && r.ops.none { it in entries } -> f.delete()
                    else -> {
                        requests[r.id] = r
                        requestFiles[r.id] = f
                    }
                }
            }
        }
    }

    /** 讀不懂的正式紀錄：確定是上一次開機留下的移到旁邊（留著不刪），不然記著（整個回收桶先當成受保護） */
    private fun unreadable(f: File) {
        if (fromEarlierBoot(f)) {
            val aside = File(f.parentFile, f.name + BAD_SUFFIX)
            val moved = try {
                Files.move(f.toPath(), aside.toPath(), StandardCopyOption.REPLACE_EXISTING)
                true
            } catch (e: Exception) {
                false
            }
            if (moved) return
        }
        broken.add(f)
    }

    /** 單元測試用：換一個資料夾重新讀（像 App 重開） */
    fun resetForTest(dir: File?, binRoot: File? = null, bootCount: Int = -1, bootWallTime: Long = 0L) {
        synchronized(entries) {
            this.dir = null
            entries.clear()
            files.clear()
            keys.clear()
            requests.clear()
            requestFiles.clear()
            broken.clear()
        }
        if (dir != null) init(dir, binRoot, bootCount, bootWallTime)
    }

    private fun safe(name: String): String = name.replace(Regex("[^A-Za-z0-9_-]"), "_")

    private fun bootTag(): String = if (bootNow >= 0) bootNow.toString() else "x"

    /** 先寫 .part、fsync、再一步換上（蓋掉舊的也是一步：File.renameTo 在有些檔案系統上不肯蓋掉已經存在的檔） */
    private fun write(f: File, text: String): Boolean {
        val part = File(f.parentFile, f.name + ".part")
        return try {
            f.parentFile?.mkdirs()
            FileOutputStream(part).use {
                it.write(text.toByteArray(Charsets.UTF_8))
                it.flush()
                it.fd.sync()
            }
            Files.move(part.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            true
        } catch (ex: Exception) {
            part.delete()
            false
        }
    }

    /** 記一筆（寫到儲存裝置上才算數）。寫不進去、內容不合理回傳 false：呼叫的地方就不要動原檔 */
    fun put(e: Entry): Boolean = synchronized(entries) {
        val d = dir ?: return false
        if (!valid(e)) return false
        val f = files[e.op] ?: File(d, "${safe(e.op)}~${bootTag()}$SUFFIX")
        if (!write(f, e.encode())) return false
        entries[e.op] = e
        files[e.op] = f
        keys[e.op] = keyOf(e.trash)
        true
    }

    /**
     * 改狀態。寫不進去時檔案裡還是舊的那筆（照樣受保護，下次開 App 一樣會結算），
     * 記憶體這份照實改，這次開著的時候就能照新狀態走；回傳 false 表示檔案沒改到。
     */
    fun setState(op: String, state: State): Boolean = synchronized(entries) {
        val e = entries[op] ?: return false
        if (e.state == state) return true
        if (put(e.copy(state = state))) return true
        entries[op] = e.copy(state = state)
        false
    }

    /** 記下「系統自己說這一張刪了」（見 [Entry.gone]）。寫不進去時記憶體那份照樣改（跟 [setState] 一樣） */
    fun setGone(op: String): Boolean = synchronized(entries) {
        val e = entries[op] ?: return false
        if (e.gone) return true
        if (put(e.copy(gone = true))) return true
        entries[op] = e.copy(gone = true)
        false
    }

    /** 拿掉一筆（結算完）。檔案刪不掉的話記憶體那筆照樣拿掉、下次開 App 會再結算一次（結算不刪照片，重複做沒關係） */
    fun remove(op: String) {
        synchronized(entries) {
            entries.remove(op)
            keys.remove(op)
            files.remove(op)?.delete()
        }
    }

    fun get(op: String): Entry? = synchronized(entries) { entries[op] }

    /** 指著回收桶這個路徑的紀錄（沒有回傳 null） */
    fun entryOf(trashPath: String): Entry? = synchronized(entries) {
        if (entries.isEmpty()) return null
        val key = keyOf(trashPath)
        entries.values.firstOrNull { keys[it.op] == key }
    }

    /** 回收桶裡這個路徑現在是不是受保護（有紀錄指著它；有讀不懂的紀錄時回收桶裡每一個路徑都算） */
    fun protects(trashPath: String): Boolean = synchronized(entries) {
        if (broken.isEmpty() && entries.isEmpty()) return false
        val key = keyOf(trashPath)
        if (broken.isNotEmpty()) {
            // 不知道讀不懂的那筆保護哪一份：回收桶裡的全部算（回收桶外面的路徑不歸這裡管）
            val root = binRoot
            if (root == null || key.startsWith(root + File.separator)) return true
        }
        entries.values.any { keys[it.op] == key }
    }

    fun count(): Int = synchronized(entries) { entries.size }

    fun all(): List<Entry> = synchronized(entries) { ArrayList(entries.values) }

    /** 讀不懂、又不能確定是上一次開機留下的紀錄有幾筆（>0：整個回收桶先當成受保護） */
    fun brokenCount(): Int = synchronized(entries) { broken.size }

    /**
     * 編號 [id] 的系統刪除請求準備送出，管 [ops] 這幾張：先記下來（寫到儲存裝置上才算數）。
     * 回傳 false＝記不下來，呼叫的地方就不要送。同一個編號再記一次（讓位後重新核對）整份換掉；[ops] 是空的＝這個編號不送了。
     */
    fun openRequest(id: Int, boot: Int, task: Int, ops: List<String>, now: Long = System.currentTimeMillis()): Boolean = synchronized(entries) {
        val d = dir ?: return false
        val mine = ops.filter { it in entries }
        if (mine.isEmpty()) {
            dropRequest(id)
            return ops.isEmpty()
        }
        val r = Request(id, boot, task, mine, 0L, now)
        if (!valid(r)) return false
        val f = requestFiles[id] ?: File(d, "req-$id~${bootTag()}$REQUEST_SUFFIX")
        if (!write(f, r.encode())) return false
        requests[id] = r
        requestFiles[id] = f
        true
    }

    private fun dropRequest(id: Int): Boolean {
        val had = requests.remove(id) != null
        requestFiles.remove(id)?.delete()
        return had
    }

    /**
     * 編號 [id] 的系統請求確定結束了（收到它的結果、根本沒送出、確認系統畫面已經不在）。回傳原本是不是還掛著。
     * 檔案刪不掉的話記憶體照樣拿掉；下次開 App 它又會被當成可能還沒結束（多保護一陣子，不會少保護）。
     */
    fun closeRequest(id: Int): Boolean = synchronized(entries) { dropRequest(id) }

    /** 記下「第一次確認那個工作裡已經沒有系統畫面」的時間 */
    fun noteGone(id: Int, at: Long): Boolean = synchronized(entries) {
        val r = requests[id] ?: return false
        val f = requestFiles[id] ?: return false
        val next = r.copy(goneAt = at)
        requests[id] = next
        write(f, next.encode())
    }

    /** 還掛著、管這一張（[op]）的系統請求（沒有回傳 null） */
    fun requestOf(op: String): Request? = synchronized(entries) { requests.values.firstOrNull { op in it.ops } }

    fun openRequests(): List<Request> = synchronized(entries) { ArrayList(requests.values) }

    /** 編號 [id] 的請求現在記著管哪幾張（沒有這個請求回傳空的） */
    fun requestOps(id: Int): List<String> = synchronized(entries) { requests[id]?.ops ?: emptyList() }

    /** 這個編號還有請求掛著：新的系統確認不能拿來用（晚到的結果照編號認，不能認錯） */
    fun reservedRequest(id: Int): Boolean = synchronized(entries) { id in requests }
}
