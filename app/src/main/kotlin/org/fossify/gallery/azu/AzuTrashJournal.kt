package org.fossify.gallery.azu

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * azu27 第六輪（原則 2；Codex 第 1、2、3 項，Claude 必修 1）：「抄進回收桶了、原檔還沒確定刪掉」的那幾份，記在檔案裡（不只記憶體）。
 *
 * - [State.WAITING]：抄好了，正在等刪原檔（可能在排隊等系統刪除確認）。
 * - [State.UNKNOWN]：系統刪除確認已經送出，但結果收不到了（畫面被關掉、結果丟了）。系統確認框可能還開著，
 *   使用者之後按允許照樣會刪原檔，所以回收桶那份絕不能撤回。
 *
 * 記錄還在的期間，回收桶那份受保護：清空、還原、永久刪除、同名照片再丟進來都不碰它（不會因為時間到就解除，Codex 第 3 項）。
 * 結算（[AzuTrashReconcile]）只在「確定沒有系統確認框開著」的時候做（下次開 App、或回到畫面而且沒有排隊中的系統確認），
 * 照實際檔案狀態：原檔不在了＝回收桶那份就是正常的回收桶項目；原檔還在＝兩份都留，告訴使用者回收桶那份是重複的。
 * 結算絕不刪任何一份。
 *
 * 一筆一個小檔（op 編號當檔名），先寫 .part、fsync、再改名，寫到一半被砍掉也不會留下讀不懂的紀錄。
 * 放在不會被雲端備份帶走的資料夾（裡面有照片路徑；還原到別台手機不該照著動檔案）。
 */
object AzuTrashJournal {
    enum class State { WAITING, UNKNOWN }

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
    ) {
        fun encode(): String = listOf(op, source, trash, size.toString(), modified.toString(), state.name, token, at.toString())
            .joinToString("\n") { escape(it) }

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

            fun decode(text: String): Entry? = try {
                val l = text.split("\n").map { unescape(it) }
                if (l.size < 8 || l[0].isEmpty() || l[1].isEmpty() || l[2].isEmpty()) {
                    null
                } else {
                    Entry(l[0], l[1], l[2], l[3].toLong(), l[4].toLong(), State.valueOf(l[5]), l[6], l[7].toLong())
                }
            } catch (e: Exception) {
                null
            }
        }
    }

    private const val SUFFIX = ".rec"

    @Volatile
    private var dir: File? = null

    /** op → 紀錄（記憶體裡的一份，跟資料夾裡的檔案同步） */
    private val entries = LinkedHashMap<String, Entry>()

    /** App 啟動時設定一次（[dir] 不存在會建立）；讀進上次留下的紀錄。讀不懂的檔案留著不刪（之後人工看得到） */
    fun init(dir: File) {
        synchronized(entries) {
            if (this.dir?.absolutePath == dir.absolutePath) return
            this.dir = dir
            entries.clear()
            dir.mkdirs()
            dir.listFiles()?.forEach { f ->
                if (f.name.endsWith(".part")) {
                    // 寫到一半的新紀錄：那一筆還沒生效（寫紀錄在抄完之後、動原檔之前，這時原檔一定還在）
                    f.delete()
                } else if (f.name.endsWith(SUFFIX)) {
                    val e = try {
                        Entry.decode(f.readText(Charsets.UTF_8))
                    } catch (ex: Exception) {
                        null
                    }
                    if (e != null) entries[e.op] = e
                }
            }
        }
    }

    /** 單元測試用：換一個資料夾重新讀 */
    fun resetForTest(dir: File?) {
        synchronized(entries) {
            this.dir = null
            entries.clear()
        }
        if (dir != null) init(dir)
    }

    private fun fileOf(op: String): File? = dir?.let { File(it, op.replace(Regex("[^A-Za-z0-9_-]"), "_") + SUFFIX) }

    /** 記一筆（寫到儲存裝置上才算數）。寫不進去回傳 false：呼叫的地方就不要動原檔 */
    fun put(e: Entry): Boolean = synchronized(entries) {
        val f = fileOf(e.op) ?: return false
        val part = File(f.parentFile, f.name + ".part")
        try {
            f.parentFile?.mkdirs()
            FileOutputStream(part).use {
                it.write(e.encode().toByteArray(Charsets.UTF_8))
                it.flush()
                it.fd.sync()
            }
            // 蓋掉舊的那筆（改狀態）也要是一步完成：File.renameTo 在有些檔案系統上不肯蓋掉已經存在的檔
            Files.move(part.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            entries[e.op] = e
            true
        } catch (ex: Exception) {
            part.delete()
            false
        }
    }

    /**
     * 改狀態（例如結果收不到 → [State.UNKNOWN]）。寫不進去時檔案裡還是舊的那筆（照樣受保護，下次開 App 一樣會結算），
     * 記憶體這份照實改，這次開著的時候就能結算；回傳 false 表示檔案沒改到。
     */
    fun setState(op: String, state: State): Boolean = synchronized(entries) {
        val e = entries[op] ?: return false
        if (put(e.copy(state = state))) return true
        entries[op] = e.copy(state = state)
        false
    }

    /** 拿掉一筆（結算完）。檔案刪不掉的話記憶體那筆照樣拿掉、下次開 App 會再結算一次（結算不刪照片，重複做沒關係） */
    fun remove(op: String) {
        synchronized(entries) {
            entries.remove(op)
            fileOf(op)?.delete()
        }
    }

    fun get(op: String): Entry? = synchronized(entries) { entries[op] }

    /** 回收桶裡這個路徑現在是不是受保護（有紀錄指著它） */
    fun protects(trashPath: String): Boolean = synchronized(entries) {
        val key = File(trashPath).path
        entries.values.any { File(it.trash).path == key }
    }

    fun count(): Int = synchronized(entries) { entries.size }

    fun all(): List<Entry> = synchronized(entries) { ArrayList(entries.values) }
}
