package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuHash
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
 *
 * azu27 第十輪（Codex 抽查）：
 * - A2：查詢回傳的 Cursor 是 null＝提供者沒有回答，不是「沒有這一筆」（[nameFrom]、[NoAnswer]）。原本 null 和「查詢成功、一列都沒有」
 *   都當成沒有這一筆：子文件那一問沒有回答、資料夾那一問剛好答得出來，就被判成「不在」。
 * - A4、(b)：交換的紀錄多記一行（[Meta]）：原檔的修改時間、換上之後該有的修改時間、原檔和新內容各自該有的媒體庫拍攝時間，
 *   新內容確認好、要開始交換之前再補記它的大小和雜湊（[replace] 的 ready）。換到一半被砍掉、下次開 App 救回之後，
 *   靠它認出現在留著的是哪一份（[leftAfter]），補修改時間、對拍攝時間（AzuSafeWrite.recoverSaf）。
 *   原本救回之後只重新掃描：新內容的修改時間停在寫暫存檔的那一刻（不是「原本的 + 1 秒」），媒體庫的拍攝時間照掃描的結果。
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

    /**
     * 交換紀錄多記的一行（azu27 第十輪，Codex 抽查 A4、(b)）。換到一半被砍掉、下次開 App 救回之後，靠它補修改時間、對媒體庫的拍攝時間。
     * [beforeTime]：原檔寫入前的修改時間（毫秒；原本沒有這個檔是 0）。[newTime]：新內容換上之後該有的修改時間（原本的 + 1 秒；0＝不用改）。
     * [taken]／[editedTaken]：原檔寫入前、這次寫進去的內容各自該有的媒體庫拍攝時間（[AzuDirectJournal.takenCode] 的寫法；
     * 沒有值可記是 [AzuDirectJournal.NO_TAKEN]）——另存蓋到別張上時兩個不一樣，救回時照「現在留著的是哪一份」選。
     * [newSize]／[newSha]：新內容的大小和雜湊，確認好、要開始交換之前才補記（[replace] 的 ready）；還沒記是 -1 和 ""。
     * [beforeSize]／[beforeSha]（azu27 第十四輪，Codex 抽查第十三輪 A1）：原檔的大小和雜湊，交換開始之前量的；量不到、
     * 第十三輪以前的紀錄（m1）沒記是 -1 和 ""。救回時改名留著的「-原圖」核對得上，才照原檔的值收尾（[Proof.ofOriginal]）
     */
    data class Meta(
        val beforeTime: Long, val newTime: Long, val taken: String, val editedTaken: String,
        val newSize: Long = -1L, val newSha: String = "",
        val beforeSize: Long = -1L, val beforeSha: String = "",
    ) {
        /** 新內容的大小和雜湊記了沒（交換是記好之後才開始的） */
        val hasContent: Boolean get() = newSize >= 0L && newSha.length == 64

        /** 原檔的大小和雜湊記了沒（azu27 第十四輪） */
        val hasBefore: Boolean get() = beforeSize >= 0L && beforeSha.length == 64

        /**
         * 兩個時間合不合規則（azu27 第十四輪，Codex 抽查第十三輪 B）：原本有檔的，換上之後的修改時間一定是原本的＋1 秒
         * （[AzuMediaDates.afterSave]）。原本沒有檔的是來源的時間，沒有規則可對
         */
        val timesAgree: Boolean get() = beforeTime <= 0L || newTime == AzuMediaDates.afterContentChange(beforeTime)

        fun encode() = listOf(TAG, beforeTime, newTime, taken, editedTaken, newSize, newSha, beforeSize, beforeSha).joinToString("|")

        companion object {
            private const val TAG = "m2"

            /** 第十三輪以前的寫法：少最後兩欄（原檔的大小和雜湊），照樣讀 */
            private const val OLD_TAG = "m1"

            /** 舊版的紀錄沒有這一行、看不懂的：回傳 null（救回時照舊只重新掃描，不補時間、不登記拍攝時間） */
            fun decode(line: String?): Meta? {
                val p = line?.split('|') ?: return null
                val fields = when (p[0]) {
                    TAG -> 9
                    OLD_TAG -> 7
                    else -> return null
                }
                if (p.size != fields) return null
                // 兩個拍攝時間欄一定有字（沒有值可記的是 [AzuDirectJournal.NO_TAKEN]）；空的就是寫壞了
                if (p[3].isEmpty()) return null
                if (p[4].isEmpty()) return null
                val before = p[1].toLongOrNull() ?: return null
                val new = p[2].toLongOrNull() ?: return null
                val size = p[5].toLongOrNull() ?: return null
                if (fields == 7) return Meta(before, new, p[3], p[4], size, p[6])
                val beforeSize = p[7].toLongOrNull() ?: return null
                return Meta(before, new, p[3], p[4], size, p[6], beforeSize, p[8])
            }
        }
    }

    /**
     * 一筆交換紀錄：資料夾、三個檔名，第五行是 [Meta]（舊版的紀錄沒有那一行，照樣讀得進來）。
     * azu27 第十四輪（Codex 抽查第十三輪 B）：有 [Meta] 的多寫第六行，前五行的 SHA-256（[SEAL]）。
     * [intact]：讀的時候這筆看起來完好——m2 的第六行對得上、兩個時間合規則（[Meta.timesAgree]，m1 也看）、
     * 第五行有字的讀得懂。不完好的：[meta] 一律不信（null：不補時間、不登記拍攝時間），救回時也當成「原本可能有檔」
     * （[Proof.unsure]：只剩暫存檔的時候不刪，改名留著）。原本只看欄位是不是數字，時間壞成另一個數字照樣寫進去
     */
    data class Record(val parentPath: String, val names: Names, val meta: Meta? = null, val intact: Boolean = true) {
        fun encode(): String {
            val body = parentPath + "\n" + names.encode() + (meta?.let { "\n" + it.encode() } ?: "")
            return if (meta == null) body else body + "\n" + SEAL + AzuHash.sha256(body.toByteArray(Charsets.UTF_8))
        }

        companion object {
            /** 第六行的開頭 */
            private const val SEAL = "k|"

            /** 看不懂（檔名不滿三行）回傳 null */
            fun decode(text: String): Record? {
                val names = Names.decode(text.substringAfter('\n')) ?: return null
                val lines = text.split('\n')
                val meta = Meta.decode(lines.getOrNull(4))
                val intact = when {
                    lines.size <= 4 -> true
                    meta == null -> false
                    lines[4].startsWith("m1|") -> meta.timesAgree
                    else -> meta.timesAgree && lines.getOrNull(5) == SEAL + AzuHash.sha256(lines.take(5).joinToString("\n").toByteArray(Charsets.UTF_8))
                }
                return Record(lines[0], names, meta.takeIf { intact }, intact)
            }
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
         * 新內容寫好、確認過了，要開始換上之前叫（azu27 第十輪，Codex 抽查 A4、(b)）：把新內容的大小和雜湊補記進紀錄。
         * 記不下來（回傳 false、丟例外）就不換：暫存檔收掉、目標沒動，跟一開始記不下來一樣回 NO_DIRECT_ACCESS
         */
        ready: () -> Boolean = { true },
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
        // azu27 第十輪（Codex 抽查 A4、(b)）：到這裡還沒改過任何檔名。新內容的大小和雜湊記好了才往下換
        if (!safe { ready() }) {
            // 記不下來：自己剛建的暫存檔收掉，目標沒動；讓呼叫的人走原本的寫法
            safe { docs.delete(names.tmp) }
            return AzuSafeWrite.Result.NO_DIRECT_ACCESS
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

    /** [Proof.of] 的回答 */
    enum class Match {
        /** 就是紀錄記的那份新內容（大小、雜湊都一樣） */
        YES,

        /** 讀得到，不是那一份 */
        NO,

        /** 紀錄沒記那份新內容的雜湊（舊紀錄、還沒記到就被砍掉）：怎麼讀都證明不了 */
        NOT_RECORDED,

        /** 現在讀不到 */
        UNREADABLE,
    }

    /**
     * 救回時拿來認「這個名字現在的內容，是不是那次存檔確認過的新內容」（azu27 第十一輪，Codex 抽查 A-1）。
     * [meta]：紀錄多記的那一行（舊紀錄是 null）；[content]：資料夾裡這個名字現在的大小和雜湊（打不開、讀不到是 null）。
     * 沒有預設值：每個叫 [recover] 的地方都要交代拿什麼認——漏了就等於沒驗
     */
    class Proof(val meta: Meta?, val unsure: Boolean, val content: (String) -> AzuHash.Copied?) {
        /** 紀錄看起來完好（[unsure] 是 false）的寫法 */
        constructor(meta: Meta?, content: (String) -> AzuHash.Copied?) : this(meta, false, content)

        fun of(name: String): Match {
            val m = meta?.takeIf { it.hasContent } ?: return Match.NOT_RECORDED
            return matches(name, m.newSize, m.newSha)
        }

        /**
         * 這個名字現在的內容是不是紀錄記的原檔（azu27 第十四輪，Codex 抽查第十三輪 A1）：改名留著的「-原圖」對得上，
         * 才照原檔的值收尾。舊紀錄沒記原檔的內容是 [Match.NOT_RECORDED]
         */
        fun ofOriginal(name: String): Match {
            val m = meta?.takeIf { it.hasBefore } ?: return Match.NOT_RECORDED
            return matches(name, m.beforeSize, m.beforeSha)
        }

        private fun matches(name: String, size: Long, sha: String): Match {
            val now = try {
                content(name)
            } catch (e: Exception) {
                null
            } ?: return Match.UNREADABLE
            return if (now.size == size && now.sha == sha) Match.YES else Match.NO
        }

        /**
         * 紀錄記著這個位置在那次存檔之前就有檔（[Meta.beforeTime]；舊紀錄沒記，算不知道＝false）。
         * azu27 第十四輪（Codex 抽查第十三輪 B）：紀錄壞了（[unsure]，見 [Record.intact]）也算有：原本可能有檔，只剩的暫存檔可能是
         * 那次編輯唯一的一份，不能當成沒存完的新檔刪掉
         */
        val hadTarget: Boolean get() = unsure || (meta?.beforeTime ?: 0L) > 0L
    }

    /** 那次編輯的結果改成看得到的名字時用的檔名：證明得了是確認過的那一份叫「-編輯後」，證明不了的再加「-可能不完整」 */
    fun editedAsideName(target: String, match: Match): String =
        AzuRescueCopy.editedName(target).let { if (match == Match.YES) it else AzuRescueCopy.damagedName(it) }

    /**
     * 下次開 App 照紀錄修：回傳做了什麼（給紀錄用）。
     * [setAside]：原檔改成看得到的名字留著的時候叫（原檔現在的名字、新內容現在的名字——沒改成、沒有這一份是 null）：
     * 原本的位置有了別的檔，或證明不了那個位置現在的檔就是那次存的新內容。
     * [kept]（azu27 第十一輪）：那次編輯的結果沒有換上、改成看得到的名字留著的時候叫（它現在的名字、原檔是不是已經不在了）。
     * [touched]（azu27 第十三輪，Codex 抽查第十二輪 A3）：這次真的把一個檔改名放到目標的名字上（換上新內容、放回原檔）的時候叫。
     * 呼叫的地方只照這個決定要不要請系統重新掃描目標，不再看回傳的字樣——原本列舉「哪些字樣算有動到」，漏掉了三個檔都在、
     * 目標證明不了是新內容那幾條：目標是別人放的、這次完全沒碰，也被送去重掃（改名一直失敗的話每次開 App 都重掃）。
     *
     * azu27 第十一輪（Codex 抽查 A-1）：要刪原檔、要拿暫存檔換上之前，先用 [proof] 證明那一份就是紀錄記的新內容。
     * 原本先換、先刪，之後才比雜湊（[leftAfter]）：暫存檔在中斷之後壞掉的會被換上、原檔跟著刪掉；
     * 原本的位置後來被放了別的檔、暫存檔又不在的，原檔直接被當成「換下來的舊檔」刪掉——比出來不對也來不及了。
     */
    fun recover(
        docs: Docs,
        names: Names,
        proof: Proof,
        kept: (edited: String, originalGone: Boolean) -> Unit = { _, _ -> },
        touched: () -> Unit = {},
        setAside: (original: String, edited: String?) -> Unit = { _, _ -> },
    ): String {
        // 改名放到目標的名字上：只有這裡會動到目標（救回從來不刪目標、不寫目標）。改成了就說一聲（[touched]）
        fun intoTarget(from: String): Boolean = docs.rename(from, names.target).also { if (it) touched() }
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
                    PLACE_TAKEN_NOT_MOVED
                } else {
                    // azu27 第十一輪：那次編輯的結果證明得了是確認過的那一份才叫「-編輯後」，證明不了的檔名多標「-可能不完整」
                    val edited = moveAside(docs, names.tmp, editedAsideName(names.target, proof.of(names.tmp)))
                    setAside(original, edited)
                    PLACE_TAKEN_SET_ASIDE
                }
            }
            !hasTarget && hasTmp && hasOld -> {
                // 原檔已經改成舊檔名、新內容還在暫存檔名。暫存檔證明得了就是那次確認過的新內容，才換上、才刪原檔
                val match = proof.of(names.tmp)
                if (match == Match.YES) {
                    if (intoTarget(names.tmp)) {
                        docs.delete(names.old)
                        "換上新內容"
                    } else if (intoTarget(names.old)) {
                        DID_PUT_BACK
                    } else "看不懂，沒動"
                } else if (intoTarget(names.old)) {
                    // 證明不了（對不上＝中斷之後壞了、現在讀不到、舊紀錄沒記）：原檔放回原位；暫存檔不刪，改成看得到的名字留著
                    moveAside(docs, names.tmp, editedAsideName(names.target, match))?.let { kept(it, false) }
                    DID_PUT_BACK
                } else "看不懂，沒動"
            }
            !hasTarget && hasOld -> if (intoTarget(names.old)) DID_PUT_BACK else "看不懂，沒動"
            // 目標在、舊檔也在（暫存檔不在）：看起來是「已經換上了，只剩舊的沒刪」——要證明得了目標就是那次的新內容才刪舊檔
            hasTarget && hasOld -> when (proof.of(names.target)) {
                Match.YES -> {
                    docs.delete(names.old)
                    "刪掉換下來的舊檔"
                }
                // 確定不是那一份（中斷之後別人放進來的檔）、舊紀錄沒記、現在讀不到：舊檔可能是原本那張照片唯一的一份，不刪，
                // 改成看得到的名字留著。讀不到的也不等下次——目標一直讀不到的話，原檔就會一直藏在看不到的檔名上
                Match.NO, Match.NOT_RECORDED, Match.UNREADABLE -> {
                    val original = moveAside(docs, names.old, AzuRescueCopy.originalName(names.target))
                    if (original == null) {
                        "證明不了換上的是新內容，這次沒動"
                    } else {
                        setAside(original, null)
                        "證明不了換上的是新內容，原檔改名留著"
                    }
                }
            }
            // azu27 第十二輪（Codex 抽查 A-1）：目標在、暫存檔也在（舊檔不在）。原本一律當成「沒用到的暫存檔」直接刪掉，連內容都沒看——
            // 可是上面幾條把原檔救出來之後（原檔改名留著、原檔放回原位），暫存檔自己改名失敗的，下次開 App 看到的就是這個樣子：
            // 那次編輯唯一的一份就這樣被刪掉。
            // 現在：目標證明得了就是那次確認過的新內容（暫存檔是多的一份）才刪；證明不了的不刪，改成看得到的名字留著並告訴使用者。
            // 這次改不成就不動：紀錄因為暫存檔還在不會收（[settled]），下次開 App 再試。
            // 還沒開始換就被砍掉的（目標是沒動過的原檔、暫存檔是還沒換上的那次編輯）也走這裡：一樣留著，不再默默刪掉
            hasTarget && hasTmp -> if (proof.of(names.target) == Match.YES) {
                docs.delete(names.tmp)
                "刪掉沒用到的暫存檔"
            } else {
                val edited = moveAside(docs, names.tmp, editedAsideName(names.target, proof.of(names.tmp)))
                if (edited == null) {
                    DID_NOT_MOVE_EDITED
                } else {
                    kept(edited, false)
                    DID_KEEP_EDITED
                }
            }
            // 只剩暫存檔，而紀錄記著這個位置原本有檔：原檔（兩個名字都）不在了，暫存檔可能是唯一剩下的一份——不刪，改成看得到的名字留著
            hasTmp && proof.hadTarget -> {
                val edited = moveAside(docs, names.tmp, editedAsideName(names.target, proof.of(names.tmp)))
                if (edited == null) {
                    "原檔不在了，暫存檔這次沒動"
                } else {
                    kept(edited, true)
                    "原檔不在了，那次編輯的結果改名留著"
                }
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

    /** [recover] 的回傳值：三個檔都在（原本的位置是別人放的檔），原檔改不了名，這次什麼都沒動 */
    const val PLACE_TAKEN_NOT_MOVED = "原本的位置有別的檔，這次沒動"

    /** [recover] 的回傳值：三個檔都在，原檔（和那次編輯的結果）改成看得到的名字留著；原本位置上的檔沒碰 */
    const val PLACE_TAKEN_SET_ASIDE = "原本的位置有別的檔，原檔改名留著"

    /** [recover] 的回傳值：換下來的原檔改回原本的檔名了（內容沒動過） */
    const val DID_PUT_BACK = "放回原檔"

    /** [recover] 的回傳值（azu27 第十二輪）：目標不是那次的新內容，暫存檔（那次編輯的結果）改成看得到的名字留著了 */
    const val DID_KEEP_EDITED = "那次編輯的結果改名留著"

    /** [recover] 的回傳值（azu27 第十二輪）：同上，但這次沒改成名字——暫存檔沒動、紀錄留著，下次開 App 再試 */
    const val DID_NOT_MOVE_EDITED = "那次編輯的結果這次沒改成名字，沒動"

    /** [recover] 做完之後，目標位置現在留著的是哪一份（[leftAfter]） */
    enum class Left {
        /** 那次存檔的新內容（內容跟紀錄裡記的大小、雜湊一模一樣） */
        NEW,

        /** 原檔（改名放回去的） */
        ORIGINAL,

        /** 認不出來（舊紀錄沒記、別的內容、目標不在）：媒體庫照舊只重新掃描，不補時間、不登記拍攝時間 */
        OTHER,

        /** 這次確認不了（目標查不出來在不在、內容讀不到）：紀錄留著，下次開 App 再看 */
        RETRY,
    }

    /**
     * azu27 第十輪（Codex 抽查 A4、(b)）。[did]：[recover] 回傳的（不是 [UNSURE]）；[meta]：紀錄多記的那一行（舊紀錄是 null）；
     * [target]：目標現在在不在；[content]：目標現在的大小和雜湊（讀不到是 null）——用得到才會問。
     * - 放回原檔：留著的是原檔。
     * - 其餘：紀錄裡有新內容的雜湊、目標現在的內容跟它一模一樣，才算新內容在位——剛換上的、已經換上只剩舊檔沒刪的、
     *   整個換完只差收尾的，三種都一樣。只看內容，不看 [did] 的字樣：後來別人放進同一個位置的檔、沒換成又改回去的原檔，內容對不上就不算。
     */
    fun leftAfter(did: String, meta: Meta?, target: () -> Seen, content: () -> AzuHash.Copied?): Left {
        if (did == DID_PUT_BACK) return Left.ORIGINAL
        // azu27 第十四輪（Codex 抽查第十三輪 A3）：三個檔都在＝這次交換還沒換上，原本位置上的是別人放的檔——
        // 內容剛好跟新內容一模一樣也不是我們換上的，不收尾（不改它的時間、不登記拍攝時間、不重掃）。
        // 原本照內容判成「新內容在位」：改了它的修改時間和拍攝時間並重掃，原檔改名一直失敗的話每次開 App 都重做
        if (did == PLACE_TAKEN_NOT_MOVED || did == PLACE_TAKEN_SET_ASIDE) return Left.OTHER
        if (meta == null || !meta.hasContent) return Left.OTHER
        return when (target()) {
            Seen.NO -> Left.OTHER
            Seen.UNKNOWN -> Left.RETRY
            Seen.YES -> {
                val now = content() ?: return Left.RETRY
                if (now.size == meta.newSize && now.sha == meta.newSha) Left.NEW else Left.OTHER
            }
        }
    }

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
     * - 提供者沒有回答（[NoAnswer]；azu27 第十輪，Codex 抽查 A2）：查不出來——就算 [missing] 什麼例外都認也一樣。
     */
    fun seenBy(name: String, child: () -> String?, parentThere: () -> Boolean, missing: (Exception) -> Boolean = { false }): Seen = try {
        val got = try {
            child()
        } catch (e: Exception) {
            if (e is NoAnswer || !missing(e)) throw e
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
     * 提供者沒有回答：查詢回傳的 Cursor 是 null（azu27 第十輪，Codex 抽查 A2）。這不是「沒有這一筆」——
     * 查詢成功、一列都沒有才是。[seenBy] 遇到它一律算查不出來
     */
    class NoAnswer : IllegalStateException("提供者沒有回答")

    /**
     * 「查一個文件的檔名」的查詢結果怎麼讀（不碰 Android，單元測試直接跑；正式的 SafDocs.queryName 用它）。
     * - [cursor] 是 null＝提供者沒有回答：丟 [NoAnswer]。
     * - 查詢成功、一列都沒有（[first] 回傳 false）：回傳 null（沒有這一筆）。
     * - 有一列：回傳那一列的檔名（[name]）；有這一筆但沒有檔名回傳 ""。
     * 原本 null 和一列都沒有都回傳 null。
     */
    fun <C> nameFrom(cursor: C?, first: (C) -> Boolean, name: (C) -> String?): String? {
        if (cursor == null) throw NoAnswer()
        return if (first(cursor)) name(cursor) ?: "" else null
    }

    /** 「這個資料夾自己查得到嗎」的查詢結果：[cursor] 是 null 丟 [NoAnswer]；有一列才算查得到 */
    fun <C> rowFrom(cursor: C?, first: (C) -> Boolean): Boolean {
        if (cursor == null) throw NoAnswer()
        return first(cursor)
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
