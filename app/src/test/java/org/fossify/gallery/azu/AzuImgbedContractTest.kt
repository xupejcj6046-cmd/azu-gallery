package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 本機圖床契約測試：用 App 真的上傳程式（準備檔＋送出＋判斷結果）打本機的圖床伺服器（wrangler dev）。
 *
 * 平常跑單元測試時沒有本機圖床，整組自動略過。要跑的話用 tools/imgbed-contract/run.mjs：
 * 它會開本機圖床（本機假資料庫、假登入，不連正式站），現場產生一把本機金鑰，從環境變數傳進來。
 * 金鑰不寫進任何檔案；測試結果檔只寫網址和數字。
 */
class AzuImgbedContractTest {
    private val base: String? = System.getenv("AZU_CONTRACT_BASE")
    private val key: String? = System.getenv("AZU_CONTRACT_KEY")
    private val revoked: String? = System.getenv("AZU_CONTRACT_REVOKED")
    private val files: String? = System.getenv("AZU_CONTRACT_FILES")
    private val out: String? = System.getenv("AZU_CONTRACT_OUT")
    private lateinit var work: File

    @Before
    fun need() {
        assumeTrue("沒有本機圖床，略過（用 tools/imgbed-contract/run.mjs 跑）", base != null && key != null && revoked != null && files != null && out != null)
        work = Files.createTempDirectory("azu_contract").toFile()
    }

    private fun ep() = AzuImgbedClient.endpoint("$base/api/upload")

    private fun send(source: File, hold: String = "keep", sha: String? = null, useKey: String = key!!): Pair<AzuImgbedPrepare.Prepared, AzuImgbedClient.Response> {
        val prepared = (AzuImgbedPrepare.prepare(source, File(work, source.name)) as AzuImgbedPrepare.Result.Ok).prepared
        val r = AzuImgbedClient.upload(
            ep(), true, useKey, prepared.file, prepared.format.mime,
            if (prepared.format.video) "video" else "image", hold, sha ?: prepared.sha256, AzuImgbedClient.Call(), 120_000L,
        )
        return prepared to r
    }

    private fun outcome(r: AzuImgbedClient.Response) = AzuImgbedPolicy.classify(r.attempt(), 0, false, System.currentTimeMillis())

    @Test
    fun 契約_本機圖床() {
        val lines = ArrayList<String>()
        // 1. 檢查金鑰：空本文 → 411（金鑰對、不吃名額）
        assertEquals(AzuImgbedClient.KeyCheck.OK, AzuImgbedClient.testKey(ep(), true, key!!).first)
        // 格式對但伺服器不認得的金鑰、作廢的金鑰 → 金鑰不對
        val unknown = "azk_" + (1..40).map { "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789".random() }.joinToString("")
        assertEquals(AzuImgbedClient.KeyCheck.BAD_KEY, AzuImgbedClient.testKey(ep(), true, unknown).first)
        assertEquals(AzuImgbedClient.KeyCheck.BAD_KEY, AzuImgbedClient.testKey(ep(), true, revoked!!).first)
        lines += "testKey ok/unknown/revoked = OK/BAD_KEY/BAD_KEY"

        // 2. 每種格式都傳一次：200、JSON 欄位齊全、伺服器沒找到位置（App 已經先拿掉）
        val dir = File(files!!)
        val names = listOf("azu24_gps.jpg", "MVIMG_azu24_motion.jpg", "azu24_gps.png", "azu24_gps.webp", "azu24_plain.gif", "azu24_gps.mp4")
        for (name in names) {
            val (prepared, r) = send(File(dir, name))
            assertEquals("$name 狀態碼（${r.reason} ${r.message}）", 200, r.status)
            assertTrue("$name 回應是 JSON", r.jsonOk)
            assertTrue("$name 全部送完", r.sentAll)
            assertNotNull("$name 有網址", r.url)
            assertNotNull("$name 有檔案頁", r.page)
            // 圖床只給圖片巴哈語法；影片是 null（App 這時改複製檔案頁網址）
            if (prepared.format.video) assertNull("$name 影片沒有巴哈語法", r.bbcode) else assertNotNull("$name 有巴哈語法", r.bbcode)
            assertNotNull("$name 有刪除網址", r.deleteUrl)
            assertNull("$name 選永久就沒有到期時間", r.expires)
            assertFalse("$name 伺服器不該再找到位置（App 已先拿掉）", r.gpsRemoved)
            assertEquals("$name 判斷成功", AzuImgbedPolicy.Outcome.Done, outcome(r))
            lines += "upload $name ${prepared.format} ${prepared.length}B trimmed=${prepared.trimmed} -> ${r.status} url=${r.url} gpsRemoved=${r.gpsRemoved}"
        }

        // 3. 保存 1 天 → 有到期時間
        run {
            val (_, r) = send(File(dir, "azu24_plain.gif"), hold = "1d")
            assertEquals(200, r.status)
            assertNotNull("1 天的有到期時間", r.expires)
            assertTrue("到期時間大約一天後", r.expires!! > System.currentTimeMillis() + 20 * 3600_000L)
            lines += "hold=1d expires=${r.expires}"
        }

        // 4. 指紋對不上 → 400，判斷成「再試一次」（重新讀檔）
        run {
            val (_, r) = send(File(dir, "azu24_plain.gif"), sha = "0".repeat(64))
            assertEquals(400, r.status)
            val o = outcome(r)
            assertTrue("指紋不符要重試，實際 $o（reason=${r.reason}）", o is AzuImgbedPolicy.Outcome.Retry)
            lines += "checksum mismatch -> ${r.status} reason=${r.reason} outcome=$o"
        }

        // 5. 作廢的金鑰傳檔 → 401，判斷成「全部暫停：金鑰」
        run {
            val (_, r) = send(File(dir, "azu24_plain.gif"), useKey = revoked!!)
            assertEquals(401, r.status)
            val o = outcome(r)
            assertEquals(AzuImgbedPolicy.Outcome.PauseAll(AzuImgbedPolicy.PauseKind.KEY, null), o)
            lines += "revoked upload -> ${r.status} reason=${r.reason} outcome=$o"
        }
        File(out!!).writeText(lines.joinToString("\n") + "\n")
        work.deleteRecursively()
    }
}
