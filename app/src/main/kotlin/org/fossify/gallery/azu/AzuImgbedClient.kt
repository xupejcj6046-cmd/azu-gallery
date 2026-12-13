package org.fossify.gallery.azu

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Azu 相簿 azu24：把一個檔送到圖床（POST /api/upload，一個請求一個原始檔，不包成表單）。
 * - 只送到寫死的 https://azu-cat.com/api/upload；正式版不能改網址（避免被騙把金鑰送到別的地方），
 *   送出前再核對一次主機名稱一字不差。只有 debug 版能改成本機測試伺服器（見 AzuImgbedEndpoint，正式版沒有那段程式）。
 * - 關掉自動轉址，收到任何 3xx 都當失敗、不重送；不送 Origin；憑證照系統預設驗證，不自己放寬。
 * - 金鑰只放在 Authorization 標頭（伺服器不收放在網址的金鑰）。這裡不 Log 任何標頭；
 *   回傳的錯誤只有狀態碼、reason、伺服器的中文訊息和例外的類別名，不放標頭、網址參數、金鑰、回應原文。
 * - 固定長度邊讀邊送（95 MB 的影片也不整個讀進記憶體）；每個檔最多 50 分鐘，到了就斷線。
 * - 記下「檔案是不是已經整個送出去」：送完才斷線的，伺服器可能已經存好（規格：標「待確認」，不自動重傳）。
 */
object AzuImgbedClient {
    const val RELEASE_URL = "https://azu-cat.com/api/upload"
    private const val RELEASE_HOST = "azu-cat.com"

    /** debug 版才能用的本機測試伺服器；清單放在 debug 版的 AzuImgbedEndpoint，正式版是空的（正式版安裝檔裡不留本機網址） */
    private val DEBUG_HOSTS get() = AzuImgbedEndpoint.DEBUG_HOSTS

    private const val CONNECT_TIMEOUT_MS = 20_000
    private const val READ_TIMEOUT_MS = 120_000
    private const val MAX_RESPONSE_BYTES = 64 * 1024

    private val watchdog = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "azu-imgbed-timeout").apply { isDaemon = true } }

    /**
     * 要送去哪裡。override 只有 debug 版會給（正式版的 AzuImgbedEndpoint 一律回傳 null）；
     * 給了也只接受本機測試的主機，其他一律退回正式網址。
     */
    fun endpoint(override: String?): URL {
        if (override != null) {
            val url = try {
                URL(override)
            } catch (e: Exception) {
                null
            }
            if (url != null && (url.protocol == "http" || url.protocol == "https") && url.host in DEBUG_HOSTS && url.path == "/api/upload") return url
        }
        return URL(RELEASE_URL)
    }

    /** 送出前再核對一次：正式網址一字不差，或（只有 debug 版）本機測試伺服器 */
    fun isAllowed(url: URL, debugAllowed: Boolean): Boolean {
        if (url.protocol == "https" && url.host == RELEASE_HOST && (url.port == -1 || url.port == 443) && url.path == "/api/upload" && url.userInfo == null) return true
        return debugAllowed && url.host in DEBUG_HOSTS && url.path == "/api/upload"
    }

    /** 一次上傳；cancel() 會斷線（使用者按暫停、系統停止工作、超過 50 分鐘） */
    class Call {
        @Volatile
        var conn: HttpURLConnection? = null

        @Volatile
        var cancelled = false

        @Volatile
        var timedOut = false

        fun cancel() {
            cancelled = true
            try {
                conn?.disconnect()
            } catch (ignored: Exception) {
            }
        }
    }

    class Response(
        /** null＝沒拿到回應（連不上、斷線、逾時） */
        val status: Int?,
        val reason: String? = null,
        /** 伺服器的中文訊息（JSON 的 error），原樣顯示給使用者 */
        val message: String? = null,
        val jsonOk: Boolean = false,
        val sentAll: Boolean = false,
        val url: String? = null,
        val page: String? = null,
        val bbcode: String? = null,
        val deleteUrl: String? = null,
        val expires: Long? = null,
        val gpsRemoved: Boolean = false,
        /** 出錯時的例外類別名（不放訊息內容） */
        val error: String? = null,
    ) {
        fun attempt() = AzuImgbedPolicy.Attempt(status, reason, jsonOk, sentAll)
    }

    /**
     * 送一個檔。key 只在這個函式的參數和標頭裡，不存起來。
     * kind：image／video；hold：保存時間（1d、7d、30d、90d、365d、keep）；sha256：送出那個檔的指紋（64 個小寫十六進位字）。
     */
    fun upload(
        endpoint: URL,
        debugAllowed: Boolean,
        key: String,
        file: File,
        mime: String,
        kind: String,
        hold: String,
        sha256: String,
        call: Call,
        timeoutMs: Long = AzuImgbedPolicy.FILE_TIMEOUT_MS,
        onProgress: (sent: Long, total: Long) -> Unit = { _, _ -> },
    ): Response {
        require(hold in AzuImgbedPolicy.HOLDS && (kind == "image" || kind == "video") && sha256.matches(Regex("^[0-9a-f]{64}$")))
        val url = URL(endpoint.protocol, endpoint.host, endpoint.port, endpoint.path + "?kind=$kind&hold=$hold")
        if (!isAllowed(url, debugAllowed)) return Response(null, reason = "host", error = "HostNotAllowed")
        val length = file.length()
        var sentAll = false
        val timer: ScheduledFuture<*> = watchdog.schedule({ call.timedOut = true; call.cancel() }, timeoutMs, TimeUnit.MILLISECONDS)
        var conn: HttpURLConnection? = null
        try {
            conn = url.openConnection() as HttpURLConnection
            call.conn = conn
            if (call.cancelled) return Response(null, error = "Cancelled")
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(length)
            conn.setRequestProperty("Authorization", "Bearer $key")
            conn.setRequestProperty("Content-Type", mime)
            conn.setRequestProperty("X-Content-SHA256", sha256)
            conn.setRequestProperty("Accept", "application/json")
            try {
                file.inputStream().use { input ->
                    conn.outputStream.use { out ->
                        val buf = ByteArray(64 * 1024)
                        var sent = 0L
                        var lastReport = 0L
                        while (true) {
                            val r = input.read(buf)
                            if (r < 0) break
                            if (call.cancelled) throw IOException("cancelled")
                            out.write(buf, 0, r)
                            sent += r
                            if (sent - lastReport >= 256 * 1024 || sent == length) {
                                lastReport = sent
                                onProgress(sent, length)
                            }
                        }
                        if (sent != length) throw IOException("file changed")
                        out.flush()
                    }
                }
                sentAll = true
            } catch (e: IOException) {
                // 送到一半被拒（例如伺服器先回了錯誤再關連線）：看看拿不拿得到狀態碼
                if (call.cancelled) return Response(null, sentAll = false, error = if (call.timedOut) "Timeout" else "Cancelled")
                val early = try {
                    conn.responseCode
                } catch (e2: Exception) {
                    -1
                }
                if (early <= 0) return Response(null, sentAll = false, error = e.javaClass.simpleName)
                return read(conn, early, sentAll = false)
            }
            val status = try {
                conn.responseCode
            } catch (e: IOException) {
                return Response(null, sentAll = true, error = if (call.timedOut) "Timeout" else e.javaClass.simpleName)
            }
            return read(conn, status, sentAll = true)
        } catch (e: IOException) {
            return Response(null, sentAll = sentAll, error = if (call.timedOut) "Timeout" else e.javaClass.simpleName)
        } catch (e: SecurityException) {
            return Response(null, sentAll = sentAll, error = e.javaClass.simpleName)
        } finally {
            timer.cancel(false)
            call.conn = null
            try {
                conn?.disconnect()
            } catch (ignored: Exception) {
            }
        }
    }

    private fun read(conn: HttpURLConnection, status: Int, sentAll: Boolean): Response {
        if (status in 300..399) return Response(status, reason = "redirect", sentAll = sentAll) // 不讀、不跟過去
        val body = try {
            val stream = if (status >= 400) conn.errorStream else conn.inputStream
            stream?.let { readLimited(it) }
        } catch (e: IOException) {
            null
        }
        val json = body?.let {
            try {
                AzuMiniJson.parseObject(String(it, Charsets.UTF_8))
            } catch (e: Exception) {
                null
            }
        }
        if (json == null) return Response(status, jsonOk = false, sentAll = sentAll, error = if (body == null) "BodyTooLarge" else "BadJson")
        val reason = json["reason"] as? String
        val message = (json["error"] as? String)?.take(300)
        if (status in 200..299) {
            val url = json["url"] as? String
            val page = json["page"] as? String
            val ok = url != null && page != null && (url.startsWith("https://") || url.startsWith("http://"))
            return Response(
                status, reason, message, jsonOk = ok, sentAll = sentAll,
                url = url, page = page, bbcode = json["bbcode"] as? String, deleteUrl = json["deleteUrl"] as? String,
                expires = (json["expires"] as? Number)?.toLong(), gpsRemoved = json["gpsRemoved"] == true,
            )
        }
        return Response(status, reason, message, jsonOk = message != null || reason != null, sentAll = sentAll)
    }

    /** 最多讀 64 KB；超過就當作回應不對（回傳 null） */
    private fun readLimited(input: InputStream): ByteArray? = input.use { inp ->
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val r = inp.read(buf)
            if (r < 0) break
            out.write(buf, 0, r)
            if (out.size() > MAX_RESPONSE_BYTES) return null
        }
        out.toByteArray()
    }

    enum class KeyCheck { OK, BAD_KEY, BANNED, NETWORK, OTHER }

    // ---------- 一鍵連結（2026-12-13）：跟上傳一樣只送到 azu-cat.com（debug 版另外可以是本機測試伺服器），不跟轉址、不 Log ----------

    /** 上傳網址換成同一台主機的其他路徑（一鍵連結、取消連結用）；主機不對就回 null */
    fun sibling(endpoint: URL, debugAllowed: Boolean, path: String): URL? {
        val ok = (endpoint.protocol == "https" && endpoint.host == RELEASE_HOST && (endpoint.port == -1 || endpoint.port == 443) && endpoint.userInfo == null) ||
            (debugAllowed && endpoint.host in DEBUG_HOSTS)
        return if (ok) URL(endpoint.protocol, endpoint.host, endpoint.port, path) else null
    }

    enum class Exchange { OK, BAD_CODE, MAX, BANNED, NETWORK, OTHER }

    class ExchangeResult(val result: Exchange, val key: String? = null, val account: String? = null, val provider: String? = null, val message: String? = null)

    /** 拿一次性代碼＋verifier 換上傳金鑰（POST /api/app/token）。code、verifier 呼叫前已經檢查過格式（只有英數和 -_.~），直接放進 JSON */
    fun exchange(endpoint: URL, debugAllowed: Boolean, code: String, verifier: String): ExchangeResult {
        val url = sibling(endpoint, debugAllowed, "/api/app/token") ?: return ExchangeResult(Exchange.OTHER)
        var conn: HttpURLConnection? = null
        return try {
            val body = "{\"code\":\"$code\",\"verifier\":\"$verifier\"}".toByteArray(Charsets.UTF_8)
            conn = url.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = 30_000
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(body.size)
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "application/json")
            conn.outputStream.use { it.write(body) }
            val status = conn.responseCode
            if (status in 300..399) return ExchangeResult(Exchange.OTHER, message = "HTTP $status")
            val raw = (if (status >= 400) conn.errorStream else conn.inputStream)?.let { readLimited(it) }
            val json = raw?.let { runCatching { AzuMiniJson.parseObject(String(it, Charsets.UTF_8)) }.getOrNull() } ?: return ExchangeResult(Exchange.OTHER, message = "HTTP $status")
            val message = (json["error"] as? String)?.take(300)
            val key = json["key"] as? String
            when {
                status == 200 && key != null && AzuImgbedKey.isValidFormat(key) ->
                    ExchangeResult(Exchange.OK, key, (json["account"] as? String)?.take(64), (json["provider"] as? String)?.take(20))
                status == 400 && json["reason"] == "code" -> ExchangeResult(Exchange.BAD_CODE, message = message)
                status == 409 && json["reason"] == "max" -> ExchangeResult(Exchange.MAX, message = message)
                status == 403 && json["reason"] == "banned" -> ExchangeResult(Exchange.BANNED, message = message)
                else -> ExchangeResult(Exchange.OTHER, message = message ?: "HTTP $status")
            }
        } catch (e: IOException) {
            ExchangeResult(Exchange.NETWORK)
        } finally {
            try {
                conn?.disconnect()
            } catch (ignored: Exception) {
            }
        }
    }

    enum class Revoke { OK, ALREADY_GONE, NETWORK, OTHER }

    /** 取消連結：用金鑰作廢這一把（POST /api/keys/self-revoke）。401＝網站上已經沒有這把 */
    fun selfRevoke(endpoint: URL, debugAllowed: Boolean, key: String): Revoke {
        val url = sibling(endpoint, debugAllowed, "/api/keys/self-revoke") ?: return Revoke.OTHER
        var conn: HttpURLConnection? = null
        return try {
            conn = url.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = 30_000
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(0)
            conn.setRequestProperty("Authorization", "Bearer $key")
            conn.setRequestProperty("Accept", "application/json")
            conn.outputStream.close()
            when (conn.responseCode) {
                200 -> Revoke.OK
                401 -> Revoke.ALREADY_GONE
                else -> Revoke.OTHER
            }
        } catch (e: IOException) {
            Revoke.NETWORK
        } finally {
            try {
                conn?.disconnect()
            } catch (ignored: Exception) {
            }
        }
    }

    /**
     * 測試金鑰：送一個空本文的請求（Content-Length: 0）。金鑰不對回 401、對的話回 411「沒有收到檔案」，
     * 圖床在檢查長度之後才扣 15 分鐘的名額，所以不會用掉名額。
     */
    fun testKey(endpoint: URL, debugAllowed: Boolean, key: String): Pair<KeyCheck, String?> {
        val url = URL(endpoint.protocol, endpoint.host, endpoint.port, endpoint.path)
        if (!isAllowed(url, debugAllowed)) return KeyCheck.OTHER to null
        var conn: HttpURLConnection? = null
        return try {
            conn = url.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = 30_000
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(0)
            conn.setRequestProperty("Authorization", "Bearer $key")
            conn.setRequestProperty("Accept", "application/json")
            conn.outputStream.close()
            val status = conn.responseCode
            val r = read(conn, status, sentAll = true)
            when {
                status == 411 -> KeyCheck.OK to null
                status == 401 -> KeyCheck.BAD_KEY to r.message
                status == 403 && r.reason == "banned" -> KeyCheck.BANNED to r.message
                else -> KeyCheck.OTHER to (r.message ?: "HTTP $status")
            }
        } catch (e: IOException) {
            KeyCheck.NETWORK to null
        } finally {
            try {
                conn?.disconnect()
            } catch (ignored: Exception) {
            }
        }
    }
}

/** 很小的 JSON 讀取器（只用來讀圖床的回應；android 內建的 org.json 在電腦上的測試裡不能用） */
object AzuMiniJson {
    class Bad : Exception()

    fun parseObject(text: String): Map<String, Any?> {
        val p = Parser(text)
        p.ws()
        val v = p.value(0)
        p.ws()
        if (p.i != text.length || v !is Map<*, *>) throw Bad()
        @Suppress("UNCHECKED_CAST")
        return v as Map<String, Any?>
    }

    private class Parser(val s: String) {
        var i = 0

        fun ws() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        fun value(depth: Int): Any? {
            if (depth > 20) throw Bad()
            ws()
            if (i >= s.length) throw Bad()
            return when (s[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> str()
                't' -> lit("true", true)
                'f' -> lit("false", false)
                'n' -> lit("null", null)
                else -> num()
            }
        }

        fun lit(word: String, v: Any?): Any? {
            if (!s.startsWith(word, i)) throw Bad()
            i += word.length
            return v
        }

        fun num(): Number {
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
            val t = s.substring(start, i)
            if (t.isEmpty()) throw Bad()
            return t.toLongOrNull() ?: t.toDoubleOrNull() ?: throw Bad()
        }

        fun str(): String {
            i++ // "
            val sb = StringBuilder()
            while (true) {
                if (i >= s.length) throw Bad()
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= s.length) throw Bad()
                        when (val e = s[i++]) {
                            '"', '\\', '/' -> sb.append(e)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) throw Bad()
                                sb.append(s.substring(i, i + 4).toInt(16).toChar())
                                i += 4
                            }

                            else -> throw Bad()
                        }
                    }

                    else -> sb.append(c)
                }
            }
        }

        fun obj(depth: Int): Map<String, Any?> {
            i++ // {
            val m = LinkedHashMap<String, Any?>()
            ws()
            if (i < s.length && s[i] == '}') {
                i++
                return m
            }
            while (true) {
                ws()
                if (i >= s.length || s[i] != '"') throw Bad()
                val k = str()
                ws()
                if (i >= s.length || s[i] != ':') throw Bad()
                i++
                m[k] = value(depth + 1)
                ws()
                if (i >= s.length) throw Bad()
                when (s[i++]) {
                    ',' -> continue
                    '}' -> return m
                    else -> throw Bad()
                }
            }
        }

        fun arr(depth: Int): List<Any?> {
            i++ // [
            val l = ArrayList<Any?>()
            ws()
            if (i < s.length && s[i] == ']') {
                i++
                return l
            }
            while (true) {
                l += value(depth + 1)
                ws()
                if (i >= s.length) throw Bad()
                when (s[i++]) {
                    ',' -> continue
                    ']' -> return l
                    else -> throw Bad()
                }
            }
        }
    }
}
