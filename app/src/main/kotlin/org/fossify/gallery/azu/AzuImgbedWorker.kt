package org.fossify.gallery.azu

import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.fossify.gallery.R
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Azu 相簿 azu24：圖床上傳排隊的「開關」：排工作、暫停、繼續、通知、複製網址。
 * - 用 WorkManager（AndroidX 官方）：一次只傳一個檔，有網路才跑（設定勾了「只用 Wi-Fi」就要 Wi-Fi），
 *   App 被關掉、被滑掉、手機重開機都會接著傳；被「強制停止」的話要等下次打開相簿（系統規定）。
 * - 工作參數什麼都不放（不放金鑰、不放網址、連編號都不用）：要傳哪一個看 azu_imgbed.db。
 * - 前景通知（「上傳中 3／20」＋「暫停」）只在真的在傳的時候開；排隊等待時工作已經結束，不佔前景服務。
 */
object AzuImgbed {
    private const val WORK_NAME = "azu_imgbed"
    const val CHANNEL = "azu_imgbed"
    const val NOTIF_PROGRESS = 7301
    private const val NOTIF_DONE = 7302
    private const val NOTIF_PAUSE = 7303
    const val NO_KEY = "NO_KEY"

    /** 這個程序裡上傳工作是不是正在跑（同一時間只會有一個） */
    val running = AtomicBoolean(false)

    /**
     * 工作正在跑時有人 kick（按繼續、加入新的）：記下來，工作結束時再排一次。
     * 不然「剛按暫停又馬上按繼續」「工作正要結束時加了新的」會被略過，要等下次打開相簿才傳（審查抓到）。
     */
    val rerun = AtomicBoolean(false)

    fun workDir(context: Context) = File(context.applicationContext.cacheDir, "azu_upload")

    /**
     * 有東西要傳就排工作。fromWorker：上傳工作自己在結束前排下一次（接在自己後面，不能取代正在跑的自己）。
     * 其他地方（加入排隊、打開相簿、按繼續）：正在跑就不用管（它每傳完一個都會重新看排隊），沒在跑就立刻排一個新的。
     */
    fun schedule(context: Context, delayMs: Long, unmeteredOnly: Boolean = false, fromWorker: Boolean = false) {
        val app = context.applicationContext
        val wifi = unmeteredOnly || AzuPrefs.imgbedWifiOnly(app)
        val request = OneTimeWorkRequestBuilder<AzuImgbedWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(if (wifi) NetworkType.UNMETERED else NetworkType.CONNECTED).build())
            .setInitialDelay(maxOf(0L, delayMs), TimeUnit.MILLISECONDS)
            .addTag(WORK_NAME)
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork(WORK_NAME, if (fromWorker) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE, request)
    }

    /** 加入排隊、打開相簿、按「繼續」時呼叫（背景執行緒） */
    fun kick(context: Context) {
        val app = context.applicationContext
        if (!AzuPrefs.imgbedEnabled(app)) return
        if (running.get()) {
            rerun.set(true)
            return
        }
        val q = AzuImgbedQueue.get(app)
        if (q.count(AzuImgbedQueue.WAITING) == 0 && q.count(AzuImgbedQueue.UPLOADING) == 0) return
        // 系統已經在跑（別的程序狀態還沒同步過來）就不要取代它
        val infos = try {
            WorkManager.getInstance(app).getWorkInfosForUniqueWork(WORK_NAME).get(5, TimeUnit.SECONDS)
        } catch (e: Exception) {
            emptyList()
        }
        if (infos.any { it.state == WorkInfo.State.RUNNING }) return
        schedule(app, 0)
    }

    /** 工作結束後補排：等系統把這次工作的狀態改成「不在跑」（最多約 5 秒）再 kick，不然 kick 會以為還在跑 */
    fun kickAfterFinish(context: Context) {
        val app = context.applicationContext
        org.fossify.commons.helpers.ensureBackgroundThread {
            try {
                for (i in 0 until 20) {
                    val infos = WorkManager.getInstance(app).getWorkInfosForUniqueWork(WORK_NAME).get(5, TimeUnit.SECONDS)
                    if (infos.none { it.state == WorkInfo.State.RUNNING }) break
                    Thread.sleep(250)
                }
                kick(app)
            } catch (ignored: Exception) {
            }
        }
    }

    fun kickAsync(context: Context) {
        val app = context.applicationContext
        if (!AzuPrefs.imgbedEnabled(app)) return
        org.fossify.commons.helpers.ensureBackgroundThread {
            try {
                kick(app)
            } catch (ignored: Exception) {
            }
        }
    }

    /** 全部暫停：記下來、停掉正在跑的（正在傳的那個斷線，回到等待；已經送完的標待確認） */
    fun pauseAll(context: Context) {
        val app = context.applicationContext
        AzuImgbedQueue.get(app).setUserPaused(true)
        WorkManager.getInstance(app).cancelUniqueWork(WORK_NAME)
        NotificationManagerCompat.from(app).cancel(NOTIF_PROGRESS)
    }

    fun resumeAll(context: Context) {
        val app = context.applicationContext
        AzuImgbedQueue.get(app).setUserPaused(false)
        org.fossify.commons.helpers.ensureBackgroundThread { kick(app) }
    }

    /** 關掉「啟用圖床上傳」：停掉工作，App 不再連圖床（排隊留著，再打開會接著傳） */
    fun stop(context: Context) {
        val app = context.applicationContext
        WorkManager.getInstance(app).cancelUniqueWork(WORK_NAME)
        NotificationManagerCompat.from(app).cancel(NOTIF_PROGRESS)
    }

    fun isMetered(context: Context): Boolean = try {
        (context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered
    } catch (e: Exception) {
        true
    }

    // ---------------- 複製 ----------------

    fun copy(context: Context, text: String, toast: String? = null) {
        val app = context.applicationContext
        Handler(Looper.getMainLooper()).post {
            try {
                (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("azu-cat", text))
                // Android 13 起系統自己會跳「已複製」，不用再跳一次
                if (toast != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) Toast.makeText(app, toast, Toast.LENGTH_SHORT).show()
            } catch (ignored: Exception) {
            }
        }
    }

    /** App 有畫面在最前面（不是只有前景服務） */
    fun appVisible(): Boolean = try {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    } catch (e: Exception) {
        false
    }

    // ---------------- 通知 ----------------

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.azu_imgbed_channel), NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun listIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 0, Intent(context, AzuImgbedActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    fun receiverIntent(context: Context, action: String, code: Int, extra: (Intent) -> Unit = {}): PendingIntent = PendingIntent.getBroadcast(
        context, code, Intent(context, AzuImgbedReceiver::class.java).setAction(action).also(extra),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    fun progressNotification(context: Context, index: Int, total: Int, name: String, percent: Int): android.app.Notification {
        ensureChannel(context)
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.azu_ic_upload)
            .setContentTitle(context.getString(R.string.azu_imgbed_notif_progress, index, total))
            .setContentText(name)
            .setProgress(100, percent, percent < 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(listIntent(context))
            .addAction(0, context.getString(R.string.azu_imgbed_notif_pause), receiverIntent(context, AzuImgbedReceiver.PAUSE, 1))
            .build()
    }

    private fun notify(context: Context, id: Int, build: NotificationCompat.Builder.() -> Unit) {
        try {
            val nm = NotificationManagerCompat.from(context)
            if (!nm.areNotificationsEnabled()) return // 沒給通知權限：照樣傳，進度看上傳清單
            ensureChannel(context)
            val b = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.azu_ic_upload)
                .setContentIntent(listIntent(context))
                .setAutoCancel(true)

            nm.notify(id, b.apply(build).build())
        } catch (ignored: SecurityException) {
        }
    }

    fun notifyDoneOne(context: Context, name: String, text: String) = notify(context, NOTIF_DONE) {
        setContentTitle(context.getString(R.string.azu_imgbed_notif_done_one, name))
        setContentText(text)
        addAction(0, context.getString(R.string.azu_imgbed_notif_copy), receiverIntent(context, AzuImgbedReceiver.COPY, 2) { it.putExtra(AzuImgbedReceiver.EXTRA_TEXT, text) })
    }

    fun notifyDoneBatch(context: Context, batch: Long, ok: Int, failed: Int) = notify(context, NOTIF_DONE) {
        setContentTitle(context.getString(R.string.azu_imgbed_notif_done_batch, ok, failed))
        if (ok > 0) addAction(0, context.getString(R.string.azu_imgbed_notif_copy_all), receiverIntent(context, AzuImgbedReceiver.COPY_ALL, 3) { it.putExtra(AzuImgbedReceiver.EXTRA_BATCH, batch) })
    }

    fun notifyPause(context: Context, title: String, text: String?, longFull: Boolean) = notify(context, NOTIF_PAUSE) {
        setContentTitle(title)
        if (text != null) {
            setContentText(text)
            setStyle(NotificationCompat.BigTextStyle().bigText(text))
        }
        if (longFull) addAction(0, context.getString(R.string.azu_imgbed_change_30d), receiverIntent(context, AzuImgbedReceiver.SHORTEN, 4))
    }

    fun cancelPauseNotification(context: Context) = NotificationManagerCompat.from(context).cancel(NOTIF_PAUSE)

    /** 清單上方和通知用的「為什麼停了」 */
    fun pauseTitle(context: Context, kind: String?): String? = when (kind) {
        null -> null
        NO_KEY -> context.getString(R.string.azu_imgbed_pause_no_key)
        AzuImgbedPolicy.PauseKind.KEY.name -> context.getString(R.string.azu_imgbed_pause_key)
        AzuImgbedPolicy.PauseKind.BANNED.name -> context.getString(R.string.azu_imgbed_pause_banned)
        AzuImgbedPolicy.PauseKind.KEYDAY.name -> context.getString(R.string.azu_imgbed_pause_keyday)
        AzuImgbedPolicy.PauseKind.USER.name -> context.getString(R.string.azu_imgbed_pause_user_day)
        AzuImgbedPolicy.PauseKind.SITE.name -> context.getString(R.string.azu_imgbed_pause_site)
        AzuImgbedPolicy.PauseKind.LONG.name -> context.getString(R.string.azu_imgbed_pause_long)
        else -> null
    }

    fun isDaily(kind: String?) = kind == AzuImgbedPolicy.PauseKind.KEYDAY.name || kind == AzuImgbedPolicy.PauseKind.USER.name || kind == AzuImgbedPolicy.PauseKind.SITE.name
}

/**
 * 上傳工作本身：一個接一個傳，直到沒有可以傳的、要等（15 分鐘的名額、明天、重試的時間）、或被停掉。
 * 要等的話排一個延後的工作接在自己後面，然後結束（不佔前景服務）。
 */
class AzuImgbedWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    /** 目前這一個檔的連線。每個檔一個新的：逾時、取消的旗標不能留給下一個檔（審查抓到：逾時後後面的檔全部秒失敗） */
    @Volatile
    private var call: AzuImgbedClient.Call? = null

    override fun onStopped() {
        call?.cancel() // 斷線；傳到一半的回到等待（已經送完的標待確認）
    }

    override fun doWork(): Result {
        if (!AzuImgbed.running.compareAndSet(false, true)) return Result.success()
        val ctx = applicationContext
        try {
            loop(ctx)
        } catch (e: Exception) {
            // 不讓一個意外讓排隊整個卡住：一分鐘後再來
            android.util.Log.w("AzuImgbed", "worker error: " + e.javaClass.simpleName)
            try {
                AzuImgbed.schedule(ctx, AzuImgbedPolicy.MINUTE, fromWorker = true)
            } catch (ignored: Exception) {
            }
        } finally {
            AzuImgbed.running.set(false)
            NotificationManagerCompat.from(ctx).cancel(AzuImgbed.NOTIF_PROGRESS)
            if (AzuImgbed.rerun.getAndSet(false)) AzuImgbed.kickAfterFinish(ctx)
        }
        return Result.success()
    }

    private fun loop(ctx: Context) {
        val q = AzuImgbedQueue.get(ctx)
        q.recoverInterrupted()
        // 上次被砍掉（當掉、重開機）時留下的暫存副本；running 旗標保證這時沒有別的上傳在用
        AzuImgbedPrepare.clearLeftovers(AzuImgbed.workDir(ctx))
        val store = AzuImgbedKey.store(ctx)
        val started = SystemClock.elapsedRealtime()
        var foreground = false
        var doneThisRun = 0
        while (!isStopped) {
            if (!AzuPrefs.imgbedEnabled(ctx) || q.userPaused()) return
            val now = System.currentTimeMillis()
            val pause = q.pauseKind()
            if (pause != null) {
                val until = q.pauseUntil()
                when {
                    // 只看檔案在不在的話，解不開時會清暫停→讀不到→又暫停，一直空轉
                    pause == AzuImgbed.NO_KEY -> if (store.canUse()) q.setPause(null, null, null) else return
                    until == null -> return // 金鑰失效、停權、長期名額滿了：等使用者處理
                    until > now -> {
                        AzuImgbed.schedule(ctx, until - now, fromWorker = true)
                        return
                    }
                    // 時間到了：先試一個，成功才解除暫停（見 handle）
                }
            }
            val hold = q.holdUntil()
            if (hold > now) {
                AzuImgbed.schedule(ctx, hold - now, fromWorker = true)
                return
            }
            val window = q.window()
            val allowed = window.nextAllowed(now)
            if (allowed > now) {
                AzuImgbed.schedule(ctx, allowed - now, fromWorker = true)
                return
            }
            val metered = AzuImgbed.isMetered(ctx)
            if (metered && AzuPrefs.imgbedWifiOnly(ctx)) {
                AzuImgbed.schedule(ctx, 0, unmeteredOnly = true, fromWorker = true)
                return
            }
            val item = q.nextDue(now, metered)
            if (item == null) {
                val next = q.earliestWaiting(metered)
                when {
                    next != null -> AzuImgbed.schedule(ctx, next - now, fromWorker = true)
                    metered && q.hasWifiOnlyWaiting() -> AzuImgbed.schedule(ctx, 0, unmeteredOnly = true, fromWorker = true)
                }
                return
            }
            // 不是前景服務的話系統只給 10 分鐘：8 分鐘後先結束，馬上排下一次
            if (!foreground && SystemClock.elapsedRealtime() - started > 8 * AzuImgbedPolicy.MINUTE) {
                AzuImgbed.schedule(ctx, 0, fromWorker = true)
                return
            }
            val total = doneThisRun + q.count(AzuImgbedQueue.WAITING)
            if (!foreground) foreground = startForeground(ctx, doneThisRun + 1, total, item.name)
            upload(ctx, q, store, item, doneThisRun + 1, total, foreground)
            doneThisRun++
        }
    }

    /** 開前景服務（通知「上傳中」）。Android 12 以上從背景開不了時（系統限制）就當一般背景工作照傳 */
    private fun startForeground(ctx: Context, index: Int, total: Int, name: String): Boolean = try {
        val n = AzuImgbed.progressNotification(ctx, index, total, name, -1)
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(AzuImgbed.NOTIF_PROGRESS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(AzuImgbed.NOTIF_PROGRESS, n)
        }
        setForegroundAsync(info).get(10, TimeUnit.SECONDS)
        true
    } catch (e: Exception) {
        false
    }

    private fun progress(ctx: Context, index: Int, total: Int, name: String, percent: Int) {
        try {
            if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) return
            NotificationManagerCompat.from(ctx).notify(AzuImgbed.NOTIF_PROGRESS, AzuImgbed.progressNotification(ctx, index, total, name, percent))
        } catch (ignored: SecurityException) {
        }
    }

    /** 原檔讀得到就直接用（只讀）；讀不到（權限、路徑變了）改用媒體庫的 content:// 讀一份到暫存區 */
    private sealed class Source {
        class Ok(val file: File, val temp: Boolean) : Source()
        class Bad(val reason: String) : Source()
    }

    private fun openSource(ctx: Context, item: AzuImgbedQueue.Item, dir: File): Source {
        val f = File(item.path)
        if (f.isFile && f.canRead()) return Source.Ok(f, false)
        val uri = item.mediaUri
        if (uri != null) {
            try {
                ctx.contentResolver.openInputStream(Uri.parse(uri))?.use { input ->
                    dir.mkdirs()
                    if (dir.usableSpace < item.size + AzuImgbedPrepare.SPARE_BYTES) return Source.Bad(AzuImgbedPrepare.Reject.SPACE)
                    val head = ByteArray(AzuImgbedPrepare.HEAD_BYTES)
                    val bin = input.buffered()
                    bin.mark(AzuImgbedPrepare.HEAD_BYTES)
                    val n = bin.read(head)
                    bin.reset()
                    val format = AzuImgbedPrepare.sniff(head.copyOf(maxOf(0, n))) ?: return Source.Bad(AzuImgbedPrepare.Reject.TYPE)
                    // 副檔名照內容取（AzuLocationStrip 照副檔名選讀法）
                    val copy = File(dir, "source.${format.ext}")
                    copy.outputStream().use { out -> bin.copyTo(out, 256 * 1024) }
                    return Source.Ok(copy, true)
                }
            } catch (e: SecurityException) {
                return Source.Bad("permission")
            } catch (e: java.io.FileNotFoundException) {
                // 媒體庫裡也沒有了
            } catch (e: java.io.IOException) {
                return Source.Bad(AzuImgbedPrepare.Reject.UNREADABLE)
            }
        }
        return Source.Bad(if (f.exists()) "permission" else "missing")
    }

    private fun upload(ctx: Context, q: AzuImgbedQueue, store: AzuImgbedKey.Store, item: AzuImgbedQueue.Item, index: Int, total: Int, foreground: Boolean) {
        q.update(item.id, ContentValues().apply { put("state", AzuImgbedQueue.UPLOADING); put("sent_all", 0) })
        val dir = File(AzuImgbed.workDir(ctx), item.id.toString())
        try {
            val source = when (val s = openSource(ctx, item, dir)) {
                is Source.Bad -> {
                    q.setState(item.id, AzuImgbedQueue.FAILED, s.reason)
                    batchFinished(ctx, q, item.batch)
                    return
                }

                is Source.Ok -> s
            }
            val changed = source.file.length() != item.size || (!source.temp && source.file.lastModified() != item.mtime)
            val prepared = when (val r = AzuImgbedPrepare.prepare(source.file, File(dir, "clean"))) {
                is AzuImgbedPrepare.Result.Bad -> {
                    q.setState(item.id, AzuImgbedQueue.FAILED, r.reason)
                    batchFinished(ctx, q, item.batch)
                    return
                }

                is AzuImgbedPrepare.Result.Ok -> r.prepared
            }
            if (isStopped) {
                q.setState(item.id, AzuImgbedQueue.WAITING)
                return
            }
            val notes = ArrayList<String>()
            if (changed) notes += "changed"
            if (prepared.trimmed > 0 && prepared.format == AzuImgbedPrepare.Format.JPG) notes += "trimmed"
            val endpoint = AzuImgbedClient.endpoint(AzuImgbedEndpoint.override(ctx))
            var lastPercent = -1
            var lastAt = 0L
            val c = AzuImgbedClient.Call()
            call = c
            if (isStopped) c.cancel() // onStopped 在換新連線之前就來了
            val response = run {
                // 金鑰只在這裡解密、只放在這個區域變數
                val key = store.load() ?: run {
                    q.setState(item.id, AzuImgbedQueue.WAITING)
                    q.setPause(AzuImgbed.NO_KEY, null, null)
                    AzuImgbed.notifyPause(ctx, ctx.getString(R.string.azu_imgbed_pause_no_key), null, false)
                    return
                }
                AzuImgbedClient.upload(
                    endpoint, AzuImgbedEndpoint.DEBUG_ALLOWED, key, prepared.file, prepared.format.mime,
                    if (prepared.format.video) "video" else "image", item.hold, prepared.sha256, c,
                    AzuImgbedEndpoint.fileTimeoutMs(ctx) ?: AzuImgbedPolicy.FILE_TIMEOUT_MS,
                ) { sent, len ->
                    if (sent == len) q.update(item.id, ContentValues().apply { put("sent_all", 1) })
                    val pct = if (len > 0) (sent * 100 / len).toInt() else 0
                    val t = SystemClock.elapsedRealtime()
                    if (pct != lastPercent && t - lastAt > 1000) {
                        lastPercent = pct
                        lastAt = t
                        progress(ctx, index, total, item.name, pct)
                    }
                }
            }
            handle(ctx, q, item, prepared, response, notes, c, foreground)
        } finally {
            dir.deleteRecursively() // 去位置的複本傳完就刪
        }
    }

    private fun handle(
        ctx: Context, q: AzuImgbedQueue, item: AzuImgbedQueue.Item, prepared: AzuImgbedPrepare.Prepared, r: AzuImgbedClient.Response, notes: List<String>,
        c: AzuImgbedClient.Call, foreground: Boolean,
    ) {
        val now = System.currentTimeMillis()
        // 使用者按了暫停、系統停掉工作：不算失敗。沒送完的回到等待；送完的照樣當待確認（伺服器可能已經存好）
        if (r.status == null && c.cancelled && !c.timedOut) {
            if (r.sentAll) q.saveWindow(q.window().record(now))
            // 沒開成前景服務時，系統大約 10 分鐘就會停掉工作：大檔會一直從頭重傳、耗流量（審查抓到）。
            // 這種「不是使用者按的」停止要算次數，超過 5 次就標失敗，讓使用者打開相簿再按重試
            val systemStop = !r.sentAll && !foreground && !q.userPaused() && AzuPrefs.imgbedEnabled(ctx)
            val tries = item.tries + 1
            q.update(item.id, ContentValues().apply {
                when {
                    r.sentAll -> {
                        put("state", AzuImgbedQueue.UNKNOWN); put("reason", "unknown")
                    }

                    systemStop && tries > AzuImgbedPolicy.RETRY_DELAYS.size -> {
                        put("state", AzuImgbedQueue.FAILED); put("reason", "background"); put("tries", tries)
                    }

                    systemStop -> {
                        put("state", AzuImgbedQueue.WAITING); put("next_at", 0); put("tries", tries)
                    }

                    else -> {
                        put("state", AzuImgbedQueue.WAITING); put("next_at", 0)
                    }
                }
            })
            if (systemStop && tries > AzuImgbedPolicy.RETRY_DELAYS.size) batchFinished(ctx, q, item.batch)
            return
        }
        if (AzuImgbedPolicy.countsTowardWindow(r.status, r.reason)) q.saveWindow(q.window().record(now))
        val pauseKind = q.pauseKind()
        val dailyDay = if (AzuImgbed.isDaily(pauseKind)) q.pauseDay() else null
        val outcome = AzuImgbedPolicy.classify(r.attempt(), item.tries + 1, item.checksumRetry, now, dailyDay)
        val note = notes.joinToString(",").ifEmpty { null }
        when (outcome) {
            AzuImgbedPolicy.Outcome.Done -> {
                q.update(item.id, ContentValues().apply {
                    put("state", AzuImgbedQueue.DONE); put("reason", null as String?); put("message", null as String?)
                    put("url", r.url); put("page", r.page); put("bbcode", r.bbcode); put("delete_url", r.deleteUrl)
                    if (r.expires != null) put("expires", r.expires) else putNull("expires")
                    put("sha", prepared.sha256); put("gps_warn", if (r.gpsRemoved) 1 else 0); put("note", note); put("done_at", now)
                })
                if (pauseKind != null) {
                    q.setPause(null, null, null)
                    AzuImgbed.cancelPauseNotification(ctx)
                }
                finished(ctx, q, item, r)
            }

            is AzuImgbedPolicy.Outcome.Retry -> q.update(item.id, ContentValues().apply {
                put("state", AzuImgbedQueue.WAITING)
                put("reason", if (r.status == null) "network" else "http_${r.status}")
                put("message", r.message)
                if (outcome.counted) put("tries", item.tries + 1) else put("checksum_retry", 1)
                put("next_at", now + outcome.delayMs)
                put("note", note)
            })

            AzuImgbedPolicy.Outcome.Unknown -> {
                q.update(item.id, ContentValues().apply { put("state", AzuImgbedQueue.UNKNOWN); put("reason", "unknown"); put("message", r.message); put("note", note) })
                batchFinished(ctx, q, item.batch)
            }

            is AzuImgbedPolicy.Outcome.Fail -> {
                q.update(item.id, ContentValues().apply { put("state", AzuImgbedQueue.FAILED); put("reason", outcome.code); put("message", r.message); put("note", note) })
                batchFinished(ctx, q, item.batch)
            }

            is AzuImgbedPolicy.Outcome.Hold -> {
                q.update(item.id, ContentValues().apply { put("state", AzuImgbedQueue.WAITING) })
                q.setHoldUntil(outcome.until)
                q.saveWindow(q.window().full(now))
            }

            is AzuImgbedPolicy.Outcome.PauseAll -> {
                q.update(item.id, ContentValues().apply { put("state", AzuImgbedQueue.WAITING); put("next_at", 0) })
                val kind = outcome.kind.name
                val firstTime = pauseKind != kind
                val day = if (AzuImgbed.isDaily(kind)) (if (AzuImgbed.isDaily(pauseKind)) q.pauseDay() else null) ?: AzuImgbedPolicy.taiwanDay(now) else null
                q.setPause(kind, outcome.until, r.message, day)
                if (firstTime) notifyPaused(ctx, q, kind, r.message)
            }
        }
    }

    private fun notifyPaused(ctx: Context, q: AzuImgbedQueue, kind: String, serverMessage: String?) {
        val title = AzuImgbed.pauseTitle(ctx, kind) ?: return
        val left = q.count(AzuImgbedQueue.WAITING)
        val lines = ArrayList<String>()
        if (AzuImgbed.isDaily(kind)) lines += ctx.getString(R.string.azu_imgbed_pause_daily_more, left)
        if (!serverMessage.isNullOrBlank()) lines += ctx.getString(R.string.azu_imgbed_server_says, serverMessage)
        AzuImgbed.notifyPause(ctx, title, lines.joinToString("\n").ifEmpty { null }, longFull = kind == AzuImgbedPolicy.PauseKind.LONG.name)
    }

    /** 傳好一個：單張一鍵、App 在最前面 → 自動複製；不然通知上有「複製網址」；批次全部做完 → 一則「複製全部」 */
    private fun finished(ctx: Context, q: AzuImgbedQueue, item: AzuImgbedQueue.Item, r: AzuImgbedClient.Response) {
        val bb = AzuPrefs.imgbedCopyBbcode(ctx)
        val text = (if (item.isVideo) r.page ?: r.url else if (bb) r.bbcode ?: r.url else r.url) ?: return
        val batch = q.byBatch(item.batch)
        if (batch.size <= 1) {
            if (item.autoCopy && AzuImgbed.appVisible()) {
                AzuImgbed.copy(ctx, text, ctx.getString(R.string.azu_imgbed_copied_url))
            } else {
                AzuImgbed.notifyDoneOne(ctx, item.name, text)
            }
        } else {
            batchFinished(ctx, q, item.batch)
        }
    }

    private fun batchFinished(ctx: Context, q: AzuImgbedQueue, batch: Long) {
        val items = q.byBatch(batch)
        if (items.size <= 1) return
        if (items.any { it.state == AzuImgbedQueue.WAITING || it.state == AzuImgbedQueue.UPLOADING }) return
        AzuImgbed.notifyDoneBatch(ctx, batch, items.count { it.state == AzuImgbedQueue.DONE }, items.count { it.state == AzuImgbedQueue.FAILED || it.state == AzuImgbedQueue.UNKNOWN })
    }
}

/** 通知上的按鈕：暫停、複製網址、複製全部、剩下的改成 30 天 */
class AzuImgbedReceiver : BroadcastReceiver() {
    companion object {
        const val PAUSE = "org.fossify.gallery.azu.IMGBED_PAUSE"
        const val COPY = "org.fossify.gallery.azu.IMGBED_COPY"
        const val COPY_ALL = "org.fossify.gallery.azu.IMGBED_COPY_ALL"
        const val SHORTEN = "org.fossify.gallery.azu.IMGBED_SHORTEN"
        const val EXTRA_TEXT = "text"
        const val EXTRA_BATCH = "batch"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        when (intent.action) {
            PAUSE -> AzuImgbed.pauseAll(app)
            COPY -> intent.getStringExtra(EXTRA_TEXT)?.let { AzuImgbed.copy(app, it, app.getString(R.string.azu_imgbed_copied_url)) }
            COPY_ALL -> {
                val batch = intent.getLongExtra(EXTRA_BATCH, -1)
                val pending = goAsync()
                org.fossify.commons.helpers.ensureBackgroundThread {
                    try {
                        val bb = AzuPrefs.imgbedCopyBbcode(app)
                        val lines = AzuImgbedQueue.get(app).byBatch(batch).filter { it.state == AzuImgbedQueue.DONE }.mapNotNull { it.copyText(bb) }
                        if (lines.isNotEmpty()) AzuImgbed.copy(app, lines.joinToString("\n"), app.getString(R.string.azu_imgbed_copied_all, lines.size))
                    } finally {
                        pending.finish()
                    }
                }
            }

            SHORTEN -> {
                val pending = goAsync()
                org.fossify.commons.helpers.ensureBackgroundThread {
                    try {
                        val q = AzuImgbedQueue.get(app)
                        q.shortenPending("30d")
                        if (q.pauseKind() == AzuImgbedPolicy.PauseKind.LONG.name) q.setPause(null, null, null)
                        AzuImgbed.cancelPauseNotification(app)
                        AzuImgbed.kick(app)
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }
}
