package org.fossify.gallery.azu

import java.text.Normalizer
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Azu 相簿：用圖片上的字搜尋——跟 Android 無關的部分（文字正規化、比對、找字框、認字結果解碼）。
 * 寫成純 Kotlin 才能用一般的單元測試驗證（見 test/AzuOcrTextTest）。
 * 每一步都跟電腦上的 tools/azu-ai/ocr/ocr_pc.py 一樣，那邊量的正確率才算數。
 */
object AzuOcrText {
    // 找字（det）
    const val DET = 640
    const val STRIP_RATIO = 2.0
    const val MAX_TILES = 12
    const val BIN_THRESH = 0.3f
    const val BOX_THRESH = 0.6f
    const val UNCLIP = 1.5
    const val MIN_SIDE = 3
    const val MERGE = 0.3

    // 認字（rec）
    const val REC_H = 48
    const val REC_W = 480
    const val VERTICAL = 1.5
    const val SQUARISH = 2.5
    const val SURE = 0.85
    const val MIN_CONF = 0.5
    const val INK = 64f

    /** 縮圖：總像素最多這麼多（大約 24 MB 的記憶體） */
    const val MAX_PIXELS = 6_000_000.0

    /** 一張圖最多存多少字（海報、文件的字很多，搜尋用不到那麼多） */
    const val MAX_TEXT = 4000

    // ---------------------------------------------------------------- 正規化、比對

    /** 繁轉簡字表（OpenCC 的 TSCharacters，一行兩個字「繁簡」） */
    fun parseT2s(lines: Sequence<String>): Map<Char, Char> {
        val map = HashMap<Char, Char>(8192)
        for (line in lines) if (line.length == 2) map[line[0]] = line[1]
        return map
    }

    /**
     * 比對用的樣子：全形轉半形（NFKC）、英文小寫、繁轉簡、只留字母和數字（標點、空白、符號、表情都拿掉）。
     * 搜尋框打的字和圖上讀到的字都先這樣轉，所以「太難了」找得到「我太难了」，「DON'T」找得到「don't」。
     */
    fun normalize(text: String, t2s: Map<Char, Char>): String {
        val s = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (Character.isLetterOrDigit(cp)) {
                if (cp < 0x10000) out.append(t2s[cp.toChar()] ?: cp.toChar()) else out.appendCodePoint(cp)
            }
            i += Character.charCount(cp)
        }
        return out.toString()
    }

    /** 存進資料庫的樣子：每一段正規化後用換行隔開（空的不要），太長截掉 */
    fun toStored(lines: List<String>, t2s: Map<Char, Char>): String {
        val sb = StringBuilder()
        for (line in lines) {
            val n = normalize(line, t2s)
            if (n.isEmpty()) continue
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(n)
            if (sb.length >= MAX_TEXT) break
        }
        // 長度上限以 UTF-16 計，避免截斷代理對或留下半個段落分隔符。
        if (sb.length > MAX_TEXT) sb.setLength(MAX_TEXT)
        if (sb.lastOrNull()?.isHighSurrogate() == true) sb.setLength(sb.length - 1)
        if (sb.lastOrNull() == '\n') sb.setLength(sb.length - 1)
        return sb.toString()
    }

    /**
     * 搜尋詞要不要比圖上的字：空的不比；只有一個英文字母或數字、而且是整個搜尋唯一的詞時不比（打「a」幾乎每張英文圖都中）。
     */
    fun searchable(queryNorm: String, onlyWord: Boolean): Boolean {
        if (queryNorm.isEmpty()) return false
        if (onlyWord && queryNorm.length == 1 && queryNorm[0].code < 128) return false
        return true
    }

    /**
     * 圖上的字（toStored 的樣子）有沒有這個詞：在同一段裡，或相鄰的兩段接起來（一句話換行被拆成兩段）。
     * 不會把整張圖所有的段落全部接起來比，免得不相干的字黏在一起變成「找到了」。
     */
    fun contains(stored: String, queryNorm: String): Boolean {
        if (queryNorm.isEmpty() || stored.isEmpty()) return false
        val idx = stored.indexOf(queryNorm)
        if (idx >= 0) return true
        var start = 0
        var prevStart = -1
        while (start <= stored.length) {
            val end = stored.indexOf('\n', start).let { if (it < 0) stored.length else it }
            if (prevStart >= 0) {
                // 上一段＋這一段（中間的換行拿掉）
                val prevEnd = start - 1
                val joinedLen = (prevEnd - prevStart) + (end - start)
                if (joinedLen >= queryNorm.length && crossContains(stored, prevStart, prevEnd, start, end, queryNorm)) return true
            }
            prevStart = start
            start = end + 1
        }
        return false
    }

    /**
     * 這個詞在圖上的字裡佔多少（0～1，排序用）：沒有這個詞＝0；有的話＝詞的字數／整張圖的字數。
     * 梗圖一行大字「我要吃火鍋」搜「火鍋」是 0.4；遊戲截圖一大堆小字裡剛好有一個角色叫「芋頭火鍋讚」只有零點零幾。
     */
    fun share(stored: String, queryNorm: String): Double {
        if (!contains(stored, queryNorm)) return 0.0
        val total = stored.codePointCount(0, stored.length) - stored.count { it == '\n' }
        if (total <= 0) return 0.0
        val size = queryNorm.codePointCount(0, queryNorm.length)
        // 兩字短詞可能由不相干段落的首尾拼成。保留命中，僅降低排序權重。
        val weight = if (size == 2 && !stored.contains(queryNorm)) 0.5 else 1.0
        return min(1.0, size.toDouble() / total) * weight
    }

    private fun crossContains(s: String, aStart: Int, aEnd: Int, bStart: Int, bEnd: Int, q: String): Boolean {
        // 只看「跨過接縫」的位置：同一段裡的前面已經比過了
        val aLen = aEnd - aStart
        val bLen = bEnd - bStart
        val from = max(0, aLen - q.length + 1)
        for (offset in from until aLen) {
            val needB = q.length - (aLen - offset)
            if (needB <= 0 || needB > bLen) continue
            if (s.regionMatches(aStart + offset, q, 0, aLen - offset) && s.regionMatches(bStart, q, aLen - offset, needB)) return true
        }
        return false
    }

    // ---------------------------------------------------------------- 找字

    /** 找字的縮放比例 s、縮完的大小、每一格的左上角（x、y 各一串） */
    class Layout(val scale: Double, val width: Int, val height: Int, val xs: IntArray, val ys: IntArray)

    fun detLayout(w: Int, h: Int): Layout {
        val long = max(w, h)
        val short = min(w, h)
        var s = if (long >= short * STRIP_RATIO) min(1.0, DET * 0.75 / short) else min(1.0, DET.toDouble() / long)
        val step = DET - DET / 6
        while (true) {
            val sw = max(1, (w * s).roundToInt())
            val sh = max(1, (h * s).roundToInt())
            val xs = starts(sw, step)
            val ys = starts(sh, step)
            if (xs.size * ys.size <= MAX_TILES) return Layout(s, sw, sh, xs, ys)
            s *= 0.9
        }
    }

    private fun starts(size: Int, step: Int): IntArray {
        if (size <= DET) return intArrayOf(0)
        val out = ArrayList<Int>()
        var v = 0
        while (v < size - DET) {
            out.add(v)
            v += step
        }
        out.add(size - DET)
        return out.toIntArray()
    }

    /** 重疊的格子：這一格負責的範圍 [a, b)（每個點用離格子邊緣比較遠的那一格的結果） */
    fun core(vs: IntArray, i: Int, size: Int): IntArray {
        val a = if (i == 0) 0 else (vs[i] + vs[i - 1] + DET) / 2
        val b = if (i == vs.size - 1) size else (vs[i] + DET + vs[i + 1]) / 2
        return intArrayOf(a, min(b, size))
    }

    /** 字框，座標是「縮圖」上的（x1、y1 不含） */
    class Box(val x0: Double, val y0: Double, val x1: Double, val y1: Double) {
        override fun toString() = "Box(${x0.roundToInt()}, ${y0.roundToInt()}, ${x1.roundToInt()}, ${y1.roundToInt()})"
    }

    /**
     * 「這裡有字」的機率圖 → 字框（座標換回原圖：除以縮放比例 s，夾在 0～w、0～h 之間）。
     * 機率 > 0.3 的點用 8 連通連成一塊一塊；短邊 ≥ 3、平均機率 ≥ 0.6 的才算；重疊很多的合併；再往外擴一圈。
     */
    fun boxes(prob: FloatArray, sw: Int, sh: Int, s: Double, w: Int, h: Int): List<Box> {
        val label = IntArray(sw * sh)
        val raw = ArrayList<IntArray>()
        val stack = IntArray(sw * sh)
        var next = 0
        for (start in 0 until sw * sh) {
            if (label[start] != 0 || prob[start] <= BIN_THRESH) continue
            next++
            var top = 0
            stack[top++] = start
            label[start] = next
            var x0 = Int.MAX_VALUE
            var y0 = Int.MAX_VALUE
            var x1 = -1
            var y1 = -1
            var sum = 0.0
            var n = 0
            while (top > 0) {
                val p = stack[--top]
                val px = p % sw
                val py = p / sw
                sum += prob[p]
                n++
                if (px < x0) x0 = px
                if (px > x1) x1 = px
                if (py < y0) y0 = py
                if (py > y1) y1 = py
                for (dy in -1..1) {
                    val ny = py + dy
                    if (ny < 0 || ny >= sh) continue
                    for (dx in -1..1) {
                        val nx = px + dx
                        if (nx < 0 || nx >= sw || (dx == 0 && dy == 0)) continue
                        val q = ny * sw + nx
                        if (label[q] == 0 && prob[q] > BIN_THRESH) {
                            label[q] = next
                            stack[top++] = q
                        }
                    }
                }
            }
            val bw = x1 + 1 - x0
            val bh = y1 + 1 - y0
            if (min(bw, bh) < MIN_SIDE) continue
            if (sum / n < BOX_THRESH) continue
            raw.add(intArrayOf(x0, y0, x1 + 1, y1 + 1))
        }
        val out = ArrayList<Box>()
        for (b in mergeOverlapping(raw)) {
            val bw = (b[2] - b[0]).toDouble()
            val bh = (b[3] - b[1]).toDouble()
            val d = bw * bh * UNCLIP / (2 * (bw + bh))
            out.add(
                Box(
                    max(0.0, (b[0] - d) / s), max(0.0, (b[1] - d) / s),
                    min(w.toDouble(), (b[2] + d) / s), min(h.toDouble(), (b[3] + d) / s),
                )
            )
        }
        // 由上到下、由左到右（跟電腦上的一樣，Python 的 round 是「四捨六入五成雙」）
        return out.sortedWith(compareBy<Box>({ Math.rint(it.y0 / 20) }, { it.x0 }))
    }

    /**
     * 還沒往外擴的框，重疊很多（佔小的那個 30% 以上）而且大小差不多（小的至少是大的 1/5）就合成一個：
     * 漫畫直排常被切成上下兩塊互相疊著。相鄰的兩行、兩欄這時還不會疊到；大小差太多的（整張照片被當成一塊）不併。
     */
    fun mergeOverlapping(input: List<IntArray>): List<IntArray> {
        val boxes = input.map { it.copyOf() }.toMutableList()
        // 一輪裡每個框把後面能併的都併進來（併完不從頭重來，免得框很多時變很慢），有併到就再來一輪
        var changed = true
        while (changed) {
            changed = false
            var i = 0
            while (i < boxes.size) {
                var j = i + 1
                while (j < boxes.size) {
                    val a = boxes[i]
                    val b = boxes[j]
                    val iw = min(a[2], b[2]) - max(a[0], b[0])
                    val ih = min(a[3], b[3]) - max(a[1], b[1])
                    if (iw > 0 && ih > 0) {
                        val aa = (a[2] - a[0]).toLong() * (a[3] - a[1])
                        val ba = (b[2] - b[0]).toLong() * (b[3] - b[1])
                        if (iw.toLong() * ih >= MERGE * min(aa, ba) && min(aa, ba) * 5 >= max(aa, ba)) {
                            boxes[i] = intArrayOf(min(a[0], b[0]), min(a[1], b[1]), max(a[2], b[2]), max(a[3], b[3]))
                            boxes.removeAt(j)
                            changed = true
                            continue
                        }
                    }
                    j++
                }
                i++
            }
        }
        return boxes
    }

    // ---------------------------------------------------------------- 認字

    /** 字框四捨五入成整數（Python 的 round：五成雙） */
    fun roundBox(b: Box): IntArray = intArrayOf(Math.rint(b.x0).toInt(), Math.rint(b.y0).toInt(), Math.rint(b.x1).toInt(), Math.rint(b.y1).toInt())

    /** 縮成高 48 之後的寬 */
    fun lineWidth(cw: Int, ch: Int): Int = max(1, ceil(REC_H.toDouble() * cw / ch).toInt())

    /**
     * 寬超過 REC_W 的一行：在每段的後 1/4 找最「空」的一欄切開（字跟字的空隙）。
     * colStd：每一欄灰階的標準差（越小越空）。回傳切點，含頭尾。
     */
    fun splitPoints(colStd: FloatArray, width: Int): IntArray {
        val cuts = arrayListOf(0)
        while (width - cuts.last() > REC_W) {
            val a = cuts.last() + REC_W * 3 / 4
            val b = cuts.last() + REC_W
            var best = a
            for (x in a until b) if (colStd[x] < colStd[best]) best = x
            cuts.add(best)
        }
        cuts.add(width)
        return cuts.toIntArray()
    }

    /** 認字的結果：字、平均信心、字數 */
    class Decoded(val text: String, val conf: Double, val count: Int)

    /**
     * CTC 解碼：每一格取機率最高的字，跟前一格一樣的跳過、空白（0）跳過。
     * probs：steps × classes（一格一列）。
     */
    fun ctcDecode(probs: FloatArray, steps: Int, classes: Int, keys: List<String>, into: StringBuilder, confs: MutableList<Double>) {
        var prev = 0
        for (t in 0 until steps) {
            val base = t * classes
            var best = 0
            var bestP = probs[base]
            for (k in 1 until classes) {
                val p = probs[base + k]
                if (p > bestP) {
                    bestP = p
                    best = k
                }
            }
            if (best != prev && best != 0) {
                into.append(if (best < keys.size) keys[best] else "")
                confs.add(bestP.toDouble())
            }
            prev = best
        }
    }

    /**
     * 方方的一塊裡如果是好幾行直排（漫畫對話框），用直的空白切成一欄一欄，由右到左。
     * gray：w×h 的灰階（0～255）。回傳每一欄的 [x0, y0, x1, y1]（在這一塊裡的座標）；切不出 2 欄以上就回傳空的。
     */
    fun splitColumns(gray: FloatArray, w: Int, h: Int): List<IntArray> {
        val bg = median(gray)
        val ink = BooleanArray(w * h) { kotlin.math.abs(gray[it] - bg) > INK }
        val filled = BooleanArray(w) { x ->
            var c = 0
            for (y in 0 until h) if (ink[y * w + x]) c++
            c > max(1.0, h * 0.02)
        }
        val runs = ArrayList<IntArray>()
        var x = 0
        while (x < w) {
            if (filled[x]) {
                var e = x
                while (e < w && filled[e]) e++
                runs.add(intArrayOf(x, e))
                x = e
            } else {
                x++
            }
        }
        val minGap = max(2, Math.rint(w * 0.03).toInt())
        val merged = ArrayList<IntArray>()
        for (r in runs) {
            if (merged.isNotEmpty() && r[0] - merged.last()[1] < minGap) merged.last()[1] = r[1] else merged.add(r)
        }
        if (merged.isEmpty()) return emptyList()
        val widest = merged.maxOf { it[1] - it[0] }
        val cols = merged.filter { it[1] - it[0] >= widest * 0.4 }
        if (cols.size < 2) return emptyList()
        val out = ArrayList<IntArray>()
        for (c in cols.asReversed()) {
            var y0 = -1
            var y1 = -1
            for (y in 0 until h) {
                var any = false
                for (xx in c[0] until c[1]) if (ink[y * w + xx]) {
                    any = true
                    break
                }
                if (any) {
                    if (y0 < 0) y0 = y
                    y1 = y + 1
                }
            }
            if (y0 < 0) continue
            val m = 2
            out.add(intArrayOf(max(0, c[0] - m), max(0, y0 - m), min(w, c[1] + m), min(h, y1 + m)))
        }
        return out
    }

    /** 中位數（跟 numpy 一樣：偶數個取中間兩個的平均） */
    fun median(values: FloatArray): Float {
        if (values.isEmpty()) return 0f
        val sorted = values.copyOf()
        sorted.sort()
        val n = sorted.size
        return if (n % 2 == 1) sorted[n / 2] else (sorted[n / 2 - 1] + sorted[n / 2]) / 2f
    }

    /** 一段讀出來的字要不要留：信心夠、不是空白、不是只有一個英文字母或數字（條紋、網點常被認成 0、O） */
    fun keep(text: String, conf: Double): Boolean {
        val t = text.trim()
        if (conf < MIN_CONF || t.isEmpty()) return false
        return !(t.length == 1 && t[0].code < 128)
    }
}
