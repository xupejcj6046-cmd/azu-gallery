package org.fossify.gallery.azu

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.net.URL
import java.nio.file.Files
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList

/**
 * azu24：上傳程式對著電腦上的小伺服器（127.0.0.1）實際送檔：標頭、轉址不跟、送完才斷線、逾時、壞掉或超大的回應、測金鑰。
 * 假金鑰在這裡現場產生，不寫進任何檔案。
 */
class AzuImgbedClientTest {
    private lateinit var server: HttpServer
    private lateinit var other: HttpServer
    private lateinit var dir: File
    private val seen = CopyOnWriteArrayList<Map<String, String?>>()
    private val otherSeen = CopyOnWriteArrayList<Map<String, String?>>()
    private val key = "azk_" + (1..40).map { "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"[SecureRandom().nextInt(62)] }.joinToString("")

    @Volatile
    private var handler: (HttpExchange, ByteArray) -> Unit = { ex, _ -> reply(ex, 200, "{}") }

    private fun reply(ex: HttpExchange, status: Int, body: String, headers: Map<String, String> = emptyMap()) {
        val b = body.toByteArray()
        headers.forEach { (k, v) -> ex.responseHeaders.add(k, v) }
        ex.responseHeaders.add("Content-Type", "application/json")
        ex.sendResponseHeaders(status, if (b.isEmpty()) -1 else b.size.toLong())
        if (b.isNotEmpty()) ex.responseBody.use { it.write(b) } else ex.close()
    }

    private fun record(ex: HttpExchange, body: ByteArray) = mapOf(
        "method" to ex.requestMethod,
        "query" to ex.requestURI.rawQuery,
        "auth" to ex.requestHeaders.getFirst("Authorization"),
        "type" to ex.requestHeaders.getFirst("Content-Type"),
        "sha" to ex.requestHeaders.getFirst("X-Content-SHA256"),
        "origin" to ex.requestHeaders.getFirst("Origin"),
        "length" to body.size.toString(),
    )

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("azu_client_test").toFile()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/api/upload") { ex ->
                val body = ex.requestBody.readBytes()
                seen += record(ex, body)
                try {
                    handler(ex, body)
                } catch (e: Exception) {
                    ex.close()
                }
            }
            executor = java.util.concurrent.Executors.newCachedThreadPool()
            start()
        }
        other = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex ->
                otherSeen += record(ex, ex.requestBody.readBytes())
                reply(ex, 200, """{"url":"https://evil/x.jpg","page":"https://evil/x"}""")
            }
            start()
        }
    }

    @After
    fun tearDown() {
        server.stop(0)
        other.stop(0)
        dir.deleteRecursively()
    }

    private val endpoint get() = URL("http://127.0.0.1:${server.address.port}/api/upload")

    private fun file(size: Int = 5000) = File(dir, "a.jpg").apply { writeBytes(ByteArray(size) { (it % 251).toByte() }) }

    private fun upload(f: File = file(), call: AzuImgbedClient.Call = AzuImgbedClient.Call(), timeoutMs: Long = 30_000) =
        AzuImgbedClient.upload(endpoint, true, key, f, "image/jpeg", "image", "keep", AzuImgbedPrepare.sha256(f), call, timeoutMs)

    @Test
    fun 成功_標頭和本文都對_不送Origin() {
        handler = { ex, body ->
            reply(ex, 200, """{"id":"abc","kind":"image","url":"https://i.azu-cat.com/abc.jpg","page":"https://azu-cat.com/f/abc","bbcode":"[img=https://i.azu-cat.com/abc.jpg]","deleteUrl":"https://azu-cat.com/d/xyz","expires":null,"hold":"keep","size":${body.size}}""")
        }
        val f = file()
        val r = upload(f)
        assertEquals(200, r.status)
        assertTrue(r.jsonOk)
        assertTrue(r.sentAll)
        assertEquals("https://i.azu-cat.com/abc.jpg", r.url)
        assertEquals("[img=https://i.azu-cat.com/abc.jpg]", r.bbcode)
        assertNull(r.expires)
        assertEquals(AzuImgbedPolicy.Outcome.Done, AzuImgbedPolicy.classify(r.attempt(), 1, false, 0))
        val req = seen.single()
        assertEquals("POST", req["method"])
        assertEquals("kind=image&hold=keep", req["query"])
        assertEquals("Bearer $key", req["auth"])
        assertEquals("image/jpeg", req["type"])
        assertEquals(AzuImgbedPrepare.sha256(f), req["sha"])
        assertNull(req["origin"])
        assertEquals("5000", req["length"])
        assertFalse("金鑰不能在網址上", req["query"]!!.contains("azk_"))
    }

    @Test
    fun 轉址不跟過去_金鑰沒有送到別的主機() {
        handler = { ex, _ -> reply(ex, 302, "", mapOf("Location" to "http://127.0.0.1:${other.address.port}/steal")) }
        val r = upload()
        assertEquals(302, r.status)
        assertEquals(AzuImgbedPolicy.Outcome.Fail("redirect"), AzuImgbedPolicy.classify(r.attempt(), 1, false, 0))
        Thread.sleep(200)
        assertTrue("轉址的目標一個請求都不能收到", otherSeen.isEmpty())
    }

    @Test
    fun 只送到允許的主機() {
        assertFalse(AzuImgbedClient.isAllowed(URL("https://azu-cat.com.evil.com/api/upload"), false))
        assertFalse(AzuImgbedClient.isAllowed(URL("https://evil.com/api/upload"), true))
        assertFalse(AzuImgbedClient.isAllowed(URL("http://azu-cat.com/api/upload"), false))
        assertFalse(AzuImgbedClient.isAllowed(URL("https://azu-cat.com:8443/api/upload"), false))
        assertFalse(AzuImgbedClient.isAllowed(URL("https://user@azu-cat.com/api/upload"), false))
        assertFalse("正式版不准本機", AzuImgbedClient.isAllowed(URL("http://10.0.2.2:8787/api/upload"), false))
        assertTrue(AzuImgbedClient.isAllowed(URL("https://azu-cat.com/api/upload"), false))
        assertTrue(AzuImgbedClient.isAllowed(URL("http://10.0.2.2:8787/api/upload"), true))
        // 覆寫網址只收本機測試主機，其他退回正式網址
        assertEquals(AzuImgbedClient.RELEASE_URL, AzuImgbedClient.endpoint("https://evil.com/api/upload").toString())
        assertEquals(AzuImgbedClient.RELEASE_URL, AzuImgbedClient.endpoint(null).toString())
        assertEquals("http://10.0.2.2:8787/api/upload", AzuImgbedClient.endpoint("http://10.0.2.2:8787/api/upload").toString())
        // 不允許的主機：連線都不開
        val r = AzuImgbedClient.upload(URL("http://203.0.113.9/api/upload"), true, key, file(), "image/jpeg", "image", "keep", "0".repeat(64), AzuImgbedClient.Call())
        assertNull(r.status)
        assertEquals("host", r.reason)
    }

    @Test
    fun 送完才斷線_標待確認不自動重傳() {
        handler = { ex, _ -> ex.close() } // 收完整個檔，不回應就斷線
        val r = upload()
        assertNull(r.status)
        assertTrue(r.sentAll)
        assertEquals(AzuImgbedPolicy.Outcome.Unknown, AzuImgbedPolicy.classify(r.attempt(), 1, false, 0))
    }

    @Test
    fun 收完不回應_逾時也是待確認() {
        handler = { ex, _ -> Thread.sleep(3000); reply(ex, 200, "{}") }
        val call = AzuImgbedClient.Call()
        val started = System.currentTimeMillis()
        val r = upload(call = call, timeoutMs = 800)
        assertTrue(System.currentTimeMillis() - started < 2500)
        assertTrue(call.timedOut)
        assertNull(r.status)
        assertTrue(r.sentAll)
        assertEquals("Timeout", r.error)
    }

    @Test
    fun 錯誤回應_讀出reason和中文訊息() {
        handler = { ex, _ -> reply(ex, 429, """{"error":"今天的額度用完了","reason":"keyday"}""") }
        val r = upload()
        assertEquals(429, r.status)
        assertEquals("keyday", r.reason)
        assertEquals("今天的額度用完了", r.message)
        assertTrue(AzuImgbedPolicy.classify(r.attempt(), 1, false, 0) is AzuImgbedPolicy.Outcome.PauseAll)
    }

    @Test
    fun 成功但JSON壞掉或超大_當作待確認() {
        handler = { ex, _ -> reply(ex, 200, "{not json") }
        val bad = upload()
        assertFalse(bad.jsonOk)
        assertEquals(AzuImgbedPolicy.Outcome.Unknown, AzuImgbedPolicy.classify(bad.attempt(), 1, false, 0))
        handler = { ex, _ -> reply(ex, 200, """{"url":"https://i.azu-cat.com/a.jpg","page":"https://azu-cat.com/f/a","pad":"${"x".repeat(100_000)}"}""") }
        val big = upload()
        assertFalse(big.jsonOk)
        assertEquals("BodyTooLarge", big.error)
        handler = { ex, _ -> reply(ex, 200, """{"url":"javascript:alert(1)","page":"x"}""") }
        assertFalse("網址不是 http(s) 的不收", upload().jsonOk)
    }

    @Test
    fun 伺服器502不是JSON_送完的當待確認() {
        handler = { ex, _ -> ex.responseHeaders.add("Content-Type", "text/html"); val b = "<html>bad gateway</html>".toByteArray(); ex.sendResponseHeaders(502, b.size.toLong()); ex.responseBody.use { it.write(b) } }
        val r = upload()
        assertEquals(502, r.status)
        assertFalse(r.jsonOk)
        assertEquals(AzuImgbedPolicy.Outcome.Unknown, AzuImgbedPolicy.classify(r.attempt(), 1, false, 0))
    }

    @Test
    fun 取消就斷線_沒送完() {
        val call = AzuImgbedClient.Call()
        call.cancel()
        val r = upload(call = call)
        assertNull(r.status)
        assertFalse(r.sentAll)
    }

    @Test
    fun 測金鑰_送空本文() {
        handler = { ex, body ->
            when {
                body.isNotEmpty() -> reply(ex, 400, """{"error":"x"}""")
                ex.requestHeaders.getFirst("Authorization") == "Bearer $key" -> reply(ex, 411, """{"error":"沒有收到檔案"}""")
                else -> reply(ex, 401, """{"error":"金鑰不對","reason":"key"}""")
            }
        }
        assertEquals(AzuImgbedClient.KeyCheck.OK, AzuImgbedClient.testKey(endpoint, true, key).first)
        assertEquals(AzuImgbedClient.KeyCheck.BAD_KEY, AzuImgbedClient.testKey(endpoint, true, "azk_" + "Z".repeat(40)).first)
        assertTrue(seen.all { it["length"] == "0" && it["query"] == null })
        handler = { ex, _ -> reply(ex, 403, """{"error":"停權","reason":"banned"}""") }
        assertEquals(AzuImgbedClient.KeyCheck.BANNED, AzuImgbedClient.testKey(endpoint, true, key).first)
        server.stop(0)
        assertEquals(AzuImgbedClient.KeyCheck.NETWORK, AzuImgbedClient.testKey(endpoint, true, key).first)
    }

    @Test
    fun 迷你JSON() {
        val m = AzuMiniJson.parseObject("""{"a":"x\"y\\z中","n":12,"f":1.5,"t":true,"z":null,"arr":[1,{"b":false}],"o":{}}""")
        assertEquals("x\"y\\z中", m["a"])
        assertEquals(12L, m["n"])
        assertEquals(1.5, m["f"])
        assertEquals(true, m["t"])
        assertTrue(m.containsKey("z") && m["z"] == null)
        for (bad in listOf("", "[]", "{", "{\"a\":}", "{\"a\":1,}", "{\"a\":1} x", "{'a':1}", "{\"a\":tru}")) {
            try {
                AzuMiniJson.parseObject(bad)
                throw AssertionError("應該讀不了：$bad")
            } catch (e: AzuMiniJson.Bad) {
            } catch (e: NumberFormatException) {
            }
        }
        // 很深的巢狀不會讓程式當掉
        try {
            AzuMiniJson.parseObject("{\"a\":" + "[".repeat(5000) + "]".repeat(5000) + "}")
            throw AssertionError()
        } catch (e: AzuMiniJson.Bad) {
        }
    }
}
