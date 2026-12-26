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
 *
 * azu27 第八輪（Codex 第 17 項）：
 * - 交換的紀錄記好了才開始（[replace] 的 record）：記不下來就什麼都不做。原本記不下來照樣換，換到一半被砍掉就沒有紀錄可以救。
 * - recover() 看到目標、暫存檔、換下來的原檔三個都在：自己的交換不會留下這個樣子，是換到一半被砍掉之後別人在原本的位置放了別的檔。
 *   原本當成「已經換上了」把原檔和新內容都刪掉；現在一個都不刪，改成看得到的名字留著。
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
        /** 把這次交換記下來（寫到儲存裝置上才回傳 true）。一開始就叫：記不下來（回傳 false、丟例外）就什麼都不做，目標沒動 */
        record: () -> Boolean = { true },
        /**
         * 一開始這個位置沒有檔、新內容準備好要換上的時候卻有了（準備期間別人放進來的）：不換掉它，回傳 FAILED 之前叫這個
         * （azu27 第八輪，Codex 第 12 項；原本會把它改成舊檔名、換上新內容之後刪掉）
         */
        appeared: () -> Unit = {},
    ): AzuSafeWrite.Result {
        if (!safe { record() }) return AzuSafeWrite.Result.NO_DIRECT_ACCESS
        // 一開始目標在不在（同一個來源看兩次才比得出來）。看不出來的當成在：照原本的做法走
        val wasThere = try {
            docs.exists(names.target)
        } catch (e: Exception) {
            true
        }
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
        if (!wasThere) {
            // 一開始沒有、現在有了：準備期間別人放進來的，不換掉它。暫存檔收掉，什麼都沒變
            safe { docs.delete(names.tmp) }
            try {
                appeared()
            } catch (e: Exception) {
            }
            return AzuSafeWrite.Result.FAILED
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

    /**
     * 下次開 App 照紀錄修：回傳做了什麼（給紀錄用）。
     * [setAside]：原本的位置有了別的檔、原檔改成看得到的名字留著的時候叫（原檔現在的名字、新內容現在的名字——沒改成是 null）
     */
    fun recover(docs: Docs, names: Names, setAside: (original: String, edited: String?) -> Unit = { _, _ -> }): String {
        val hasTarget = docs.exists(names.target)
        val hasTmp = docs.exists(names.tmp)
        val hasOld = docs.exists(names.old)
        return when {
            // azu27 第八輪（Codex 第 17 項）：三個都在。自己的交換不會留下這個樣子（新內容換上之後暫存檔就不在了）——
            // 是原檔已經改成暫存檔名、新內容還沒換上的時候被砍掉，之後別人在原本的位置放了別的檔。
            // 原本這裡會走到下面「已經換上了，只剩舊的沒刪」，把原檔和新內容都刪掉。現在一個都不刪：
            // 原檔先改成看得到的名字（檔名-原圖），改成了才把新內容也改成看得到的名字（檔名-編輯後）；原檔改不了名就都先不動，下次再試
            hasTarget && hasTmp && hasOld -> {
                val original = moveAside(docs, names.old, AzuRescueCopy.originalName(names.target))
                if (original == null) {
                    "原本的位置有別的檔，這次沒動"
                } else {
                    val edited = moveAside(docs, names.tmp, AzuRescueCopy.editedName(names.target))
                    setAside(original, edited)
                    "原本的位置有別的檔，原檔改名留著"
                }
            }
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

    /**
     * 把 [from] 改成看得到的名字 [wanted]（已經有同名的檔就在主檔名後面加 (1)、(2)…，絕不蓋掉）。
     * 改成了回傳新名字；改不了回傳 null（[from] 沒動）
     */
    private fun moveAside(docs: Docs, from: String, wanted: String): String? {
        val dot = wanted.lastIndexOf('.')
        val stem = if (dot > 0) wanted.substring(0, dot) else wanted
        val ext = if (dot > 0) wanted.substring(dot) else ""
        for (i in 0..9) {
            val name = if (i == 0) wanted else "$stem($i)$ext"
            if (safe { !docs.exists(name) && docs.rename(from, name) }) return name
        }
        return null
    }

    private inline fun safe(block: () -> Boolean): Boolean = try {
        block()
    } catch (e: Exception) {
        false
    }
}
