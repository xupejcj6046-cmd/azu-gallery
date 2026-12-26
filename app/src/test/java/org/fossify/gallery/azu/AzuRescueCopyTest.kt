package org.fossify.gallery.azu

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * azu27 第七輪（原則 4；Codex 第 8、24、26 項，Claude 建議 2、小問題 4）：把 App 裡的救援檔匯出到看得到的資料夾。
 *
 * 匯出「成功」之後，呼叫的地方會刪掉 App 裡那一份，所以每一步都要確認過才算成功：
 * 公開的更新筆數要是 1、重新查要確定已經公開、讀回雜湊要相同；任何一步不對就收掉這次建的，App 裡那份留著。
 * 這裡用假的目的地（[FakeSlot]：檔案是真的，「公開」這個動作是假的，可以照情境回傳 0 筆、還在等待中、查不到……）
 * 照順序跑 AzuRescueCopy.run，看結果和留下來的檔，不比對原始碼。
 */
class AzuRescueCopyTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val t0 = 1684030830000L
    private val bytes = ByteArray(5000) { (it * 31 + 7).toByte() }
    private val shown = "Pictures/阿梓相簿救回"

    /** App 裡的救援檔（修改時間是存下來的當下，不是照片原本的） */
    private fun privateCopy(name: String = "before-9f3c.jpg", content: ByteArray = bytes): File = File(tmp.root, name).apply {
        writeBytes(content)
        setLastModified(t0 + 777_000L)
    }

    private fun out(name: String = "IMG_1.jpg") = File(tmp.newFolder(), name)

    /** 假的匯出目的地：檔案是真的，「公開」是假的 */
    private open class FakeSlot(val dst: File) : AzuRescueCopy.Slot {
        /** 公開時回報更新了幾筆 */
        var publishReturns = 1

        /** 公開之後重新查到的：false 已經公開、true 還在等待中、null 查不到這一筆 */
        var pendingAfter: Boolean? = false
        var setTimeWorks = true
        var realName: String? = null
        var discarded = false
        val steps = ArrayList<String>()

        /** 公開的那一刻，檔案的修改時間 */
        var timeAtPublish = -1L

        override fun open(): OutputStream? {
            steps.add("open")
            return FileOutputStream(dst)
        }

        override fun read(): InputStream? = dst.inputStream()

        override fun setTime(time: Long): Boolean {
            steps.add("setTime")
            return setTimeWorks && dst.setLastModified(time)
        }

        override fun timeOf(): Long = dst.lastModified()

        override fun publish(): Int {
            steps.add("publish")
            timeAtPublish = dst.lastModified()
            return publishReturns
        }

        override fun pending(): Boolean? = pendingAfter

        override fun name(): String? = realName ?: dst.name

        override fun discard() {
            discarded = true
            dst.delete()
        }
    }

    private fun run(src: File, slot: AzuRescueCopy.Slot?, name: String = "IMG_1.jpg", time: Long = t0) =
        AzuRescueCopy.run(AzuRescueCopy.Request(src, name, time), shown) { _, _ -> slot }

    // ---------------------------------------------------------------- 成功的樣子

    @Test
    fun goodExport_sameBytes_originalTime_setBeforePublishing() {
        val src = privateCopy()
        val slot = FakeSlot(out())
        val r = run(src, slot)!!
        assertEquals(shown, r.to)
        assertEquals("IMG_1.jpg", r.name)
        assertTrue(r.timeKept)
        assertArrayEquals("一個位元都不差（EXIF 也就原封不動）", bytes, slot.dst.readBytes())
        assertEquals("修改時間是照片原本的，不是匯出的當下", t0, slot.dst.lastModified())
        // 公開之前就設好：公開的時候系統照檔案的修改時間登記，之後才改，相簿看到的日期會是今天
        assertEquals(t0, slot.timeAtPublish)
        assertTrue(slot.steps.indexOf("setTime") in 0 until slot.steps.indexOf("publish"))
        assertFalse(slot.discarded)
        assertTrue("App 裡那份由呼叫的地方拿到結果之後才刪，這裡不刪", src.isFile)
    }

    @Test
    fun unknownOriginalTime_isLeftAlone() {
        val slot = FakeSlot(out())
        val r = run(privateCopy(), slot, time = 0L)!!
        assertTrue("沒有要設也算保住", r.timeKept)
        assertFalse(slot.steps.contains("setTime"))
    }

    // ---------------------------------------------------------------- Codex 第八節 P0：公開沒有真的完成 → 保留私有備份

    @Test
    fun publishUpdatesZeroRows_isNotSuccess_thePrivateCopyStays() {
        // Codex 第 8 項：IS_PENDING 改成 0 的更新回傳 0 筆（那一筆被系統清掉了）：原本不看回傳值，照樣回報成功、刪掉 App 裡那份
        val src = privateCopy()
        val slot = FakeSlot(out()).apply { publishReturns = 0 }
        assertNull(run(src, slot))
        assertTrue("這次建的收掉", slot.discarded)
        assertArrayEquals("App 裡那份還在", bytes, src.readBytes())
    }

    @Test
    fun stillPendingAfterPublishing_isNotSuccess() {
        val src = privateCopy()
        val slot = FakeSlot(out()).apply { pendingAfter = true }
        assertNull(run(src, slot))
        assertTrue(slot.discarded)
        assertTrue(src.isFile)
    }

    @Test
    fun rowGoneAfterPublishing_isNotSuccess() {
        val src = privateCopy()
        val slot = FakeSlot(out()).apply { pendingAfter = null }
        assertNull(run(src, slot))
        assertTrue(slot.discarded)
        assertTrue(src.isFile)
    }

    @Test
    fun copyThatReadsBackDifferent_isNotSuccess_andIsNeverPublished() {
        val src = privateCopy()
        // 寫進去的少了最後一個位元組（儲存空間滿了、寫到一半斷掉卻沒報錯）
        val slot = object : FakeSlot(out()) {
            override fun open(): OutputStream {
                steps.add("open")
                return object : FileOutputStream(dst) {
                    override fun write(b: ByteArray, off: Int, len: Int) = super.write(b, off, len - 1)
                }
            }
        }
        assertNull(run(src, slot))
        assertFalse("讀回對不上的不公開", slot.steps.contains("publish"))
        assertTrue(slot.discarded)
        assertTrue(src.isFile)
    }

    @Test
    fun contentChangedByPublishing_isCaughtByTheSecondReadBack() {
        val src = privateCopy()
        // 公開的時候內容被動到（系統搬檔沒搬完整）：公開之後還要再讀回一次
        val slot = object : FakeSlot(out()) {
            override fun publish(): Int {
                dst.writeBytes(bytes.copyOf(100))
                return super.publish()
            }
        }
        assertNull(run(src, slot))
        assertTrue(slot.discarded)
        assertTrue(src.isFile)
    }

    @Test
    fun anyStepThatThrowsOrCannotOpen_isNotSuccess() {
        val src = privateCopy()
        // 建不出來
        assertNull(run(src, null))
        assertNull(AzuRescueCopy.run(AzuRescueCopy.Request(src, "IMG_1.jpg", t0), shown) { _, _ -> throw SecurityException("沒有權限") })
        // 打不開
        val noOpen = object : FakeSlot(out()) {
            override fun open(): OutputStream? = null
        }
        assertNull(run(src, noOpen))
        assertTrue(noOpen.discarded)
        // 寫到一半出錯
        val breaks = object : FakeSlot(out()) {
            override fun open(): OutputStream = object : OutputStream() {
                override fun write(b: Int) {
                    throw IOException("空間不足")
                }
            }
        }
        assertNull(run(src, breaks))
        assertTrue(breaks.discarded)
        // 公開丟例外、查詢丟例外
        val publishThrows = object : FakeSlot(out()) {
            override fun publish(): Int = throw IllegalStateException("媒體庫出錯")
        }
        assertNull(run(src, publishThrows))
        assertTrue(publishThrows.discarded)
        val queryThrows = object : FakeSlot(out()) {
            override fun pending(): Boolean? = throw IllegalStateException("媒體庫出錯")
        }
        assertNull(run(src, queryThrows))
        assertTrue(queryThrows.discarded)
        // 收掉的時候又出錯：照樣回報失敗，不會丟出來
        val discardThrows = object : FakeSlot(out()) {
            override fun discard() {
                throw IllegalStateException("刪不掉")
            }
        }.apply { publishReturns = 0 }
        assertNull(run(src, discardThrows))
        assertTrue(src.isFile)
    }

    @Test
    fun emptyOrMissingPrivateCopy_isNeverExported() {
        var asked = false
        val create: (String, ByteArray) -> AzuRescueCopy.Slot? = { _, _ ->
            asked = true
            FakeSlot(out())
        }
        assertNull(AzuRescueCopy.run(AzuRescueCopy.Request(privateCopy(content = ByteArray(0)), "a.jpg", t0), shown, create))
        assertNull(AzuRescueCopy.run(AzuRescueCopy.Request(File(tmp.root, "不在.jpg"), "a.jpg", t0), shown, create))
        assertFalse("空的、不在的不會在外面建出一個空檔", asked)
    }

    // ---------------------------------------------------------------- Codex 第 26 項：修改時間

    @Test
    fun timeThatCannotBeSet_isReported_theCopyIsStillGood() {
        val slot = FakeSlot(out()).apply { setTimeWorks = false }
        val r = run(privateCopy(), slot)!!
        assertFalse("內容匯出了、時間沒保住：照實回報（呼叫的地方告訴使用者）", r.timeKept)
        assertArrayEquals(bytes, slot.dst.readBytes())
    }

    @Test
    fun timeLostWhenPublishing_isSetAgain() {
        // 公開的時候系統把修改時間改成現在：再設一次
        val slot = object : FakeSlot(out()) {
            override fun publish(): Int {
                val n = super.publish()
                dst.setLastModified(t0 + 86_400_000L)
                return n
            }
        }
        val r = run(privateCopy(), slot)!!
        assertTrue(r.timeKept)
        assertEquals(t0, slot.dst.lastModified())
        assertEquals(2, slot.steps.count { it == "setTime" })
        // 第二次也設不上去：照實回報
        val stuck = object : FakeSlot(out()) {
            var sets = 0

            override fun setTime(time: Long): Boolean = if (sets++ == 0) super.setTime(time) else false

            override fun publish(): Int {
                val n = super.publish()
                dst.setLastModified(t0 + 86_400_000L)
                return n
            }
        }
        assertFalse(run(privateCopy("before-2.jpg"), stuck)!!.timeKept)
    }

    // ---------------------------------------------------------------- 檔名、類型

    @Test
    fun resultCarriesTheNameTheSystemActuallyUsed() {
        val slot = FakeSlot(out()).apply { realName = "IMG_1 (1).jpg" }
        assertEquals("撞名時系統會改名：提示要用實際的檔名", "IMG_1 (1).jpg", run(privateCopy(), slot)!!.name)
    }

    @Test
    fun createGetsACleanNameAndTheFileHead() {
        var gotName = ""
        var gotHead = ByteArray(0)
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte()) + ByteArray(100) { 1 }
        val src = privateCopy(content = jpeg)
        val r = AzuRescueCopy.run(AzuRescueCopy.Request(src, "DCIM/新 資料夾/a:b?.jpg", t0), shown) { name, head ->
            gotName = name
            gotHead = head
            FakeSlot(out(name))
        }
        assertNotNull(r)
        assertEquals("a_b_.jpg", gotName)
        assertEquals("image/jpeg", AzuRescueCopy.sniff(gotHead))
        assertEquals(32, gotHead.size)
        // 檔名是空的：用 App 裡那份的檔名
        assertEquals("before-9f3c.jpg", AzuRescueCopy.cleanName("", "before-9f3c.jpg"))
        assertEquals("before-9f3c.jpg", AzuRescueCopy.cleanName("DCIM/", "before-9f3c.jpg"))
    }

    @Test
    fun namesForTheEditedAndTheDamagedCopies() {
        assertEquals("IMG_1-編輯後.jpg", AzuRescueCopy.editedName("IMG_1.jpg"))
        assertEquals("IMG_1-可能不完整.jpg", AzuRescueCopy.damagedName("IMG_1.jpg"))
        assertEquals("沒有副檔名-編輯後", AzuRescueCopy.editedName("沒有副檔名"))
        assertEquals(".nomedia-編輯後", AzuRescueCopy.editedName(".nomedia"))
        // 很長的中日文檔名：加上尾巴也不能超過檔名上限（255 個位元組），副檔名要留著
        val long = "あ".repeat(84) + ".jpeg"
        val edited = AzuRescueCopy.editedName(long)
        assertTrue(edited.toByteArray(Charsets.UTF_8).size <= 255)
        assertTrue(edited.endsWith("-編輯後.jpeg"))
        assertTrue(edited.startsWith("あああ"))
    }

    @Test
    fun leftoverWithoutARecord_isNamedByItsDate() {
        // Claude 小問題 4：沒有紀錄指著的救援檔，原本匯出成一串亂碼的檔名。改用它存下來的日期時間，看得出是什麼時候的
        val name = AzuRescueCopy.orphanName("before-0b1e6a52-7c1d-4a8e-9a57-3f0d2b6c9e11.jpg", t0)
        assertTrue(name, Regex("阿梓相簿救回-\\d{8}-\\d{6}\\.jpg").matches(name))
        val expect = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date(t0))
        assertEquals("阿梓相簿救回-$expect.jpg", name)
        // 編輯結果標明；沒有副檔名、副檔名怪怪的就不加
        assertEquals("阿梓相簿救回-$expect-編輯後.png", AzuRescueCopy.orphanName("after-direct-1f.png", t0))
        assertEquals("阿梓相簿救回-$expect", AzuRescueCopy.orphanName("before-abc", t0))
        assertEquals("阿梓相簿救回-$expect", AzuRescueCopy.orphanName("before-abc.verylongext", t0))
    }

    @Test
    fun typeIsTakenFromTheExtensionOrTheContent() {
        fun head(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
        fun text(s: String) = s.toByteArray(Charsets.ISO_8859_1)
        val jpeg = head(0xFF, 0xD8, 0xFF, 0xE0)
        val png = head(0x89) + text("PNG\r\n")
        val webp = text("RIFF") + ByteArray(4) + text("WEBPVP8 ")
        assertEquals("image/jpeg", AzuRescueCopy.sniff(jpeg))
        assertEquals("image/png", AzuRescueCopy.sniff(png))
        assertEquals("image/gif", AzuRescueCopy.sniff(text("GIF89a")))
        assertEquals("image/webp", AzuRescueCopy.sniff(webp))
        assertEquals("image/bmp", AzuRescueCopy.sniff(text("BM") + ByteArray(10)))
        assertEquals("image/avif", AzuRescueCopy.sniff(ByteArray(4) + text("ftypavif")))
        assertEquals("image/heic", AzuRescueCopy.sniff(ByteArray(4) + text("ftypheic")))
        assertEquals("image/heif", AzuRescueCopy.sniff(ByteArray(4) + text("ftypmif1")))
        assertNull(AzuRescueCopy.sniff(ByteArray(4) + text("ftypisom")))
        assertNull(AzuRescueCopy.sniff(ByteArray(0)))
        assertNull(AzuRescueCopy.sniff(text("RIFF")))
        // 副檔名系統認得而且是圖片：照副檔名（原本不認得的一律當 JPEG，.bmp 會被系統加上 .jpg）
        assertEquals("image/bmp", AzuRescueCopy.mimeFor("image/bmp", jpeg))
        // 不認得、不是圖片（.img、沒有副檔名）：照內容認
        assertEquals("image/png", AzuRescueCopy.mimeFor(null, png))
        assertEquals("image/webp", AzuRescueCopy.mimeFor("application/octet-stream", webp))
        // 都認不出來才當 JPEG
        assertEquals("image/jpeg", AzuRescueCopy.mimeFor(null, ByteArray(8)))
    }

    // ---------------------------------------------------------------- Codex 第 24 項 / 第八節 P1：大檔一塊一塊抄

    @Test
    fun largeFile_isCopiedInChunks_andVerified() {
        val big = ByteArray(6 * 1024 * 1024 + 321) { (it * 131 + it / 4096).toByte() }
        val src = privateCopy("before-big.jpg", big)
        var maxWrite = 0
        var writes = 0
        val slot = object : FakeSlot(out("BIG.jpg")) {
            override fun open(): OutputStream {
                steps.add("open")
                return object : FileOutputStream(dst) {
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        if (len > maxWrite) maxWrite = len
                        writes++
                        super.write(b, off, len)
                    }
                }
            }
        }
        val r = run(src, slot, name = "BIG.jpg")
        assertNotNull(r)
        assertTrue(big.contentEquals(slot.dst.readBytes()))
        assertTrue("一塊一塊寫（整張讀進記憶體再寫會是一次 6 MB）：最大一塊 $maxWrite", maxWrite in 1..(1024 * 1024))
        assertTrue(writes > 6)
    }

    private val root = listOf(File("src/main/kotlin/org/fossify/gallery"), File("app/src/main/kotlin/org/fossify/gallery")).first { it.isDirectory }

    private fun code(rel: String) = File(root, rel).readText().replace("\r\n", "\n").replace(Regex("""//.*"""), "")

    @Test
    fun realExport_goesThroughTheVerifiedSteps() {
        // 真的接上媒體庫／檔案的那一層碰 Android，這裡只確認它把每一步都交給上面測過的 AzuRescueCopy.run，沒有另外一條捷徑
        val export = code("azu/AzuRescueExport.kt")
        assertEquals(1, Regex("""AzuRescueCopy\.run\(""").findAll(export).count())
        // 公開的回傳值、重新查 IS_PENDING 都真的接上（Codex 第 8 項）
        val store = export.substringAfter("private fun storeSlot(").substringBefore("private fun fileSlot(")
        assertTrue(store.contains("val n = cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)"))
        assertTrue(store.contains("override fun pending(): Boolean?"))
        assertTrue(store.contains("MediaStore.MediaColumns.IS_PENDING"))
        assertTrue(store.contains("put(MediaStore.MediaColumns.IS_PENDING, 1)"))
        // 匯出、救回、紀錄這幾個檔不准有整份讀進記憶體的寫法（Codex 第 24 項）
        for (name in listOf("azu/AzuRescueExport.kt", "azu/AzuRescueCopy.kt", "azu/AzuDirectRecover.kt")) {
            val c = code(name)
            assertFalse(name, c.contains("readBytes()"))
            assertFalse(name, c.contains("readAllBytes"))
        }
    }
}
