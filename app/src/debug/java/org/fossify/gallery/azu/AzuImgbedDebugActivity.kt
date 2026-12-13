package org.fossify.gallery.azu

import android.app.Activity
import android.os.Bundle
import android.util.Log
import java.io.File

/**
 * Azu 相簿 azu24：只有 debug 版有的測試入口（正式版沒有這個畫面），用 adb 設定假伺服器和假金鑰，見 tools/fake-imgbed/README.md。
 *   adb shell am start -n org.fossify.gallery.debug/org.fossify.gallery.azu.AzuImgbedDebugActivity --es url http://10.0.2.2:8787/api/upload --ez enable true
 * 可以用的 extra：
 *   url（空字串＝清掉）、timeout_ms、enable、hold、wifi_only、bbcode、
 *   key（假金鑰，直接加密存起來，不測）、clear_key、delete_keystore（只刪 Keystore 的鑰匙、留著加密檔：模擬換機）、
 *   enqueue（一個文字檔的路徑，裡面一行一個要傳的檔；不跳對話框，不能傳的略過）、single（enqueue 當成單張一鍵）、
 *   wake（暫停時間和 15 分鐘那一輪都當作到了，馬上再試）、reset（清空排隊和狀態）、dump（把排隊印到 logcat，tag AzuImgbedDebug，不含金鑰）
 * 不在 logcat 印金鑰；做完就關掉畫面。
 */
class AzuImgbedDebugActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = applicationContext
        val x = intent.extras ?: Bundle()
        Thread {
            try {
                run(app, x)
            } catch (e: Exception) {
                Log.w(TAG, "error " + e.javaClass.simpleName)
            }
        }.start()
        finish()
    }

    private fun run(app: android.content.Context, x: Bundle) {
        val q = AzuImgbedQueue.get(app)
        if (x.containsKey("url") || x.containsKey("timeout_ms")) {
            AzuImgbedEndpoint.set(app, x.getString("url") ?: AzuImgbedEndpoint.override(app), if (x.containsKey("timeout_ms")) x.getString("timeout_ms")?.toLongOrNull() ?: x.getLong("timeout_ms") else AzuImgbedEndpoint.fileTimeoutMs(app))
            Log.i(TAG, "url=" + AzuImgbedEndpoint.override(app) + " timeout=" + AzuImgbedEndpoint.fileTimeoutMs(app))
        }
        if (x.containsKey("enable")) AzuPrefs.setImgbedEnabled(app, x.getBoolean("enable"))
        x.getString("hold")?.let { AzuPrefs.setImgbedHold(app, it) }
        if (x.containsKey("wifi_only")) AzuPrefs.setImgbedWifiOnly(app, x.getBoolean("wifi_only"))
        if (x.containsKey("bbcode")) AzuPrefs.setImgbedCopyBbcode(app, x.getBoolean("bbcode"))
        if (x.getBoolean("clear_key")) AzuImgbedKey.store(app).clear()
        if (x.getBoolean("delete_keystore")) AzuImgbedKey.KeystoreSealer.destroy()
        x.getString("key")?.let {
            AzuImgbedKey.store(app).save(AzuImgbedKey.normalize(it))
            // 跟設定頁存金鑰的做法一樣：金鑰相關的暫停一併解除
            val kind = q.pauseKind()
            if (kind == AzuImgbed.NO_KEY || kind == AzuImgbedPolicy.PauseKind.KEY.name || kind == AzuImgbedPolicy.PauseKind.BANNED.name) {
                q.setPause(null, null, null)
                AzuImgbed.cancelPauseNotification(app)
            }
            Log.i(TAG, "key saved: " + AzuImgbedKey.store(app).shortName() + "…")
        }
        if (x.getBoolean("reset")) {
            AzuImgbed.stop(app)
            q.remove(q.all().map { it.id })
            q.setPause(null, null, null)
            q.setUserPaused(false)
            q.setHoldUntil(null)
            q.saveWindow(AzuImgbedPolicy.Window.EMPTY)
            Log.i(TAG, "reset")
        }
        x.getString("enqueue")?.let { listFile ->
            val paths = File(listFile).readLines().map { it.trim() }.filter { it.isNotEmpty() }
            val started = System.currentTimeMillis()
            val ok = ArrayList<AzuImgbedQueue.NewItem>()
            for (p in paths) {
                val f = File(p)
                when (val c = AzuImgbedPrepare.check(f)) {
                    is AzuImgbedPrepare.Check.Ok -> ok += AzuImgbedQueue.NewItem(p, null, f.name, if (c.format.video) "video" else "image", c.size, f.lastModified(), false)
                    is AzuImgbedPrepare.Check.Bad -> Log.i(TAG, "rejected ${f.name}: ${c.reason}")
                }
            }
            val checked = System.currentTimeMillis()
            q.add(ok, AzuPrefs.imgbedHold(app), autoCopy = x.getBoolean("single"))
            Log.i(TAG, "enqueue ${ok.size}/${paths.size}: check ${checked - started} ms, insert ${System.currentTimeMillis() - checked} ms")
        }
        if (x.getBoolean("wake")) {
            q.putState(mapOf(AzuImgbedQueue.S_PAUSE_UNTIL to q.pauseUntil()?.let { System.currentTimeMillis().toString() }, AzuImgbedQueue.S_HOLD_UNTIL to null))
            q.saveWindow(AzuImgbedPolicy.Window.EMPTY)
            AzuImgbed.stop(app)
            Log.i(TAG, "wake")
        }
        if (x.getBoolean("dump")) {
            val w = q.window()
            Log.i(TAG, "state pause=${q.pauseKind()} until=${q.pauseUntil()} day=${q.pauseDay()} user_paused=${q.userPaused()} hold_until=${q.holdUntil()} win=${w.start}/${w.count} running=${AzuImgbed.running.get()}")
            for (i in q.all().reversed()) {
                Log.i(TAG, "item ${i.id} ${i.name} state=${i.state} reason=${i.reason} tries=${i.tries} sent_all=${i.sentAll} next=${i.nextAt} url=${i.url} page=${i.page} expires=${i.expires} gps=${i.gpsWarn} note=${i.note} batch=${i.batch} hold=${i.hold} wifi=${i.wifi}")
            }
        }
        if (AzuPrefs.imgbedEnabled(app)) AzuImgbed.kick(app)
    }

    companion object {
        private const val TAG = "AzuImgbedDebug"
    }
}
