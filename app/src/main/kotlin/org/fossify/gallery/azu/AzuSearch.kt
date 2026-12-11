package org.fossify.gallery.azu

import android.content.Context
import org.fossify.commons.extensions.getFilenameFromPath
import org.fossify.gallery.models.Medium
import java.util.Calendar

/**
 * Azu 相簿：比較聰明的搜尋（不連網；用檔名、資料夾、日期、類型，有打開 AI 看圖搜尋的話再加上圖片內容）。
 *
 * 輸入用空白隔開的每個詞都要符合（全部符合才算）。一個詞符合的條件是下面任何一個：
 * - 檔名裡有這個詞（原本的搜尋只有這一條）
 * - 資料夾名稱裡有這個詞（只在「搜尋所有檔案」時）
 * - 這個詞是類型：影片、圖片／照片、GIF、RAW、SVG、截圖、編輯過、最近編輯、最愛
 * - 這個詞是日期：2026、2026-11、2026/11/29、20261129、11/29、11月、今天、昨天、本週、上週、本月、上個月、今年、去年、去年今天
 *
 * - 設定裡有打開「AI 看圖搜尋」時：這個詞是 AI 認得的東西（貓、海邊、收據…），而且圖片內容符合（見 AzuAi）
 * - 設定裡有打開「搜尋圖片上的字」時：圖上的字有這個詞（繁簡、全形半形、大小寫、標點都不管；見 AzuOcr）
 *
 * 有打開 AI 看圖搜尋時，日期、類型、#標籤以外的詞會再合成一句描述交給 AI 看（「a red bus」「海邊的狗」），
 * 圖片內容符合這句描述的也算——跟上面「每個詞都要符合」是「或」的關係。
 *
 * 因為「檔名裡有這個詞」一直都算，所以以前搜得到的，現在照樣搜得到。
 */
object AzuSearch {

    class Query internal constructor(
        val text: String,
        internal val tokens: List<Token>,
        // 日期、類型、#標籤以外的詞合成的一句描述，AI 看得懂的話：圖片內容符合這句的，那些詞就不用各自符合
        internal val phrase: ((Medium) -> Boolean)? = null,
    ) {
        val isEmpty get() = tokens.isEmpty()
    }

    /**
     * hard：日期、類型、#標籤這種「篩選條件」（不會合進描述裡，一定要符合）。
     * special：篩選條件或標籤名稱；ocr：圖上的字；ai：AI 看圖（詞彙表的詞）。分開放是為了在結果上標出是哪一種找到的。
     */
    internal class Token(
        val word: String,
        val special: ((Medium) -> Boolean)?,
        val hard: Boolean = false,
        val ocr: ((Medium) -> Boolean)? = null,
        val ai: ((Medium) -> Boolean)? = null,
        // 圖上的字裡這個詞佔多少（0～1），排序用
        val ocrShare: ((Medium) -> Double)? = null,
    )

    /** sources() 的結果：圖上的字找到的、AI 看圖找到的（可以兩個都有；檔名、資料夾、日期這些不標） */
    const val SOURCE_TEXT = 1
    const val SOURCE_AI = 2

    private val VIDEO = setOf("影片", "視訊", "錄影", "video", "videos")
    private val IMAGE = setOf("圖片", "照片", "相片", "photo", "photos", "image", "images")
    private val GIF = setOf("gif", "gifs", "動圖")
    private val RAW = setOf("raw", "raws")
    private val SVG = setOf("svg", "svgs")
    private val SCREENSHOT = setOf("截圖", "螢幕截圖", "擷取畫面", "screenshot", "screenshots")
    private val EDITED = setOf("編輯過", "已編輯", "修過", "edited")
    private val RECENT_EDITS = setOf("最近編輯", "最近修改")
    private val ON_THIS_DAY = setOf("去年今天", "往年今天", "那年今天")
    private val FAVORITE = setOf("最愛", "我的最愛", "收藏", "favorite", "favorites")
    private val FILE_NAME_LIKE = Regex("[_./\\\\]|\\d{3,}")

    fun parse(context: Context, text: String, now: Long = System.currentTimeMillis()): Query {
        val app = context.applicationContext
        val words = text.trim().split(Regex("[\\s\\u3000]+")).filter { it.isNotEmpty() }
        val tokens = words.map { raw ->
            val word = raw.lowercase()
            val hard = hardRule(app, word, now)
            // AI 看圖搜尋有打開、這個詞又在詞彙表裡：圖片內容符合的也算
            // 搜尋圖片上的字有打開：圖上的字有這個詞的也算（日期、類型、#標籤這種篩選條件不比圖上的字）
            val ocr = if (hard == null) AzuOcr.rule(app, raw, onlyWord = words.size == 1) else null
            Token(
                word,
                special = hard ?: tagRule(app, word),
                hard = hard != null,
                ocr = ocr?.hit,
                ai = AzuAi.matcher(app, word),
                ocrShare = ocr?.share,
            )
        }
        // 其他的詞合成一句給 AI 看（只有一個詞、而且是詞彙表裡的詞時，上面已經處理過了）
        val free = tokens.filter { !it.hard }
        val freeText = free.joinToString(" ") { it.word }
        val phrase = when {
            free.isEmpty() -> null
            free.size == 1 && AzuAi.isVocabWord(app, free[0].word) -> null
            // 看起來是在找檔名（IMG_1234、DSC01234.jpg）：不用 AI
            FILE_NAME_LIKE.containsMatchIn(freeText) -> null
            else -> AzuAi.phraseMatcher(app, freeText)
        }
        return Query(text, tokens, phrase)
    }

    /** includeFolder：資料夾名稱也算（在單一資料夾裡搜尋時不要，不然打資料夾的名字會全部符合） */
    fun matches(query: Query, medium: Medium, includeFolder: Boolean): Boolean {
        if (query.tokens.isEmpty()) return true
        val name = medium.name.lowercase()
        val folder = if (includeFolder) medium.parentPath.getFilenameFromPath().lowercase() else ""
        fun hit(token: Token) =
            name.contains(token.word) || (includeFolder && folder.contains(token.word)) || token.special?.invoke(medium) == true ||
                token.ocr?.invoke(medium) == true || token.ai?.invoke(medium) == true

        val phrase = query.phrase ?: return query.tokens.all { hit(it) }
        return query.tokens.all { !it.hard || hit(it) } && (query.tokens.all { it.hard || hit(it) } || phrase(medium))
    }

    /**
     * 這個結果是怎麼找到的（給結果上的小標籤）：SOURCE_TEXT＝圖上的字、SOURCE_AI＝AI 看圖，可以兩個都有。
     * 沒符合、或只是檔名／資料夾／日期／類型／標籤符合的，回傳 0（不標）。
     */
    fun sources(query: Query, medium: Medium, includeFolder: Boolean): Int {
        if (query.tokens.isEmpty() || !matches(query, medium, includeFolder)) return 0
        return sourcesOfMatch(query, medium)
    }

    /** 已經知道符合的結果（篩過一次了）：不用再比一次檔名、日期 */
    fun sourcesOfMatch(query: Query, medium: Medium): Int {
        var out = 0
        for (token in query.tokens) {
            if (token.hard) continue
            if (token.ocr?.invoke(medium) == true) out = out or SOURCE_TEXT
            if (token.ai?.invoke(medium) == true) out = out or SOURCE_AI
        }
        if (query.phrase?.invoke(medium) == true) out = out or SOURCE_AI
        return out
    }

    /** 搜尋結果：路徑 → 來源（只放有標的）；給 MediaAdapter 在縮圖左下角標小字 */
    fun sourcesOf(query: Query, results: List<Medium>): Map<String, Int> {
        if (query.tokens.isEmpty()) return emptyMap()
        val out = HashMap<String, Int>()
        for (m in results) {
            val s = sourcesOfMatch(query, m)
            if (s != 0) out[m.path] = s
        }
        return out
    }

    /**
     * 結果的順序：檔名開頭就是這個詞的最前面（原本就這樣）；接著是圖上的字找到的，
     * 這個詞在圖上的字裡佔越多的越前面（梗圖的大字在前，一大堆小字的遊戲截圖在後）；其他的照原本的順序。
     * 只換順序，不會多也不會少（排序是穩定的）。
     */
    fun rank(query: Query, results: List<Medium>): List<Medium> {
        val text = query.text
        val scorers = query.tokens.mapNotNull { if (it.hard) null else it.ocrShare }
        if (scorers.isEmpty()) return results.sortedBy { !it.name.startsWith(text, true) }
        class Keyed(val medium: Medium, val prefix: Boolean, val share: Double)
        return results
            .map { m -> Keyed(m, m.name.startsWith(text, true), scorers.sumOf { it(m) }) }
            .sortedWith(compareBy<Keyed>({ !it.prefix }, { -it.share }))
            .map { it.medium }
    }

    /** 小標的字：「圖上的字」「AI 看圖」或兩個都有；0 回傳 null（不標） */
    fun sourceLabel(context: Context, sources: Int): String? = when (sources) {
        SOURCE_TEXT -> context.getString(org.fossify.gallery.R.string.azu_source_text)
        SOURCE_AI -> context.getString(org.fossify.gallery.R.string.azu_source_ai)
        SOURCE_TEXT or SOURCE_AI -> context.getString(org.fossify.gallery.R.string.azu_source_both)
        else -> null
    }

    /** 篩選條件：#標籤、類型、日期。不是的話回傳 null */
    private fun hardRule(context: Context, word: String, now: Long): ((Medium) -> Boolean)? {
        // 「#標籤」：有這個標籤的（要整個一樣）
        if (word.length > 1 && (word[0] == '#' || word[0] == '＃')) {
            val tag = word.substring(1)
            return { m -> AzuTags.hasTag(context, m.path, tag) }
        }
        when (word) {
            in VIDEO -> return { it.isVideo() }
            in IMAGE -> return { it.isImage() || it.isPortrait() || it.isRaw() }
            in GIF -> return { it.isGIF() }
            in RAW -> return { it.isRaw() }
            in SVG -> return { it.isSVG() }
            in SCREENSHOT -> return { m ->
                val path = m.path.lowercase()
                path.contains("screenshot") || path.contains("截圖") || path.contains("截屏") || path.contains("screen_shot")
            }
            in EDITED -> return { m -> AzuOriginals.isEdited(context, m.path) }
            in RECENT_EDITS -> return { m -> AzuVirtualFolders.editTimeOf(context, m.path) > 0L }
            in ON_THIS_DAY -> {
                val today = Calendar.getInstance().apply { timeInMillis = now }
                return { m ->
                    val t = time(m)
                    t > 0L && AzuVirtualFolders.isOnThisDay(Calendar.getInstance().apply { timeInMillis = t }, today)
                }
            }
            in FAVORITE -> return { it.isFavorite }
        }
        val range = dateRange(word, now)
        if (range != null) return { m -> time(m) in range.first until range.second }
        val monthDay = monthDay(word)
        if (monthDay != null) return { m ->
            val t = time(m)
            if (t <= 0L) {
                false
            } else {
                val c = Calendar.getInstance().apply { timeInMillis = t }
                c.get(Calendar.MONTH) + 1 == monthDay.first && (monthDay.second == 0 || c.get(Calendar.DAY_OF_MONTH) == monthDay.second)
            }
        }
        return null
    }

    /** 其他的詞：標籤名稱裡有這個詞也算（完全沒用過標籤就不用查） */
    private fun tagRule(context: Context, word: String): ((Medium) -> Boolean)? {
        if (!AzuTags.isEmpty(context)) return { m -> AzuTags.anyTagContains(context, m.path, word) }
        return null
    }

    /** 拍攝時間，沒有就用修改時間 */
    private fun time(m: Medium): Long = if (m.taken > 0L) m.taken else m.modified

    private fun startOfDay(now: Long): Calendar = Calendar.getInstance().apply {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }

    private fun range(start: Calendar, field: Int, amount: Int): Pair<Long, Long> {
        val end = (start.clone() as Calendar).apply { add(field, amount) }
        return start.timeInMillis to end.timeInMillis
    }

    private fun ymd(year: Int, month: Int, day: Int): Calendar? {
        if (year !in 1970..2100 || month !in 1..12 || day !in 1..31) return null
        val c = Calendar.getInstance().apply {
            clear()
            isLenient = false
            set(year, month - 1, day)
        }
        return try {
            c.timeInMillis
            c
        } catch (e: Exception) {
            null   // 例如 2 月 30 日
        }
    }

    /** 這個詞代表的時間範圍 [開始, 結束)；不是日期就回傳 null */
    internal fun dateRange(word: String, now: Long): Pair<Long, Long>? {
        val today = startOfDay(now)
        when (word) {
            "今天", "今日", "today" -> return range(today, Calendar.DAY_OF_MONTH, 1)
            "昨天", "昨日", "yesterday" -> return range(today.apply { add(Calendar.DAY_OF_MONTH, -1) }, Calendar.DAY_OF_MONTH, 1)
            "前天" -> return range(today.apply { add(Calendar.DAY_OF_MONTH, -2) }, Calendar.DAY_OF_MONTH, 1)
            "本週", "本周", "這週", "這周", "這星期", "這禮拜" -> return range(weekStart(today), Calendar.DAY_OF_MONTH, 7)
            "上週", "上周", "上星期", "上禮拜" -> return range(weekStart(today).apply { add(Calendar.DAY_OF_MONTH, -7) }, Calendar.DAY_OF_MONTH, 7)
            "本月", "這個月", "這月" -> return range(today.apply { set(Calendar.DAY_OF_MONTH, 1) }, Calendar.MONTH, 1)
            "上個月", "上月" -> return range(today.apply { set(Calendar.DAY_OF_MONTH, 1); add(Calendar.MONTH, -1) }, Calendar.MONTH, 1)
            "今年" -> return range(today.apply { set(Calendar.DAY_OF_YEAR, 1) }, Calendar.YEAR, 1)
            "去年" -> return range(today.apply { set(Calendar.DAY_OF_YEAR, 1); add(Calendar.YEAR, -1) }, Calendar.YEAR, 1)
        }

        // 2026、2026年
        Regex("^(\\d{4})年?$").matchEntire(word)?.let { m ->
            return ymd(m.groupValues[1].toInt(), 1, 1)?.let { range(it, Calendar.YEAR, 1) }
        }
        // 2026-11、2026/11、2026.11、2026年11月
        Regex("^(\\d{4})[-/.年](\\d{1,2})月?$").matchEntire(word)?.let { m ->
            return ymd(m.groupValues[1].toInt(), m.groupValues[2].toInt(), 1)?.let { range(it, Calendar.MONTH, 1) }
        }
        // 2026-11-29、2026/11/29、2026年11月29日
        Regex("^(\\d{4})[-/.年](\\d{1,2})[-/.月](\\d{1,2})日?$").matchEntire(word)?.let { m ->
            return ymd(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())?.let { range(it, Calendar.DAY_OF_MONTH, 1) }
        }
        // 20261129
        Regex("^(\\d{4})(\\d{2})(\\d{2})$").matchEntire(word)?.let { m ->
            return ymd(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())?.let { range(it, Calendar.DAY_OF_MONTH, 1) }
        }
        return null
    }

    /** 每年的某月（日＝0）或某月某日：11月、11/29、11月29日 */
    internal fun monthDay(word: String): Pair<Int, Int>? {
        Regex("^(\\d{1,2})月$").matchEntire(word)?.let { m ->
            val month = m.groupValues[1].toInt()
            return if (month in 1..12) month to 0 else null
        }
        Regex("^(\\d{1,2})[/月](\\d{1,2})日?$").matchEntire(word)?.let { m ->
            val month = m.groupValues[1].toInt()
            val day = m.groupValues[2].toInt()
            return if (month in 1..12 && day in 1..31) month to day else null
        }
        return null
    }

    /** 這一週的星期一 00:00 */
    private fun weekStart(today: Calendar): Calendar = (today.clone() as Calendar).apply {
        val back = (get(Calendar.DAY_OF_WEEK) + 5) % 7   // 星期一＝0 … 星期日＝6
        add(Calendar.DAY_OF_MONTH, -back)
    }
}
