package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuTakenKeep
import org.fossify.commons.helpers.AzuTakenKeep.Taken
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * azu27 第七輪（Codex 第 16 項；第八節 P1「同一照片同時縮小、編輯、復原 → 不得使用過時內容或日期快照」）。
 *
 * 一張照片的一次操作從頭到尾一把鎖（AzuPhotoOp）。這裡用真的執行緒、真的寫入（AzuSafeWrite）、真的拍攝時間登記（AzuTakenKeep）
 * 照情境跑：兩個操作撞在一起、兩張照片順序相反、等使用者授權的期間被別的操作寫過。
 * 四個流程（旋轉、縮小、編輯存檔、復原）有沒有真的從入口就拿這把鎖：最後一個測試讀原始碼確認（畫面的程式單元測試跑不到）。
 */
class AzuPhotoOpTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val t0 = 1684030830000L
    private val original = ByteArray(4000) { (it * 31).toByte() }

    private lateinit var dcim: File

    @Before
    fun setUp() {
        AzuSafeWrite.resetDirectForTest()
        AzuTakenKeep.clearForTest()
        AzuSafeWrite.init(tmp.newFolder("app_files"))
        AzuDirectJournal.resetForTest(tmp.newFolder("direct_pending"))
        dcim = tmp.newFolder("DCIM")
    }

    @After
    fun tearDown() {
        AzuDirectJournal.resetForTest(null)
        AzuSafeWrite.resetDirectForTest()
        AzuTakenKeep.clearForTest()
    }

    private fun photo(name: String = "P.jpg"): File = File(dcim, name).apply {
        writeBytes(original)
        setLastModified(t0)
    }

    private fun save(p: File, bytes: ByteArray) = AzuSafeWrite.replace(p, verify = { true }) { it.write(bytes); true }

    /** 背景執行緒跑 [block]；丟出來的錯誤留到 [join] 再丟（不然測試會以為沒事） */
    private class Job(block: () -> Unit) {
        private val error = AtomicReference<Throwable?>()
        private val thread = Thread {
            try {
                block()
            } catch (e: Throwable) {
                error.set(e)
            }
        }.apply {
            isDaemon = true
            start()
        }

        fun join(ms: Long = 10_000L): Boolean {
            thread.join(ms)
            error.get()?.let { throw it }
            return !thread.isAlive
        }
    }

    // ---------------------------------------------------------------- 鎖本身

    @Test
    fun holds_isTrueOnlyInsideTheOperation_andTheSameThreadCanReenter() {
        val a = photo("A.jpg").absolutePath
        val b = photo("B.jpg").absolutePath
        assertFalse(AzuPhotoOp.holds(listOf(a)))
        val result = AzuPhotoOp.run(a) {
            assertTrue(AzuPhotoOp.holds(listOf(a)))
            assertFalse("只拿了一張", AzuPhotoOp.holds(listOf(a, b)))
            // 流程的入口：已經拿著就直接做（同一個執行緒再拿一次不會卡住）
            AzuPhotoOp.run(listOf(b, a)) {
                assertTrue(AzuPhotoOp.holds(listOf(a, b)))
                "做完了"
            }
        }
        assertEquals("回傳值照樣帶出來", "做完了", result)
        assertFalse(AzuPhotoOp.holds(listOf(a)))
        assertFalse(AzuPhotoOp.holds(listOf(b)))
        // 中途丟例外也會放掉
        try {
            AzuPhotoOp.run(a) { throw IOException("x") }
        } catch (e: IOException) {
        }
        assertFalse(AzuPhotoOp.holds(listOf(a)))
        assertTrue("別的執行緒拿得到", Job { AzuPhotoOp.run(a) {} }.join())
    }

    @Test
    fun holds_isPerThread() {
        val a = photo().absolutePath
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        val job = Job {
            AzuPhotoOp.run(a) {
                inside.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        assertTrue(inside.await(10, TimeUnit.SECONDS))
        assertFalse("別的執行緒拿著不算自己拿著", AzuPhotoOp.holds(listOf(a)))
        release.countDown()
        assertTrue(job.join())
    }

    @Test
    fun samePhotoSpelledTwoWays_isOneLock() {
        val p = photo()
        val other = File(dcim, "../DCIM/" + p.name).path
        assertNotEquals(p.absolutePath, other)
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        val entered = AtomicBoolean(false)
        val first = Job {
            AzuPhotoOp.run(p.absolutePath) {
                inside.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        assertTrue(inside.await(10, TimeUnit.SECONDS))
        val second = Job { AzuPhotoOp.run(other) { entered.set(true) } }
        Thread.sleep(300)
        assertFalse("同一張照片（路徑寫法不同）要等前一個操作做完", entered.get())
        release.countDown()
        assertTrue(first.join() && second.join())
        assertTrue(entered.get())
    }

    @Test
    fun twoPhotosTakenInOppositeOrder_neverDeadlock() {
        // 另存：來源、目的兩張都要拿。A→B 和 B→A 同時來，各拿了一張等另一張就永遠卡住；照固定順序拿就不會
        val a = photo("A.jpg").absolutePath
        val b = photo("B.jpg").absolutePath
        var n1 = 0
        var n2 = 0
        val one = Job { repeat(3000) { AzuPhotoOp.run(listOf(a, b)) { n1++ } } }
        val two = Job { repeat(3000) { AzuPhotoOp.run(listOf(b, a)) { n2++ } } }
        assertTrue("10 秒內要做完（卡死就是互相等）", one.join() && two.join())
        assertEquals(3000, n1)
        assertEquals(3000, n2)
    }

    // ---------------------------------------------------------------- P1：兩個操作撞在一起

    @Test
    fun twoOperationsOnOnePhoto_theSecondSeesTheFirstsResult() {
        // 兩個操作都是「讀現在的內容 → 算新的 → 寫回去」（縮小、旋轉、編輯存檔都是）。
        // 原本只有「寫」那一小段有鎖：兩邊都先讀到舊的，後寫的拿舊圖蓋掉先寫的結果
        val p = photo()
        fun derive(tag: Byte, pause: () -> Unit = {}) = AzuPhotoOp.run(p.absolutePath) {
            val seen = p.readBytes()
            pause()
            assertEquals(AzuSafeWrite.Result.OK, save(p, seen + tag))
        }

        val firstRead = CountDownLatch(1)
        val secondStarted = CountDownLatch(1)
        val first = Job {
            derive(1) {
                firstRead.countDown()
                // 讀完、還沒寫：等第二個操作開始，再多等一下讓它有機會搶先
                secondStarted.await(10, TimeUnit.SECONDS)
                Thread.sleep(300)
            }
        }
        assertTrue(firstRead.await(10, TimeUnit.SECONDS))
        val second = Job {
            secondStarted.countDown()
            derive(2)
        }
        assertTrue(first.join() && second.join())
        assertArrayEquals("第二個操作是照第一個的結果做的，兩個的修改都在", original + 1 + 2, p.readBytes())
        assertEquals("修改時間各往後 1 秒", t0 + 2000L, p.lastModified())
    }

    // ---------------------------------------------------------------- 等使用者授權的期間（不佔鎖）

    @Test
    fun version_changesWhenTheAppWrites_evenIfSizeAndTimeLookTheSame() {
        val p = photo()
        val path = p.absolutePath
        val v1 = AzuPhotoOp.versionOf(path)
        assertEquals(original.size.toLong(), v1.size)
        assertEquals(t0, v1.time)
        assertTrue("沒有人動過", AzuPhotoOp.same(v1, AzuPhotoOp.versionOf(path)))
        assertTrue("當初沒記就不比", AzuPhotoOp.same(null, AzuPhotoOp.versionOf(path)))
        // App 寫了一次一樣大的內容，修改時間又剛好被改回原本的：大小、時間都看不出來，寫入次數看得出來
        assertEquals(AzuSafeWrite.Result.OK, save(p, ByteArray(original.size) { 7 }))
        p.setLastModified(t0)
        val v2 = AzuPhotoOp.versionOf(path)
        assertEquals(v1.size to v1.time, v2.size to v2.time)
        assertFalse(AzuPhotoOp.same(v1, v2))
        // 別的程式改的（App 沒寫）：大小或時間看得出來
        p.appendBytes(byteArrayOf(1))
        assertFalse(AzuPhotoOp.same(v2, AzuPhotoOp.versionOf(path)))
        val v3 = AzuPhotoOp.versionOf(path)
        p.setLastModified(t0 + 60_000L)
        assertFalse(AzuPhotoOp.same(v3, AzuPhotoOp.versionOf(path)))
        // 檔案不在了
        assertTrue(p.delete())
        assertEquals(-1L to 0L, AzuPhotoOp.versionOf(path).let { it.size to it.time })
        assertFalse(AzuPhotoOp.same(v3, AzuPhotoOp.versionOf(path)))
    }

    @Test
    fun version_isUnchangedWhenAnotherOperationFailedAndPutThePhotoBack() {
        // 別的操作寫壞了、放回原樣（內容和修改時間都放回）：這張還是等之前看到的那一份，等的人可以照舊寫
        val p = photo()
        val v1 = AzuPhotoOp.versionOf(p.absolutePath)
        var first = true
        AzuSafeWrite.openTargetForTest = { f ->
            if (first) {
                first = false
                object : OutputStream() {
                    val o = FileOutputStream(f)
                    var n = 0
                    override fun write(b: Int) {
                        if (n++ < 10) o.write(b) else throw IOException("記憶卡被拔掉")
                    }

                    override fun close() = o.close()
                }
            } else {
                FileOutputStream(f)
            }
        }
        assertEquals(AzuSafeWrite.Result.FAILED, save(p, ByteArray(5000) { 9 }))
        assertArrayEquals(original, p.readBytes())
        assertTrue(AzuPhotoOp.same(v1, AzuPhotoOp.versionOf(p.absolutePath)))
    }

    @Test
    fun mayWriteAfterWait_rules() {
        val v = AzuPhotoOp.Version(3L, 4000L, t0)
        val moved = v.copy(gen = 4L)
        var asked = 0
        fun held(answer: Boolean): () -> Boolean = { asked++; answer }
        // 這次沒登記拍攝時間（takenOp = 0）：只看版本
        assertTrue(AzuPhotoOp.mayWriteAfterWait(v, v, 0L, held(false), writesTaken = true))
        assertEquals("沒登記就不用問", 0, asked)
        // 版本變了：不寫，也不用再問登記還在不在（不要白白重新起算保留時間）
        assertFalse(AzuPhotoOp.mayWriteAfterWait(v, moved, 5L, held(true), writesTaken = true))
        assertEquals(0, asked)
        // 版本沒變、登記還在：寫
        assertTrue(AzuPhotoOp.mayWriteAfterWait(v, v, 5L, held(true), writesTaken = true))
        assertEquals(1, asked)
        // 版本沒變、登記不在了：Android 8～10 不寫（寫了放不回原本的拍攝時間）；Android 11 以上本來就不寫拍攝時間，照寫
        assertFalse(AzuPhotoOp.mayWriteAfterWait(v, v, 5L, held(false), writesTaken = true))
        assertTrue(AzuPhotoOp.mayWriteAfterWait(v, v, 5L, held(false), writesTaken = false))
        // 當初沒記版本（null）：不比版本，登記照樣要在
        assertTrue(AzuPhotoOp.mayWriteAfterWait(null, moved, 0L, held(false), writesTaken = true))
        assertFalse(AzuPhotoOp.mayWriteAfterWait(null, moved, 5L, held(false), writesTaken = true))
    }

    @Test
    fun whileWaitingForPermission_anotherOperationWroteThePhoto_theStaleOneDoesNotWrite() {
        // P1：縮小讀了原圖、算好縮小後的內容、登記了拍攝時間，然後等使用者授權（不知道要等多久，不佔鎖）。
        // 等的期間使用者又按了復原原圖（或編輯存檔），那個操作寫了這張。授權回來：手上那份是照舊內容算的，不能寫
        val p = photo()
        val path = p.absolutePath
        val takenOriginal = Taken.Value(1600000000000L)
        var seen: AzuPhotoOp.Version? = null
        var resized = ByteArray(0)
        val resizeOp = AzuTakenKeep.newOp()
        AzuPhotoOp.run(path) {
            seen = AzuPhotoOp.versionOf(path)
            resized = p.readBytes().copyOf(1000)
            AzuTakenKeep.keep(path, takenOriginal, resizeOp)
        }
        // 另一個操作（在同一把鎖裡）：登記自己的、寫、提交
        val otherOp = AzuTakenKeep.newOp()
        val otherContent = ByteArray(3000) { 5 }
        AzuPhotoOp.run(path) {
            AzuTakenKeep.keep(path, takenOriginal, otherOp)
            assertEquals(AzuSafeWrite.Result.OK, save(p, otherContent))
            assertTrue(AzuTakenKeep.commit(path, otherOp, id = null))
        }
        // 授權回來：重新拿鎖、核對
        val may = AzuPhotoOp.run(path) {
            AzuPhotoOp.mayWriteAfterWait(seen, AzuPhotoOp.versionOf(path), resizeOp, takenHeld = { AzuTakenKeep.renew(path, resizeOp) }, writesTaken = true)
        }
        assertFalse("照舊內容算的那一份不能寫", may)
        assertArrayEquals("另一個操作的結果留著", otherContent, p.readBytes())
        assertTrue(resized.size == 1000)
        assertEquals("另一個操作登記的拍攝時間沒被動到", Triple(otherOp, takenOriginal as Taken, true), AzuTakenKeep.entryForTest(path))
    }

    @Test
    fun whileWaitingForPermission_anotherOperationFailed_theDateRegistrationIsGone_android8to10DoesNotWrite() {
        // 等的期間另一個操作登記了自己的拍攝時間（把等的人那一筆換掉）、沒寫成、放回了、只拿掉自己登記的。
        // 照片還是原樣（版本沒變），可是等的人登記的那一筆已經不在：Android 8～10 寫了就放不回原本的拍攝時間 → 不寫，請使用者再做一次
        val p = photo()
        val path = p.absolutePath
        val seen = AzuPhotoOp.versionOf(path)
        val waitingOp = AzuTakenKeep.newOp()
        AzuTakenKeep.keep(path, Taken.Value(1600000000000L), waitingOp)
        val otherOp = AzuTakenKeep.newOp()
        AzuPhotoOp.run(path) {
            AzuTakenKeep.keep(path, Taken.Value(1600000000000L), otherOp)
            assertTrue("失敗只拿掉自己登記的", AzuTakenKeep.forget(path, otherOp))
        }
        assertNull(AzuTakenKeep.entryForTest(path))
        assertTrue(AzuPhotoOp.same(seen, AzuPhotoOp.versionOf(path)))
        fun may(writesTaken: Boolean) = AzuPhotoOp.mayWriteAfterWait(
            seen, AzuPhotoOp.versionOf(path), waitingOp, takenHeld = { AzuTakenKeep.renew(path, waitingOp) }, writesTaken = writesTaken
        )
        assertFalse("Android 8～10", may(writesTaken = true))
        assertTrue("Android 11 以上本來就不寫拍攝時間", may(writesTaken = false))
    }

    @Test
    fun waitingLongerThanTheKeepTime_renewsItsOwnRegistration_soTheDateIsStillPutBack() {
        // 使用者 11 分鐘後才按允許：登記從那一刻重新起算，寫完提交之後掃描還放得回原本的拍攝時間
        val p = photo()
        val path = p.absolutePath
        val seen = AzuPhotoOp.versionOf(path)
        val op = AzuTakenKeep.newOp()
        val start = System.currentTimeMillis() - 11 * 60_000L
        AzuTakenKeep.keep(path, Taken.Value(1600000000000L), op, now = start)
        val may = AzuPhotoOp.mayWriteAfterWait(seen, AzuPhotoOp.versionOf(path), op, takenHeld = { AzuTakenKeep.renew(path, op) }, writesTaken = true)
        assertTrue(may)
        val now = System.currentTimeMillis()
        assertTrue(AzuTakenKeep.commit(path, op, id = null, now = now))
        assertEquals(true to Taken.Value(1600000000000L), AzuTakenKeep.peekForTest(path, now + 1, null))
    }

    // ---------------------------------------------------------------- 四個流程的入口（畫面的程式，讀原始碼確認）

    private val root = listOf(File("src/main/kotlin/org/fossify/gallery"), File("app/src/main/kotlin/org/fossify/gallery")).first { it.isDirectory }

    private fun code(rel: String) = File(root, rel).readText().replace("\r\n", "\n")

    @Test
    fun everyFlowTakesTheOperationLockAtItsEntry_andFailuresOnlyDropTheirOwnDate() {
        val act = code("extensions/Activity.kt")
        // 旋轉：還沒拿鎖就拿了再進來一次，來源、目的兩張都拿；入口在讀來源、登記拍攝時間之前
        val rotate = act.substringAfter("fun BaseSimpleActivity.saveRotatedImageToFile(").substringBefore("\nfun ")
        assertTrue(
            rotate.contains(
                "val photos = listOf(oldPath, newPath)\n    if (!AzuPhotoOp.holds(photos)) {\n" +
                    "        AzuPhotoOp.run(photos) { saveRotatedImageToFile(oldPath, newPath, degrees, showToasts, onFailure, savedToast, callback) }\n        return\n    }"
            )
        )
        assertTrue(rotate.indexOf("AzuPhotoOp.holds(photos)") in 0 until rotate.indexOf("AzuTakenKeep."))
        assertTrue(rotate.indexOf("AzuPhotoOp.holds(photos)") in 0 until rotate.indexOf("AzuSafeWrite."))
        // 縮小
        // 從函式本體開始比（參數列本身就有 AzuSafeWrite.Stamp）
        val resize = act.substringAfter("fun BaseSimpleActivity.resizeImage(").substringBefore("\nfun ").substringAfter("callback: (success: Boolean) -> Unit\n) {\n")
        assertTrue(resize.startsWith("    // azu27 第七輪（Codex 第 16 項）"))
        assertTrue(
            resize.contains(
                "val photos = listOf(oldPath, newPath)\n    if (!AzuPhotoOp.holds(photos)) {\n" +
                    "        AzuPhotoOp.run(photos) { resizeImage(oldPath, newPath, size, quiet, stamp, callback) }\n        return\n    }"
            )
        )
        assertTrue(resize.indexOf("AzuPhotoOp.holds(photos)") in 0 until resize.indexOf("AzuTakenKeep."))
        assertTrue(resize.indexOf("AzuPhotoOp.holds(photos)") in 0 until resize.indexOf("AzuSafeWrite."))
        // 等授權之前記下這張的版本，交給直接寫的入口。
        // azu27 第十二輪：這一行原本釘的是 versionOf(newPath)。記版本之前要先補上一次欠的修改時間（versionForWrite），
        // 不然 AzuSafeWrite.replace 進去補的那一下會讓等授權回來的核對誤判成「被別人改過」。換成更嚴的：
        // 整行要一樣、舊的寫法不能留著、而且要在拿到操作鎖之後
        assertTrue(resize.contains("\n    val seen = AzuPhotoOp.versionForWrite(newPath)\n"))
        assertFalse(resize.contains("AzuPhotoOp.versionOf(newPath)"))
        assertTrue(resize.indexOf("AzuPhotoOp.versionForWrite(newPath)") > resize.indexOf("AzuPhotoOp.holds(photos)"))
        assertTrue(resize.contains("azuDirectWrite(\n                    newPath, sourceTime, stamp,\n                    seen = seen, takenOp = takenOp,"))
        // 直接寫的入口：等授權回來重新拿鎖，在鎖裡核對版本和登記，可以才寫；結果的回呼也在鎖裡叫
        val direct = act.substringAfter("fun BaseSimpleActivity.azuDirectWrite(").substringBefore("\nfun ")
        val inLock = direct.substringAfter("AzuPhotoOp.run(path) {")
        assertTrue(inLock.length < direct.length)
        assertTrue(inLock.indexOf("AzuPhotoOp.mayWriteAfterWait(") in 0 until inLock.indexOf("AzuSafeWrite.direct("))
        assertTrue(inLock.contains("seen, AzuPhotoOp.versionOf(path), takenOp,"))
        assertTrue(inLock.contains("takenHeld = { org.fossify.commons.helpers.AzuTakenKeep.renew(path, takenOp) }"))
        assertTrue(inLock.contains("writesTaken = org.fossify.commons.helpers.AzuTakenKeep.mayWriteTaken()"))
        assertTrue(inLock.contains("val r = if (!unchanged) {"))
        assertTrue(inLock.contains("AzuSafeWrite.DirectResult(AzuSafeWrite.Direct.FAILED, AzuSafeWrite.Why.CHANGED)"))
        assertTrue(inLock.indexOf("AzuSafeWrite.direct(") in 0 until inLock.indexOf("done(r)"))
        // 編輯存檔（存到路徑、存回網址）
        val edit = code("activities/EditActivity.kt")
        val toPath = edit.substringAfter("private fun saveBitmapToPath(").substringBefore("\n    private fun ")
        assertTrue(toPath.contains("val photos = listOfNotNull(path, azuSourceFile()?.absolutePath)"))
        assertTrue(
            toPath.contains(
                "if (!org.fossify.gallery.azu.AzuPhotoOp.holds(photos)) {\n" +
                    "                org.fossify.gallery.azu.AzuPhotoOp.run(photos) { saveBitmapToPath(bitmap, path, showSavingToast, markCopy) }\n" +
                    "                return@ensureBackgroundThread\n            }"
            )
        )
        assertTrue(toPath.indexOf("AzuPhotoOp.holds(photos)") in 0 until toPath.indexOf("AzuTakenKeep."))
        // 打開編輯器之後原圖被寫過就不蓋（存到路徑比版本；存回網址比修改時間）
        assertTrue(edit.contains("azuSourceVersion = azuSourceFile()?.let { org.fossify.gallery.azu.AzuPhotoOp.versionOf(it.absolutePath) }"))
        // azu27 第十二輪：這裡原本釘的是「先記版本（versionOf）、再跟開圖版本比（same）」。順序改成
        // 「核對開圖版本 → 補上一次欠的修改時間 → 才記存檔版本」，三步都在 AzuPhotoOp.baselineForSave 裡
        // （行為見 AzuRound12Test）；它說不行（null）一樣不蓋。換成更嚴的：不行就不蓋之外，存檔版本只能從它拿、
        // 這個函式裡不能自己再量一次版本
        val base = toPath.indexOf(
            "val baseline = org.fossify.gallery.azu.AzuPhotoOp.baselineForSave(file.absolutePath, if (overwritingSource) azuSourceVersion else null)\n" +
                "                if (baseline == null) {\n" +
                "                    toast(R.string.azu_edit_source_changed, android.widget.Toast.LENGTH_LONG)\n" +
                "                    return@ensureBackgroundThread"
        )
        assertTrue(base > toPath.indexOf("AzuPhotoOp.holds(photos)"))
        assertTrue(toPath.indexOf("val seen = baseline.seen\n") > base)
        assertFalse(toPath.contains("AzuPhotoOp.versionOf("))
        assertFalse(toPath.contains("AzuPhotoOp.same("))
        assertTrue(toPath.contains("azuDirectWrite(path, job.newFileTime, job.stamp, staged = encoded, seen = seen, takenOp = job.takenOp)"))
        val toUri = edit.substringAfter("private fun saveBitmapToContentUri(").substringBefore("\n    private fun ")
        assertTrue(toUri.contains("val opKey = listOf(lockPath ?: uri.toString())"))
        assertTrue(
            toUri.contains(
                "if (!org.fossify.gallery.azu.AzuPhotoOp.holds(opKey)) {\n" +
                    "                org.fossify.gallery.azu.AzuPhotoOp.run(opKey) { saveBitmapToContentUri(bitmap, uri, showSavingToast, isCropCommit, announce = false) }\n" +
                    "                return@ensureBackgroundThread\n            }"
            )
        )
        assertTrue(toUri.indexOf("AzuPhotoOp.holds(opKey)") in 0 until toUri.indexOf("AzuSafeWrite.direct("))
        assertTrue(toUri.contains("if (toSource && timeNow > 0L && azuSourceLastModified > 0L && !org.fossify.gallery.azu.AzuMediaDates.sameTime(timeNow, azuSourceLastModified)) {"))
        // 復原：整個流程在 AzuOriginals.revert，一進去就拿鎖（行為見 AzuRevertProofTest）；看圖頁叫的就是它
        val orig = code("azu/AzuOriginals.kt")
        assertTrue(orig.contains("fun revert(path: String, backup: File, confirmed: Revert, io: RevertIo): Reverted = AzuPhotoOp.run(path) {"))
        val pager = code("activities/ViewPagerActivity.kt")
        val confirmed = pager.substringAfter("private fun azuRevertConfirmed(").substringBefore("\n    private fun ")
        assertTrue(confirmed.startsWith("path: String, confirmed: AzuOriginals.Revert) = org.fossify.gallery.azu.AzuPhotoOp.run(path) {"))
        assertTrue(confirmed.contains("when (val r = AzuOriginals.revert(path, backup, confirmed, io)) {"))
        // 失敗只拿掉自己登記的那一筆（帶操作編號）：這幾個檔裡不能再有「不管是誰登記的都清掉」的寫法
        for ((name, body) in listOf("EditActivity.kt" to edit, "ViewPagerActivity.kt" to pager, "AzuOriginals.kt" to orig)) {
            assertFalse(name, body.contains("AzuTakenKeep.forget(listOf("))
        }
        // azu27 第十二輪（Codex 抽查 (i) A4）：Activity.kt 原本也釘「沒有 forget(listOf(」，可是同一個檔的手動「修復拍攝日期」
        // 一開始就 forget(paths)——選到的全部、不管是誰登記的都清掉，而且一張都還沒修（那個寫法沒被這條釘到）。
        // 現在改成一張一張做：只有「這一張改成了、但媒體庫那一筆沒有跟著改」才整筆拿掉（是使用者自己換了日期，
        // 不是哪個操作失敗；行為見 AzuRound12Test 的 manualFix_ 那幾項）。換成更嚴的：整個檔不帶操作編號的作廢
        // 只准有那一處（一次一張，寫在 fixOne 的 forget 接線上），整批的 forget(paths) 也不准；其他三處都帶操作編號
        val manualFix = act.substringAfter("fun AppCompatActivity.fixDateTakenByUser(").substringBefore("\nfun BaseSimpleActivity.saveRotatedImageToFile(")
        assertTrue(manualFix.contains("                            forget = { org.fossify.commons.helpers.AzuTakenKeep.forget(listOf(path)) },\n"))
        assertEquals("Activity.kt：不帶操作編號的只有手動修復那一處", 1, act.split("AzuTakenKeep.forget(listOf(").size - 1)
        // azu27 第十六輪（Codex 抽查第十五輪 A1）：多了「待確認」的三個出口（旋轉、原地改方向、縮小），一樣只拿掉這次操作自己登記的、
        // 都帶操作編號。數字跟著改（3→5、4→7、旋轉 2→3），一樣釘死：不帶操作編號的還是只有手動修復那一處
        assertEquals("Activity.kt：其他作廢都帶操作編號", 5, act.split("AzuTakenKeep.forget(newPath, takenOp)").size - 1)
        assertEquals("Activity.kt：原地改方向的待確認也帶操作編號", 1, act.split("AzuTakenKeep.forget(path, takenOp)").size - 1)
        assertEquals("Activity.kt：一共就這七處", 7, act.split("AzuTakenKeep.forget(").size - 1)
        assertEquals("旋轉：兩個失敗的出口＋待確認", 3, Regex("AzuTakenKeep\\.forget\\(newPath, takenOp\\)").findAll(rotate).count())
        assertTrue(resize.contains("AzuTakenKeep.forget(newPath, takenOp)"))
        assertTrue(edit.contains("if (job.takenOp != 0L) org.fossify.commons.helpers.AzuTakenKeep.forget(file.absolutePath, job.takenOp)"))
        val revertDirect = pager.substringAfter("private fun azuRevertDirect(").substringBefore("\n    override fun ")
        assertEquals("直接寫回原圖：備份壞了、沒寫成", 2, Regex("AzuTakenKeep\\.forget\\(path, takenOp\\)").findAll(revertDirect).count())
        assertTrue(orig.contains("AzuTakenKeep.forget(path, takenOp)"))
    }
}
