package org.fossify.gallery.azu

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 用圖片上的字搜尋：正規化、比對、找字框、解碼（跟 tools/azu-ai/ocr/ocr_pc.py 同一套規則） */
class AzuOcrTextTest {
    // 單元測試讀 App 裡真的那份繁轉簡字表（OpenCC），測的是會出貨的資料
    private val t2s: Map<Char, Char> = run {
        val candidates = listOf("src/azuAi/assets/azu_ai/azu_ocr_t2s.txt", "app/src/azuAi/assets/azu_ai/azu_ocr_t2s.txt")
        val f = candidates.map { File(it) }.first { it.exists() }
        f.useLines { AzuOcrText.parseT2s(it) }
    }

    private fun n(s: String) = AzuOcrText.normalize(s, t2s)

    // ---------------------------------------------------------------- 正規化

    @Test
    fun t2sTable_isTheShippedOpenccTable() {
        assertTrue("字表太小：${t2s.size}", t2s.size > 2500)
        assertEquals('难', t2s['難'])
        assertEquals('锅', t2s['鍋'])
        assertEquals('板', t2s['闆'])
    }

    @Test
    fun normalize_traditionalAndSimplifiedBecomeTheSame() {
        assertEquals(n("我太难了"), n("我太難了"))
        assertEquals(n("今晚吃火锅吗"), n("今晚吃火鍋嗎"))
        assertEquals(n("老板大气"), n("老闆大氣"))
    }

    @Test
    fun normalize_ignoresCaseWidthPunctuationAndSpaces() {
        assertEquals("butyoudontknowwhy", n("BUT YOU DON'T KNOW WHY"))
        assertEquals("wifi", n("Ｗｉ－Ｆｉ"))
        assertEquals(n("怎樣不服來咬我"), n("怎樣，不服來咬我！"))
        assertEquals(n("怎樣不服來咬我"), n("怎樣·不服來咬我"))
        assertEquals("1100", n("11:00"))
        assertEquals("", n("！？。，、 … ・"))
    }

    @Test
    fun normalize_keepsJapaneseAndEmojiIsDropped() {
        assertEquals("ふざけるな", n("ふざけるな！"))
        assertEquals("ドドド", n("ドドド"))
        assertEquals("负けられない", n("負けられない")) // 漢字照樣繁轉簡（兩邊都轉，比得上）
        assertEquals("ok", n("OK 👍"))
    }

    @Test
    fun toStored_oneLinePerSegmentAndSkipsEmpty() {
        assertEquals(n("我就是不想上班") + "\n" + n("怎樣不服來咬我"), AzuOcrText.toStored(listOf("我就是不想上班", "…", "怎樣，不服來咬我"), t2s))
        assertEquals("", AzuOcrText.toStored(emptyList(), t2s))
        val long = AzuOcrText.toStored(List(500) { "很長很長的一段字" }, t2s)
        assertTrue(long.length <= AzuOcrText.MAX_TEXT)
    }

    // ---------------------------------------------------------------- 比對

    private fun stored(vararg lines: String) = AzuOcrText.toStored(lines.toList(), t2s)

    @Test
    fun contains_partOfALine() {
        val s = stored("我就是不想上班", "怎樣，不服來咬我")
        assertTrue(AzuOcrText.contains(s, n("不想上班")))
        assertTrue(AzuOcrText.contains(s, n("不服來咬我")))
        assertFalse(AzuOcrText.contains(s, n("下班")))
    }

    @Test
    fun contains_traditionalQueryFindsSimplifiedImageAndBack() {
        assertTrue(AzuOcrText.contains(stored("我太难了", "打工人打工魂"), n("太難了")))
        assertTrue(AzuOcrText.contains(stored("今天的晚餐", "老闆說加班費下個月再發"), n("老板")))
    }

    @Test
    fun contains_sentenceWrappedIntoTwoLines() {
        val s = stored("我就是不想", "上班", "怎樣")
        assertTrue(AzuOcrText.contains(s, n("不想上班")))
        assertTrue(AzuOcrText.contains(s, n("就是不想上")))
        // 隔一段的不接（不把整張圖的字全部黏在一起）
        assertFalse(AzuOcrText.contains(s, n("不想怎樣")))
        assertFalse(AzuOcrText.contains(s, n("不想上班怎樣")))
    }

    @Test
    fun contains_emptyNeverMatches() {
        assertFalse(AzuOcrText.contains("", "abc"))
        assertFalse(AzuOcrText.contains("abc", ""))
    }

    @Test
    fun searchable_singleLetterOnlyWhenNotAlone() {
        assertFalse(AzuOcrText.searchable("a", onlyWord = true))
        assertTrue(AzuOcrText.searchable("a", onlyWord = false))
        assertTrue(AzuOcrText.searchable("貓", onlyWord = true))
        assertTrue(AzuOcrText.searchable("3am", onlyWord = true))
        assertFalse(AzuOcrText.searchable("", onlyWord = false))
    }

    @Test
    fun keep_dropsLowConfidenceAndLoneLetters() {
        assertTrue(AzuOcrText.keep("便當", 0.9))
        assertFalse(AzuOcrText.keep("便當", 0.3))
        assertFalse(AzuOcrText.keep("0", 0.99))
        assertFalse(AzuOcrText.keep("  ", 0.99))
        assertTrue(AzuOcrText.keep("咦", 0.9))
    }

    // ---------------------------------------------------------------- 找字

    @Test
    fun detLayout_normalImageFitsIn640() {
        val l = AzuOcrText.detLayout(4000, 3000)
        assertEquals(640, l.width)
        assertEquals(480, l.height)
        assertArrayEquals(intArrayOf(0), l.xs)
        assertArrayEquals(intArrayOf(0), l.ys)
        // 小圖不放大
        val small = AzuOcrText.detLayout(300, 200)
        assertEquals(300, small.width)
        assertEquals(1.0, small.scale, 0.0)
    }

    @Test
    fun detLayout_longStripIsCutIntoTiles() {
        val l = AzuOcrText.detLayout(720, 3600)
        assertEquals(480, l.width)
        assertEquals(2400, l.height)
        assertArrayEquals(intArrayOf(0), l.xs)
        // 每格 640、重疊 1/6，最後一格貼齊底
        assertArrayEquals(intArrayOf(0, 534, 1068, 1602, 1760), l.ys)
    }

    @Test
    fun detLayout_veryLongStripStaysWithinTileLimit() {
        val l = AzuOcrText.detLayout(720, 40000)
        assertTrue(l.xs.size * l.ys.size <= AzuOcrText.MAX_TILES)
        assertEquals(l.height - AzuOcrText.DET, l.ys.last())
    }

    @Test
    fun core_eachPixelBelongsToExactlyOneTile() {
        val ys = intArrayOf(0, 534, 1068, 1602, 1760)
        var covered = 0
        var prevEnd = 0
        for (i in ys.indices) {
            val r = AzuOcrText.core(ys, i, 2400)
            assertEquals(prevEnd, r[0])
            assertTrue(r[0] >= ys[i] && r[1] <= ys[i] + AzuOcrText.DET)
            covered += r[1] - r[0]
            prevEnd = r[1]
        }
        assertEquals(2400, covered)
    }

    @Test
    fun boxes_findsBlobsAndUnclips() {
        val w = 100
        val h = 50
        val prob = FloatArray(w * h)
        // 一塊 40×10 的字（機率 0.9），一塊太小的（2×2），一塊機率不夠的（0.4）
        for (y in 10 until 20) for (x in 10 until 50) prob[y * w + x] = 0.9f
        for (y in 30 until 32) for (x in 80 until 82) prob[y * w + x] = 0.9f
        for (y in 30 until 40) for (x in 60 until 75) prob[y * w + x] = 0.4f
        val boxes = AzuOcrText.boxes(prob, w, h, 0.5, 200, 100)
        assertEquals(1, boxes.size)
        val b = boxes[0]
        // 擴 d = 40×10×1.5 / (2×50) = 6，再除以縮放 0.5
        assertEquals((10 - 6) / 0.5, b.x0, 1e-9)
        assertEquals((10 - 6) / 0.5, b.y0, 1e-9)
        assertEquals((50 + 6) / 0.5, b.x1, 1e-9)
        assertEquals((20 + 6) / 0.5, b.y1, 1e-9)
    }

    @Test
    fun boxes_areClampedToImageAndSortedTopToBottom() {
        val w = 60
        val h = 60
        val prob = FloatArray(w * h)
        for (y in 40 until 50) for (x in 0 until 30) prob[y * w + x] = 0.95f
        for (y in 0 until 10) for (x in 30 until 60) prob[y * w + x] = 0.95f
        val boxes = AzuOcrText.boxes(prob, w, h, 1.0, 60, 60)
        assertEquals(2, boxes.size)
        assertTrue(boxes[0].y0 < boxes[1].y0)
        assertEquals(0.0, boxes[0].y0, 0.0)
        assertEquals(60.0, boxes[0].x1, 0.0)
        assertEquals(0.0, boxes[1].x0, 0.0)
    }

    @Test
    fun mergeOverlapping_mergesStackedHalvesButNotNeighbours() {
        // 漫畫直排被切成上下兩塊互相疊著：併
        val merged = AzuOcrText.mergeOverlapping(listOf(intArrayOf(10, 10, 50, 60), intArrayOf(12, 40, 52, 100)))
        assertEquals(1, merged.size)
        assertArrayEquals(intArrayOf(10, 10, 52, 100), merged[0])
        // 相鄰的兩行（只疊到一點點）：不併
        assertEquals(2, AzuOcrText.mergeOverlapping(listOf(intArrayOf(0, 0, 200, 40), intArrayOf(0, 35, 200, 75))).size)
        // 一大塊（整張照片）蓋住一行字：大小差太多，不併
        assertEquals(2, AzuOcrText.mergeOverlapping(listOf(intArrayOf(0, 0, 900, 900), intArrayOf(40, 100, 540, 160))).size)
    }

    // ---------------------------------------------------------------- 認字

    @Test
    fun ctcDecode_collapsesRepeatsAndBlanks() {
        val keys = listOf("<blank>", "便", "當", "!")
        // 每格的機率：便 便 空 便 當 當 空
        val seq = intArrayOf(1, 1, 0, 1, 2, 2, 0)
        val probs = FloatArray(seq.size * keys.size)
        for ((t, k) in seq.withIndex()) {
            for (c in keys.indices) probs[t * keys.size + c] = if (c == k) 0.8f else 0.05f
        }
        val sb = StringBuilder()
        val confs = ArrayList<Double>()
        AzuOcrText.ctcDecode(probs, seq.size, keys.size, keys, sb, confs)
        assertEquals("便便當", sb.toString())
        assertEquals(3, confs.size)
        assertEquals(0.8, confs.average(), 1e-6)
    }

    @Test
    fun lineWidth_scalesToHeight48() {
        assertEquals(480, AzuOcrText.lineWidth(1000, 100))
        assertEquals(1, AzuOcrText.lineWidth(1, 1000))
        assertEquals(97, AzuOcrText.lineWidth(201, 100))
    }

    @Test
    fun splitPoints_cutsAtTheEmptiestColumn() {
        val width = 1000
        val std = FloatArray(width) { 0.3f }
        std[400] = 0.01f   // 第一段後 1/4（360～479）裡最空的一欄
        std[850] = 0.0f    // 第二段（760～879）
        val cuts = AzuOcrText.splitPoints(std, width)
        assertArrayEquals(intArrayOf(0, 400, 850, 1000), cuts)
        assertArrayEquals(intArrayOf(0, 480), AzuOcrText.splitPoints(FloatArray(480), 480))
    }

    @Test
    fun splitColumns_findsVerticalColumnsRightToLeft() {
        // 白底，三欄黑字（各寬 10，中間空 8），最右邊那欄比較短
        val w = 60
        val h = 80
        val gray = FloatArray(w * h) { 255f }
        fun col(x0: Int, y1: Int) {
            for (y in 5 until y1) for (x in x0 until x0 + 10) gray[y * w + x] = 0f
        }
        col(5, 75)
        col(23, 75)
        col(41, 50)
        val cols = AzuOcrText.splitColumns(gray, w, h)
        assertEquals(3, cols.size)
        assertArrayEquals(intArrayOf(39, 3, 53, 52), cols[0])   // 最右邊先
        assertArrayEquals(intArrayOf(3, 3, 17, 77), cols[2])
    }

    @Test
    fun splitColumns_singleBlockIsNotSplit() {
        val w = 60
        val h = 40
        val gray = FloatArray(w * h) { 255f }
        for (y in 5 until 35) for (x in 5 until 55) gray[y * w + x] = 0f
        assertTrue(AzuOcrText.splitColumns(gray, w, h).isEmpty())
    }

    @Test
    fun median_likeNumpy() {
        assertEquals(2f, AzuOcrText.median(floatArrayOf(3f, 1f, 2f)), 0f)
        assertEquals(2.5f, AzuOcrText.median(floatArrayOf(4f, 1f, 2f, 3f)), 0f)
    }

    @Test
    fun shortCrossLineMatchRanksBelowSameLengthDirectMatch() {
        val q = n("火鍋")
        val direct = stored("今晚吃火鍋")
        val wrapped = stored("今晚吃火", "鍋")
        assertTrue(AzuOcrText.contains(wrapped, q))
        assertTrue(AzuOcrText.share(wrapped, q) > 0)
        assertTrue(AzuOcrText.share(wrapped, q) < AzuOcrText.share(direct, q))
        assertEquals(0.4, AzuOcrText.share(direct, q), 1e-9)
        assertEquals(1.0, AzuOcrText.share(stored("不想", "上班"), n("不想上班")), 1e-9)
    }

    @Test
    fun supplementaryCharactersCountOnceAndAreNeverCutInHalf() {
        val rare = "\uD840\uDC00"
        assertEquals(0.5, AzuOcrText.share(stored(rare + "字"), rare), 1e-9)
        val long = "字".repeat(AzuOcrText.MAX_TEXT - 1)
        assertEquals(long, stored(long + rare))
        assertEquals(long, stored(long, "尾"))
    }
}
