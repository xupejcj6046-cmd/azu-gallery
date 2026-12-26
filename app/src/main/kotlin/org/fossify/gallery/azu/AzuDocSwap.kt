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
 *
 * azu27 第九輪（Codex 抽查第 6 項）：一個檔「在不在」分三種（[Seen]）：在、不在、查不出來。
 * 原本只有在／不在，正式的 SAF 查詢出錯（授權沒了、記憶卡剛被拔掉、提供者掛了）時回的是「不在」：
 * [recover] 就照「檔不在」的樣子判斷——把還有用的暫存檔當成殘留刪掉，或把紀錄收掉（原檔從此停在看不到的暫存檔名上）。
 * 現在只要有一個查不出來：不刪、不改名、紀錄不收（[settled]），等下次；要建檔、改名的目的名字，也要確定不在才做。
 *
 * azu27 第九輪補修（Android 8 模擬器、虛擬記憶卡實測）：系統的文件提供者對「樹狀授權底下不存在的檔」不是回空的結果，是丟例外
 * （[saysMissing]）。上面那一版把所有例外都算「查不出來」，在真的手機上每個不存在的名字都查不出來：暫存檔永遠建不了
 * （這條「先寫好再換上」的路等於停用，每次都退回直接寫），交換的紀錄也永遠收不掉、每存一次多一筆。
 * 現在認得這一種例外＝「沒有這一筆」（資料夾查得到才算不在）；要建的暫存檔名查不出來也不開始、不留紀錄（[replace]）。
 */
object AzuDocSwap {

    /** 一個檔在不在：在、不在、查不出來（查詢失敗——不能當成不在） */
    enum class Seen { YES, NO, UNKNOWN }

    /** 同一個資料夾裡的檔案操作（只用檔名） */
    interface Docs {
        fun exists(name: String): Boolean

        /**
         * [name] 在不在，分三種。預設照 [exists]（不會查詢失敗的實作、單元測試的假資料夾）；
         * 查詢會失敗的實作（正式的 SAF）要自己分出 [Seen.UNKNOWN]
         */
        fun seen(name: String): Seen = if (exists(name)) Seen.YES else Seen.NO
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
        // 一開始目標在不在（同一個來源看兩次才比得出來）。azu27 第九輪（Codex 抽查第 6 項）：查不出來的再查一次；
        // 還是查不出來就不開始（還沒記、還沒建任何檔），回傳 NO_DIRECT_ACCESS 讓呼叫的人走原本的寫法。
        // 原本查不出來一律當成「在」照樣做：其實不在、準備期間別人放進來的同名檔，會被當成原檔換掉、刪掉
        var first = seenOf(docs, names.target)
        if (first == Seen.UNKNOWN) first = seenOf(docs, names.target)
        if (first == Seen.UNKNOWN) return AzuSafeWrite.Result.NO_DIRECT_ACCESS
        // azu27 第九輪補修：要建的暫存檔名也一樣，查不出來在不在（查兩次）就不開始——這時還沒記、還沒建任何檔。
        // 原本記完紀錄才去建：查不出來的名字建不了（Docs.create 要「確定沒有檔」），什麼都沒建卻留下一筆收不掉的紀錄
        // （收紀錄也要「確定不在」）。分不出「不在」的提供者、存檔當下記憶卡剛好卸載，都會走到這裡
        if (seenOf(docs, names.tmp) == Seen.UNKNOWN && seenOf(docs, names.tmp) == Seen.UNKNOWN) return AzuSafeWrite.Result.NO_DIRECT_ACCESS
        if (!safe { record() }) return AzuSafeWrite.Result.NO_DIRECT_ACCESS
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
        when (seenOf(docs, names.target)) {
            Seen.UNKNOWN -> {
                // azu27 第九輪（Codex 抽查第 6 項）：要換上之前查不出目標在不在：不換（原本當成「不在」，直接把暫存檔改成目標的名字）。
                // 自己剛建的暫存檔收掉；收不掉的有紀錄指著，下次開 App 再收
                safe { docs.delete(names.tmp) }
                return AzuSafeWrite.Result.FAILED
            }
            Seen.NO -> {
                // 原檔不在（另存成新檔名）：直接改名就好
                if (safe { docs.rename(names.tmp, names.target) }) return AzuSafeWrite.Result.OK
                safe { docs.delete(names.tmp) }
                return AzuSafeWrite.Result.NO_DIRECT_ACCESS
            }
            Seen.YES -> Unit
        }
        if (first == Seen.NO) {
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
        val target = seenOf(docs, names.target)
        val tmp = seenOf(docs, names.tmp)
        val old = seenOf(docs, names.old)
        // azu27 第九輪（Codex 抽查第 6 項）：三個裡面有一個查不出來在不在：這次什麼都不做（不刪、不改名），紀錄留著，下次開 App 再試。
        // 原本查不出來的算「不在」——例如原檔已經改成舊檔名、新內容還在暫存檔名的時候，舊檔名剛好查不到：
        // 會走到最下面「暫存檔是沒完成的新檔」把新內容刪掉，紀錄也跟著收掉，原檔就停在看不到的舊檔名上
        if (target == Seen.UNKNOWN || tmp == Seen.UNKNOWN || old == Seen.UNKNOWN) return UNSURE
        val hasTarget = target == Seen.YES
        val hasTmp = tmp == Seen.YES
        val hasOld = old == Seen.YES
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

    /** [recover] 的回傳值：有檔查不出來在不在，這次什麼都沒動（紀錄要留著） */
    const val UNSURE = "查不出檔案在不在，這次沒動"

    /**
     * 這次交換的紀錄可以收掉了嗎（azu27 第九輪，Codex 抽查第 6 項）：暫存檔、換下來的原檔都「確定不在」才可以。
     * 原本是「兩個都查不到」就收：查詢失敗也算查不到，紀錄一收，還停在暫存檔名上的原檔就再也沒有人去放回來
     */
    fun settled(docs: Docs, names: Names): Boolean = seenOf(docs, names.tmp) == Seen.NO && seenOf(docs, names.old) == Seen.NO

    /** [Docs.seen]，出錯算查不出來 */
    fun seenOf(docs: Docs, name: String): Seen = try {
        docs.seen(name)
    } catch (e: Exception) {
        Seen.UNKNOWN
    }

    /**
     * 正式的 SAF 怎麼分三種（不碰 Android，單元測試直接跑；[AzuSafeWrite] 的 SafDocs 用它）。
     * [child]：查 [name] 這一筆，回傳查到的檔名；沒有這一筆回傳 null；查詢出錯就丟例外。
     * [parentThere]：這個資料夾自己查得到嗎（出錯就丟例外）。
     * [missing]：[child] 丟的這個例外，是不是提供者在說「沒有這一筆」（系統的提供者就是用例外說的，見 [saysMissing]）。
     * - 查到同一個名字：在。
     * - 沒有這一筆（[child] 回傳 null，或丟了 [missing] 認得的例外）：資料夾查得到才是「不在」；資料夾也查不到就是查不出來。
     * - 查到的是別的名字、其他的查詢錯誤（授權沒了、記憶卡卸載了、讀卡出錯）：查不出來。
     */
    fun seenBy(name: String, child: () -> String?, parentThere: () -> Boolean, missing: (Exception) -> Boolean = { false }): Seen = try {
        val got = try {
            child()
        } catch (e: Exception) {
            if (!missing(e)) throw e
            null
        }
        when (got) {
            name -> Seen.YES
            null -> if (parentThere()) Seen.NO else Seen.UNKNOWN
            else -> Seen.UNKNOWN
        }
    } catch (e: Exception) {
        Seen.UNKNOWN
    }

    /**
     * 系統的文件提供者（com.android.externalstorage.documents）說「沒有這個檔」的那一種查詢錯誤。
     * azu27 第九輪補修，Android 8.0 模擬器實測（虛擬記憶卡、樹狀授權底下的文件網址）：
     * - 檔不在：IllegalArgumentException「Failed to determine if 卡:路徑 is child of 卡:: java.io.FileNotFoundException:
     *   Missing file for 卡:路徑 at /mnt/media_rw/卡/路徑」——不是空的結果。
     * - 記憶卡卸載之後（檔其實還在）：同一種例外，後半是「java.io.FileNotFoundException: No root for 卡」；資料夾自己也查不到。
     * - 授權沒了：SecurityException。
     * 只認第一種的字樣；其他的（包括讀卡出錯）都不算「不在」。
     * 字樣對不上的手機（沒遇過）：每個不存在的名字都是查不出來，[replace] 一開始就不做，退回原本直接寫的做法。
     */
    fun saysMissing(e: Throwable): Boolean =
        e is IllegalArgumentException && e.message?.contains("FileNotFoundException: Missing file for ") == true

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
            // 這個名字要確定沒有檔才用（查不出來的當成有人佔著，換下一個）
            if (safe { docs.seen(name) == Seen.NO && docs.rename(from, name) }) return name
        }
        return null
    }

    private inline fun safe(block: () -> Boolean): Boolean = try {
        block()
    } catch (e: Exception) {
        false
    }
}
