package org.fossify.gallery.azu

import java.io.InputStream
import java.io.OutputStream

/**
 * Azu 相簿：記憶卡這類只能走系統文件介面（SAF）的位置，存回原檔也「先寫好再換上」（純邏輯，好測；Android 的部分在 AzuSafeWrite.replaceViaSaf）。
 *
 * SAF 的改名（renameDocument）不能蓋過已經存在的檔，所以換上要三步：
 * 1. 寫到同資料夾的隱藏暫存檔（.檔名.xxx.azusave.tmp），確認打得開
 * 2. 原檔改名成 .檔名.xxx.azuold.tmp（改不了名 → 檔案系統不支援，什麼都沒動，回 NO_DIRECT_ACCESS 讓呼叫的人走原本的寫法）
 * 3. 暫存檔改成原檔名（失敗就把原檔改回來），再刪掉 .azuold
 * 2、3 中間被砍掉時，recover() 照 App 裡的紀錄修好：新內容已經確認過，就換上；暫存檔不見了就把原檔放回去。
 */
object AzuDocSwap {

    /** 同一個資料夾裡的檔案操作（只用檔名） */
    interface Docs {
        fun exists(name: String): Boolean
        fun create(name: String): OutputStream?
        fun open(name: String): InputStream?
        fun rename(from: String, to: String): Boolean
        fun delete(name: String): Boolean
    }

    data class Names(val target: String, val tmp: String, val old: String) {
        fun encode() = "$target\n$tmp\n$old"

        companion object {
            fun forTarget(target: String, unique: String) =
                Names(target, ".${AzuNames.tmpStem(target)}.$unique.azusave.tmp", ".${AzuNames.tmpStem(target)}.$unique.azuold.tmp")

            fun decode(s: String): Names? = s.split('\n').takeIf { it.size >= 3 }?.let { Names(it[0], it[1], it[2]) }
        }
    }

    fun replace(
        docs: Docs,
        names: Names,
        verify: (Docs, String) -> Boolean,
        prepare: (String) -> Boolean,
        write: (OutputStream) -> Boolean,
    ): AzuSafeWrite.Result {
        val out = try {
            docs.create(names.tmp)
        } catch (e: Exception) {
            null
        } ?: return AzuSafeWrite.Result.NO_DIRECT_ACCESS
        val written = try {
            out.use { write(it) }
        } catch (e: Exception) {
            false
        }
        if (!written || !safe { prepare(names.tmp) } || !safe { verify(docs, names.tmp) }) {
            safe { docs.delete(names.tmp) }
            return AzuSafeWrite.Result.FAILED
        }
        if (!docs.exists(names.target)) {
            // 原檔不在（另存成新檔名）：直接改名就好
            if (safe { docs.rename(names.tmp, names.target) }) return AzuSafeWrite.Result.OK
            safe { docs.delete(names.tmp) }
            return AzuSafeWrite.Result.NO_DIRECT_ACCESS
        }
        if (!safe { docs.rename(names.target, names.old) }) {
            safe { docs.delete(names.tmp) }
            return AzuSafeWrite.Result.NO_DIRECT_ACCESS
        }
        if (!safe { docs.rename(names.tmp, names.target) }) {
            // 換不上：原檔改回原名，什麼都沒變
            if (safe { docs.rename(names.old, names.target) }) {
                safe { docs.delete(names.tmp) }
                return AzuSafeWrite.Result.NO_DIRECT_ACCESS
            }
            return AzuSafeWrite.Result.FAILED   // 兩個都留著，下次開 App recover() 再處理
        }
        safe { docs.delete(names.old) }
        return AzuSafeWrite.Result.OK
    }

    /** 下次開 App 照紀錄修：回傳做了什麼（給紀錄用） */
    fun recover(docs: Docs, names: Names): String {
        val hasTarget = docs.exists(names.target)
        val hasTmp = docs.exists(names.tmp)
        val hasOld = docs.exists(names.old)
        return when {
            !hasTarget && hasTmp && hasOld -> {
                if (docs.rename(names.tmp, names.target)) {
                    docs.delete(names.old)
                    "換上新內容"
                } else if (docs.rename(names.old, names.target)) {
                    "放回原檔"
                } else "看不懂，沒動"
            }
            !hasTarget && hasOld -> if (docs.rename(names.old, names.target)) "放回原檔" else "看不懂，沒動"
            hasTarget && hasOld -> {
                // 已經換上了，只剩舊的沒刪
                docs.delete(names.old)
                if (hasTmp) docs.delete(names.tmp)
                "刪掉換下來的舊檔"
            }
            hasTarget && hasTmp -> {
                docs.delete(names.tmp)
                "刪掉沒用到的暫存檔"
            }
            // 原本沒有這個檔（另存成新檔名）時被砍：暫存檔是沒完成的新檔
            hasTmp -> {
                docs.delete(names.tmp)
                "刪掉沒存完的新檔"
            }
            else -> ""
        }
    }

    private inline fun safe(block: () -> Boolean): Boolean = try {
        block()
    } catch (e: Exception) {
        false
    }
}
