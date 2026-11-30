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
 *
 * 全部在手機裡完成：不連網，照片和算出來的數字都不會離開手機。
 * 模型只認得詞彙表裡的詞，而且看的是「這張圖主要是什麼」，所以不是每張都找得到，也會有認錯的。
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

    /** words：使用者可能打的說法（小寫）→ 這個說法代表的詞，連同它下層的詞（「動物」包含貓、狗…） */
    class Vocab(
        val version: Int, val count: Int, val zhNames: Array<String>, val enNames: Array<String>, val vectors: ByteArray,
        val refMean: FloatArray, val refStd: FloatArray, val words: Map<String, IntArray>,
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
        return Vocab(version, count, zh, en, vectors, refMean, refStd, words.mapValues { it.value.toIntArray() })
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

    private class Model(context: Context) {
        private val interpreter: Interpreter
        private val input: ByteBuffer = ByteBuffer.allocateDirect(SIZE * SIZE * 3 * 4).order(ByteOrder.nativeOrder())
        private val output = Array(1) { FloatArray(DIM) }
        private val pixels = IntArray(SIZE * SIZE)

        init {
            val model: ByteBuffer = try {
                // 模型檔在安裝檔裡沒有壓縮，可以直接對應到記憶體，不用整個讀進來
                context.assets.openFd("$ASSET_DIR/vision.tflite").use { fd ->
                    FileInputStream(fd.fileDescriptor).channel.use { it.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength) }
                }
            } catch (e: Exception) {
                val bytes = context.assets.open("$ASSET_DIR/vision.tflite").use { it.readBytes() }
                ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply { put(bytes); rewind() }
            }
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
    }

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

        // 已經不在的檔案：從資料庫拿掉
        val current = HashSet<String>(media.size * 2)
        media.forEach { current.add(it.path) }
        val gone = known.keys.filter { it !in current && !File(it).exists() }
        if (gone.isNotEmpty()) {
            db.beginTransaction()
            try {
                gone.forEach { db.delete("img", "path = ?", arrayOf(it)) }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            generation++
        }

        val todo = media.filter { known[it.path] != (it.size xor (it.mtime shl 20)) }
        totalCount = media.size
        scannedCount = media.size - todo.size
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
                val old: ByteArray? = db.rawQuery(
                    "SELECT emb FROM img WHERE size = ? AND mtime = ? AND name = ? AND model = ? AND emb IS NOT NULL LIMIT 1",
                    arrayOf(item.size.toString(), item.mtime.toString(), name, MODEL_VERSION.toString())
                ).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getBlob(0).takeIf { it.size == DIM } else null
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

        fun match(v: Vocab, concepts: IntArray): BooleanArray {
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
            return hit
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
        val hit = snap.match(v, concepts)
        return { medium -> snap.index[medium.path]?.let { hit[it] } ?: false }
    }
}
