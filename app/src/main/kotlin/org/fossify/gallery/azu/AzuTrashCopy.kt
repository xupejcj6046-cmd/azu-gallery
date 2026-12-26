package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuHash
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * azu27 第七輪（原則 1、5、7；Codex 第 13、23 項，Claude 建議 5）：丟進回收桶時「抄一張」的那一步
 * （背景執行緒、在回收桶的鎖裡叫；那個位置空不空得出來由呼叫的地方先處理好）。
 *
 * 從 movePathsInRecycleBin 抽出來：外面的動作（讀原檔、記拍攝時間、處理中紀錄、資料庫）都從 [Io] 接進來，
 * 單元測試可以照情境一步一步跑（原本只能比對程式碼字串）。
 *
 * 一般路徑和 USB（OTG）同一套：
 * 1. 回收桶那個位置一定是這一次新建的（已經有檔就失敗，絕不蓋掉）。
 * 2. 一塊一塊抄、邊抄邊算內容雜湊；寫完要求系統真的寫到儲存裝置上（之後原檔會被刪，這一份不能只停在系統的暫存區裡）。
 * 3. 回收桶那份改成原檔的修改時間（還原時才會回到原本的日期）；設不上去就不算抄好。
 * 4. 把回收桶那份讀回來算一次雜湊：跟抄的時候算的一樣、大小對、而且抄的這段時間原檔沒被改過（大小、修改時間沒變），才算抄好。
 * 5. 依序：記的拍攝時間確實寫進去（Codex 第 13 項）→ 處理中紀錄（帶雜湊）寫進檔案 → 資料庫紀錄。
 * 中間任何一步失敗，這一張整個撤回（只刪這一次自己新建的那份；紀錄都拿掉），原檔不動
 * （Codex 第 23 項：原本處理中紀錄寫好之後出錯，那筆紀錄沒有人結算，同一張之後一直被擋）。
 */
object AzuTrashCopy {
    class Io(
        /** 原檔現在的大小、修改時間（讀不到是 null） */
        val stat: (source: String) -> AzuTrashBatch.Stat?,
        /** 打開原檔（打不開是 null） */
        val open: (source: String) -> InputStream?,
        /** 記下原本的拍攝時間：確實寫到儲存裝置上才回傳 true */
        val putTaken: (source: String, trash: File, op: String) -> Boolean,
        /** 拿掉這一次記的拍攝時間（別次記的不碰） */
        val removeTaken: (trash: File, op: String) -> Unit,
        /** 記「處理中」：寫到儲存裝置上才回傳 true */
        val journal: (AzuTrashBatch.Copied) -> Boolean,
        /** 拿掉這一次的處理中紀錄 */
        val unjournal: (op: String) -> Unit,
        /** 資料庫那一筆改到回收桶（沒有那一筆就補建） */
        val moveRow: (source: String, trash: File, op: String) -> Unit,
        /** 資料庫那一筆改回原處 */
        val restoreRow: (source: String) -> Unit,
        /** 要求系統真的寫到儲存裝置上（做不到要丟例外） */
        val sync: (FileOutputStream) -> Unit = { it.fd.sync() },
        /** 回收桶那份現在的內容雜湊（讀不到是 null） */
        val readBack: (File) -> String? = { f -> AzuHash.sha256({ f.inputStream() }) },
    )

    sealed class One {
        /** 抄好、驗證過、紀錄都寫好了：可以排進「要刪原檔」的清單 */
        class Done(val copied: AzuTrashBatch.Copied) : One()

        /** 自己擋下的（原檔讀不到、抄的時候被改過、紀錄寫不進去…）：原檔不動，不另外跳錯誤訊息 */
        class Stopped(val why: String) : One()

        /** 讀寫出錯（空間不夠、位置上已經有檔、讀到一半斷掉…）：原檔不動，錯誤交給呼叫的地方回報 */
        class Broke(val error: Exception) : One()
    }

    private class Stop(message: String) : Exception(message)

    fun one(source: String, trashFile: File, op: String, io: Io): One {
        var created = false
        var takenTried = false
        var journalTried = false
        var rowTried = false
        try {
            // 抄之前記下原檔的大小、修改時間：抄完再對一次（抄的時候被改過就不算），刪原檔前也拿來核對
            val before = io.stat(source) ?: throw Stop("原檔讀不到")
            trashFile.parentFile?.mkdirs()
            // 不准蓋掉（舊檔應該已經移開；還在就是有別的東西，寧可失敗）：這個位置是這一次新建的才往下寫
            if (!trashFile.createNewFile()) throw FileAlreadyExistsException(trashFile)
            created = true
            val copied = (io.open(source) ?: throw IOException("原檔打不開")).use { input ->
                FileOutputStream(trashFile).use { out ->
                    val c = AzuHash.copy(input, out)
                    io.sync(out)
                    c
                }
            }
            if (before.modified > 0L) {
                trashFile.setLastModified(before.modified)
                // 設不上去的話，還原出來的照片日期會變成「丟的那一天」：這一張不丟（秒以下的差別是檔案系統的精度）
                if (trashFile.lastModified() / 1000L != before.modified / 1000L) throw Stop("回收桶那份的修改時間設不上去")
            }
            val intact = copied.size == before.size && trashFile.isFile && trashFile.length() == copied.size &&
                io.readBack(trashFile) == copied.sha && io.stat(source) == before
            if (!intact) throw Stop("抄進回收桶的那份跟原檔不一樣")
            val done = AzuTrashBatch.Copied(source, trashFile.path, before.size, before.modified, op, copied.sha)
            takenTried = true
            if (!io.putTaken(source, trashFile, op)) throw Stop("拍攝時間記不下來")
            journalTried = true
            if (!io.journal(done)) throw Stop("處理中紀錄寫不進去")
            rowTried = true
            io.moveRow(source, trashFile, op)
            return One.Done(done)
        } catch (e: Exception) {
            // 還沒排進「要刪原檔」的清單就出錯：原檔一定還在、也沒有人會去刪它。這一張整個撤回，不留半套紀錄
            if (rowTried) quiet { io.restoreRow(source) }
            if (takenTried) quiet { io.removeTaken(trashFile, op) }
            // 只刪這一次自己新建的那個檔；刪不掉就留著（多一份副本，不會少）
            if (created) quiet { trashFile.delete() }
            if (journalTried) quiet { io.unjournal(op) }
            return if (e is Stop) One.Stopped(e.message ?: "") else One.Broke(e)
        }
    }

    private fun quiet(block: () -> Unit) {
        try {
            block()
        } catch (ignored: Exception) {
        }
    }
}
