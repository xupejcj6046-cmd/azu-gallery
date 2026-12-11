package org.fossify.gallery.azu

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DecodeFormat
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.request.RequestOptions
import org.fossify.gallery.databases.GalleryDatabase
import org.fossify.gallery.helpers.TYPE_GIFS
import org.fossify.gallery.helpers.TYPE_IMAGES
import org.fossify.gallery.helpers.TYPE_PORTRAITS
import org.fossify.gallery.models.Medium
import org.tensorflow.lite.Interpreter
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Azu 相簿：AI 看圖搜尋（實驗功能，預設關閉）。
 *
 * 做法：
 * 1. 安裝檔裡放一個小的看圖模型（TinyCLIP ViT-8M/16 的圖片那一半，MIT 授權，約 9 MB），用 LiteRT 在手機上跑。
 *    每張圖算出一串 512 個數字（「這張圖像什麼」的座標），存在 App 自己的資料庫 azu_ai.db。
 * 2. 安裝檔裡另外放一份詞彙表：三百多個常見的東西（貓、海邊、收據、動漫…），每個詞事先在電腦上算好同一種座標。
 *    詞彙表的原始檔和產生方式在專案的 tools/azu-ai/。
 * 3. 搜尋時，輸入的詞如果在詞彙表裡，就比對「圖的座標」和「詞的座標」有多接近。
 * 4. 不在詞彙表裡的描述（「a red bus」「海邊的狗」）：用模型的「文字」那一半（也在安裝檔裡）當場算出那句話的座標再比對。
 *    這個模型只懂英文，中文的描述先用詞彙表和一份小字典（azu_ai_zh_en.tsv）拆成詞、組成英文；有不認得的字就不用 AI。
 *
 * 全部在手機裡完成：不連網，照片和算出來的數字都不會離開手機。
 * 看的是「這張圖主要是什麼」，所以不是每張都找得到，也會有認錯的。
 */
object AzuAi {
    private const val DIM = 512
    private const val SIZE = 224
    private const val ASSET_DIR = "azu_ai"
    private const val MODEL_VERSION = 1
    private const val SCALE = 127f * 127f

    // 怎樣算「符合」（在電腦上用測試圖調出來的，偏向寧可少找也不要亂找）：
    // 這個詞的分數離這張圖最高分的詞很近；
    // 或是比「一般的照片」明顯高（高出 4 個標準差）而且離最高分不太遠——這樣照片裡不是主角的東西（雪地、桌上的貓）也找得到。
    // 「一般的照片」的平均和標準差是在電腦上用 287 張公開照片算好、跟詞彙表放在一起的，
    // 不用手機上自己的照片來算：相簿裡如果大多是漫畫或截圖，自己算出來的基準會偏掉。
    private const val NEAR_TOP = 0.02f
    private const val STAND_OUT_Z = 4.0f
    private const val STAND_OUT_GAP = 0.06f

    // 「也算」的詞（詞彙表第 5 欄，例如「滑雪」也算「人」）：要幾乎是這張圖最像的詞才算。
    // 小模型看不太出「有人」，但看得出「在滑雪、打網球」；用 60 張測試照調的，見 tools/azu-ai/README.md。
    private const val NEAR_IMPLIED = 0.01f

    // 任意描述裡沒有詞彙表的詞時，「接近最高分」那一條另外要比一般照片高 3 個標準差。
    // 電腦上試過：「draft」原本找到 6 張（多半不到 1 個標準差，是桌布、截圖），改完剩 1 張；代價是比較弱的也會漏掉（「a skateboard trick」3.9 個標準差留著，「waves」2.6 漏掉）。
    private const val NEAR_TOP_FREE_Z = 3.0f

    // 算一句話的座標時套的句型（跟電腦上算詞彙表時一樣），結果取平均
    private val TEMPLATES = listOf("a photo of %s", "a picture of %s", "%s")

    private val MEAN = floatArrayOf(0.48145466f, 0.4578275f, 0.40821073f)
    private val STD = floatArrayOf(0.26862954f, 0.26130258f, 0.27577711f)

    private fun prefs(context: Context) = context.getSharedPreferences("azu_ai", Context.MODE_PRIVATE)

    @Volatile
    private var available: Boolean? = null

    /** 這個安裝檔有沒有帶 AI 模型（編譯時可以選擇不帶，見 app/build.gradle.kts 的 AZU_AI） */
    fun isAvailable(context: Context): Boolean = available ?: try {
        context.assets.open("$ASSET_DIR/azu_ai_vocab.tsv").close()
        true
    } catch (e: Exception) {
        false
    }.also { available = it }

    fun isEnabled(context: Context) = isAvailable(context) && prefs(context).getBoolean("enabled", false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("enabled", enabled).apply()
        if (enabled) startIndexing(context)
    }

    // ---------------------------------------------------------------- 詞彙表

    /**
     * words：使用者可能打的說法（小寫）→ 這個說法代表的詞，連同它下層的詞（「動物」包含貓、狗…）
     * implied：同一個說法「也算」的詞（搜「人」時的滑雪、網球…），比對時要求比較嚴
     * zhWords：中文說法 → 英文（把中文描述組成英文句子用）
     */
    class Vocab(
        val version: Int, val count: Int, val zhNames: Array<String>, val enNames: Array<String>, val vectors: ByteArray,
        val refMean: FloatArray, val refStd: FloatArray, val words: Map<String, IntArray>,
        val implied: Map<String, IntArray>, val zhWords: Map<String, String>,
    )

    @Volatile
    private var vocab: Vocab? = null
    private var vocabFailed = false

    fun vocab(context: Context): Vocab? {
        vocab?.let { return it }
        synchronized(this) {
            if (vocab == null && !vocabFailed) {
                try {
                    vocab = loadVocab(context.applicationContext)
                } catch (e: Exception) {
                    vocabFailed = true
                }
            }
            return vocab
        }
    }

    private fun loadVocab(context: Context): Vocab {
        val lines = context.assets.open("$ASSET_DIR/azu_ai_vocab.tsv").bufferedReader().use { it.readLines() }.filter { it.isNotBlank() }
        val raw = context.assets.open("$ASSET_DIR/azu_ai_vocab.bin").use { it.readBytes() }
        val header = ByteBuffer.wrap(raw, 0, 16).order(ByteOrder.LITTLE_ENDIAN)
        require(raw[0] == 'A'.code.toByte() && raw[1] == 'Z'.code.toByte() && raw[2] == 'V'.code.toByte() && raw[3] == '2'.code.toByte())
        header.position(4)
        val version = header.int
        val count = header.int
        val dim = header.int
        // 檔案內容：每個詞的向量，接著是每個詞在「一般照片」上的平均分數、標準差
        require(dim == DIM && count == lines.size && raw.size == 16 + count * DIM + count * 8)
        val vectors = raw.copyOfRange(16, 16 + count * DIM)
        val stats = ByteBuffer.wrap(raw, 16 + count * DIM, count * 8).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val refMean = FloatArray(count).also { stats.get(it) }
        val refStd = FloatArray(count).also { stats.get(it) }

        val parent = IntArray(count)
        val also = Array(count) { IntArray(0) }
        val zhWords = HashMap<String, String>()
        val zh = Array(count) { "" }
        val en = Array(count) { "" }
        val aliases = ArrayList<List<String>>(count)
        lines.forEachIndexed { i, line ->
            val cols = line.split('\t')
            parent[i] = cols[1].toInt()
            val zhAliases = cols.getOrElse(2) { "" }.split(',').filter { it.isNotEmpty() }
            val enAliases = cols.getOrElse(3) { "" }.split(',').filter { it.isNotEmpty() }
            zh[i] = zhAliases.firstOrNull() ?: cols[0]
            en[i] = enAliases.firstOrNull() ?: cols[0]
            aliases.add((zhAliases + enAliases).map { it.lowercase() })
            also[i] = cols.getOrElse(4) { "" }.split(',').mapNotNull { it.trim().toIntOrNull() }.filter { it in 0 until count }.toIntArray()
            for (alias in zhAliases) if (alias.any { it.code >= 128 }) zhWords.putIfAbsent(alias.lowercase(), en[i])
        }
        // 每個詞連同它下層的所有詞
        val children = Array(count) { ArrayList<Int>() }
        for (i in 0 until count) if (parent[i] in 0 until count) children[parent[i]].add(i)
        fun family(root: Int): Set<Int> {
            val out = LinkedHashSet<Int>()
            val queue = ArrayDeque<Int>()
            queue.add(root)
            while (queue.isNotEmpty()) {
                val c = queue.removeFirst()
                if (out.add(c)) queue.addAll(children[c])
            }
            return out
        }

        val words = HashMap<String, MutableSet<Int>>()
        for (i in 0 until count) {
            val all = family(i)
            for (alias in aliases[i]) words.getOrPut(alias) { LinkedHashSet() }.addAll(all)
        }
        // 「也算」：哪些詞（連同下層）也算是這個說法
        val implied = HashMap<String, IntArray>()
        for ((alias, own) in words) {
            val extra = LinkedHashSet<Int>()
            for (i in 0 until count) if (i !in own && also[i].any { it in own }) extra.addAll(family(i))
            extra.removeAll(own)
            if (extra.isNotEmpty()) implied[alias] = extra.toIntArray()
        }
        return Vocab(
            version, count, zh, en, vectors, refMean, refStd, words.mapValues { it.value.toIntArray() }, implied, zhWords,
        )
    }

    /** 可以搜的詞（給設定裡的說明用）；手機語言是中文就給中文 */
    fun wordList(context: Context): List<String> {
        val v = vocab(context) ?: return emptyList()
        val chinese = Locale.getDefault().language == "zh"
        return (if (chinese) v.zhNames else v.enNames).toList()
    }

    private fun dot(a: ByteArray, aOffset: Int, b: ByteArray, bOffset: Int): Int {
        var sum = 0
        for (k in 0 until DIM) sum += a[aOffset + k] * b[bOffset + k]
        return sum
    }

    /** 這張圖跟詞彙表裡最像的那個詞有多像（之後判斷「離最高分多遠」用） */
    private fun topScore(v: Vocab, emb: ByteArray, offset: Int = 0): Float {
        var best = Int.MIN_VALUE
        for (c in 0 until v.count) {
            val s = dot(emb, offset, v.vectors, c * DIM)
            if (s > best) best = s
        }
        return best / SCALE
    }

    // ---------------------------------------------------------------- 模型

    /** 安裝檔裡沒有壓縮的檔案直接對應到記憶體，不用整個讀進來；萬一被壓縮了就整個讀進來 */
    private fun mapAsset(context: Context, name: String): ByteBuffer = try {
        context.assets.openFd("$ASSET_DIR/$name").use { fd ->
            FileInputStream(fd.fileDescriptor).channel.use { it.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength) }
        }
    } catch (e: Exception) {
        val bytes = context.assets.open("$ASSET_DIR/$name").use { it.readBytes() }
        ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply { put(bytes); rewind() }
    }

    private class Model(context: Context) {
        private val interpreter: Interpreter
        private val input: ByteBuffer = ByteBuffer.allocateDirect(SIZE * SIZE * 3 * 4).order(ByteOrder.nativeOrder())
        private val output = Array(1) { FloatArray(DIM) }
        private val pixels = IntArray(SIZE * SIZE)

        init {
            val model: ByteBuffer = mapAsset(context, "vision.tflite")
            // 最多用一半的核心（上限 4），掃描的時候手機還是可以順順地用
            val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
            interpreter = Interpreter(model, Interpreter.Options().setNumThreads(threads))
        }

        /** bitmap 要是 224×224。回傳 512 個 -127～127 的數字（長度調成 1 之後 ×127） */
        fun embed(bitmap: Bitmap): ByteArray {
            bitmap.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
            input.rewind()
            for (p in pixels) {
                // 透明的地方當成白底
                val a = (p ushr 24) / 255f
                val r = ((p shr 16 and 0xFF) * a + 255f * (1f - a)) / 255f
                val g = ((p shr 8 and 0xFF) * a + 255f * (1f - a)) / 255f
                val b = ((p and 0xFF) * a + 255f * (1f - a)) / 255f
                input.putFloat((r - MEAN[0]) / STD[0])
                input.putFloat((g - MEAN[1]) / STD[1])
                input.putFloat((b - MEAN[2]) / STD[2])
            }
            input.rewind()
            interpreter.run(input, output)
            val raw = output[0]
            var norm = 0.0
            for (x in raw) norm += x * x
            val scale = if (norm > 0.0) (127.0 / sqrt(norm)).toFloat() else 0f
            return ByteArray(DIM) { (raw[it] * scale).roundToInt().coerceIn(-127, 127).toByte() }
        }

        fun close() {
            try {
                interpreter.close()
            } catch (ignored: Exception) {
            }
        }
    }

    private fun loadBitmap(context: Context, path: String): Bitmap? {
        val options = RequestOptions()
            .format(DecodeFormat.PREFER_ARGB_8888)
            .disallowHardwareConfig()
            .skipMemoryCache(true)
            .diskCacheStrategy(DiskCacheStrategy.NONE)
            .override(SIZE, SIZE)
            .centerCrop()
        val target = Glide.with(context).asBitmap().load(path).apply(options).submit()
        return try {
            val loaded = target.get(30, TimeUnit.SECONDS)
            // 複製一份自己的（原本那張要還給圖片載入器）
            if (loaded.width == SIZE && loaded.height == SIZE) {
                loaded.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                Bitmap.createScaledBitmap(loaded, SIZE, SIZE, true)
            }
        } catch (e: Throwable) {
            null
        } finally {
            try {
                Glide.with(context).clear(target)
            } catch (ignored: Exception) {
            }
        }
    }

    // ---------------------------------------------------------------- 資料庫

    private class Store(context: Context) : SQLiteOpenHelper(context, "azu_ai.db", null, 1) {
        init {
            // 掃描在寫的時候，搜尋照樣可以讀
            setWriteAheadLoggingEnabled(true)
        }

        override fun onCreate(db: SQLiteDatabase) {
            // emb 是空的 = 這張讀不了（記下來，檔案沒變就不再重試）
            db.execSQL("CREATE TABLE img (path TEXT PRIMARY KEY, name TEXT NOT NULL, size INTEGER NOT NULL, mtime INTEGER NOT NULL, emb BLOB, top REAL NOT NULL, model INTEGER NOT NULL, vocab INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX img_same ON img (size, mtime, name)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            db.execSQL("DROP TABLE IF EXISTS img")
            onCreate(db)
        }

        override fun onOpen(db: SQLiteDatabase) {
            // 檔案不見的紀錄先放這裡 GONE_KEEP_MS（不算已看張數、搜尋也不找），只給「搬了位置」的照片沿用：
            // 別的 App 把整個資料夾改名、搬走時，相簿的清單晚一點才會出現新位置，那時舊的結果還在
            if (!db.isReadOnly) {
                db.execSQL("CREATE TABLE IF NOT EXISTS gone (path TEXT PRIMARY KEY, name TEXT NOT NULL, size INTEGER NOT NULL, mtime INTEGER NOT NULL, emb BLOB, model INTEGER NOT NULL, since INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS gone_same ON gone (size, mtime, name)")
            }
        }
    }

    /** 檔案不見的紀錄留多久（給搬了位置的照片沿用） */
    private const val GONE_KEEP_MS = 7L * 24 * 60 * 60 * 1000

    @Volatile
    private var store: Store? = null

    private fun store(context: Context): Store = store ?: synchronized(this) {
        store ?: Store(context.applicationContext).also { store = it }
    }

    // ---------------------------------------------------------------- 掃描

    @Volatile
    var isScanning = false
        private set

    @Volatile
    var scannedCount = 0
        private set

    @Volatile
    var totalCount = 0
        private set

    /** 模型在這支手機上載不起來（設定頁會顯示） */
    @Volatile
    var modelFailed = false
        private set

    /** 每存一批就加一，搜尋那邊看到數字變了才會重新讀 */
    @Volatile
    private var generation = 0

    private var worker: Thread? = null

    /** 有打開 AI 搜尋才會動；已經在掃就不重複開。相簿主畫面每次回到前景會呼叫一次，把新照片補上 */
    fun startIndexing(context: Context) {
        val appContext = context.applicationContext
        if (!isEnabled(appContext)) return
        synchronized(this) {
            if (worker?.isAlive == true) return
            // 在開執行緒之前就標成「掃描中」：讀圖片上的字（AzuOcr）會看這個，避免兩邊剛好同時開始
            isScanning = true
            worker = Thread {
                isScanning = true
                try {
                    index(appContext)
                } catch (ignored: Throwable) {
                } finally {
                    isScanning = false
                }
            }.apply {
                name = "AzuAiIndex"
                priority = Thread.MIN_PRIORITY
                start()
            }
        }
    }

    private class Item(val path: String, val size: Long, val mtime: Long)

    private fun index(context: Context) {
        val v = vocab(context) ?: return
        val db = store(context).writableDatabase

        // 相簿自己的清單裡的圖片（不含影片、RAW、SVG、回收桶）
        val media = ArrayList<Item>()
        GalleryDatabase.getInstance(context).openHelper.readableDatabase
            .query("SELECT full_path, last_modified, size FROM media WHERE deleted_ts = 0 AND type IN ($TYPE_IMAGES, $TYPE_GIFS, $TYPE_PORTRAITS)")
            .use { cursor ->
                while (cursor.moveToNext()) media.add(Item(cursor.getString(0), cursor.getLong(2), cursor.getLong(1)))
            }

        val known = HashMap<String, Long>()
        val outdated = ArrayList<String>()
        db.rawQuery("SELECT path, size, mtime, model, vocab, emb IS NULL FROM img", null).use { cursor ->
            while (cursor.moveToNext()) {
                val path = cursor.getString(0)
                when {
                    cursor.getInt(3) != MODEL_VERSION -> Unit // 模型換過：當成沒掃過
                    cursor.getInt(4) != v.version && cursor.getInt(5) == 0 -> outdated.add(path).also { known[path] = cursor.getLong(1) xor (cursor.getLong(2) shl 20) }
                    else -> known[path] = cursor.getLong(1) xor (cursor.getLong(2) shl 20)
                }
            }
        }

        // 詞彙表更新過：不用重新看圖，只要把「最像的詞有多像」重算
        if (outdated.isNotEmpty()) {
            db.beginTransaction()
            try {
                for (path in outdated) {
                    db.rawQuery("SELECT emb FROM img WHERE path = ?", arrayOf(path)).use { cursor ->
                        if (cursor.moveToFirst() && !cursor.isNull(0)) {
                            val emb = cursor.getBlob(0)
                            if (emb.size == DIM) {
                                db.execSQL("UPDATE img SET top = ?, vocab = ? WHERE path = ?", arrayOf<Any>(topScore(v, emb), v.version, path))
                            }
                        }
                    }
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            generation++
        }

        // 已經不在的檔案：從資料庫拿掉。除了「不在相簿清單裡、檔案也不見了」的，
        // 還有還在相簿清單裡、可是檔案已經不在的（整個資料夾被別的 App 刪掉時，相簿的清單會留著舊的）。
        // 記憶卡沒掛上、沒有讀全部照片的權限時不算不見（見 AzuGone）
        val current = HashSet<String>(media.size * 2)
        media.forEach { current.add(it.path) }
        val missing = AzuGone.find(context, HashSet<String>(known.keys).apply { addAll(current) })
        val gone = known.keys.filter { it in missing || (it !in current && !File(it).exists()) }
        val live = if (missing.isEmpty()) media else media.filter { it.path !in missing }
        // 不見的搬到 gone 留著給沿用（不算張數、不給搜尋），留太久的清掉
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            for (path in gone) {
                db.execSQL(
                    "INSERT OR REPLACE INTO gone (path, name, size, mtime, emb, model, since) SELECT path, name, size, mtime, emb, model, ? FROM img WHERE path = ?",
                    arrayOf<Any>(now, path)
                )
                db.delete("img", "path = ?", arrayOf(path))
            }
            db.delete("gone", "since < ?", arrayOf((now - GONE_KEEP_MS).toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        if (gone.isNotEmpty()) generation++

        val todo = live.filter { known[it.path] != (it.size xor (it.mtime shl 20)) }
        totalCount = live.size
        scannedCount = live.size - todo.size
        if (todo.isEmpty()) return

        var model: Model? = null
        // 看圖很花時間，所以算好的結果先放著，湊滿一批再一次寫進資料庫（寫入只佔一瞬間）。
        // 原本是整批都包在一次寫入裡，掃描中資料庫會被佔住好幾秒，這時去搜尋就會卡住（實測發現的）。
        val batch = ArrayList<ContentValues>()
        var batchLimit = 16
        fun flush() {
            if (batch.isEmpty()) return
            db.beginTransaction()
            try {
                for (values in batch) db.insertWithOnConflict("img", null, values, SQLiteDatabase.CONFLICT_REPLACE)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            batch.clear()
            generation++
        }
        try {
            for (item in todo) {
                if (!isEnabled(context)) break
                val name = item.path.substringAfterLast('/')
                // 同一個檔案只是搬了位置或資料夾改了名：直接沿用，不用重新看圖
                // 現在的找不到，再找「不見了」那邊留著的（別的 App 把整個資料夾搬走、改名時）
                val sameArgs = arrayOf(item.size.toString(), item.mtime.toString(), name, MODEL_VERSION.toString())
                val old: ByteArray? = arrayOf("img", "gone").firstNotNullOfOrNull { table ->
                    db.rawQuery(
                        "SELECT emb FROM $table WHERE size = ? AND mtime = ? AND name = ? AND model = ? AND emb IS NOT NULL LIMIT 1",
                        sameArgs
                    ).use { cursor ->
                        if (cursor.moveToFirst()) cursor.getBlob(0).takeIf { it.size == DIM } else null
                    }
                }
                val reused = old != null
                var fresh: ByteArray? = null
                if (old == null) {
                    val bitmap = loadBitmap(context, item.path)
                    if (bitmap != null) {
                        try {
                            val ready = model ?: try {
                                Model(context).also { model = it }
                            } catch (e: Throwable) {
                                // 這支手機載不起模型（例如處理器不支援）：不要每張都試一次
                                modelFailed = true
                                null
                            }
                            if (ready == null) break
                            fresh = ready.embed(bitmap)
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
                val emb = old ?: fresh
                val values = ContentValues().apply {
                    put("path", item.path)
                    put("name", name)
                    put("size", item.size)
                    put("mtime", item.mtime)
                    if (emb != null) put("emb", emb) else putNull("emb")
                    put("top", emb?.let { topScore(v, it) } ?: 0f)
                    put("model", MODEL_VERSION)
                    put("vocab", v.version)
                }
                batch.add(values)
                scannedCount++
                batchLimit = if (reused) 200 else 16
                if (batch.size >= batchLimit) flush()
            }
        } finally {
            try {
                flush()
            } catch (ignored: Exception) {
            }
            model?.close()
        }
    }

    /** 設定頁顯示用：資料庫裡已經掃好幾張（不用等掃描開始就能知道） */
    fun indexedCount(context: Context): Int = try {
        store(context).readableDatabase.rawQuery("SELECT COUNT(*) FROM img", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
    } catch (e: Exception) {
        0
    }

    /** 清掉掃描結果（關掉 AI 搜尋時可以選） */
    fun clearIndex(context: Context) {
        try {
            store(context).writableDatabase.delete("img", null, null)
            store(context).writableDatabase.delete("gone", null, null)
            generation++
            snapshot = null
            scannedCount = 0
        } catch (ignored: Exception) {
        }
    }

    // ---------------------------------------------------------------- 搜尋

    private class Snapshot(val generation: Int, val loadedAt: Long, val index: HashMap<String, Int>, val emb: ByteArray, val top: FloatArray, val count: Int) {
        private val simsCache = HashMap<Int, FloatArray>()

        @Synchronized
        fun sims(v: Vocab, concept: Int): FloatArray = simsCache.getOrPut(concept) {
            val offset = concept * DIM
            FloatArray(count) { i -> dot(emb, i * DIM, v.vectors, offset) / SCALE }
        }

        fun match(v: Vocab, concepts: IntArray, implied: IntArray): BooleanArray {
            val hit = BooleanArray(count)
            for (c in concepts) {
                val s = sims(v, c)
                val standOut = v.refMean[c] + STAND_OUT_Z * v.refStd[c]
                for (i in 0 until count) {
                    if (hit[i]) continue
                    val gap = top[i] - s[i]
                    if (gap <= NEAR_TOP || (gap <= STAND_OUT_GAP && s[i] >= standOut)) hit[i] = true
                }
            }
            for (c in implied) {
                val s = sims(v, c)
                for (i in 0 until count) if (!hit[i] && top[i] - s[i] <= NEAR_IMPLIED) hit[i] = true
            }
            return hit
        }

        /**
         * 一句話的座標（int8）：規則跟詞彙表的詞一樣，「一般照片」的平均和標準差是當場算的。
         * anchors：句子裡出現的詞彙表的詞。有的話，圖片至少要跟其中一個詞沾得上邊（離最高分 STAND_OUT_GAP 以內），
         * 不然「紫色的公車」會因為「紫色」找到一堆紫色的桌布、截圖。
         */
        fun matchVector(v: Vocab, vector: ByteArray, mean: Float, std: Float, anchors: IntArray): BooleanArray {
            val standOut = mean + STAND_OUT_Z * std
            // 沒有詞彙表的詞可以對照時（「draft」「purple」這種），「接近最高分」也要比一般照片高出一截：
            // 桌布、截圖這種沒什麼內容的圖，最高分本來就低，隨便一個字都會「接近最高分」
            val nearFloor = if (anchors.isEmpty()) mean + NEAR_TOP_FREE_Z * std else Float.NEGATIVE_INFINITY
            val anchorSims = anchors.map { sims(v, it) }
            return BooleanArray(count) { i ->
                val s = dot(emb, i * DIM, vector, 0) / SCALE
                val gap = top[i] - s
                ((gap <= NEAR_TOP && s >= nearFloor) || (gap <= STAND_OUT_GAP && s >= standOut)) &&
                    (anchorSims.isEmpty() || anchorSims.any { top[i] - it[i] <= STAND_OUT_GAP })
            }
        }
    }

    @Volatile
    private var snapshot: Snapshot? = null
    private val snapshotLock = Any()

    private fun snapshot(context: Context): Snapshot? {
        val now = System.currentTimeMillis()
        snapshot?.let { if (it.generation == generation || now - it.loadedAt < 10_000) return it }
        synchronized(snapshotLock) {
            snapshot?.let { if (it.generation == generation || now - it.loadedAt < 10_000) return it }
            return try {
                val v = vocab(context) ?: return null
                val gen = generation
                val db = store(context).readableDatabase
                val total = db.rawQuery("SELECT COUNT(*) FROM img WHERE emb IS NOT NULL AND model = ? AND vocab = ?", arrayOf(MODEL_VERSION.toString(), v.version.toString()))
                    .use { if (it.moveToFirst()) it.getInt(0) else 0 }
                val index = HashMap<String, Int>(total * 2)
                val emb = ByteArray(total * DIM)
                val top = FloatArray(total)
                var n = 0
                db.rawQuery("SELECT path, emb, top FROM img WHERE emb IS NOT NULL AND model = ? AND vocab = ?", arrayOf(MODEL_VERSION.toString(), v.version.toString()))
                    .use { cursor ->
                        while (cursor.moveToNext() && n < total) {
                            val blob = cursor.getBlob(1)
                            if (blob.size != DIM) continue
                            System.arraycopy(blob, 0, emb, n * DIM, DIM)
                            top[n] = cursor.getFloat(2)
                            index[cursor.getString(0)] = n
                            n++
                        }
                    }
                Snapshot(gen, now, index, emb, top, n).also { snapshot = it }
            } catch (e: Throwable) {
                null
            }
        }
    }

    /**
     * 搜尋用：這個詞（已經轉小寫）如果是詞彙表裡的說法，回傳「這個檔案符不符合」的判斷；不是就回傳 null。
     * 要在背景執行緒呼叫（第一次會讀資料庫）。
     */
    fun matcher(context: Context, word: String): ((Medium) -> Boolean)? {
        val appContext = context.applicationContext
        if (!isEnabled(appContext)) return null
        val v = vocab(appContext) ?: return null
        val concepts = v.words[word] ?: return null
        val snap = snapshot(appContext) ?: return null
        if (snap.count == 0) return null
        val hit = snap.match(v, concepts, v.implied[word] ?: IntArray(0))
        return { medium -> snap.index[medium.path]?.let { hit[it] } ?: false }
    }

    /** 這個詞在不在詞彙表裡（不用打開 AI 也能問；給搜尋決定要不要把好幾個詞合成一句） */
    fun isVocabWord(context: Context, word: String): Boolean = vocab(context.applicationContext)?.words?.containsKey(word) == true

    /**
     * 搜尋用：一整句描述（「a red bus」「海邊的狗」）。看得懂就回傳「這個檔案符不符合」的判斷；看不懂、或 AI 沒打開就回傳 null。
     * 要在背景執行緒呼叫（第一次會載入文字模型，大約半秒）。
     */
    fun phraseMatcher(context: Context, phrase: String): ((Medium) -> Boolean)? {
        val appContext = context.applicationContext
        if (!isEnabled(appContext)) return null
        val v = vocab(appContext) ?: return null
        val text = textModel(appContext) ?: return null
        val english = text.toEnglish(v, phrase) ?: return null
        val query = text.query(english) ?: return null
        val snap = snapshot(appContext) ?: return null
        if (snap.count == 0) return null
        val hit = snap.matchVector(v, query.vector, query.mean, query.std, anchors(v, english))
        return { medium -> snap.index[medium.path]?.let { hit[it] } ?: false }
    }

    /** 英文句子裡出現的詞彙表的詞（單字或相連的兩個字，例如 bus、teddy bear），連同下層的詞 */
    private fun anchors(v: Vocab, english: String): IntArray {
        val words = english.lowercase().split(' ').filter { it.isNotEmpty() }
        val out = LinkedHashSet<Int>()
        for (i in words.indices) {
            v.words[words[i]]?.let { out.addAll(it.asList()) }
            if (i + 1 < words.size) v.words[words[i] + " " + words[i + 1]]?.let { out.addAll(it.asList()) }
        }
        return out.toIntArray()
    }

    // ---------------------------------------------------------------- 文字模型（搜任意描述）

    @Volatile
    private var textModel: TextModel? = null
    private var textModelFailedAt = 0L

    private fun textModel(context: Context): TextModel? {
        textModel?.let { return it }
        synchronized(this) {
            // 載入失敗（例如當下記憶體不夠）的話，過一分鐘再試，不要整個 App 開著的期間都不能搜描述
            val now = System.currentTimeMillis()
            if (textModel == null && now - textModelFailedAt > 60_000) {
                try {
                    textModel = TextModel(context)
                } catch (e: Throwable) {
                    textModelFailedAt = now
                }
            }
            return textModel
        }
    }

    private class PhraseQuery(val vector: ByteArray, val mean: Float, val std: Float)

    /**
     * 模型的「文字」那一半（TinyCLIP 的文字編碼器，3 層，約 2.5 MB），加上：
     * - azu_ai_text.bin：查詞表（4.9 萬個詞 × 256，8 位元）、投影矩陣、287 張一般照片的圖片座標
     * - azu_ai_merges.txt：斷詞用的合併表（CLIP 的 BPE）
     * - azu_ai_zh_en.tsv：中文組英文用的小字典
     * 查詞表不放在模型裡是為了小：放在模型裡要 4 倍大。產生方式見 tools/azu-ai/。
     */
    private class TextModel(context: Context) {
        private val interpreter: Interpreter
        private val data: ByteBuffer = mapAsset(context, "azu_ai_text.bin").order(ByteOrder.LITTLE_ENDIAN)
        private val vocabSize: Int
        private val dim: Int
        private val outDim: Int
        private val seq: Int
        private val refCount: Int
        private val scalesAt: Int
        private val projAt: Int
        private val refAt: Int
        private val tableAt: Int
        private val proj: FloatArray
        private val ranks = HashMap<String, Int>(64 * 1024)
        private val ids = HashMap<String, Int>(64 * 1024)
        private val byteChars = arrayOfNulls<String>(256)
        private val zhEn = HashMap<String, String>()
        private val input: ByteBuffer
        private val output: Array<Array<FloatArray>>
        private val queries = object : LinkedHashMap<String, PhraseQuery>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PhraseQuery>?) = size > 32
        }

        init {
            require(data.get(0) == 'A'.code.toByte() && data.get(1) == 'Z'.code.toByte() && data.get(2) == 'T'.code.toByte() && data.get(3) == '1'.code.toByte())
            vocabSize = data.getInt(4)
            dim = data.getInt(8)
            outDim = data.getInt(12)
            seq = data.getInt(16)
            refCount = data.getInt(20)
            require(outDim == DIM)
            scalesAt = 24
            projAt = scalesAt + vocabSize * 4
            refAt = projAt + dim * outDim * 4
            tableAt = refAt + refCount * DIM
            require(data.capacity() == tableAt + vocabSize * dim)
            proj = FloatArray(dim * outDim) { data.getFloat(projAt + it * 4) }

            // CLIP 的斷詞：每個位元組先換成一個字（可以印出來的字照舊），詞號 0～255 是單一個字，256～511 是「字＋結尾」，之後照合併表的順序
            val bs = ArrayList<Int>()
            bs.addAll('!'.code..'~'.code)
            bs.addAll(0xA1..0xAC)
            bs.addAll(0xAE..0xFF)
            val cs = ArrayList<Int>(bs)
            var extra = 0
            for (b in 0..255) if (b !in bs) {
                bs.add(b)
                cs.add(256 + extra++)
            }
            for (k in 0 until 256) {
                val ch = cs[k].toChar().toString()
                byteChars[bs[k]] = ch
                ids[ch] = k
                ids["$ch</w>"] = 256 + k
            }
            context.assets.open("$ASSET_DIR/azu_ai_merges.txt").bufferedReader().useLines { lines ->
                var rank = 0
                for (line in lines) {
                    if (line.isEmpty()) continue
                    val space = line.indexOf(' ')
                    ranks[line] = rank
                    ids[line.substring(0, space) + line.substring(space + 1)] = 512 + rank
                    rank++
                }
            }
            require(ids.size == vocabSize - 2)
            context.assets.open("$ASSET_DIR/azu_ai_zh_en.tsv").bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (line.startsWith("#")) continue
                    val cols = line.split('\t')
                    if (cols.size >= 2 && cols[0].isNotBlank() && cols[1].isNotBlank()) zhEn[cols[0].trim().lowercase()] = cols[1].trim()
                }
            }

            interpreter = Interpreter(mapAsset(context, "text.tflite"), Interpreter.Options().setNumThreads(2))
            input = ByteBuffer.allocateDirect(seq * dim * 4).order(ByteOrder.nativeOrder())
            output = Array(1) { Array(seq) { FloatArray(dim) } }
        }

        private fun bpe(chars: List<String>): List<String> {
            val parts = ArrayList(chars)
            parts[parts.lastIndex] = parts.last() + "</w>"
            while (parts.size > 1) {
                var best = -1
                var bestRank = Int.MAX_VALUE
                for (i in 0 until parts.size - 1) {
                    val r = ranks[parts[i] + " " + parts[i + 1]] ?: continue
                    if (r < bestRank) {
                        bestRank = r
                        best = i
                    }
                }
                if (best < 0) break
                parts[best] = parts[best] + parts[best + 1]
                parts.removeAt(best + 1)
            }
            return parts
        }

        /** 英文句子 → 詞號（開頭、結尾各加一個特別的詞號；太長的截掉） */
        private fun tokenize(text: String): IntArray {
            val clean = text.lowercase(Locale.ROOT).replace(SPACES, " ").trim()
            val out = ArrayList<Int>()
            out.add(vocabSize - 2)
            for (m in WORD.findAll(clean)) {
                val chars = m.value.toByteArray(Charsets.UTF_8).map { byteChars[it.toInt() and 0xFF]!! }
                for (piece in bpe(chars)) out.add(ids[piece] ?: (vocabSize - 1))
                if (out.size >= seq - 1) break
            }
            while (out.size > seq - 1) out.removeAt(out.lastIndex)
            out.add(vocabSize - 1)
            return out.toIntArray()
        }

        /** 一句英文的座標（長度 1） */
        private fun encode(text: String): FloatArray {
            val tokens = tokenize(text)
            input.rewind()
            for (p in 0 until seq) {
                if (p < tokens.size) {
                    val id = tokens[p]
                    val scale = data.getFloat(scalesAt + id * 4)
                    val row = tableAt + id * dim
                    for (k in 0 until dim) input.putFloat(data.get(row + k) * scale)
                } else {
                    for (k in 0 until dim) input.putFloat(0f)
                }
            }
            input.rewind()
            interpreter.run(input, output)
            // 結尾那個詞號的位置就是整句的結果，再乘上投影矩陣
            val h = output[0][tokens.size - 1]
            val e = FloatArray(outDim)
            for (k in 0 until dim) {
                val x = h[k]
                val base = k * outDim
                for (j in 0 until outDim) e[j] += x * proj[base + j]
            }
            var norm = 0.0
            for (x in e) norm += x * x
            val s = if (norm > 0.0) (1.0 / sqrt(norm)).toFloat() else 0f
            for (j in e.indices) e[j] *= s
            return e
        }

        @Synchronized
        fun query(english: String): PhraseQuery? {
            queries[english]?.let { return it }
            val sum = FloatArray(DIM)
            for (t in TEMPLATES) {
                val e = encode(t.format(english))
                for (j in 0 until DIM) sum[j] += e[j]
            }
            var norm = 0.0
            for (x in sum) norm += x * x
            if (norm <= 0.0) return null
            val scale = (127.0 / sqrt(norm)).toFloat()
            val vector = ByteArray(DIM) { (sum[it] * scale).roundToInt().coerceIn(-127, 127).toByte() }
            // 「一般照片」對這句話的分數：平均、標準差
            val refs = ByteArray(refCount * DIM)
            for (k in refs.indices) refs[k] = data.get(refAt + k)
            var mean = 0.0
            var square = 0.0
            for (r in 0 until refCount) {
                val s = dot(refs, r * DIM, vector, 0) / SCALE
                mean += s
                square += s * s
            }
            mean /= refCount
            val std = sqrt((square / refCount - mean * mean).coerceAtLeast(1e-8)).toFloat()
            return PhraseQuery(vector, mean.toFloat(), std.coerceAtLeast(0.005f)).also { queries[english] = it }
        }

        /**
         * 搜尋框打的字 → 英文句子。英文照原樣；中文用詞彙表和小字典從左邊開始找最長的詞換成英文，
         * 「的、在、一隻」這種跳過。有不認得的中文字就回傳 null（不硬猜）。
         */
        fun toEnglish(v: Vocab, text: String): String? {
            val s = text.lowercase(Locale.ROOT)
            val words = ArrayList<String>()
            var i = 0
            while (i < s.length) {
                val ch = s[i]
                if (ch.isWhitespace() || ch in PUNCTUATION) {
                    i++
                    continue
                }
                if (ch.code < 128) {
                    var j = i
                    while (j < s.length && s[j].code < 128 && !s[j].isWhitespace()) j++
                    words.add(s.substring(i, j))
                    i = j
                    continue
                }
                var matched = 0
                for (len in minOf(MAX_WORD, s.length - i) downTo 1) {
                    val piece = s.substring(i, i + len)
                    if (piece in SKIP_WORDS) {
                        matched = len
                        break
                    }
                    val english = zhEn[piece] ?: v.zhWords[piece]
                    if (english != null) {
                        words.add(english)
                        matched = len
                        break
                    }
                }
                if (matched > 0) {
                    i += matched
                    continue
                }
                if (ch in SKIP_CHARS) {
                    i++
                    continue
                }
                return null
            }
            return if (words.isEmpty()) null else words.joinToString(" ")
        }
    }

    private val SPACES = Regex("\\s+")
    private val WORD = Regex("[a-z]+|[0-9]|[^\\sa-z0-9]+")
    private const val MAX_WORD = 8
    private const val PUNCTUATION = "，,。.、！!？?：:；;「」『』（）()"
    private val SKIP_WORDS = setOf("照片", "相片", "圖片", "一張", "一個", "一隻", "一位", "一台", "一輛", "一條", "有的", "那些", "這些")
    private const val SKIP_CHARS = "的地得和跟與及在有是著了個隻張位條輛台些把被從到又也很都還就那這裡上中之其或"
}
