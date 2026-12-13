package org.fossify.gallery.azu

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.gallery.R
import org.fossify.gallery.activities.SimpleActivity
import java.io.File
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Azu 相簿：一鍵連結 azu-cat 帳號（2026-12-13，規格：規格-一鍵連結圖床帳號.md）。
 * 相簿產生 verifier（32 個安全亂數位元組）和 state，開瀏覽器到 azu-cat.com/app/link；使用者按允許後，
 * 網站把「一次性代碼」用 https://azu-cat.com/app/callback 帶回來（正式版是驗證過的 App Link；沒接到時網站備用頁的按鈕只開這個套件），
 * 相簿再用代碼＋verifier 換金鑰（PKCE：代碼被別的 App 看到也換不到）。金鑰從頭到尾不顯示、不經過剪貼簿。
 * - 每一次連結用 state 當索引存在 App 私人資料夾（noBackupFilesDir），10 分鐘有效；相簿在背景被系統關掉，回來照樣接得上。
 * - 換金鑰沒收到回應（斷網）時 verifier 留著可以重試；成功、代碼作廢、帳號停權才刪。
 * - install_id 只是「這個安裝」的標籤：同一支手機重新連結時網站會作廢舊的那把，不是安全憑證。
 */
object AzuImgbedLink {
    const val CLIENT = "azu-gallery"
    const val TTL_MS = 10 * 60 * 1000L
    private const val DIR = "azu_imgbed"
    private const val PENDING_FILE = "link_pending"
    private const val INSTALL_FILE = "install_id"
    private const val LINKED_FILE = "linked"
    private const val CALLBACK_HOST = "azu-cat.com"
    private const val CALLBACK_PATH = "/app/callback"
    private val CODE = Regex("^[A-Za-z0-9]{43}$")
    private val STATE = Regex("^[A-Za-z0-9_-]{22,128}$")
    private val VERIFIER = Regex("^[A-Za-z0-9._~-]{43,128}$")

    /** 每次 store(context) 都是新的 Store，鎖要放在這裡才鎖得住同一個檔 */
    private val LOCK = Any()

    private fun b64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    private fun random(rnd: SecureRandom, n: Int) = ByteArray(n).also { rnd.nextBytes(it) }

    /** PKCE 的 verifier：32 個安全亂數位元組 → 43 個字 */
    fun newVerifier(rnd: SecureRandom = SecureRandom()) = b64(random(rnd, 32))

    fun newState(rnd: SecureRandom = SecureRandom()) = b64(random(rnd, 24))

    /** S256：BASE64URL(SHA-256(verifier)) */
    fun challenge(verifier: String) = b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    fun linkUrl(origin: URL, challenge: String, state: String, install: String, device: String, pkg: String): String {
        fun e(s: String) = URLEncoder.encode(s, "UTF-8")
        val base = URL(origin.protocol, origin.host, origin.port, "/app/link").toString()
        return "$base?client=$CLIENT&method=S256&challenge=${e(challenge)}&state=${e(state)}&install=${e(install)}&device=${e(device.take(40))}&pkg=${e(pkg)}"
    }

    /** 網站帶回來的網址：只收 https://azu-cat.com/app/callback，代碼、state 格式要對 */
    data class Callback(val code: String, val state: String)

    fun parseCallback(scheme: String?, host: String?, path: String?, code: String?, state: String?): Callback? {
        if (scheme != "https" || host != CALLBACK_HOST || path != CALLBACK_PATH) return null
        if (code == null || state == null || !CODE.matches(code) || !STATE.matches(state)) return null
        return Callback(code, state)
    }

    /** 進行中的連結（以 state 為索引）、這個安裝的代號、「是用連結存的」標記；都放在 App 私人資料夾，不會被備份 */
    class Store(private val dir: File) {
        private val pending get() = File(dir, PENDING_FILE)

        private fun readAll(): MutableMap<String, Pair<String, Long>> = synchronized(LOCK) {
            val out = LinkedHashMap<String, Pair<String, Long>>()
            if (!pending.isFile) return out
            pending.readLines().forEach { line ->
                val p = line.split('\t')
                if (p.size == 3 && STATE.matches(p[0]) && VERIFIER.matches(p[1])) p[2].toLongOrNull()?.let { out[p[0]] = p[1] to it }
            }
            return out
        }

        private fun writeAll(map: Map<String, Pair<String, Long>>) = synchronized(LOCK) {
            dir.mkdirs()
            val tmp = File(dir, "$PENDING_FILE.tmp")
            tmp.writeText(map.entries.joinToString("") { "${it.key}\t${it.value.first}\t${it.value.second}\n" })
            if (!tmp.renameTo(pending)) {
                pending.delete()
                tmp.renameTo(pending)
            }
        }

        /** 新的一次連結：存好 verifier，順便清掉過期的；最多留 5 筆 */
        fun begin(state: String, verifier: String, now: Long) = synchronized(LOCK) {
            val map = readAll().filterValues { now - it.second in 0 until TTL_MS }.toMutableMap()
            map[state] = verifier to now
            while (map.size > 5) map.remove(map.keys.first())
            writeAll(map)
        }

        /** 拿這次的 verifier（不刪：換金鑰失敗還能重試）；過期或不是這支手機發出的回 null */
        fun verifierFor(state: String, now: Long): String? = synchronized(LOCK) { readAll() }[state]?.takeIf { now - it.second in 0 until TTL_MS }?.first

        fun finish(state: String) = synchronized(LOCK) {
            val map = readAll()
            if (map.remove(state) != null) writeAll(map)
        }

        fun installId(rnd: SecureRandom = SecureRandom()): String = synchronized(LOCK) {
            val f = File(dir, INSTALL_FILE)
            f.takeIf { it.isFile }?.readText()?.trim()?.takeIf { Regex("^[A-Za-z0-9_-]{16,64}$").matches(it) }?.let { return it }
            dir.mkdirs()
            return b64(random(rnd, 16)).also { f.writeText(it) }
        }

        /** 用連結存的金鑰：記下帳號名稱（顯示用）；手動貼、清除時拿掉 */
        fun setLinked(account: String?) {
            val f = File(dir, LINKED_FILE)
            if (account == null) f.delete() else {
                dir.mkdirs()
                f.writeText(account.replace('\n', ' ').take(100))
            }
        }

        fun linkedAccount(): String? = File(dir, LINKED_FILE).takeIf { it.isFile }?.readText()
    }

    fun store(context: Context) = Store(File(context.applicationContext.noBackupFilesDir, DIR))

    private fun endpoint(context: Context) = AzuImgbedClient.endpoint(AzuImgbedEndpoint.override(context))

    /** 設定頁按「連結 azu-cat 帳號」：開瀏覽器（不指定哪個瀏覽器，和平常的瀏覽器共用登入） */
    fun start(activity: BaseSimpleActivity) {
        val ep = endpoint(activity)
        val origin = AzuImgbedClient.sibling(ep, AzuImgbedEndpoint.DEBUG_ALLOWED, "/") ?: run {
            activity.toast(R.string.azu_imgbed_link_bad_endpoint)
            return
        }
        val s = store(activity)
        val verifier = newVerifier()
        val state = newState()
        s.begin(state, verifier, System.currentTimeMillis())
        val url = linkUrl(origin, challenge(verifier), state, s.installId(), Build.MODEL ?: "Android", activity.packageName)
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (e: ActivityNotFoundException) {
            activity.toast(R.string.azu_imgbed_link_no_browser)
        }
    }

    /** 取消連結：先請網站作廢這把，成功（或網站上本來就沒了）才清掉手機上的；連不上就問要不要只清手機上的 */
    fun unlink(activity: BaseSimpleActivity, onChanged: () -> Unit) {
        val key = AzuImgbedKey.store(activity)
        fun clearLocal() {
            ensureBackgroundThread {
                key.clear()
                store(activity).setLinked(null)
                val q = AzuImgbedQueue.get(activity)
                AzuImgbed.stop(activity)
                if (q.count(AzuImgbedQueue.WAITING) > 0 || q.count(AzuImgbedQueue.UPLOADING) > 0) q.setPause(AzuImgbed.NO_KEY, null, null)
                activity.runOnUiThread { onChanged() }
            }
        }
        ensureBackgroundThread {
            val k = key.load()
            val r = if (k == null) AzuImgbedClient.Revoke.ALREADY_GONE else AzuImgbedClient.selfRevoke(endpoint(activity), AzuImgbedEndpoint.DEBUG_ALLOWED, k)
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                when (r) {
                    AzuImgbedClient.Revoke.OK, AzuImgbedClient.Revoke.ALREADY_GONE -> {
                        clearLocal()
                        activity.toast(R.string.azu_imgbed_unlinked)
                    }

                    else -> activity.getAlertDialogBuilder()
                        .setPositiveButton(R.string.azu_imgbed_unlink_local) { _, _ ->
                            clearLocal()
                            activity.toast(R.string.azu_imgbed_unlinked_local)
                        }
                        .setNegativeButton(org.fossify.commons.R.string.cancel, null)
                        .apply { activity.setupDialogStuff(AzuImgbedText.messageView(activity, activity.getString(R.string.azu_imgbed_unlink_offline)), this) }
                }
            }
        }
    }
}

/**
 * 接 https://azu-cat.com/app/callback（App Link，或網站備用頁的 intent:// 按鈕）：檢查 state 是這支手機發出、還沒過期的，
 * 用代碼＋verifier 換金鑰、加密存好。畫面只有一個對話框，做完就關。
 */
class AzuImgbedLinkActivity : SimpleActivity() {
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 畫面被重建（系統收掉後回來）：上一次可能已經換好金鑰、這次連結的 verifier 也刪了，再處理一次會誤報「過期」
        val links = AzuImgbedLink.store(this)
        val key = AzuImgbedKey.store(this)
        val account = links.linkedAccount()
        if (savedInstanceState?.getBoolean(HANDLED) == true && account != null && key.state() == AzuImgbedKey.State.OK) {
            done(getString(R.string.azu_imgbed_linked_ok, account, key.shortName() ?: "azk_"))
        } else {
            handle(intent)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(HANDLED, true)
    }

    private companion object {
        const val HANDLED = "azu_link_handled"
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        if (busy) return
        val uri = intent?.data
        val cb = uri?.let { AzuImgbedLink.parseCallback(it.scheme, it.host, it.path, it.getQueryParameter("code"), it.getQueryParameter("state")) }
        val links = AzuImgbedLink.store(this)
        val verifier = cb?.let { links.verifierFor(it.state, System.currentTimeMillis()) }
        if (cb == null || verifier == null) {
            done(getString(R.string.azu_imgbed_link_expired))
            return
        }
        exchange(cb, verifier)
    }

    private fun exchange(cb: AzuImgbedLink.Callback, verifier: String) {
        busy = true
        val progress = getAlertDialogBuilder().setCancelable(false)
        var shown: androidx.appcompat.app.AlertDialog? = null
        setupDialogStuff(AzuImgbedText.messageView(this, getString(R.string.azu_imgbed_linking)), progress) { shown = it }
        val links = AzuImgbedLink.store(this)
        val keyStore = AzuImgbedKey.store(this)
        ensureBackgroundThread {
            val hadManualKey = keyStore.hasFile() && links.linkedAccount() == null
            val endpoint = AzuImgbedClient.endpoint(AzuImgbedEndpoint.override(this))
            val r = AzuImgbedClient.exchange(endpoint, AzuImgbedEndpoint.DEBUG_ALLOWED, cb.code, verifier)
            var saved = false
            if (r.result == AzuImgbedClient.Exchange.OK && r.key != null) {
                saved = try {
                    keyStore.save(r.key)
                    true
                } catch (e: Exception) {
                    false
                }
                if (saved) {
                    val account = listOfNotNull(r.account?.takeIf { it.isNotBlank() }, r.provider?.takeIf { it.isNotBlank() }?.let { "（$it）" }).joinToString("")
                    links.setLinked(account.ifEmpty { "azu-cat" })
                    links.finish(cb.state)
                    val q = AzuImgbedQueue.get(this)
                    val kind = q.pauseKind()
                    if (kind == AzuImgbed.NO_KEY || kind == AzuImgbedPolicy.PauseKind.KEY.name || kind == AzuImgbedPolicy.PauseKind.BANNED.name) {
                        q.setPause(null, null, null)
                        AzuImgbed.cancelPauseNotification(this)
                    }
                    AzuImgbed.kick(this)
                }
            }
            // 代碼作廢、用過、帳號停權：這次連結不能再用，verifier 刪掉；斷網、3 把滿了、其他錯誤：留著，可以重試
            if (r.result == AzuImgbedClient.Exchange.BAD_CODE || r.result == AzuImgbedClient.Exchange.BANNED) links.finish(cb.state)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                shown?.dismiss()
                busy = false
                val retry = { exchange(cb, verifier) }
                when {
                    saved -> done(
                        getString(R.string.azu_imgbed_linked_ok, links.linkedAccount() ?: "azu-cat", keyStore.shortName() ?: "azk_") +
                            if (hadManualKey) "\n\n" + getString(R.string.azu_imgbed_linked_old_manual) else ""
                    )

                    r.result == AzuImgbedClient.Exchange.OK -> done(getString(R.string.azu_imgbed_key_save_failed))
                    r.result == AzuImgbedClient.Exchange.BAD_CODE -> done(getString(R.string.azu_imgbed_link_expired))
                    r.result == AzuImgbedClient.Exchange.BANNED -> done(getString(R.string.azu_imgbed_key_banned))
                    r.result == AzuImgbedClient.Exchange.MAX -> done(r.message ?: getString(R.string.azu_imgbed_link_max), retry)
                    r.result == AzuImgbedClient.Exchange.NETWORK -> done(getString(R.string.azu_imgbed_key_network), retry)
                    else -> done(getString(R.string.azu_imgbed_key_other, r.message ?: "?"), retry)
                }
            }
        }
    }

    private fun done(text: String, retry: (() -> Unit)? = null) {
        val b = getAlertDialogBuilder()
            .setPositiveButton(org.fossify.commons.R.string.ok) { _, _ -> finish() }
            .setOnCancelListener { finish() }
        if (retry != null) b.setNeutralButton(R.string.azu_imgbed_link_retry) { _, _ -> retry() }
        setupDialogStuff(AzuImgbedText.messageView(this, text), b)
    }
}
