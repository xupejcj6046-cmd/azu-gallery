package org.fossify.gallery.azu

import android.app.Activity
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.widget.TextView
import java.io.File

/**
 * 只在 debug 版：讀字測速。讀 App 自己的資料夾 Android/data/<套件>/files/ocrbench/ 裡的測試圖（用 adb push 放進去），
 * 每張量「讀圖＋讀字」要幾毫秒，結果寫到同一個資料夾的 results.tsv（格式跟 tools/azu-ai/ocr/ocr_pc.py run 一樣，可以直接拿去打分數）。
 * 不碰手機相簿裡的任何照片。
 * 用法：adb shell am start -n org.fossify.gallery.debug/org.fossify.gallery.azu.AzuOcrBenchActivity --ei rounds 2 [--ei threads 4]
 */
class AzuOcrBenchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val view = TextView(this).apply { text = "讀字測速中…"; textSize = 18f; setPadding(40, 80, 40, 40) }
        setContentView(view)
        val rounds = intent.getIntExtra("rounds", 1).coerceIn(1, 5)
        val threads = intent.getIntExtra("threads", 2).coerceIn(1, 8)
        // --es models f16 → 用 App 內部的 files/models/f16_det.tflite、f16_rec.tflite（用 adb run-as 放進去；比較不同模型檔的速度）
        val models = intent.getStringExtra("models")
        Thread {
            val dir = getExternalFilesDir("ocrbench") ?: return@Thread
            val done = File(dir, "done.txt")
            done.delete()
            val names = File(dir, "truth.tsv").takeIf { it.exists() }?.readLines()?.mapNotNull { it.split('\t').firstOrNull()?.takeIf { n -> n.isNotBlank() } }
                ?: dir.listFiles()?.map { it.name }?.filter { it.endsWith(".jpg") || it.endsWith(".png") }?.sorted() ?: emptyList()
            val t0 = SystemClock.elapsedRealtime()
            val reader = AzuOcr.Reader(this, threads, models?.let { File(filesDir, "models/${it}_det.tflite") to File(filesDir, "models/${it}_rec.tflite") })
            val loadMs = SystemClock.elapsedRealtime() - t0
            val out = StringBuilder()
            var total = 0L
            for (round in 1..rounds) {
                out.setLength(0)
                total = 0L
                for (n in names) {
                    reader.detMs = 0L
                    reader.recMs = 0L
                    reader.recRuns = 0
                    val s = SystemClock.elapsedRealtime()
                    val bitmap = AzuOcr.loadBitmap(this, File(dir, n).absolutePath)
                    val lines = bitmap?.let { reader.read(it).also { _ -> it.recycle() } } ?: emptyList()
                    val ms = SystemClock.elapsedRealtime() - s
                    total += ms
                    if (round == rounds) Log.i("AzuOcrBench", "$n 共 $ms ms：偵測 ${reader.detMs} ms，認字 ${reader.recMs} ms／${reader.recRuns} 次")
                    out.append(n).append('\t').append(ms).append('\t').append(lines.joinToString(" | ")).append('\n')
                    runOnUiThread { view.text = "第 $round／$rounds 輪：$n $ms ms" }
                }
            }
            reader.close()
            File(dir, "results.tsv").writeText(out.toString())
            val summary = "執行緒 $threads；模型 ${models ?: "內建"}；模型載入 $loadMs ms；${names.size} 張共 $total ms，平均 ${if (names.isEmpty()) 0 else total / names.size} ms（最後一輪）"
            done.writeText(summary + "\n")
            Log.i("AzuOcrBench", summary)
            runOnUiThread { view.text = summary }
        }.start()
    }
}
