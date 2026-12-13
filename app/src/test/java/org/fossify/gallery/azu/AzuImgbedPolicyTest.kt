package org.fossify.gallery.azu

import org.fossify.gallery.azu.AzuImgbedPolicy.Attempt
import org.fossify.gallery.azu.AzuImgbedPolicy.MINUTE
import org.fossify.gallery.azu.AzuImgbedPolicy.Outcome
import org.fossify.gallery.azu.AzuImgbedPolicy.PauseKind
import org.fossify.gallery.azu.AzuImgbedPolicy.Window
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.TimeZone

/** azu24：圖床上傳的回應分類（規格第一節第 7 點那張表逐列一個）、15 分鐘 20 個、台灣時間換日 */
class AzuImgbedPolicyTest {
    private val now = Instant.parse("2026-12-13T05:00:00Z").toEpochMilli() // 台灣 13:00

    private fun classify(a: Attempt, tries: Int = 1, checksumRetried: Boolean = false, dailyDay: Long? = null) =
        AzuImgbedPolicy.classify(a, tries, checksumRetried, now, dailyDay)

    // ---- 設定頁保存時間選單（12/13 realme 選「1 天」閃退的回歸測試） ----

    @Test
    fun 保存時間選單_每個選項照對話框的回傳方式送回來_都對得到而且不會閃退() {
        val items = AzuImgbedPolicy.holdItems { "標籤$it" }
        assertEquals(AzuImgbedPolicy.HOLDS.size, items.size)
        items.forEachIndexed { i, item ->
            // RadioGroupDialog.itemSelected(i) 做的事：callback(items[i].value)
            assertEquals(i, item.id)
            assertEquals(AzuImgbedPolicy.HOLDS[i], AzuImgbedPolicy.holdFromChoice(items[i].value))
        }
        assertEquals("1d", AzuImgbedPolicy.holdFromChoice(items.first { it.value == "1d" }.value))
    }

    @Test
    fun 保存時間選單_看不懂的值不改設定() {
        assertEquals(null, AzuImgbedPolicy.holdFromChoice("2d"))
        assertEquals(null, AzuImgbedPolicy.holdFromChoice(99))
        assertEquals(null, AzuImgbedPolicy.holdFromChoice(-1))
        assertEquals(null, AzuImgbedPolicy.holdFromChoice(null))
        assertEquals(null, AzuImgbedPolicy.holdFromChoice(1L))
        assertEquals("7d", AzuImgbedPolicy.holdFromChoice(1)) // 舊寫法（第幾項）也接受
    }

    // ---- 表格逐列 ----

    @Test
    fun 沒送完就斷線_照1_5_15_30_60分鐘重試_第6次失敗() {
        val expected = listOf(1L, 5, 15, 30, 60).map { it * MINUTE }
        for (i in 1..5) assertEquals(Outcome.Retry(expected[i - 1]), classify(Attempt(null, sentAll = false), tries = i))
        assertEquals(Outcome.Fail("network"), classify(Attempt(null, sentAll = false), tries = 6))
    }

    @Test
    fun 伺服器500_502_和408_自動重試() {
        assertEquals(Outcome.Retry(MINUTE), classify(Attempt(500, "store", jsonOk = true, sentAll = true)))
        assertEquals(Outcome.Retry(MINUTE), classify(Attempt(502, "store", jsonOk = true, sentAll = true)))
        assertEquals(Outcome.Retry(5 * MINUTE), classify(Attempt(408, "stale", sentAll = true), tries = 2))
        assertEquals(Outcome.Retry(MINUTE), classify(Attempt(503, null, jsonOk = false, sentAll = false)))
    }

    @Test
    fun 檔案整個送完才斷線或逾時_待確認不自動重傳() {
        assertEquals(Outcome.Unknown, classify(Attempt(null, sentAll = true)))
        // 不是圖床自己回的 5xx（例如 Cloudflare 錯誤頁）又已經送完：也不知道存了沒
        assertEquals(Outcome.Unknown, classify(Attempt(502, null, jsonOk = false, sentAll = true)))
    }

    @Test
    fun 轉址_當失敗不重送() {
        for (s in listOf(301, 302, 307, 308)) assertEquals(Outcome.Fail("redirect"), classify(Attempt(s)))
    }

    @Test
    fun 指紋對不上_重傳一次_再壞就失敗() {
        assertEquals(Outcome.Retry(0, counted = false), classify(Attempt(400, "checksum", sentAll = true)))
        assertEquals(Outcome.Fail("checksum"), classify(Attempt(400, "checksum", sentAll = true), checksumRetried = true))
    }

    @Test
    fun 金鑰401_整個排隊暫停不重試() {
        assertEquals(Outcome.PauseAll(PauseKind.KEY, null), classify(Attempt(401, "key")))
    }

    @Test
    fun 停權403_整個暫停_下架403_這筆失敗() {
        assertEquals(Outcome.PauseAll(PauseKind.BANNED, null), classify(Attempt(403, "banned")))
        assertEquals(Outcome.Fail("blocked"), classify(Attempt(403, "blocked")))
    }

    @Test
    fun 太大413_格式415_這筆失敗() {
        assertEquals(Outcome.Fail("size"), classify(Attempt(413, "size")))
        assertEquals(Outcome.Fail("type"), classify(Attempt(415, "type")))
        assertEquals(Outcome.Fail("type"), classify(Attempt(415, "kind")))
    }

    @Test
    fun 十五分鐘二十個_等5分鐘_不算失敗() {
        assertEquals(Outcome.Hold(now + 5 * MINUTE), classify(Attempt(429, "key_rate"), tries = 0))
    }

    @Test
    fun 今天滿了_三種分開_等到台灣隔天00點05() {
        val resume = Instant.parse("2026-12-13T16:05:00Z").toEpochMilli() // 台灣 12/14 00:05
        assertEquals(Outcome.PauseAll(PauseKind.KEYDAY, resume), classify(Attempt(429, "keyday")))
        assertEquals(Outcome.PauseAll(PauseKind.USER, resume), classify(Attempt(429, "user")))
        assertEquals(Outcome.PauseAll(PauseKind.SITE, resume), classify(Attempt(429, "site")))
    }

    @Test
    fun 隔天還是被擋_再等1小時_不一次衝出去() {
        val yesterday = AzuImgbedPolicy.taiwanDay(now) - 1
        assertEquals(Outcome.PauseAll(PauseKind.USER, now + AzuImgbedPolicy.HOUR), classify(Attempt(429, "user"), dailyDay = yesterday))
        // 同一天又被擋（例如手動按了繼續）：照樣等到隔天 00:05
        val resume = Instant.parse("2026-12-13T16:05:00Z").toEpochMilli()
        assertEquals(Outcome.PauseAll(PauseKind.USER, resume), classify(Attempt(429, "user"), dailyDay = AzuImgbedPolicy.taiwanDay(now)))
    }

    @Test
    fun 長期名額或永久空間滿了_暫停等使用者選() {
        assertEquals(Outcome.PauseAll(PauseKind.LONG, null), classify(Attempt(429, "long")))
        assertEquals(Outcome.PauseAll(PauseKind.LONG, null), classify(Attempt(429, "keep")))
    }

    @Test
    fun 成功_回應壞掉就待確認() {
        assertEquals(Outcome.Done, classify(Attempt(200, null, jsonOk = true, sentAll = true)))
        assertEquals(Outcome.Unknown, classify(Attempt(200, null, jsonOk = false, sentAll = true)))
    }

    // ---- 15 分鐘 20 個 ----

    @Test
    fun 一輪20個滿了_要等這一輪結束再多5秒() {
        var w = Window.EMPTY
        for (i in 0 until 20) {
            assertEquals(now + i * 1000, w.nextAllowed(now + i * 1000))
            w = w.record(now + i * 1000)
        }
        val boundary = now + AzuImgbedPolicy.WINDOW_MS + AzuImgbedPolicy.WINDOW_MARGIN_MS
        assertEquals(boundary, w.nextAllowed(now + 20_000))
        assertEquals(boundary, w.nextAllowed(boundary - 1)) // 剛好到期前 1 毫秒還不行
        assertEquals(boundary, w.nextAllowed(boundary)) // 到期那一刻可以
    }

    @Test
    fun 一輪剛好15分鐘時送的那一個開新的一輪_跟伺服器一樣() {
        var w = Window.EMPTY.record(now)
        // 伺服器：win_start <= t - 15 分鐘就重開一輪
        w = w.record(now + AzuImgbedPolicy.WINDOW_MS)
        assertEquals(Window(now + AzuImgbedPolicy.WINDOW_MS, 1), w)
        w = Window(now, 5).record(now + AzuImgbedPolicy.WINDOW_MS - 1)
        assertEquals(Window(now, 6), w)
    }

    @Test
    fun 批次60個_照節奏送_約30分鐘() {
        var w = Window.EMPTY
        var t = now
        val sent = ArrayList<Long>()
        while (sent.size < 60) {
            t = w.nextAllowed(t)
            sent += t
            w = w.record(t)
            t += 1000 // 一個檔傳 1 秒
        }
        // 任何 15 分鐘之內都不超過 20 個（伺服器的算法：從一輪的第一個開始算）
        for (i in 20 until 60) assertTrue(sent[i] - sent[i - 20] >= AzuImgbedPolicy.WINDOW_MS)
        assertEquals(2 * (AzuImgbedPolicy.WINDOW_MS + AzuImgbedPolicy.WINDOW_MARGIN_MS) + 19_000L, sent[59] - sent[0])
    }

    @Test
    fun 伺服器說滿了_手機也當作滿了_5分鐘後才送() {
        val w = Window(now - 60_000, 3).full(now)
        assertEquals(now + 5 * MINUTE, w.nextAllowed(now))
        val after = w.record(now + 5 * MINUTE)
        assertEquals(Window(now + 5 * MINUTE, 1), after)
    }

    @Test
    fun 哪些請求算用掉名額() {
        assertTrue(AzuImgbedPolicy.countsTowardWindow(200, null))
        assertTrue(AzuImgbedPolicy.countsTowardWindow(null, null)) // 不知道伺服器收到沒有：當作算
        assertTrue(AzuImgbedPolicy.countsTowardWindow(429, "user")) // 額度在扣名額之後才檢查
        assertTrue(AzuImgbedPolicy.countsTowardWindow(415, "type"))
        assertFalse(AzuImgbedPolicy.countsTowardWindow(429, "key_rate"))
        assertFalse(AzuImgbedPolicy.countsTowardWindow(401, "key"))
        assertFalse(AzuImgbedPolicy.countsTowardWindow(403, "blocked"))
        assertFalse(AzuImgbedPolicy.countsTowardWindow(302, null))
    }

    @Test
    fun 預計時間和一天傳不完() {
        assertEquals(1L, AzuImgbedPolicy.estimateMinutes(1))
        assertEquals(1L, AzuImgbedPolicy.estimateMinutes(20))
        assertEquals(16L, AzuImgbedPolicy.estimateMinutes(21))
        assertEquals(31L, AzuImgbedPolicy.estimateMinutes(60))
        assertEquals(136L, AzuImgbedPolicy.estimateMinutes(200)) // 約 2.3 小時（規格說約 2.5 小時，含傳檔時間）
        assertFalse(AzuImgbedPolicy.exceedsOneDay(200, 2 * AzuImgbedPolicy.GB))
        assertTrue(AzuImgbedPolicy.exceedsOneDay(201, 0))
        assertTrue(AzuImgbedPolicy.exceedsOneDay(1, 2 * AzuImgbedPolicy.GB + 1))
    }

    // ---- 台灣時間換日 ----

    @Test
    fun 台灣時間00點換日_手機時區不是台灣也一樣() {
        val zones = listOf("Asia/Taipei", "America/Los_Angeles", "UTC", "Pacific/Kiritimati")
        val original = TimeZone.getDefault()
        try {
            for (zone in zones) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone))
                val before = Instant.parse("2026-12-13T15:59:59.999Z").toEpochMilli() // 台灣 23:59:59.999
                val after = Instant.parse("2026-12-13T16:00:00Z").toEpochMilli() // 台灣 12/14 00:00
                assertEquals(zone, AzuImgbedPolicy.taiwanDay(before) + 1, AzuImgbedPolicy.taiwanDay(after))
                assertEquals(zone, Instant.parse("2026-12-13T16:05:00Z").toEpochMilli(), AzuImgbedPolicy.nextTaiwanResume(before))
                assertEquals(zone, Instant.parse("2026-12-14T16:05:00Z").toEpochMilli(), AzuImgbedPolicy.nextTaiwanResume(after))
            }
        } finally {
            TimeZone.setDefault(original)
        }
    }

    @Test
    fun 跨台灣00點被擋_00點前被擋等今晚00點05_00點後被擋等明晚() {
        val lateNight = Instant.parse("2026-12-13T15:58:00Z").toEpochMilli() // 台灣 23:58
        val a = AzuImgbedPolicy.classify(Attempt(429, "keyday"), 1, false, lateNight, null)
        assertEquals(Outcome.PauseAll(PauseKind.KEYDAY, Instant.parse("2026-12-13T16:05:00Z").toEpochMilli()), a)
        // 00:05 試了一個還是被擋（伺服器的日子是用它自己的時鐘換的）：記的是 12/13，現在是 12/14 → 只等 1 小時
        val resumeTry = Instant.parse("2026-12-13T16:05:00Z").toEpochMilli()
        val b = AzuImgbedPolicy.classify(Attempt(429, "keyday"), 1, false, resumeTry, AzuImgbedPolicy.taiwanDay(lateNight))
        assertEquals(Outcome.PauseAll(PauseKind.KEYDAY, resumeTry + AzuImgbedPolicy.HOUR), b)
    }
}
