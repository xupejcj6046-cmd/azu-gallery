package org.fossify.commons.helpers

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Azu 相簿：改名到一半被關掉的修復。
 *
 * 改名（renameCasually）是兩步：原檔 → 同資料夾的暫時檔名（temp123…）→ 新名字。兩步中間 App 被砍掉、沒電，
 * 照片就停在沒有副檔名的暫時檔名，相簿看不到。
 * 每次改名前在 App 自己的資料夾記一筆（原名、暫時名、新名、哪一次執行），改完刪掉；
 * 下次開 App（不是同一次執行留下的；「哪一次執行」用每次啟動隨機產生的識別碼，不用 PID，重開機後 PID 可能重複）照紀錄修好：
 * - 暫時檔還在、原檔不在：照片停在暫時名 → 新名字空著就改成新名字（完成），不然改回原名
 * - 暫時檔還在、原檔也在：還沒搬，暫時檔是空白的佔位檔 → 刪掉（有內容就不碰）
 * - 暫時檔不在：已經改好或改回去了，什麼都不用做
 * 做了什麼寫進 App 資料夾的 azu_rename_recovery.log。絕不刪有內容的檔案、絕不蓋掉已經存在的檔案。
 * 看不懂、改不動的（LEFT_ALONE）紀錄留著，下次開 App 再試；紀錄檔只記第一次。
 */
object AzuRenameJournal {
    enum class Done { FINISHED, REVERTED, CLEANED, LEFT_ALONE }

    class Action(val done: Done, val oldPath: String, val tempPath: String, val finalPath: String?)

    @Volatile
    private var dir: File? = null

    @Volatile
    private var session = ""

    private val counter = java.util.concurrent.atomic.AtomicLong(System.nanoTime() and 0xffffffL)

    fun init(filesDir: File, session: String = java.util.UUID.randomUUID().toString()) {
        dir = File(filesDir, "azu_rename_journal")
        this.session = session
    }

    fun logFile(): File? = dir?.parentFile?.let { File(it, "azu_rename_recovery.log") }

    /** 改名前呼叫；回傳紀錄檔，改完（不管成功或已經改回去）交給 end() */
    fun begin(oldPath: String, tempPath: String, newPath: String): File? {
        val d = dir ?: return null
        return try {
            d.mkdirs()
            val entry = File(d, "${session.take(8)}_${counter.incrementAndGet()}.txt")
            entry.writeText("$session\n$oldPath\n$tempPath\n$newPath\n")
            entry
        } catch (e: Exception) {
            null
        }
    }

    fun end(entry: File?) {
        try {
            entry?.delete()
        } catch (ignored: Exception) {
        }
    }

    /** 開 App 時（背景）呼叫。回傳做了什麼；做完要讓媒體庫重新掃描 finalPath */
    fun recover(currentSession: String = session): List<Action> {
        val d = dir ?: return emptyList()
        val out = ArrayList<Action>()
        val toLog = ArrayList<Action>()
        d.listFiles()?.sortedBy { it.name }?.forEach { entry ->
            val lines = try {
                entry.readLines()
            } catch (e: Exception) {
                return@forEach
            }
            if (lines.size < 4) {
                entry.delete()
                return@forEach
            }
            if (lines[0] == currentSession) return@forEach   // 這次執行自己正在改的
            val action = fixOne(File(lines[1]), File(lines[2]), File(lines[3]))
            if (action?.done == Done.LEFT_ALONE) {
                // 留著下次再試；紀錄檔只記第一次（第 5 行做記號）
                if (lines.size < 5 || lines[4] != "logged") {
                    toLog.add(action)
                    try {
                        entry.writeText(lines.take(4).joinToString("") { "$it\n" } + "logged\n")
                    } catch (ignored: Exception) {
                    }
                }
            } else {
                action?.let { toLog.add(it) }
                entry.delete()
            }
            action?.let { out.add(it) }
        }
        if (toLog.isNotEmpty()) writeLog(toLog)
        return out
    }

    private fun isEmptyPlaceholder(f: File) = (f.isFile && f.length() == 0L) || (f.isDirectory && f.list()?.isEmpty() == true)

    private fun fixOne(old: File, temp: File, new: File): Action? {
        if (!temp.exists()) return null
        if (old.exists()) {
            if (isEmptyPlaceholder(temp) && temp.delete()) return Action(Done.CLEANED, old.path, temp.path, old.path)
            return Action(Done.LEFT_ALONE, old.path, temp.path, null)
        }
        if (!new.exists() && temp.renameTo(new)) return Action(Done.FINISHED, old.path, temp.path, new.path)
        if (!old.exists() && temp.renameTo(old)) return Action(Done.REVERTED, old.path, temp.path, old.path)
        return Action(Done.LEFT_ALONE, old.path, temp.path, null)
    }

    private fun writeLog(actions: List<Action>) {
        val log = logFile() ?: return
        try {
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            val text = actions.joinToString("") { a ->
                val what = when (a.done) {
                    Done.FINISHED -> "完成改名"
                    Done.REVERTED -> "新名字被佔用，改回原名"
                    Done.CLEANED -> "刪掉空白暫時檔"
                    Done.LEFT_ALONE -> "看不懂，沒動"
                }
                "$stamp\t$what\t${a.tempPath}\t→\t${a.finalPath ?: "-"}\n"
            }
            // 最多留最後 200 行
            val old = if (log.exists()) log.readLines().takeLast(200 - actions.size.coerceAtMost(200)) else emptyList()
            log.writeText(old.joinToString("") { "$it\n" } + text)
        } catch (ignored: Exception) {
        }
    }
}
