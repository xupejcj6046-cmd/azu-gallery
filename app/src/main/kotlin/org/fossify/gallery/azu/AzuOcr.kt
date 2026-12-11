package org.fossify.gallery.azu

import android.app.Activity
import android.app.Application
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DecodeFormat
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.resource.bitmap.DownsampleStrategy
import com.bumptech.glide.request.RequestOptions
import org.fossify.gallery.databases.GalleryDatabase
import org.fossify.gallery.extensions.config
import org.fossify.gallery.extensions.shouldFolderBeVisible
import org.fossify.gallery.helpers.TYPE_GIFS
import org.fossify.gallery.helpers.TYPE_IMAGES
import org.fossify.gallery.helpers.TYPE_PORTRAITS
import org.fossify.gallery.models.Medium
import org.tensorflow.lite.Interpreter
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Azu 相簿：用圖片上的字搜尋（實驗功能，預設關閉）。
 *
 * 1. 安裝檔裡放 PaddleOCR PP-OCRv5 mobile 的「找字」和「認字」兩個模型（Apache-2.0，轉成 TFLite，共約 6.5 MB），
 *    用 AI 看圖搜尋已經有的 LiteRT 在手機上跑。轉檔方式在專案的 tools/azu-ai/ocr/。
 * 2. 每張圖讀出來的字（正規化後）存在 App 自己的資料庫 azu_ocr.db，放在系統「不備份」的資料夾，不會被雲端備份帶走。
 * 3. 搜尋時，搜尋框打的詞也正規化（全形半形、大小寫、繁簡、標點都不管），圖上的字裡有這個詞就算找到。
 *
 * 什麼時候讀：App 開著、或手機在充電時（App 關著時靠系統排程 AzuOcrJob，只在充電時跑）。
 * 電量低、手機太熱就停。上鎖、隱藏的資料夾裡的圖一律不讀，讀過之後才上鎖或隱藏的，下次掃描時刪掉，搜尋時也再擋一次。
 * 全部在手機裡完成，不連網；讀到的字不寫進錯誤記錄。
 */
object AzuOcr {
    private const val ASSET_DIR = "azu_ai"

    /** 換模型或讀字的做法時加一：手機上會全部重讀 */
    const val MODEL_VERSION = 1
    private const val JOB_ID = 0x0A2C
    private const val THREADS = 2
    private const val LOW_BATTERY = 20

    /** App 關著、靠排程跑的時候，一次最多跑多久（系統上限 10 分鐘） */
    const val JOB_BUDGET_MS = 9 * 60 * 1000L

    /** 設定裡說明「每張大約幾秒」用（realme 實測，見決策紀錄）；這支手機讀過之後改用實際的平均 */
    const val EXPECTED_SECONDS = 1.7

    private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    private fun prefs(context: Context) = context.getSharedPreferences("azu_ocr", Context.MODE_PRIVATE)

    @Volatile
    private var available: Boolean? = null

    /** 這個安裝檔有沒有帶讀字模型（-PAZU_AI=false 編的不帶） */
    fun isAvailable(context: Context): Boolean = available ?: try {
        context.assets.open("$ASSET_DIR/ocr_keys.txt").close()
        true
    } catch (e: Exception) {
        false
    }.also { available = it }

    fun isEnabled(context: Context) = isAvailable(context) && prefs(context).getBoolean("enabled", false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("enabled", enabled).apply()
        if (enabled) {
            startIndexing(context)
        } else {
            cancel.set(true)
            cancelJob(context)
        }
    }

    // ---------------------------------------------------------------- 字表

    private class Tables(val keys: List<String>, val t2s: Map<Char, Char>)

    @Volatile
    private var tables: Tables? = null

    private fun tables(context: Context): Tables? {
        tables?.let { return it }
        synchronized(this) {
            if (tables == null) {
                try {
                    val app = context.applicationContext
                    val keys = app.assets.open("$ASSET_DIR/ocr_keys.txt").bufferedReader().use { r -> r.readLines() }
                    val t2s = app.assets.open("$ASSET_DIR/azu_ocr_t2s.txt").bufferedReader().useLines { AzuOcrText.parseT2s(it) }
                    if (keys.size > 1000) tables = Tables(keys, t2s)
                } catch (ignored: Exception) {
                }
            }
            return tables
        }
    }

    /** 給搜尋用：把打的字轉成比對用的樣子 */
    fun normalize(context: Context, text: String): String? = tables(context)?.let { AzuOcrText.normalize(text, it.t2s) }

    // ---------------------------------------------------------------- 模型

    private fun mapAsset(context: Context, name: String): ByteBuffer = try {
        context.assets.openFd("$ASSET_DIR/$name").use { fd ->
            FileInputStream(fd.fileDescriptor).channel.use { it.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength) }
        }
    } catch (e: Exception) {
        val bytes = context.assets.open("$ASSET_DIR/$name").use { it.readBytes() }
        ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply { put(bytes); rewind() }
    }

    private fun readModel(file: File): ByteBuffer {
        val bytes = file.readBytes()
        return ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply { put(bytes); rewind() }
    }

    /** 一張圖讀字的全部流程（跟電腦上的 tools/azu-ai/ocr/ocr_pc.py 一樣） */
    class Reader(context: Context, threads: Int = THREADS, testModels: Pair<File, File>? = null) {
        private val det: Interpreter
        private val rec: Interpreter
        private val keys: List<String>
        private val detIn: ByteBuffer
        private val detOut: ByteBuffer
        private val recIn: ByteBuffer
        private val recOut: ByteBuffer
        private val steps: Int
        private val classes: Int
        private val recProbs: FloatArray

        /** 量時間用（測試頁看的）：偵測、認字各花多少毫秒、認字跑了幾次 */
        var detMs = 0L
        var recMs = 0L
        var recRuns = 0

        init {
            val app = context.applicationContext
            keys = tables(app)?.keys ?: throw IllegalStateException("no keys")
            // testModels 只給測速頁比較不同模型檔用
            val opts = Interpreter.Options().setNumThreads(threads)
            det = Interpreter(testModels?.first?.let { readModel(it) } ?: mapAsset(app, "ocr_det.tflite"), opts)
            rec = Interpreter(testModels?.second?.let { readModel(it) } ?: mapAsset(app, "ocr_rec.tflite"), opts)
            val d = AzuOcrText.DET
            detIn = ByteBuffer.allocateDirect(d * d * 3 * 4).order(ByteOrder.nativeOrder())
            detOut = ByteBuffer.allocateDirect(d * d * 4).order(ByteOrder.nativeOrder())
            recIn = ByteBuffer.allocateDirect(AzuOcrText.REC_H * AzuOcrText.REC_W * 3 * 4).order(ByteOrder.nativeOrder())
            val shape = rec.getOutputTensor(0).shape()   // [1, 60, 18385]
            steps = shape[1]
            classes = shape[2]
            recOut = ByteBuffer.allocateDirect(steps * classes * 4).order(ByteOrder.nativeOrder())
            recProbs = FloatArray(steps * classes)
        }

        fun close() {
            try {
                det.close()
                rec.close()
            } catch (ignored: Exception) {
            }
        }

        /** 讀一張圖（已經縮小、轉正、透明的地方墊白底）→ 一段一段的字 */
        fun read(src: Bitmap): List<String> {
            val w = src.width
            val h = src.height
            val layout = AzuOcrText.detLayout(w, h)
            val small = scaleTo(src, layout.width, layout.height)
            val sw = layout.width
            val sh = layout.height
            val pixels = IntArray(sw * sh)
            small.getPixels(pixels, 0, sw, 0, 0, sw, sh)
            if (small !== src) small.recycle()
            val prob = FloatArray(sw * sh)
            val d = AzuOcrText.DET
            val out = FloatArray(d * d)
            for ((yi, y0) in layout.ys.withIndex()) {
                for ((xi, x0) in layout.xs.withIndex()) {
                    detIn.rewind()
                    for (y in 0 until d) {
                        val sy = y0 + y
                        for (x in 0 until d) {
                            val sx = x0 + x
                            if (sy < sh && sx < sw) {
                                val p = pixels[sy * sw + sx]
                                // BGR（PaddleOCR 的習慣）
                                detIn.putFloat(((p and 0xFF) / 255f - MEAN[0]) / STD[0])
                                detIn.putFloat(((p shr 8 and 0xFF) / 255f - MEAN[1]) / STD[1])
                                detIn.putFloat(((p shr 16 and 0xFF) / 255f - MEAN[2]) / STD[2])
                            } else {
                                detIn.putFloat(0f)
                                detIn.putFloat(0f)
                                detIn.putFloat(0f)
                            }
                        }
                    }
                    detIn.rewind()
                    detOut.rewind()
                    val t0 = SystemClock.elapsedRealtime()
                    det.run(detIn, detOut)
                    detMs += SystemClock.elapsedRealtime() - t0
                    detOut.rewind()
                    detOut.asFloatBuffer().get(out)
                    val ry = AzuOcrText.core(layout.ys, yi, sh)
                    val rx = AzuOcrText.core(layout.xs, xi, sw)
                    for (y in ry[0] until ry[1]) {
                        System.arraycopy(out, (y - y0) * d + (rx[0] - x0), prob, y * sw + rx[0], rx[1] - rx[0])
                    }
                }
            }
            val lines = ArrayList<String>()
            for (box in AzuOcrText.boxes(prob, sw, sh, layout.scale, w, h)) {
                for ((text, conf) in recognize(src, box)) {
                    if (AzuOcrText.keep(text, conf)) lines.add(text)
                }
            }
            return lines
        }

        private fun recognize(src: Bitmap, box: AzuOcrText.Box): List<Pair<String, Double>> {
            val r = AzuOcrText.roundBox(box)
            val x0 = r[0].coerceIn(0, src.width)
            val y0 = r[1].coerceIn(0, src.height)
            val x1 = r[2].coerceIn(0, src.width)
            val y1 = r[3].coerceIn(0, src.height)
            if (x1 - x0 < 2 || y1 - y0 < 2) return emptyList()
            val crop = Bitmap.createBitmap(src, x0, y0, x1 - x0, y1 - y0)
            try {
                val cw = crop.width
                val ch = crop.height
                if (ch >= cw * AzuOcrText.VERTICAL) {
                    val dec = recLine(crop, true)
                    return listOf(dec.text to dec.conf)
                }
                val dec = recLine(crop, false)
                if (cw < ch * AzuOcrText.SQUARISH && dec.conf < AzuOcrText.SURE) {
                    // 不是明顯橫的、也不太有把握：試試看是不是好幾行直排（漫畫對話框）
                    val cols = AzuOcrText.splitColumns(gray(crop), cw, ch)
                    if (cols.isNotEmpty()) {
                        val got = cols.map { c ->
                            val sub = Bitmap.createBitmap(crop, c[0], c[1], c[2] - c[0], c[3] - c[1])
                            try {
                                recLine(sub, sub.height >= sub.width)
                            } finally {
                                if (sub !== crop) sub.recycle()
                            }
                        }
                        val chars = got.sumOf { it.count }
                        val vc = if (chars > 0) got.sumOf { it.conf * it.count } / chars else 0.0
                        if (vc > dec.conf) return got.map { it.text to it.conf }
                    }
                }
                return listOf(dec.text to dec.conf)
            } finally {
                if (crop !== src) crop.recycle()
            }
        }

        /** 一行：直排的先逆時針轉 90 度，縮成高 48，寬超過 480 的從空隙切開分段認 */
        private fun recLine(bitmap: Bitmap, vertical: Boolean): AzuOcrText.Decoded {
            val rotated = if (vertical) {
                Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(270f) }, true)
            } else {
                bitmap
            }
            val tw = AzuOcrText.lineWidth(rotated.width, rotated.height)
            val hh = AzuOcrText.REC_H
            val line = scaleTo(rotated, tw, hh)
            if (rotated !== bitmap && rotated !== line) rotated.recycle()
            val px = IntArray(tw * hh)
            line.getPixels(px, 0, tw, 0, 0, tw, hh)
            if (line !== bitmap) line.recycle()
            val cuts = if (tw > AzuOcrText.REC_W) {
                // 每一欄的灰階（BGR 三個的平均，0～1）的標準差
                val std = FloatArray(tw)
                for (x in 0 until tw) {
                    var s = 0.0
                    var s2 = 0.0
                    for (y in 0 until hh) {
                        val p = px[y * tw + x]
                        val g = ((p and 0xFF) + (p shr 8 and 0xFF) + (p shr 16 and 0xFF)) / 3.0 / 255.0
                        s += g
                        s2 += g * g
                    }
                    val mean = s / hh
                    std[x] = sqrt(max(0.0, s2 / hh - mean * mean)).toFloat()
                }
                AzuOcrText.splitPoints(std, tw)
            } else {
                intArrayOf(0, tw)
            }
            val text = StringBuilder()
            val confs = ArrayList<Double>()
            for (k in 0 until cuts.size - 1) {
                val a = cuts[k]
                val b = cuts[k + 1]
                recIn.rewind()
                for (y in 0 until hh) {
                    for (x in 0 until AzuOcrText.REC_W) {
                        if (x < b - a) {
                            val p = px[y * tw + a + x]
                            recIn.putFloat(((p and 0xFF) / 255f - 0.5f) / 0.5f)
                            recIn.putFloat(((p shr 8 and 0xFF) / 255f - 0.5f) / 0.5f)
                            recIn.putFloat(((p shr 16 and 0xFF) / 255f - 0.5f) / 0.5f)
                        } else {
                            recIn.putFloat(0f)
                            recIn.putFloat(0f)
                            recIn.putFloat(0f)
                        }
                    }
                }
                recIn.rewind()
                recOut.rewind()
                val t0 = SystemClock.elapsedRealtime()
                rec.run(recIn, recOut)
                recMs += SystemClock.elapsedRealtime() - t0
                recRuns++
                recOut.rewind()
                recOut.asFloatBuffer().get(recProbs)
                AzuOcrText.ctcDecode(recProbs, steps, classes, keys, text, confs)
            }
            return AzuOcrText.Decoded(text.toString(), if (confs.isEmpty()) 0.0 else confs.average(), confs.size)
        }

        /** 灰階（跟 PIL 的 convert("L") 一樣的比例），0～255 */
        private fun gray(b: Bitmap): FloatArray {
            val px = IntArray(b.width * b.height)
            b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
            return FloatArray(px.size) {
                val p = px[it]
                ((p shr 16 and 0xFF) * 299 + (p shr 8 and 0xFF) * 587 + (p and 0xFF) * 114) / 1000f
            }
        }
    }

    /** 縮小到 tw×th：先一次縮一半縮到接近，最後一步再縮到剛好（一次縮太多倍，雙線性會漏掉細節、字變得破碎） */
    private fun scaleTo(src: Bitmap, tw: Int, th: Int): Bitmap {
        if (src.width == tw && src.height == th) return src
        var cur = src
        while (cur.width / 2 >= tw && cur.height / 2 >= th && cur.width >= 2 && cur.height >= 2) {
            val next = Bitmap.createScaledBitmap(cur, cur.width / 2, cur.height / 2, true)
            if (cur !== src) cur.recycle()
            cur = next
        }
        val out = Bitmap.createScaledBitmap(cur, tw, th, true)
        if (cur !== src && cur !== out) cur.recycle()
        return out
    }

    /** 讀圖：轉正（照片的方向資訊）、總像素最多 600 萬、透明的地方墊白底 */
    fun loadBitmap(context: Context, path: String): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            BitmapFactory.decodeFile(path, bounds)
        } catch (ignored: Exception) {
        }
        val w = bounds.outWidth
        val h = bounds.outHeight
        // 讀不到大小的（HEIC 之類）：最長邊先當 3000
        val maxSide = if (w > 0 && h > 0) {
            val r = min(1.0, sqrt(AzuOcrText.MAX_PIXELS / (w.toDouble() * h)))
            max(1, (max(w, h) * r).roundToInt())
        } else {
            3000
        }
        val options = RequestOptions()
            .format(DecodeFormat.PREFER_ARGB_8888)
            .disallowHardwareConfig()
            .skipMemoryCache(true)
            .diskCacheStrategy(DiskCacheStrategy.NONE)
            .downsample(DownsampleStrategy.CENTER_INSIDE)
            .override(maxSide, maxSide)
        val target = Glide.with(context).asBitmap().load(path).apply(options).submit()
        return try {
            val loaded = target.get(30, TimeUnit.SECONDS)
            // 超過 600 萬像素的（讀不到原本大小時）再縮
            val r = min(1.0, sqrt(AzuOcrText.MAX_PIXELS / (loaded.width.toDouble() * loaded.height)))
            val tw = max(1, (loaded.width * r).roundToInt())
            val th = max(1, (loaded.height * r).roundToInt())
            val out = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
            out.eraseColor(Color.WHITE)
            val canvas = Canvas(out)
            if (tw == loaded.width && th == loaded.height) {
                canvas.drawBitmap(loaded, 0f, 0f, null)
            } else {
                val scaled = scaleTo(loaded, tw, th)
                canvas.drawBitmap(scaled, 0f, 0f, null)
                if (scaled !== loaded) scaled.recycle()
            }
            out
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

    /** 放在「不備份」的資料夾：讀到的字不會被 Google 雲端備份帶走 */
    private fun dbFile(context: Context) = File(context.noBackupFilesDir, "azu_ocr.db")

    private class Store(context: Context) : SQLiteOpenHelper(context, dbFile(context).absolutePath, null, 1) {
        init {
            setWriteAheadLoggingEnabled(true)
        }

        override fun onCreate(db: SQLiteDatabase) {
            // text 是 NULL = 這張讀不了（記下來，檔案沒變就不再重試）；空字串 = 沒有字
            db.execSQL("CREATE TABLE ocr (path TEXT PRIMARY KEY, name TEXT NOT NULL, size INTEGER NOT NULL, mtime INTEGER NOT NULL, text TEXT, model INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX ocr_same ON ocr (size, mtime, name)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            db.execSQL("DROP TABLE IF EXISTS ocr")
            onCreate(db)
        }

        override fun onOpen(db: SQLiteDatabase) {
            // 檔案不見的紀錄先放這裡 GONE_KEEP_MS（不算已讀張數、搜尋也不找），只給「搬了位置」的照片沿用：
            // 別的 App 把整個資料夾改名、搬走時，相簿的清單晚一點才會出現新位置，那時舊的字還在
            if (!db.isReadOnly) {
                db.execSQL("CREATE TABLE IF NOT EXISTS gone (path TEXT PRIMARY KEY, name TEXT NOT NULL, size INTEGER NOT NULL, mtime INTEGER NOT NULL, text TEXT, model INTEGER NOT NULL, since INTEGER NOT NULL)")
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

    /** 設定頁顯示用：已經讀好幾張 */
    fun indexedCount(context: Context): Int = try {
        store(context).readableDatabase.rawQuery("SELECT COUNT(*) FROM ocr WHERE model = ?", arrayOf(MODEL_VERSION.toString()))
            .use { if (it.moveToFirst()) it.getInt(0) else 0 }
    } catch (e: Exception) {
        0
    }

    /** 清掉讀好的字（連同資料庫的暫存檔）。要在背景執行緒呼叫：會等讀字停下來 */
    fun clearIndex(context: Context) {
        val app = context.applicationContext
        clearing.set(true)
        try {
            // 清的時候不讓新的讀字開始（startIndexing、runForJob 會看 clearing），再等正在讀的停下來
            cancel.set(true)
            while (running.get()) SystemClock.sleep(100)
            synchronized(this) {
                try {
                    store?.close()
                } catch (ignored: Exception) {
                }
                store = null
                SQLiteDatabase.deleteDatabase(dbFile(app))
                snapshot = null
                generation++
                scannedCount = 0
            }
        } finally {
            clearing.set(false)
        }
        // 清的時候又被打開了：現在才開始讀
        startIndexing(app)
    }

    // ---------------------------------------------------------------- 讀字（背景）

    @Volatile
    var isScanning = false
        private set

    @Volatile
    var scannedCount = 0
        private set

    @Volatile
    var totalCount = 0
        private set

    @Volatile
    var modelFailed = false
        private set

    /** 為什麼停下來（設定頁顯示用）：0 = 沒停、1 = 電量低、2 = 太熱、3 = App 不在前景而且沒充電 */
    @Volatile
    var pausedReason = 0
        private set

    /** 最近一次讀字，平均每張幾毫秒（設定頁顯示、實測用） */
    @Volatile
    var averageMs = 0L
        private set

    @Volatile
    private var generation = 0
    private val running = AtomicBoolean(false)
    private val cancel = AtomicBoolean(false)
    private val clearing = AtomicBoolean(false)

    /** 有人要開始讀、可是另一個還在跑（可能正要停）：跑完的那個負責再開一次 */
    private val again = AtomicBoolean(false)

    // App 有沒有在前景：數「看得到的畫面」有幾個
    @Volatile
    private var visibleActivities = 0
    private var callbacksRegistered = false

    private fun watchVisibility(context: Context) {
        synchronized(this) {
            if (callbacksRegistered) return
            val app = context.applicationContext as? Application ?: return
            callbacksRegistered = true
            // 這裡是從主畫面的 onResume 呼叫的，所以現在至少有一個畫面看得到
            visibleActivities = 1
            app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                override fun onActivityStarted(activity: Activity) {
                    visibleActivities++
                }

                override fun onActivityStopped(activity: Activity) {
                    visibleActivities = max(0, visibleActivities - 1)
                }

                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
                override fun onActivityResumed(activity: Activity) {}
                override fun onActivityPaused(activity: Activity) {}
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
                override fun onActivityDestroyed(activity: Activity) {}
            })
        }
    }

    /** 相簿主畫面每次回到前景會呼叫：有打開就在背景開始（或繼續）讀字，把新照片補上 */
    fun startIndexing(context: Context) {
        val app = context.applicationContext
        if (!isEnabled(app)) return
        if (context is Activity) watchVisibility(app)
        if (clearing.get()) return
        if (!running.compareAndSet(false, true)) {
            again.set(true)
            // 正在跑的那個可能剛好在上面兩步之間結束、沒看到 again：再搶一次，搶到就自己開
            if (!running.compareAndSet(false, true)) return
        }
        if (clearing.get()) {
            running.set(false)
            return
        }
        again.set(false)
        cancel.set(false)
        Thread {
            try {
                val done = index(app, Long.MAX_VALUE, foreground = true)
                if (!done && isEnabled(app)) scheduleJob(app)
            } catch (ignored: Throwable) {
            } finally {
                isScanning = false
                running.set(false)
                restartIfAsked(app)
            }
        }.apply {
            name = "AzuOcrIndex"
            priority = Thread.MIN_PRIORITY
            start()
        }
    }

    /**
     * 排程（AzuOcrJob）用：在充電、App 關著的時候讀字，最多跑到 deadline。
     * 已經有在讀（App 開著那邊的）就等它。回傳 true = 全部讀完了。在排程自己的執行緒上呼叫（會卡住）。
     */
    fun runForJob(context: Context, deadline: Long, stop: AtomicBoolean): Boolean {
        val app = context.applicationContext
        if (!isEnabled(app)) return true
        while (clearing.get() || !running.compareAndSet(false, true)) {
            if (stop.get() || SystemClock.elapsedRealtime() > deadline) return false
            SystemClock.sleep(1000)
        }
        if (clearing.get()) {
            running.set(false)
            return false
        }
        cancel.set(false)
        try {
            return index(app, deadline, foreground = false, stop = stop)
        } catch (ignored: Throwable) {
            return false
        } finally {
            isScanning = false
            running.set(false)
            restartIfAsked(app)
        }
    }

    /** 跑的時候 App 這邊又要開始（例如剛關掉又打開、或回到相簿畫面）：現在接著開 */
    private fun restartIfAsked(app: Context) {
        if (again.getAndSet(false) && isEnabled(app) && !clearing.get()) startIndexing(app)
    }

    fun scheduleJob(context: Context) {
        try {
            val js = context.getSystemService(JobScheduler::class.java) ?: return
            // 已經排好（或正在跑）的不要重排：重排會把正在跑的那個停掉
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && js.getPendingJob(JOB_ID) != null) return
            val info = JobInfo.Builder(JOB_ID, ComponentName(context, AzuOcrJob::class.java))
                .setRequiresCharging(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_NONE)
                .setPersisted(true) // 重開機後還在（App 原本就有 RECEIVE_BOOT_COMPLETED 權限，沒有多要）
                .build()
            js.schedule(info)
        } catch (ignored: Exception) {
        }
    }

    private fun cancelJob(context: Context) {
        try {
            context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
        } catch (ignored: Exception) {
        }
    }

    private class Item(val path: String, val size: Long, val mtime: Long)

    /** 電量、充電、發熱：回傳 0 = 可以繼續讀，其他 = 停下來的原因（同 pausedReason） */
    private fun stopReason(context: Context, foreground: Boolean): Int {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val plugged = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else 100
        if (!plugged && percent < LOW_BATTERY) return 1
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val pm = context.getSystemService(PowerManager::class.java)
            if (pm != null && pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) return 2
        }
        if (foreground && !plugged && visibleActivities <= 0 && callbacksRegistered) return 3
        return 0
    }

    /**
     * 相簿裡「可以讀」的圖：不在回收桶、是圖片、不在上鎖的資料夾、不在隱藏的資料夾
     * （有 .nomedia、名稱點開頭、被排除的資料夾；照設定裡的「顯示隱藏」，不看臨時顯示）。
     */
    private class Eligibility(context: Context) {
        private val config = context.config
        private val excluded = config.excludedFolders
        private val included = config.includedFolders
        private val showHidden = config.showHiddenMedia
        private val noMedia = HashMap<String, Boolean>()
        private val folders = HashMap<String, Boolean>()

        fun ok(path: String): Boolean {
            val parent = AzuLock.parentOf(path)
            if (parent.isEmpty()) return false
            // 上鎖每次都問設定（使用者可能剛剛才鎖），隱藏的結果記住（要碰檔案系統）
            if (config.isFolderProtected(parent)) return false
            return folders.getOrPut(parent) {
                parent.shouldFolderBeVisible(excluded, included, showHidden, noMedia) { p, has -> noMedia[p] = has }
            }
        }
    }

    /** 回傳 true = 全部讀完 */
    private fun index(context: Context, deadline: Long, foreground: Boolean, stop: AtomicBoolean? = null): Boolean {
        val t = tables(context) ?: return true
        val db = store(context).writableDatabase
        isScanning = true
        pausedReason = 0

        val media = ArrayList<Item>()
        GalleryDatabase.getInstance(context).openHelper.readableDatabase
            .query("SELECT full_path, last_modified, size FROM media WHERE deleted_ts = 0 AND type IN ($TYPE_IMAGES, $TYPE_GIFS, $TYPE_PORTRAITS)")
            .use { cursor ->
                while (cursor.moveToNext()) media.add(Item(cursor.getString(0), cursor.getLong(2), cursor.getLong(1)))
            }
        val eligibility = Eligibility(context)
        val allowed = media.filter { eligibility.ok(it.path) }

        // 資料庫裡已經有的
        val known = HashMap<String, Long>()
        db.rawQuery("SELECT path, size, mtime, model FROM ocr", null).use { cursor ->
            while (cursor.moveToNext()) {
                if (cursor.getInt(3) == MODEL_VERSION) known[cursor.getString(0)] = cursor.getLong(1) xor (cursor.getLong(2) shl 20)
                else known[cursor.getString(0)] = Long.MIN_VALUE // 舊模型讀的：重讀
            }
        }

        // 要拿掉的：上鎖、隱藏了（不管檔案在不在）；不在相簿清單裡而且檔案也不見了；
        // 還在相簿清單裡、可是檔案已經不在的（整個資料夾被別的 App 刪掉時，相簿的清單會留著舊的）。
        // 記憶卡沒掛上、沒有讀全部照片的權限時不算不見（見 AzuGone）
        val current = HashSet<String>(media.size * 2)
        media.forEach { current.add(it.path) }
        val gone = AzuGone.find(context, HashSet<String>(known.keys).apply { allowed.forEach { add(it.path) } })
        val hidden = HashSet<String>()
        val remove = known.keys.filter {
            val visible = eligibility.ok(it)
            if (!visible) hidden.add(it)
            !visible || it in gone || (it !in current && !File(it).exists())
        }
        val live = if (gone.isEmpty()) allowed else allowed.filter { it.path !in gone }

        val todo = live.filter { known[it.path] != (it.size xor (it.mtime shl 20)) }
        totalCount = live.size
        scannedCount = live.size - todo.size

        // 只搬了位置或資料夾改了名的（大小、修改時間、檔名都一樣）：一次查好，不要每張查一次。
        // 在清掉不見的紀錄之前查（別的 App 搬走整個資料夾時，舊位置的紀錄就是要沿用的那份）；上鎖、隱藏的不沿用
        val reuse = HashMap<String, String>()
        if (todo.isNotEmpty()) {
            // 先放「不見了」那邊留著的（比較舊），再放現在的：同一個鍵以現在的為準
            for (table in arrayOf("gone", "ocr")) {
                db.rawQuery("SELECT path, size, mtime, name, text FROM $table WHERE model = ? AND text IS NOT NULL", arrayOf(MODEL_VERSION.toString())).use { cursor ->
                    while (cursor.moveToNext()) {
                        if (cursor.getString(0) in hidden) continue
                        reuse["${cursor.getLong(1)}/${cursor.getLong(2)}/${cursor.getString(3)}"] = cursor.getString(4)
                    }
                }
            }
        }

        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            // 上鎖、隱藏的直接刪；檔案不見的搬到 gone 留著給沿用（不算張數、不給搜尋），留太久的清掉
            for (path in remove) {
                if (path !in hidden) {
                    db.execSQL(
                        "INSERT OR REPLACE INTO gone (path, name, size, mtime, text, model, since) SELECT path, name, size, mtime, text, model, ? FROM ocr WHERE path = ?",
                        arrayOf<Any>(now, path)
                    )
                }
                db.delete("ocr", "path = ?", arrayOf(path))
            }
            db.delete("gone", "since < ?", arrayOf((now - GONE_KEEP_MS).toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        if (remove.isNotEmpty()) {
            remove.forEach { known.remove(it) }
            generation++
        }
        if (todo.isEmpty()) return true

        var reader: Reader? = null
        val batch = ArrayList<ContentValues>()
        var spent = 0L
        var read = 0
        fun flush() {
            if (batch.isEmpty()) return
            db.beginTransaction()
            try {
                for (values in batch) {
                    // 寫進去前再問一次：讀的這段時間資料夾被鎖了，就不要寫
                    val path = values.getAsString("path")
                    if (context.config.isFolderProtected(AzuLock.parentOf(path))) continue
                    db.insertWithOnConflict("ocr", null, values, SQLiteDatabase.CONFLICT_REPLACE)
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            batch.clear()
            generation++
        }
        var finished = false
        try {
            var lastCheck = 0L
            for ((i, item) in todo.withIndex()) {
                if (!isEnabled(context) || cancel.get() || stop?.get() == true) return false
                if (SystemClock.elapsedRealtime() > deadline) return false
                // 跟 AI 看圖搜尋不要同時跑（兩個都很吃處理器）
                while (AzuAi.isScanning) {
                    if (!isEnabled(context) || cancel.get() || stop?.get() == true || SystemClock.elapsedRealtime() > deadline) return false
                    SystemClock.sleep(2000)
                }
                val now = SystemClock.elapsedRealtime()
                if (now - lastCheck > 10_000) {
                    lastCheck = now
                    val why = stopReason(context, foreground)
                    if (why != 0) {
                        pausedReason = why
                        return false
                    }
                }
                // 讀之前再確認：這段時間被鎖了的不讀
                if (context.config.isFolderProtected(AzuLock.parentOf(item.path))) continue
                val name = item.path.substringAfterLast('/')
                // 同一個檔案只是搬了位置或資料夾改了名：直接沿用
                var text: String? = reuse["${item.size}/${item.mtime}/$name"]
                val reused = text != null
                if (!reused) {
                    val ready = reader ?: try {
                        Reader(context).also { reader = it }
                    } catch (e: Throwable) {
                        modelFailed = true
                        return true
                    }
                    val started = SystemClock.elapsedRealtime()
                    text = try {
                        val bitmap = loadBitmap(context, item.path)
                        if (bitmap == null) {
                            null
                        } else {
                            try {
                                AzuOcrText.toStored(ready.read(bitmap), t.t2s)
                            } finally {
                                bitmap.recycle()
                            }
                        }
                    } catch (e: Throwable) {
                        // 記憶體不夠、壞檔：只跳過這張（記成讀不了，檔案沒變就不再試）。不記錄檔名和字
                        null
                    }
                    spent += SystemClock.elapsedRealtime() - started
                    read++
                    averageMs = spent / read
                }
                batch.add(ContentValues().apply {
                    put("path", item.path)
                    put("name", name)
                    put("size", item.size)
                    put("mtime", item.mtime)
                    put("text", text) // NULL = 讀不了
                    put("model", MODEL_VERSION)
                })
                scannedCount++
                if (batch.size >= (if (reused) 200 else 8) || i == todo.lastIndex) flush()
            }
            finished = true
            return true
        } finally {
            try {
                flush()
            } catch (ignored: Exception) {
            }
            reader?.close()
            if (finished) pausedReason = 0
            // 只記數字（張數、時間），不記檔名和讀到的字
            if (read > 0) Log.i("AzuOcr", "read=$read avgMs=$averageMs progress=$scannedCount/$totalCount finished=$finished paused=$pausedReason")
        }
    }

    // ---------------------------------------------------------------- 搜尋

    private class Snapshot(val generation: Int, val loadedAt: Long, val texts: HashMap<String, String>)

    @Volatile
    private var snapshot: Snapshot? = null
    private val snapshotLock = Any()

    private fun snapshot(context: Context): Snapshot? {
        val now = System.currentTimeMillis()
        snapshot?.let { if (it.generation == generation || now - it.loadedAt < 10_000) return it }
        synchronized(snapshotLock) {
            snapshot?.let { if (it.generation == generation || now - it.loadedAt < 10_000) return it }
            return try {
                val gen = generation
                val texts = HashMap<String, String>()
                store(context).readableDatabase.rawQuery(
                    "SELECT path, text FROM ocr WHERE model = ? AND text IS NOT NULL AND text != ''", arrayOf(MODEL_VERSION.toString())
                ).use { cursor ->
                    while (cursor.moveToNext()) texts[cursor.getString(0)] = cursor.getString(1)
                }
                Snapshot(gen, now, texts).also { snapshot = it }
            } catch (e: Throwable) {
                null
            }
        }
    }

    /**
     * 搜尋用：圖上的字有這個詞的。沒打開、還沒讀到任何字、或這個詞不適合比（見 AzuOcrText.searchable）就回傳 null。
     * onlyWord：這是整個搜尋唯一的一個詞。要在背景執行緒呼叫（第一次會讀資料庫）。
     */
    fun matcher(context: Context, word: String, onlyWord: Boolean): ((Medium) -> Boolean)? = rule(context, word, onlyWord)?.hit

    /** hit：圖上的字有沒有這個詞（同 matcher）；share：這個詞在圖上的字裡佔多少（0～1，排序用，沒有這個詞＝0） */
    class Rule(val hit: (Medium) -> Boolean, val share: (Medium) -> Double)

    fun rule(context: Context, word: String, onlyWord: Boolean): Rule? {
        val app = context.applicationContext
        if (!isEnabled(app)) return null
        val q = normalize(app, word) ?: return null
        if (!AzuOcrText.searchable(q, onlyWord)) return null
        val snap = snapshot(app) ?: return null
        if (snap.texts.isEmpty()) return null
        val eligibility = Eligibility(app)
        val ok = HashMap<String, Boolean>()
        val hit: (Medium) -> Boolean = { medium ->
            val text = snap.texts[medium.path]
            // 多一層保險：上鎖、隱藏、排除的資料夾裡的，就算資料庫還沒清掉也不算（暫時顯示隱藏時也一樣）
            text != null && AzuOcrText.contains(text, q) &&
                ok.getOrPut(AzuLock.parentOf(medium.path)) { eligibility.ok(medium.path) }
        }
        return Rule(hit) { medium ->
            if (!hit(medium)) 0.0 else AzuOcrText.share(snap.texts[medium.path] ?: "", q)
        }
    }
}
