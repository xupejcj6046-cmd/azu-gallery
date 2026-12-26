package org.fossify.commons.helpers

import org.fossify.commons.helpers.AzuSystemAsk.Answer
import org.fossify.commons.helpers.AzuSystemAsk.Kind
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * azu27 第七輪（原則 3；Codex 第 3、4 項，Claude 建議 4）：刪除前的核對、作廢、送系統確認前的計畫。
 *
 * 行為測試：假的磁碟（路徑 → 內容＋修改時間）、假的媒體庫（一列一列的路徑＋編號）、假的系統刪除確認
 * （用真的 [AzuSystemAsk] 佇列，照 BaseSimpleActivity.azuDeleteSDK30Request 的順序跑），照情境的先後順序跑。
 * 對應 Codex 第八節的 P0：「比對完切到背景，刪除目的檔，再回前景 → 不送出舊刪除清單」。
 * （「SAF 搬移等待授權期間修改來源」「等超過 60 秒之後才允許」在 AzuSourceDeleteTest；
 * 「搬移目的檔被其他 App 替換」在 AzuTransferTest。）
 */
class AzuDeleteWatchTest {
    /** 假的磁碟：路徑 → (內容, 修改時間) */
    private class Disk {
        val files = ConcurrentHashMap<String, Pair<ByteArray, Long>>()
        fun put(p: String, bytes: ByteArray, time: Long) {
            files[p] = bytes to time
        }

        fun stat(p: String): Pair<Long, Long>? = files[p]?.let { it.first.size.toLong() to it.second }
        fun exists(p: String) = files.containsKey(p)
        fun sha(p: String): String? = files[p]?.let { AzuHash.sha256(it.first) }
        fun delete(p: String): Boolean = files.remove(p) != null
    }

    /**
     * 假的系統刪除確認，照 BaseSimpleActivity.azuDeleteSDK30Request 的順序：
     * 輪到了但畫面不在前面 → 讓位；在前面 → 做送出前的計畫（[plan]，真的程式在背景做）→ 一張都不剩就不送（沒做）→
     * 做計畫的期間畫面離開過前面（azu27 第八輪，Codex 第 1 項：就算已經回來）→ 這份清單不留、整個要求從頭再來 →
     * 做完畫面被切走了 → 讓位（這份清單不留）→ 還在前面才送給系統。
     */
    private class FakeConfirm(private val owner: Any, private val disk: Disk) {
        var inFront = true

        /** 做計畫的途中發生的事（例如使用者切走、別的 App 動了檔案） */
        var whilePlanning: () -> Unit = {}
        val sent = ArrayList<List<String>>()
        val answers = ArrayList<Answer>()
        var plans = 0
        private var ask: AzuSystemAsk.Ask? = null

        fun request(plan: () -> List<String>) {
            ask = AzuSystemAsk.submit(owner, Kind.DELETE, { mine ->
                if (!inFront) {
                    AzuSystemAsk.giveWay(mine)
                } else {
                    plans++
                    val paths = plan()
                    whilePlanning()
                    if (paths.isEmpty()) {
                        AzuSystemAsk.finish(mine, Answer.NO)
                    } else if (!AzuSystemAsk.checkStillGood(mine)) {
                        // 做計畫的期間離開過前面：這份清單不留，已經排回去從頭再來
                    } else if (!inFront) {
                        AzuSystemAsk.giveWay(mine)
                    } else if (AzuSystemAsk.sending(mine)) {
                        sent.add(paths)
                    }
                }
            }) { answers.add(it) }
        }

        fun switchesAway() {
            inFront = false
            AzuSystemAsk.ownerPaused(owner)
        }

        fun comesBack() {
            inFront = true
            AzuSystemAsk.ownerResumed(owner)
        }

        /** 使用者在確認框按了允許／取消：允許就把「送出的那一份清單」上的都刪掉，結果照編號回來 */
        fun userAnswers(allow: Boolean) {
            if (allow) sent.last().forEach { disk.delete(it) }
            AzuSystemAsk.ownerPaused(owner) // 確認框蓋上來過
            assertTrue(AzuSystemAsk.result(owner, ask!!.id, if (allow) Answer.YES else Answer.NO))
            AzuSystemAsk.ownerResumed(owner)
        }
    }

    private val screen = Any()
    private val t = 1684030830000L

    private fun photo(seed: Int, size: Int = 3000) = ByteArray(size) { ((it * 7 + seed) % 251).toByte() }
    private fun src(i: Int) = "/storage/emulated/0/DCIM/Camera/azu27g_$i.jpg"
    private fun dst(i: Int) = "/storage/emulated/0/Pictures/azu27g/azu27g_$i.jpg"

    /** 搬好 [n] 張的那一刻：來源和目的各一份一樣的內容 */
    private fun movedDisk(n: Int) = Disk().apply {
        for (i in 1..n) {
            put(src(i), photo(i), t + i)
            put(dst(i), photo(i), t + i)
        }
    }

    private fun copied(i: Int) = AzuSourceDelete.Copied(src(i), dst(i), photo(i).size.toLong(), t + i, AzuHash.sha256(photo(i)), t + i)

    /** 照 CopyMoveTask.deleteProtectedFiles 的送出前計畫（[rows]：媒體庫現在的列） */
    private fun movePlan(d: Disk, items: List<AzuSourceDelete.Copied>, rows: () -> List<Pair<String, Long>>, onVerify: (AzuSourceDelete.Copied) -> Unit = {}): List<String> =
        AzuDeletePlan.plan(
            items,
            pathOf = { it.source },
            ids = { paths -> uniqueRows(rows(), paths) },
            verify = {
                onVerify(it)
                AzuSourceDelete.stillSame(it, d::stat, d::exists, d::sha)
            },
            glance = { AzuSourceDelete.looksSame(it, d::stat, d::exists) },
        ).map { it.first.source }

    /** 同 Context-storage 的 uniqueExactIds（那個在 extensions 套件，這裡照同樣的規則寫一份給假的媒體庫用；規則本身的測試在 AzuCopyMoveTest） */
    private fun uniqueRows(rows: List<Pair<String, Long>>, wanted: Collection<String>): Map<String, Long> {
        val counts = rows.toSet().groupingBy { it.first.lowercase() }.eachCount()
        return rows.toSet().filter { it.first in wanted && counts[it.first.lowercase()] == 1 }.toMap()
    }

    @Before
    fun setUp() = AzuSystemAsk.resetForTest()

    @After
    fun tearDown() = AzuSystemAsk.resetForTest()

    // ───────────────────────── 核對通過就馬上刪 ─────────────────────────

    @Test
    fun verifiedThenDeletedAtOnce() {
        val d = Disk().apply {
            put("/a.jpg", byteArrayOf(1), 1L)
            put("/changed.jpg", byteArrayOf(2), 1L)
        }
        val order = ArrayList<String>()
        val watch = AzuDeleteWatch(check = { order.add("核對 $it"); it != "/changed.jpg" })
        assertTrue(AzuDeleteWatch.guarded(watch, "/a.jpg") { order.add("刪 /a.jpg"); d.delete("/a.jpg") })
        assertFalse(d.exists("/a.jpg"))
        assertFalse("核對不過：不刪", AzuDeleteWatch.guarded(watch, "/changed.jpg") { order.add("刪 /changed.jpg"); d.delete("/changed.jpg") })
        assertTrue(d.exists("/changed.jpg"))
        assertEquals("每一次刪之前都先核對，核對完馬上刪", listOf("核對 /a.jpg", "刪 /a.jpg", "核對 /changed.jpg"), order)
        assertEquals(setOf("/changed.jpg"), watch.skipped.toSet())
        // 刪除動作自己失敗（核對有過）：回傳刪除的結果，不算跳過
        assertFalse(AzuDeleteWatch.guarded(watch, "/stuck.jpg") { false })
        assertFalse("/stuck.jpg" in watch.skipped)
        // 要分清楚「沒刪（核對不過）」和「刪了但失敗」的呼叫端
        assertNull(watch.deleteIfPasses<Boolean?>("/changed.jpg", null) { true })
        assertEquals(false, watch.deleteIfPasses<Boolean?>("/stuck.jpg", null) { false })
        // 沒有 watch（一般的永久刪除）：照舊直接刪
        assertTrue(AzuDeleteWatch.guarded(null, "/changed.jpg") { d.delete("/changed.jpg") })
    }

    @Test
    fun closed_nothingIsDeletedAnyMore_whicheverWayItComesBack() {
        var checks = 0
        val watch = AzuDeleteWatch(check = { checks++; true }, glance = { checks++; true })
        assertFalse(watch.isClosed)
        assertTrue("沒有正在刪的：馬上回來", watch.close(0L))
        assertTrue(watch.isClosed)
        var deleted = 0
        // 授權框很久以後才按：不管走哪一條路回來都不刪
        assertFalse(AzuDeleteWatch.guarded(watch, "/a.jpg") { deleted++; true })
        assertNull(watch.deleteIfPasses<Boolean?>("/b.jpg", null) { deleted++; true })
        assertFalse("也不會再送系統確認", watch.passes("/c.jpg"))
        assertFalse(watch.glances("/d.jpg"))
        assertEquals("作廢之後一張都沒刪", 0, deleted)
        assertEquals("作廢之後連核對都不做（不用再讀檔）", 0, checks)
        assertEquals(setOf("/a.jpg", "/b.jpg", "/c.jpg", "/d.jpg"), watch.skipped.toSet())
    }

    @Test(timeout = 30_000)
    fun closedWhileStillVerifying_theDeleteDoesNotHappen() {
        // 核對大檔要算很久的雜湊；算到一半，等的人不等了（作廢）。算完就算通過也不能刪
        val verifying = CountDownLatch(1)
        val letVerifyFinish = CountDownLatch(1)
        val watch = AzuDeleteWatch(check = {
            verifying.countDown()
            letVerifyFinish.await(20, TimeUnit.SECONDS)
            true
        })
        var deleted = false
        var result: Boolean? = null
        val worker = thread { result = AzuDeleteWatch.guarded(watch, "/big.mp4") { deleted = true; true } }
        assertTrue(verifying.await(20, TimeUnit.SECONDS))
        assertFalse("還在核對：等不到它做完", watch.close(50L))
        letVerifyFinish.countDown()
        worker.join(20_000)
        assertFalse("核對的期間被作廢：算完也不刪", deleted)
        assertEquals(false, result)
        assertEquals(setOf("/big.mp4"), watch.skipped.toSet())
        assertTrue("現在沒有正在刪的了", watch.close(0L))
    }

    @Test(timeout = 30_000)
    fun closeWaitsForTheDeleteThatAlreadyStarted() {
        // 核對過、刪除動作已經開始的那一下：作廢要等它做完才回來，呼叫端接著看原檔還在不在才是真的結果
        val d = Disk().apply { put("/a.jpg", byteArrayOf(1), 1L) }
        val deleting = CountDownLatch(1)
        val letDeleteFinish = CountDownLatch(1)
        val watch = AzuDeleteWatch(check = { true })
        val worker = thread {
            AzuDeleteWatch.guarded(watch, "/a.jpg") {
                deleting.countDown()
                letDeleteFinish.await(20, TimeUnit.SECONDS)
                d.delete("/a.jpg")
            }
        }
        assertTrue(deleting.await(20, TimeUnit.SECONDS))
        val closeReturned = CountDownLatch(1)
        var waited = false
        var existedWhenCloseReturned: Boolean? = null
        val closer = thread {
            waited = watch.close(20_000L)
            existedWhenCloseReturned = d.exists("/a.jpg")
            closeReturned.countDown()
        }
        assertFalse("刪除還沒做完：作廢還不能回來", closeReturned.await(300, TimeUnit.MILLISECONDS))
        letDeleteFinish.countDown()
        assertTrue(closeReturned.await(20, TimeUnit.SECONDS))
        worker.join(20_000)
        closer.join(20_000)
        assertTrue(waited)
        assertEquals("作廢回來的時候，那一下刪除已經做完了（看原檔在不在才準）", false, existedWhenCloseReturned)
        // 之後不會再有別的刪除
        assertFalse(AzuDeleteWatch.guarded(watch, "/b.jpg") { true })
    }

    @Test
    fun glance_isASeparateQuickLook_andErrorsCountAsNo() {
        val watch = AzuDeleteWatch(check = { true }, glance = { it != "/changed.jpg" })
        assertTrue(watch.glances("/a.jpg"))
        assertFalse(watch.glances("/changed.jpg"))
        assertEquals(setOf("/changed.jpg"), watch.skipped.toSet())
        // 沒給最後一眼的呼叫端照舊
        assertTrue(AzuDeleteWatch(check = { true }).glances("/a.jpg"))
        // 核對、最後一眼出錯都算不過
        val bad = AzuDeleteWatch(check = { throw SecurityException() }, glance = { throw IllegalStateException() })
        assertFalse(bad.passes("/x.jpg"))
        assertFalse(bad.glances("/y.jpg"))
        var deleted = false
        assertFalse(AzuDeleteWatch.guarded(bad, "/z.jpg") { deleted = true; true })
        assertFalse(deleted)
        assertEquals(setOf("/x.jpg", "/y.jpg", "/z.jpg"), bad.skipped.toSet())
        assertFalse("預設不是「呼叫端已經試過直接刪」", watch.directTried)
        assertTrue(AzuDeleteWatch(check = { true }, directTried = true).directTried)
    }

    // ───────────────────────── 送系統確認前的計畫 ─────────────────────────

    @Test
    fun plan_sendsOnlyExactVerifiedAndStillUnchanged_inThatOrder() {
        val calls = ArrayList<String>()
        val plan = AzuDeletePlan.plan(
            listOf("/a.jpg", "/noRow.jpg", "/changed.jpg", "/b.jpg", "/touchedLater.jpg"),
            pathOf = { it },
            ids = { paths ->
                calls.add("查 ${paths.size} 個")
                mapOf("/a.jpg" to 1L, "/changed.jpg" to 2L, "/b.jpg" to 3L, "/touchedLater.jpg" to 4L)
            },
            verify = { calls.add("核對 $it"); it != "/changed.jpg" },
            glance = { calls.add("看 $it"); it != "/touchedLater.jpg" },
        )
        assertEquals(listOf("/a.jpg" to 1L, "/b.jpg" to 3L), plan)
        // azu27 第八輪（Codex 第 2 項）換成更嚴的：原本的順序一樣都在，最後多釘一步——全部看完之後，要送的那幾張整批再查一次編號
        // （一次查完，不是一張查一次；最後一眼沒過的不用查）
        assertEquals(
            "媒體庫查不到的不核對也不送；全部核對完才看最後一眼；核對不過的不用再看；要送的最後整批再查一次編號",
            listOf(
                "查 5 個", "核對 /a.jpg", "核對 /changed.jpg", "核對 /b.jpg", "核對 /touchedLater.jpg",
                "看 /a.jpg", "看 /b.jpg", "看 /touchedLater.jpg", "查 2 個",
            ),
            calls,
        )
    }

    // ───────────────────────── azu27 第八輪（Codex 第 1、2 項） ─────────────────────────

    @Test
    fun switchedAwayAndBackWhileStillVerifying_theWholePlanIsRedone_andTheSwappedPhotoIsNotSent() {
        // 一批 4 張。核對到第 4 張的時候使用者切到別的 App，把第 1 張（已經核對過）換成大小、修改時間都一樣的另一份內容，再切回來。
        // 核對完的那一刻畫面在前面——原本只看「現在在不在前面」，就拿這份清單送了（最後一眼只看大小、時間，看不出來）
        val d = movedDisk(4)
        val items = (1..4).map { copied(it) }
        val rows = (1..4).map { src(it) to it.toLong() }
        val confirm = FakeConfirm(screen, d)
        val swapped = photo(55) // 跟第 1 張一樣大
        var swaps = 0
        confirm.request {
            movePlan(d, items, { rows }) { verifying ->
                if (verifying.source == src(4) && swaps++ == 0) {
                    confirm.switchesAway()
                    d.put(src(1), swapped, t + 1) // 修改時間也跟原本一樣
                    confirm.comesBack()
                }
            }
        }
        assertEquals("離開過：整個計畫重做一次", 2, confirm.plans)
        assertEquals("只送出一份清單，而且是重新核對過的", listOf(listOf(src(2), src(3), src(4))), confirm.sent)
        confirm.userAnswers(allow = true)
        assertArrayEquals("被換過的那一張還在（沒有被當成核對過的刪掉）", swapped, d.files[src(1)]!!.first)
        assertTrue("它的另一份也還在", d.exists(dst(1)))
        assertFalse(d.exists(src(2)) || d.exists(src(3)) || d.exists(src(4)))
    }

    @Test
    fun photoMovedAwayAndAnIdenticalCopyPutBackWhileVerifying_theOldMediaStoreIdIsNotSent() {
        // 核對的期間（一批大檔要好幾分鐘）第 2 張被別的 App 搬走，原本的位置又放了一份內容一樣的：
        // 路徑、大小、時間、雜湊都對得上，可是一開始查到的編號（2）現在是搬走的那一張的，原本的位置是新的一筆（編號 9）。
        // 原本照一開始查的編號送：系統刪掉的會是搬走的那一張
        val d = movedDisk(3)
        val items = (1..3).map { copied(it) }
        var rows = (1..3).map { src(it) to it.toLong() }
        val plan = AzuDeletePlan.plan(
            items,
            pathOf = { it.source },
            ids = { paths -> uniqueRows(rows, paths) },
            verify = {
                if (it.source == src(3)) {
                    rows = listOf(src(1) to 1L, "/storage/emulated/0/Pictures/elsewhere/azu27g_2.jpg" to 2L, src(2) to 9L, src(3) to 3L)
                }
                AzuSourceDelete.stillSame(it, d::stat, d::exists, d::sha)
            },
            glance = { AzuSourceDelete.looksSame(it, d::stat, d::exists) },
        )
        assertEquals("編號變了的那一張不送（原檔留著）", listOf(src(1) to 1L, src(3) to 3L), plan.map { it.first.source to it.second })
    }

    @Test
    fun idsAreAskedOnceMoreAfterVerifying_inOneBatch_andAnErrorThereSendsNothing() {
        val d = movedDisk(3)
        val items = (1..3).map { copied(it) }
        val rows = (1..3).map { src(it) to it.toLong() }
        val asked = ArrayList<List<String>>()
        fun plan(glanceOk: (String) -> Boolean) = AzuDeletePlan.plan(
            items,
            pathOf = { it.source },
            ids = { paths ->
                asked.add(paths.toList())
                uniqueRows(rows, paths)
            },
            verify = { AzuSourceDelete.stillSame(it, d::stat, d::exists, d::sha) },
            glance = { glanceOk(it.source) },
        )
        assertEquals(2, plan { it != src(2) }.size)
        assertEquals("整批一次查完，只查要送的", listOf((1..3).map { src(it) }, listOf(src(1), src(3))), asked)
        asked.clear()
        assertTrue(plan { false }.isEmpty())
        assertEquals("一張都不剩：不用再查", 1, asked.size)
        // 再查的時候出錯、查不到那一筆了：不送
        var calls = 0
        val broken = AzuDeletePlan.plan(
            items,
            pathOf = { it.source },
            ids = { paths -> if (calls++ == 0) uniqueRows(rows, paths) else throw IllegalStateException("媒體庫查不到") },
            verify = { true },
            glance = { true },
        )
        assertTrue(broken.isEmpty())
        calls = 0
        val gone = AzuDeletePlan.plan(
            items,
            pathOf = { it.source },
            ids = { paths -> if (calls++ == 0) uniqueRows(rows, paths) else uniqueRows(rows.filter { it.first != src(2) }, paths) },
            verify = { true },
            glance = { true },
        )
        assertEquals(listOf(src(1), src(3)), gone.map { it.first.source })
    }

    @Test
    fun plan_anyErrorKeepsThatPhoto() {
        assertTrue(AzuDeletePlan.plan(listOf("/a.jpg"), { it }, { throw SecurityException("查不到") }, { true }, { true }).isEmpty())
        assertTrue(AzuDeletePlan.plan(listOf("/a.jpg"), { it }, { mapOf("/a.jpg" to 1L) }, { throw IllegalStateException() }, { true }).isEmpty())
        assertTrue(AzuDeletePlan.plan(listOf("/a.jpg"), { it }, { mapOf("/a.jpg" to 1L) }, { true }, { throw IllegalStateException() }).isEmpty())
        // 一張出錯不影響別張
        val plan = AzuDeletePlan.plan(
            listOf("/a.jpg", "/b.jpg"), { it }, { mapOf("/a.jpg" to 1L, "/b.jpg" to 2L) },
            { if (it == "/a.jpg") throw IllegalStateException() else true }, { true },
        )
        assertEquals(listOf("/b.jpg" to 2L), plan)
        var asked = false
        assertTrue(AzuDeletePlan.plan(emptyList<String>(), { it }, { asked = true; emptyMap() }, { true }, { true }).isEmpty())
        assertFalse("沒有要送的就不用查媒體庫", asked)
    }

    // ───────────────────────── P0：比對完切到背景，刪除目的檔，再回前景 ─────────────────────────

    @Test
    fun verifiedThenSwitchedAway_destinationDeletedMeanwhile_theOldListIsNeverSent() {
        val d = movedDisk(3)
        val items = (1..3).map { copied(it) }
        val rows = (1..3).map { src(it) to it.toLong() }
        val confirm = FakeConfirm(screen, d)
        // 核對（算雜湊）的途中使用者切去別的 App
        confirm.whilePlanning = { if (confirm.plans == 1) confirm.switchesAway() }
        confirm.request { movePlan(d, items, { rows }) }
        assertEquals(1, confirm.plans)
        assertTrue("切走的期間什麼都沒送給系統", confirm.sent.isEmpty())
        assertTrue(confirm.answers.isEmpty())

        // 半小時後：別的 App 把第 2 張的目的檔刪了、把第 3 張的原檔改了
        d.delete(dst(2))
        val edited = photo(99)
        d.put(src(3), edited, t + 999_000L)
        confirm.comesBack()
        assertEquals("回到前面：整個計畫重做一次", 2, confirm.plans)
        assertEquals("送出的是重新核對的清單，不是半小時前的", listOf(listOf(src(1))), confirm.sent)

        confirm.userAnswers(allow = true)
        assertEquals(listOf(Answer.YES), confirm.answers)
        assertFalse("核對過的那張搬走了", d.exists(src(1)))
        assertTrue(d.exists(dst(1)))
        assertTrue("目的檔不見的那張：原檔還在（沒有任何一張照片不見）", d.exists(src(2)))
        assertArrayEquals("被改過的原檔：新內容還在", edited, d.files[src(3)]!!.first)
        // 結算照原檔還在不在：還在的當複製
        val kept = (1..3).map { src(it) }.filter { d.exists(it) }
        assertEquals(listOf(src(2), src(3)), kept)
    }

    @Test
    fun bigBatch_firstPhotoChangedWhileTheLastOneWasStillBeingVerified_isNotSent() {
        // 一批很多大檔：第 1 張核對完（整份算雜湊）到真的送出，中間還要核對後面每一張，可能隔好幾分鐘
        val d = movedDisk(4)
        val items = (1..4).map { copied(it) }
        val rows = (1..4).map { src(it) to it.toLong() }
        val confirm = FakeConfirm(screen, d)
        val edited = photo(77, size = 3100)
        confirm.request {
            movePlan(d, items, { rows }) { verifying ->
                // 正在核對第 4 張的時候：別的 App 改了第 1 張的原檔、刪了第 2 張的目的檔
                if (verifying.source == src(4)) {
                    d.put(src(1), edited, t + 60_000L)
                    d.delete(dst(2))
                }
            }
        }
        assertEquals("核對時都還對，送出前的最後一眼發現變了：不送", listOf(listOf(src(3), src(4))), confirm.sent)
        confirm.userAnswers(allow = true)
        assertArrayEquals(edited, d.files[src(1)]!!.first)
        assertTrue(d.exists(src(2)))
        assertFalse(d.exists(src(3)))
        assertFalse(d.exists(src(4)))
    }

    @Test
    fun mediaStoreRowsThatAreNotExactAndUnique_areNeverSent() {
        val d = movedDisk(4)
        val items = (1..4).map { copied(it) }
        val rows = listOf(
            src(1) to 1L,
            // 第 2 張：媒體庫裡只有大小寫不同的一筆（查不到完全一樣的路徑）
            src(2).replace("DCIM", "dcim") to 2L,
            // 第 3 張：同一個路徑兩筆
            src(3) to 3L, src(3) to 33L,
            // 第 4 張：完全一樣的一筆，另外還有只差大小寫的一筆（同一個檔，分不出哪一筆才對）
            src(4) to 4L, src(4).uppercase() to 44L,
        )
        val confirm = FakeConfirm(screen, d)
        confirm.request { movePlan(d, items, { rows }) }
        assertEquals(listOf(listOf(src(1))), confirm.sent)
        confirm.userAnswers(allow = true)
        assertEquals("對不上的那幾張原檔都留著", listOf(src(2), src(3), src(4)), (1..4).map { src(it) }.filter { d.exists(it) })
    }

    @Test
    fun nothingLeftToSend_isAnsweredNo_withoutOpeningADialog() {
        val d = movedDisk(1)
        d.delete(dst(1))
        val confirm = FakeConfirm(screen, d)
        confirm.request { movePlan(d, listOf(copied(1)), { listOf(src(1) to 1L) }) }
        assertTrue(confirm.sent.isEmpty())
        assertEquals("一張都不能送：沒有確認框，確定沒刪", listOf(Answer.NO), confirm.answers)
        assertTrue(d.exists(src(1)))
    }

    // ───────────────────────── 第八輪（Claude 小 4）：重做時不留上一輪記的「跳過」 ─────────────────────────

    /** 照 azuDeleteSDK30Paths 的送出前計畫（有 watch 的那條路；見 realCode_… 釘住的原始碼） */
    private fun watchPlan(watch: AzuDeleteWatch, requestId: Int, paths: List<String>, rows: () -> List<Pair<String, Long>>): List<String> {
        watch.retrying(paths)
        val plan = AzuDeletePlan.plan(
            paths,
            pathOf = { it },
            ids = { wanted -> uniqueRows(rows(), wanted) },
            verify = { watch.passes(it) },
            glance = { watch.glances(it) },
        )
        return watch.requesting(requestId, plan.map { it.first })
    }

    @Test
    fun redoneAfterGivingWay_thePhotoThatPassesThisTimeIsNoLongerMarkedSkipped() {
        val d = movedDisk(3)
        val all = (1..3).map { src(it) }
        val rows = all.mapIndexed { i, p -> p to (i + 1).toLong() }
        var scanning = true // 第一輪時第 2 張剛好在被掃描：最後一眼不過
        val watch = AzuDeleteWatch(check = { true }, glance = { path -> !(scanning && path == src(2)) })
        val confirm = FakeConfirm(screen, d)
        confirm.whilePlanning = { if (confirm.plans == 1) confirm.switchesAway() } // 第一輪核對完，畫面被切走
        confirm.request { watchPlan(watch, 1, all, { rows }) }
        assertTrue("第一輪的清單不送", confirm.sent.isEmpty())
        assertEquals("第一輪：第 2 張沒過", setOf(src(2)), watch.skipped.toSet())

        scanning = false
        confirm.comesBack() // 回到前面：整個重做
        assertEquals(2, confirm.plans)
        assertEquals(listOf(all), confirm.sent)
        // 原本：第 2 張這一輪過了、也送出去了，卻還留在 skipped 裡——之後要補刪時會被略過，整批顯示成失敗
        assertTrue("這一輪通過、送出去的不能還算跳過", watch.skipped.isEmpty())
        confirm.userAnswers(allow = true)
        assertTrue(all.none { d.exists(it) })
    }

    @Test
    fun retrying_onlyForgetsThePhotosBeingRedone_andThisRoundsFailuresAreRecordedAgain() {
        val watch = AzuDeleteWatch(check = { it != "/changed.jpg" })
        assertFalse(watch.passes("/changed.jpg"))
        watch.skipped.add("/other.jpg") // 不在這一輪重做的（別條路記的）
        assertEquals(setOf("/changed.jpg", "/other.jpg"), watch.skipped.toSet())
        watch.retrying(listOf("/changed.jpg", "/fine.jpg"))
        assertEquals("不在這一輪重做的不動", setOf("/other.jpg"), watch.skipped.toSet())
        // 這一輪還是不過的，照樣記回去
        assertFalse(watch.passes("/changed.jpg"))
        assertEquals(setOf("/other.jpg", "/changed.jpg"), watch.skipped.toSet())
    }

    // ───────────────────────── 真的程式有照這個順序接 ─────────────────────────

    @Test
    fun realCode_everyRealDeleteGoesThroughTheGate_andRequestsUseThePlan() {
        val roots = listOf(File("src/main/kotlin"), File("commons/src/main/kotlin"), File("commons/commons/src/main/kotlin"))
        val root = roots.first { it.isDirectory }
        fun code(rel: String) = File(root, rel).readText().replace("\r\n", "\n")
        val act = code("org/fossify/commons/extensions/Activity.kt")
        val body = act.substringAfter("fun BaseSimpleActivity.deleteFileBg(").substringBefore("\nprivate fun BaseSimpleActivity.deleteSdk30(")
        assertTrue(body.contains("fun guarded(delete: () -> Boolean): Boolean = org.fossify.commons.helpers.AzuDeleteWatch.guarded(watch, path, delete)"))
        // 三種系統文件介面的刪除：各只有一處，而且都包在 guarded 裡（核對通過才刪、作廢之後不刪）
        listOf(
            "deleteAndroidSAFDirectory(path, allowDeleteFolder) { deleted = it }",
            "trySAFFileDelete(fileDirItem, allowDeleteFolder) { ok -> deleted = ok }",
            "deleteDocumentWithSAFSdk30(fileDirItem, allowDeleteFolder) { ok -> deleted = ok }",
        ).forEach { call ->
            val name = call.substringBefore("(")
            assertEquals("$name 只有一處", 1, Regex("""\b$name\(""").findAll(body).count())
            val at = body.indexOf(call)
            assertTrue(call, at > 0)
            assertTrue("$name 要包在 guarded 裡", Regex("""guarded \{\s+var deleted = false\s+$""").containsMatchIn(body.substring(0, at)))
        }
        // 直接刪：有核對的走 deleteIfPasses，沒有 watch 的才直接刪；其他地方沒有第三個 file.delete()
        assertEquals(2, Regex("""file\.delete\(\)""").findAll(body).count())
        assertTrue(body.contains("val removed = watch.deleteIfPasses<Boolean?>(path, null) { file.delete() }"))
        assertTrue(body.contains("} else if (watch == null) {\n                fileDeleted = file.delete()\n            } else {"))
        // 有核對的刪除不走「整個資料夾連裡面一起刪」
        assertTrue(body.contains("if (watch == null && getIsPathDirectory(file.absolutePath) && allowDeleteFolder) {"))
        assertEquals(1, Regex("""deleteRecursively\(""").findAll(body).count())
        // 送系統確認：用同一個送出計畫，只認路徑完全一樣、只有一筆的媒體庫編號
        val request = act.substringAfter("private fun BaseSimpleActivity.azuDeleteSDK30Paths(").substringBefore("\nprivate fun BaseSimpleActivity.deleteFilesCasual(")
        assertTrue(request.contains("org.fossify.commons.helpers.AzuDeletePlan.plan("))
        assertTrue(request.contains("ids = { paths -> queryExactMediaStoreIds(this, paths) },"))
        assertTrue(request.contains("watch.passes(it)"))
        assertTrue(request.contains("glance = { watch.glances(it) },"))
        assertTrue(request.contains("val allowed = watch.requesting(requestId, plan.map { it.first })"))
        assertFalse("不再用會退回不分大小寫比對的查法", request.contains("queryMediaStoreIds(this, files.map"))
        // azu27 第八輪（Claude 小 4）：每一輪開始先忘掉上一輪記的「跳過」，再查、再核對（上面的 watchPlan 照這個順序）
        val clear = request.indexOf("sent.clear()")
        val retry = request.indexOf("watch.retrying(files.map { it.path })")
        assertTrue(clear in 0 until retry)
        assertTrue(retry in 0 until request.indexOf("org.fossify.commons.helpers.AzuDeletePlan.plan("))
        // 畫面不在前面就讓位、回來整個重做（FakeConfirm 照這個順序）
        val base = code("org/fossify/commons/activities/BaseSimpleActivity.kt")
        val req = base.substringAfter("fun azuDeleteSDK30Request(").substringBefore("\n    @SuppressLint(\"NewApi\")\n    fun trashSDK30Uris(")
        assertTrue(req.indexOf("beforeSend(ask.id)") in 0 until req.indexOf("azuSendIntentSender(ask, delete)"))
        // azu27 第八輪（Codex 第 1 項）：核對完、送出前先問「核對的期間離開過前面嗎」，離開過就不送（FakeConfirm 照這個順序）
        assertTrue(
            req.contains(
                "} else if (org.fossify.commons.helpers.AzuSystemAsk.checkStillGood(ask)) {\n" +
                    "                        azuSendIntentSender(ask, delete) { MediaStore.createDeleteRequest(contentResolver, send).intentSender }\n" +
                    "                    }"
            )
        )
        assertEquals("送出只有這一處", 1, Regex("azuSendIntentSender\\(ask, delete\\)").findAll(req).count())
        val send = base.substringAfter("private fun azuSendIntentSender(").substringBefore("\n    @SuppressLint(\"NewApi\")")
        assertTrue(send.indexOf("if (!azuMaySend(ask)) return") in 0 until send.indexOf("AzuSystemAsk.sending(ask)"))
        val may = base.substringAfter("internal fun azuMaySend(").substringBefore("\n    private fun azuAskBool(")
        assertTrue(may.contains("if (!azuCanShowSystemScreens()) {\n            org.fossify.commons.helpers.AzuSystemAsk.giveWay(ask)\n            return false\n        }"))
    }
}
