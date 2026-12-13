package org.fossify.gallery.azu

/**
 * Azu 相簿 azu24：圖床上傳的「規則」部分（純邏輯，不碰 Android，電腦上就能測）。
 * - 伺服器回應 → 這一筆要怎麼辦（重試、待確認、失敗、整個排隊暫停、等明天）。
 * - 一把金鑰 15 分鐘最多 20 個：手機盡量照這個節奏送（伺服器怎麼算就照著算），但最後以伺服器的 429 為準。
 * - 「每天」照台灣時間 00:00 換日（UTC+8，台灣沒有日光節約），跟手機自己設哪個時區無關。
 * 數字都是圖床目前部署的設定（wrangler.jsonc），以後可能再改；這裡只拿來先擋明顯不行的，以伺服器回應為準。
 */
object AzuImgbedPolicy {
    const val MINUTE = 60_000L
    const val HOUR = 60 * MINUTE
    const val DAY = 24 * HOUR
    private const val TAIWAN_OFFSET = 8 * HOUR

    const val MB = 1024L * 1024
    const val GB = 1024L * MB
    const val IMAGE_MAX = 20 * MB
    const val VIDEO_MAX = 95 * MB
    const val DAY_FILES = 200
    const val DAY_BYTES = 2 * GB
    const val WINDOW_FILES = 20
    const val WINDOW_MS = 15 * MINUTE

    /** 一次最多加這麼多個進排隊（清單和資料庫才不會太大） */
    const val MAX_BATCH = 500

    /** 15 分鐘那一輪的邊界多等幾秒：手機和伺服器的時鐘不會剛好一樣 */
    const val WINDOW_MARGIN_MS = 5_000L

    /** 網路斷線、伺服器 5xx：1、5、15、30、60 分鐘後重試，最多 5 次 */
    val RETRY_DELAYS = listOf(1 * MINUTE, 5 * MINUTE, 15 * MINUTE, 30 * MINUTE, 60 * MINUTE)

    /** 撞到 15 分鐘 20 個（key_rate）：等 5 分鐘再試 */
    const val KEY_RATE_WAIT = 5 * MINUTE

    /** 隔天 00:05 先試一個；還是被擋就再等 1 小時 */
    const val DAILY_RESUME_AFTER_MIDNIGHT = 5 * MINUTE
    const val DAILY_RETRY = HOUR

    /** 一個檔最多傳 50 分鐘（伺服器超過 1 小時會丟掉） */
    const val FILE_TIMEOUT_MS = 50 * MINUTE

    /** 設定頁可以選的保存時間（伺服器的 hold 參數），預設永久 */
    val HOLDS = listOf("1d", "7d", "30d", "90d", "365d", "keep")
    const val HOLD_DEFAULT = "keep"

    /**
     * 設定頁保存時間選單回傳的值 → 保存時間；看不懂的回 null（不改設定）。
     * RadioGroupDialog 回傳的是 RadioItem.value（選單項目放的是 "1d" 這種字串），不是第幾項。
     * 12/13 使用者在 realme 選「1 天」閃退：原本把回傳值當 Int 轉型（ClassCastException）。數字也接受（第幾項），兩種都不會再閃退。
     */
    /** 保存時間選單的項目（設定頁用這個建，測試也用同一個，避免兩邊對不起來） */
    fun holdItems(label: (String) -> String): ArrayList<org.fossify.commons.models.RadioItem> =
        HOLDS.mapIndexedTo(ArrayList()) { i, h -> org.fossify.commons.models.RadioItem(i, label(h), h) }

    fun holdFromChoice(value: Any?): String? = when (value) {
        is String -> value.takeIf { it in HOLDS }
        is Int -> HOLDS.getOrNull(value)
        else -> null
    }

    /** 90 天以上、永久算「長期」，另外吃全站每天的長期名額 */
    fun isLongHold(hold: String) = hold == "90d" || hold == "365d" || hold == "keep"

    // ---------------- 台灣時間 ----------------

    /** 台灣的第幾天（從 1970-01-01 算）；手機時區設什麼都一樣 */
    fun taiwanDay(nowMs: Long): Long = Math.floorDiv(nowMs + TAIWAN_OFFSET, DAY)

    /** 台灣時間隔天 00:05 */
    fun nextTaiwanResume(nowMs: Long): Long = (taiwanDay(nowMs) + 1) * DAY - TAIWAN_OFFSET + DAILY_RESUME_AFTER_MIDNIGHT

    // ---------------- 15 分鐘 20 個 ----------------

    /**
     * 跟伺服器一樣的算法（worker/index.js 的 useKey）：這一輪從第一個檔開始算 15 分鐘，滿 20 個就要等這一輪結束；
     * 超過 15 分鐘才送的那一個開新的一輪。手機和伺服器時鐘可能差幾秒，所以等的時候多等 [WINDOW_MARGIN_MS]。
     */
    data class Window(val start: Long, val count: Int) {
        /** 現在可以送嗎；不行的話最早什麼時候可以 */
        fun nextAllowed(now: Long): Long {
            if (count < WINDOW_FILES) return now
            if (now - start >= WINDOW_MS + WINDOW_MARGIN_MS) return now
            return start + WINDOW_MS + WINDOW_MARGIN_MS
        }

        /** 送出了一個（伺服器有算到名額的那種） */
        fun record(now: Long): Window = if (count == 0 || now - start >= WINDOW_MS) Window(now, 1) else Window(start, count + 1)

        /** 伺服器說這一輪滿了（key_rate）：手機這邊也當作滿了，至少等 [KEY_RATE_WAIT] */
        fun full(now: Long): Window = Window(now + KEY_RATE_WAIT - WINDOW_MS - WINDOW_MARGIN_MS, WINDOW_FILES)

        companion object {
            val EMPTY = Window(0, 0)
        }
    }

    /**
     * 這一次請求算不算用掉一個 15 分鐘的名額。伺服器在檢查金鑰、長度、指紋、下架清單之後才扣名額，
     * 所以這幾種被擋下的不算；其他（包括連不上、不知道伺服器有沒有收到）一律當作算，寧可慢一點。
     */
    fun countsTowardWindow(status: Int?, reason: String?): Boolean = when {
        status == null -> true
        status == 401 || status == 411 -> false
        status == 403 && (reason == "banned" || reason == "blocked") -> false
        status == 429 && reason == "key_rate" -> false
        status == 400 && (reason == "key_in_url" || reason == "hold" || reason == "sha") -> false
        status in 300..399 -> false
        else -> true
    }

    /** 確認視窗上的「預計約 Y 分鐘」：每 15 分鐘 20 個，第一輪馬上開始 */
    fun estimateMinutes(files: Int): Long {
        if (files <= 0) return 0
        val rounds = (files + WINDOW_FILES - 1) / WINDOW_FILES
        return (rounds - 1) * (WINDOW_MS / MINUTE) + 1
    }

    /** 這一批本身就一天傳不完（每天 200 個、2 GB，網頁和金鑰合計） */
    fun exceedsOneDay(files: Int, bytes: Long) = files > DAY_FILES || bytes > DAY_BYTES

    // ---------------- 伺服器回應 → 怎麼辦 ----------------

    enum class PauseKind {
        /** 401：金鑰不對、作廢、180 天沒用。不自動恢復 */
        KEY,

        /** 403 banned：帳號被停權。不自動恢復 */
        BANNED,

        /** 429 keyday：用金鑰傳的今天滿了（所有金鑰合計） */
        KEYDAY,

        /** 429 user：帳號今天滿了（網頁和金鑰合計） */
        USER,

        /** 429 site：圖床全站今天滿了 */
        SITE,

        /** 429 long／keep：今天長期保存的名額或永久空間滿了 */
        LONG,
    }

    sealed class Outcome {
        /** 傳好了 */
        object Done : Outcome()

        /** 等 delayMs 後重試這一筆；counted = 算進「最多 5 次」 */
        data class Retry(val delayMs: Long, val counted: Boolean = true) : Outcome()

        /** 檔案已經整個送完才斷線：伺服器可能已經存好，不自動重傳，讓使用者決定 */
        object Unknown : Outcome()

        /** 這一筆失敗，不重試（其他照傳） */
        data class Fail(val code: String) : Outcome()

        /** 整個排隊暫停；until = null 表示要使用者處理才恢復 */
        data class PauseAll(val kind: PauseKind, val until: Long?) : Outcome()

        /** 15 分鐘的名額用完：整個排隊等到 until，不算失敗 */
        data class Hold(val until: Long) : Outcome()
    }

    /**
     * 一次上傳的結果。
     * - status：HTTP 狀態碼；連不上、還沒拿到回應就斷線是 null
     * - reason：伺服器 JSON 裡的 reason
     * - jsonOk：回應本文是看得懂的 JSON（200 時還要有網址）
     * - sentAll：檔案已經整個送出去
     */
    data class Attempt(
        val status: Int?,
        val reason: String? = null,
        val jsonOk: Boolean = true,
        val sentAll: Boolean = false,
    )

    /**
     * 照規格第一節第 7 點那張表決定怎麼辦。
     * - tries：連這次在內，這一筆因為網路／伺服器問題失敗了幾次
     * - checksumRetried：之前已經因為指紋對不上重傳過一次了
     * - dailyDay：之前因為「今天滿了」暫停時記下的台灣日；現在已經是之後的日子還被擋，就只等 1 小時再試
     */
    fun classify(a: Attempt, tries: Int, checksumRetried: Boolean, now: Long, dailyDay: Long? = null): Outcome {
        val s = a.status
        if (s == null) {
            // 連不上、送到一半斷線：沒送完的伺服器不可能存好，可以重傳；送完才斷的結果不明
            return if (a.sentAll) Outcome.Unknown else retry(tries)
        }
        if (s in 200..299) return if (a.jsonOk) Outcome.Done else Outcome.Unknown
        if (s in 300..399) return Outcome.Fail("redirect")
        return when (s) {
            401 -> Outcome.PauseAll(PauseKind.KEY, null)
            403 -> if (a.reason == "banned") Outcome.PauseAll(PauseKind.BANNED, null) else Outcome.Fail(if (a.reason == "blocked") "blocked" else "forbidden")
            408 -> retry(tries)
            411 -> Outcome.Fail("empty")
            413 -> Outcome.Fail("size")
            415 -> Outcome.Fail("type")
            400 -> if (a.reason == "checksum") {
                if (checksumRetried) Outcome.Fail("checksum") else Outcome.Retry(0, counted = false)
            } else {
                Outcome.Fail("bad_request")
            }

            429 -> when (a.reason) {
                "key_rate" -> Outcome.Hold(now + KEY_RATE_WAIT)
                "keyday" -> daily(PauseKind.KEYDAY, now, dailyDay)
                "user", "ip" -> daily(PauseKind.USER, now, dailyDay)
                "site" -> daily(PauseKind.SITE, now, dailyDay)
                "long", "keep" -> Outcome.PauseAll(PauseKind.LONG, null)
                // 看不懂的 429：當成今天滿了，比一直重打好
                else -> daily(PauseKind.USER, now, dailyDay)
            }

            in 500..599 -> {
                // 圖床自己回的 5xx 一定是 JSON（「存檔失敗，請再試一次」），表示沒存起來，可以重傳；
                // 不是 JSON（例如 Cloudflare 的錯誤頁）又已經整個送完：不知道存了沒，當成待確認，避免重複
                if (!a.jsonOk && a.sentAll) Outcome.Unknown else retry(tries)
            }

            else -> Outcome.Fail("http_$s")
        }
    }

    private fun retry(tries: Int): Outcome =
        if (tries in 1..RETRY_DELAYS.size) Outcome.Retry(RETRY_DELAYS[tries - 1]) else Outcome.Fail("network")

    private fun daily(kind: PauseKind, now: Long, dailyDay: Long?): Outcome {
        // 同一天第一次被擋：等到隔天 00:05；已經是之後的日子還被擋（圖床還沒恢復）：再等 1 小時，不一次全部衝出去
        val until = if (dailyDay != null && taiwanDay(now) > dailyDay) now + DAILY_RETRY else nextTaiwanResume(now)
        return Outcome.PauseAll(kind, until)
    }
}
