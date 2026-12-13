package org.fossify.gallery.azu

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.net.URL
import java.net.URLDecoder
import java.nio.file.Files

/** 一鍵連結（2026-12-13）：PKCE、進行中的連結（相簿被關掉也接得上）、回傳網址檢查、換金鑰的回應 */
class AzuImgbedLinkTest {
    private lateinit var dir: File
    private var server: HttpServer? = null

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("azu_link_test").toFile()
    }

    @After
    fun tearDown() {
        server?.stop(0)
        dir.deleteRecursively()
    }

    @Test
    fun PKCE_S256_照RFC7636附錄B的範例() {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", AzuImgbedLink.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
    }

    @Test
    fun verifier和state_安全亂數_長度和字元合規定_每次不一樣() {
        val v1 = AzuImgbedLink.newVerifier()
        val v2 = AzuImgbedLink.newVerifier()
        assertTrue(Regex("^[A-Za-z0-9_-]{43}$").matches(v1))
        assertNotEquals(v1, v2)
        val s = AzuImgbedLink.newState()
        assertTrue(Regex("^[A-Za-z0-9_-]{32}$").matches(s))
        assertTrue(Regex("^[A-Za-z0-9_-]{43}$").matches(AzuImgbedLink.challenge(v1)))
    }

    @Test
    fun 開瀏覽器的網址_參數齊全_型號會編碼() {
        val u = AzuImgbedLink.linkUrl(URL("https://azu-cat.com/"), "C".repeat(43), "S".repeat(32), "I".repeat(22), "Pixel 7 & <x>", "com.azucat.gallery")
        assertTrue(u, u.startsWith("https://azu-cat.com/app/link?client=azu-gallery&method=S256&challenge="))
        val q = URL(u).query.split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        assertEquals("C".repeat(43), q["challenge"])
        assertEquals("S".repeat(32), q["state"])
        assertEquals("I".repeat(22), q["install"])
        assertEquals("Pixel 7 & <x>", q["device"])
        assertEquals("com.azucat.gallery", q["pkg"])
        assertEquals("http://10.0.2.2:8787/app/link", AzuImgbedLink.linkUrl(URL("http://10.0.2.2:8787/"), "c", "s", "i", "d", "p").substringBefore('?'))
    }

    @Test
    fun 回傳網址_只收azu_cat的app_callback_代碼和state格式要對() {
        val code = "A".repeat(43)
        val state = "s".repeat(32)
        assertEquals(AzuImgbedLink.Callback(code, state), AzuImgbedLink.parseCallback("https", "azu-cat.com", "/app/callback", code, state))
        assertNull(AzuImgbedLink.parseCallback("http", "azu-cat.com", "/app/callback", code, state))
        assertNull(AzuImgbedLink.parseCallback("https", "evil.com", "/app/callback", code, state))
        assertNull(AzuImgbedLink.parseCallback("https", "azu-cat.com.evil.com", "/app/callback", code, state))
        assertNull(AzuImgbedLink.parseCallback("https", "azu-cat.com", "/app/callback/x", code, state))
        assertNull(AzuImgbedLink.parseCallback("https", "azu-cat.com", "/app/callback", code.dropLast(1), state))
        assertNull(AzuImgbedLink.parseCallback("https", "azu-cat.com", "/app/callback", code, "short"))
        assertNull(AzuImgbedLink.parseCallback("https", "azu-cat.com", "/app/callback", null, state))
        assertNull(AzuImgbedLink.parseCallback("https", "azu-cat.com", "/app/callback", code + "\n", state))
    }

    @Test
    fun 進行中的連結_存檔後重開還在_過期或別人的state拿不到() {
        val now = 1_000_000L
        val a = AzuImgbedLink.Store(dir)
        val v = AzuImgbedLink.newVerifier()
        val s = AzuImgbedLink.newState()
        a.begin(s, v, now)
        // 相簿被系統關掉：重新建一個 Store（同一個資料夾）照樣拿得到
        val b = AzuImgbedLink.Store(dir)
        assertEquals(v, b.verifierFor(s, now + 60_000))
        assertNull("不是這支手機發出的", b.verifierFor(AzuImgbedLink.newState(), now))
        assertNull("超過 10 分鐘", b.verifierFor(s, now + AzuImgbedLink.TTL_MS))
        assertNull("時間倒退（改過時鐘）也不收", b.verifierFor(s, now - 1))
        assertEquals("拿了不會刪（換失敗可以重試）", v, b.verifierFor(s, now + 1))
        b.finish(s)
        assertNull(b.verifierFor(s, now + 1))
    }

    @Test
    fun 同時好幾筆_各自接得回來_最多留5筆_過期的順便清掉() {
        val st = AzuImgbedLink.Store(dir)
        val now = 5_000_000L
        val old = AzuImgbedLink.newState()
        st.begin(old, AzuImgbedLink.newVerifier(), now - AzuImgbedLink.TTL_MS - 1)
        val pairs = (1..6).map { AzuImgbedLink.newState() to AzuImgbedLink.newVerifier() }
        pairs.forEachIndexed { i, (s, v) -> st.begin(s, v, now + i) }
        assertNull("第一筆被擠掉", st.verifierFor(pairs[0].first, now + 10))
        pairs.drop(1).forEach { (s, v) -> assertEquals(v, st.verifierFor(s, now + 10)) }
        assertTrue(File(dir, "link_pending").readLines().none { it.startsWith(old) })
    }

    @Test
    fun 壞掉的暫存檔_不當機_當作沒有() {
        dir.mkdirs()
        File(dir, "link_pending").writeText("亂碼\n\t\t\nabc\tdef\tghi\n" + "s".repeat(32) + "\t短\t1\n")
        val st = AzuImgbedLink.Store(dir)
        assertNull(st.verifierFor("s".repeat(32), 1))
        val s = AzuImgbedLink.newState()
        st.begin(s, AzuImgbedLink.newVerifier(), 10)
        assertTrue(st.verifierFor(s, 11) != null)
    }

    @Test
    fun 安裝代號_第一次產生_之後都一樣_連結標記() {
        val st = AzuImgbedLink.Store(dir)
        val id = st.installId()
        assertTrue(Regex("^[A-Za-z0-9_-]{22}$").matches(id))
        assertEquals(id, AzuImgbedLink.Store(dir).installId())
        assertNull(st.linkedAccount())
        st.setLinked("dave（Discord）\n第二行")
        assertEquals("dave（Discord） 第二行", st.linkedAccount())
        st.setLinked(null)
        assertNull(st.linkedAccount())
    }

    private fun serve(status: Int, body: String, onRequest: (String, String) -> Unit = { _, _ -> }): URL {
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/") { ex ->
            onRequest(ex.requestURI.path, ex.requestBody.readBytes().toString(Charsets.UTF_8))
            val b = body.toByteArray()
            if (status in 300..399) ex.responseHeaders.add("Location", "http://127.0.0.1:1/steal")
            ex.sendResponseHeaders(status, if (b.isEmpty()) -1 else b.size.toLong())
            if (b.isNotEmpty()) ex.responseBody.use { it.write(b) } else ex.close()
        }
        s.start()
        server = s
        return URL("http://127.0.0.1:${s.address.port}/api/upload")
    }

    @Test
    fun 換金鑰_送代碼和verifier到api_app_token_成功拿到金鑰和帳號() {
        val key = "azk_" + "k".repeat(40)
        var got: Pair<String, String>? = null
        val ep = serve(200, "{\"key\":\"$key\",\"prefix\":\"azk_kkkk\",\"account\":\"dave\",\"provider\":\"Discord\"}") { p, b -> got = p to b }
        val r = AzuImgbedClient.exchange(ep, true, "C".repeat(43), "v".repeat(43))
        assertEquals(AzuImgbedClient.Exchange.OK, r.result)
        assertEquals(key, r.key)
        assertEquals("dave", r.account)
        assertEquals("Discord", r.provider)
        assertEquals("/api/app/token", got?.first)
        assertEquals("{\"code\":\"${"C".repeat(43)}\",\"verifier\":\"${"v".repeat(43)}\"}", got?.second)
    }

    @Test
    fun 換金鑰_各種錯誤分清楚_轉址不跟_回的金鑰格式不對不收() {
        assertEquals(AzuImgbedClient.Exchange.BAD_CODE, AzuImgbedClient.exchange(serve(400, "{\"error\":\"x\",\"reason\":\"code\"}"), true, "c", "v").result)
        server?.stop(0)
        assertEquals(AzuImgbedClient.Exchange.MAX, AzuImgbedClient.exchange(serve(409, "{\"error\":\"滿了\",\"reason\":\"max\"}"), true, "c", "v").result)
        server?.stop(0)
        assertEquals(AzuImgbedClient.Exchange.BANNED, AzuImgbedClient.exchange(serve(403, "{\"error\":\"x\",\"reason\":\"banned\"}"), true, "c", "v").result)
        server?.stop(0)
        assertEquals(AzuImgbedClient.Exchange.OTHER, AzuImgbedClient.exchange(serve(302, ""), true, "c", "v").result)
        server?.stop(0)
        assertEquals(AzuImgbedClient.Exchange.OTHER, AzuImgbedClient.exchange(serve(200, "{\"key\":\"Bearer azk_x\"}"), true, "c", "v").result)
        server?.stop(0)
        assertEquals(AzuImgbedClient.Exchange.NETWORK, AzuImgbedClient.exchange(URL("http://127.0.0.1:1/api/upload"), true, "c", "v").result)
    }

    @Test
    fun 正式版只送azu_cat_com_https_本機主機要debug才行() {
        assertEquals(URL("https://azu-cat.com/api/app/token"), AzuImgbedClient.sibling(URL("https://azu-cat.com/api/upload"), false, "/api/app/token"))
        assertNull(AzuImgbedClient.sibling(URL("http://azu-cat.com/api/upload"), false, "/x"))
        assertNull(AzuImgbedClient.sibling(URL("https://evil.com/api/upload"), true, "/x"))
        assertNull(AzuImgbedClient.sibling(URL("https://azu-cat.com:8443/api/upload"), false, "/x"))
        assertNull(AzuImgbedClient.sibling(URL("http://127.0.0.1:8787/api/upload"), false, "/x"))
        assertEquals(AzuImgbedClient.Exchange.OTHER, AzuImgbedClient.exchange(URL("http://127.0.0.1:8787/api/upload"), false, "c", "v").result)
    }

    @Test
    fun 取消連結_200和401都算網站上沒了_連不上要另外問() {
        var auth: String? = null
        val ep = serve(200, "{\"ok\":true}")
        server!!.removeContext("/")
        server!!.createContext("/") { ex ->
            auth = ex.requestHeaders.getFirst("Authorization") + " " + ex.requestURI.path
            ex.sendResponseHeaders(200, -1)
            ex.close()
        }
        assertEquals(AzuImgbedClient.Revoke.OK, AzuImgbedClient.selfRevoke(ep, true, "azk_x"))
        assertEquals("Bearer azk_x /api/keys/self-revoke", auth)
        server?.stop(0)
        assertEquals(AzuImgbedClient.Revoke.ALREADY_GONE, AzuImgbedClient.selfRevoke(serve(401, "{}"), true, "azk_x"))
        server?.stop(0)
        assertEquals(AzuImgbedClient.Revoke.NETWORK, AzuImgbedClient.selfRevoke(URL("http://127.0.0.1:1/api/upload"), true, "azk_x"))
    }
}
