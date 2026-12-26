package org.fossify.commons.helpers

import org.fossify.commons.asynctasks.CopyMoveTask
import org.fossify.commons.helpers.AzuSourceDelete.Way
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * azu27 第五輪（Codex 第 11 項，Claude 第 2 項）：搬移時原檔怎麼刪、什麼時候結算。
 * 用假的檔案系統（一組「還在的路徑」）模擬 Android 11 以上沒有所有檔案存取權：別的 App 拍的照片直接刪不掉，
 * 要等系統確認框（允許／取消），按了才結算哪些算搬走（原本還沒按就結算，原檔還在就當複製）。
 */
class AzuSourceDeleteTest {
    private class FakeStorage(paths: List<String>, private val own: Set<String> = emptySet()) {
        val files = paths.toMutableSet()

        /** File.delete：只有 App 自己建的刪得掉 */
        fun deleteNow(p: String) = p in own && files.remove(p)

        fun exists(p: String) = p in files

        /** 系統刪除確認框：允許就把問的都刪掉，取消就都不動 */
        fun answer(allow: Boolean, asked: List<String>) {
            if (allow) files.removeAll(asked.toSet())
        }
    }

    private val photos = (1..5).map { "/storage/emulated/0/DCIM/Camera/azu27e_$it.jpg" }

    /** 照 CopyMoveTask 的順序跑一次搬移：逐張抄好、刪原檔（排隊的最後一次問系統），回傳（搬走的、原檔還在的） */
    private fun move(
        storage: FakeStorage, copied: List<String>, allow: Boolean, folderDelete: ((String) -> Boolean)? = null,
    ): Pair<Set<String>, Set<String>> {
        val asked = ArrayList<String>()
        val results = ArrayList<Pair<String, String>>()
        for (src in copied) {
            results.add(src to src.replace("/DCIM/Camera/", "/Pictures/azu27e/"))
            when (AzuSourceDelete.first(src, rPlus = true, plain = true, deleteNow = storage::deleteNow, folderDelete = folderDelete, exists = storage::exists)) {
                Way.DELETED -> Unit
                Way.ASK_SYSTEM -> asked.add(src)
                Way.WAIT -> error("Android 11 以上一般資料夾不該等 deleteFileBg")
                Way.KEEP -> error("這裡沒給核對（預設通過），不該出現 KEEP")
            }
        }
        // 全部抄完才問一次（一個確認框），問完才結算
        storage.answer(allow, asked)
        val kept = CopyMoveTask.keptSourcesOf(copyOnly = false, results) { storage.exists(it) }
        return results.map { it.first }.filter { it !in kept }.toSet() to kept
    }

    @Test
    fun android11WithoutAllFilesAccess_allowMovesThemAll() {
        val storage = FakeStorage(photos)
        val (moved, kept) = move(storage, photos, allow = true)
        assertEquals(photos.toSet(), moved)
        assertTrue(kept.isEmpty())
        assertTrue(storage.files.isEmpty())
    }

    @Test
    fun android11WithoutAllFilesAccess_cancelKeepsThemAllAsCopies() {
        val storage = FakeStorage(photos)
        val (moved, kept) = move(storage, photos, allow = false)
        assertTrue(moved.isEmpty())
        assertEquals("按取消：原檔都還在，全部當複製（收藏、標籤、日期留在原檔）", photos.toSet(), kept)
        assertEquals(photos.toSet(), storage.files)
    }

    @Test
    fun batchWithPartialFailure_onlyTheCopiedOnesAreSettled() {
        // 5 張裡第 2、4 張沒抄成（例如查不到拍攝時間、目的地有同名檔）：不刪、不問、不在結果裡。
        // 抄成的 3 張裡第 1 張是 App 自己建的（直接刪掉），另外 2 張排隊問系統
        val copied = listOf(photos[0], photos[2], photos[4])
        val storage = FakeStorage(photos, own = setOf(photos[0]))
        val (moved, kept) = move(storage, copied, allow = true)
        assertEquals(copied.toSet(), moved)
        assertTrue(kept.isEmpty())
        assertEquals("沒抄成的原檔一定還在", setOf(photos[1], photos[3]), storage.files)
        // 同一批按取消：直接刪掉的那張算搬走，排隊的兩張當複製
        val storage2 = FakeStorage(photos, own = setOf(photos[0]))
        val (moved2, kept2) = move(storage2, copied, allow = false)
        assertEquals(setOf(photos[0]), moved2)
        assertEquals(setOf(photos[2], photos[4]), kept2)
        assertEquals(photos.toSet() - photos[0], storage2.files)
    }

    @Test
    fun folderAccessDeletesWithoutAsking() {
        // 已經給過那個資料夾的權限：用它刪，不跳確認框（按取消也沒差）
        val storage = FakeStorage(photos)
        val (moved, kept) = move(storage, photos, allow = false, folderDelete = { storage.files.remove(it) })
        assertEquals(photos.toSet(), moved)
        assertTrue(kept.isEmpty())
        // 用資料夾權限說刪了、其實還在：改排隊問系統，不當成刪掉
        val stubborn = FakeStorage(photos)
        assertEquals(Way.ASK_SYSTEM, AzuSourceDelete.first(photos[0], true, true, stubborn::deleteNow, { true }, stubborn::exists))
    }

    @Test
    fun otherPlacesWaitForTheirOwnAnswer() {
        val storage = FakeStorage(photos)
        // Android 8～10 直接刪不掉的（記憶卡）：交給 deleteFileBg、等它回報
        assertEquals(Way.WAIT, AzuSourceDelete.first(photos[0], rPlus = false, plain = true, deleteNow = storage::deleteNow, folderDelete = null, exists = storage::exists))
        // 隨身碟、Android/data：不直接刪，交給 deleteFileBg、等它回報
        assertEquals(Way.WAIT, AzuSourceDelete.first(photos[0], rPlus = true, plain = false, deleteNow = { error("隨身碟不直接刪") }, folderDelete = null, exists = storage::exists))
        // 直接刪得掉的（有所有檔案存取權、Android 8～10 內部空間）：刪掉就好
        val mine = FakeStorage(photos, own = photos.toSet())
        assertEquals(Way.DELETED, AzuSourceDelete.first(photos[0], rPlus = false, plain = true, deleteNow = mine::deleteNow, folderDelete = null, exists = mine::exists))
        assertEquals(Way.DELETED, AzuSourceDelete.first(photos[1], rPlus = true, plain = true, deleteNow = mine::deleteNow, folderDelete = null, exists = mine::exists))
        assertFalse(mine.exists(photos[0]))
    }

    // ---------------- azu27 第六輪（原則 3；Codex 第 5 項）：刪原檔之前的最後一刻再核對 ----------------
    // azu27 第七輪（原則 3、7）：核對改成「兩邊現在的內容雜湊都等於抄的時候記下的那一個」（原本兩邊整份讀出來互相比）。
    // 第六輪的 5 個測試都留著，只是核對的寫法換成雜湊版（stillSame 的第 4 個參數從「兩邊比」換成「算一邊的雜湊」）。
    // 斷言只有更嚴沒有變鬆——另外多了三種原本會放行、現在要擋下的情況：
    // 兩邊一起被換成同一張別的照片、沒記到雜湊、算雜湊的途中原檔被換掉。

    /** 假的檔案：路徑 → (內容, 修改時間) */
    private class Disk {
        val files = ConcurrentHashMap<String, kotlin.Pair<ByteArray, Long>>()
        fun put(p: String, bytes: ByteArray, time: Long) {
            files[p] = bytes to time
        }

        fun stat(p: String): kotlin.Pair<Long, Long>? = files[p]?.let { it.first.size.toLong() to it.second }
        fun exists(p: String) = files.containsKey(p)
        fun sha(p: String): String? = files[p]?.let { AzuHash.sha256(it.first) }
        fun delete(p: String): Boolean = files.remove(p) != null
    }

    private val src = "/storage/emulated/0/DCIM/Camera/azu27f_1.jpg"
    private val dst = "/storage/emulated/0/Pictures/azu27f/azu27f_1.jpg"
    private val photo = ByteArray(5000) { (it % 13).toByte() }
    private val t = 1684030830000L
    private val photoSha = AzuHash.sha256(photo)

    /** 抄好、核對好的那一刻 */
    private fun copiedDisk() = Disk().apply {
        put(src, photo, t)
        put(dst, photo.clone(), t)
    }

    /** 抄的時候記下的：原檔的大小、時間，內容雜湊，目的檔的時間 */
    private fun copied(sourceTime: Long = t, sha: String = photoSha, destinationTime: Long = t) =
        AzuSourceDelete.Copied(src, dst, photo.size.toLong(), sourceTime, sha, destinationTime)

    private fun check(d: Disk, sourceTime: Long = t) = AzuSourceDelete.stillSame(copied(sourceTime), d::stat, d::exists, d::sha)

    @Test
    fun stillSame_untouched_mayDelete() {
        assertTrue(check(copiedDisk()))
    }

    @Test
    fun stillSame_sourceEditedAfterTheCopy_keepsBoth() {
        // 500 張搬到一半，第一張的原檔又被編輯（時間變了）
        val d = copiedDisk().apply { put(src, photo.clone().apply { this[10] = 99 }, t + 1000L) }
        assertFalse(check(d))
        // 被同大小、同時間的別張換掉（只有內容不一樣）：內容雜湊抓得到
        val same = copiedDisk().apply { put(src, photo.clone().apply { this[4999] = 77 }, t) }
        assertFalse(check(same))
    }

    @Test
    fun stillSame_copyGoneOrBroken_keepsTheSource() {
        assertFalse("目的檔被刪掉：原檔絕對不能刪", check(copiedDisk().apply { files.remove(dst) }))
        assertFalse("目的檔被改壞", check(copiedDisk().apply { put(dst, photo.copyOf(100), t) }))
        assertFalse("目的檔被改掉一個位元組（一樣大）", check(copiedDisk().apply { put(dst, photo.clone().apply { this[2500] = 1 }, t) }))
        assertFalse("原檔已經不在（別的 App 刪了）", check(copiedDisk().apply { files.remove(src) }))
    }

    @Test
    fun stillSame_locationWithoutTimes_stillComparesBytes() {
        // 讀不到修改時間的位置（隨身碟、Android/data）：跳過時間那項，內容照比
        assertTrue(check(copiedDisk(), sourceTime = 0L))
        assertFalse(check(copiedDisk().apply { put(src, photo.clone().apply { this[0] = 1 }, 0L) }, sourceTime = 0L))
    }

    @Test
    fun stillSame_errorWhileChecking_keepsBoth() {
        val c = copied()
        val stat: (String) -> kotlin.Pair<Long, Long>? = { photo.size.toLong() to t }
        assertFalse(AzuSourceDelete.stillSame(c, { throw SecurityException("沒有權限") }, { true }, { photoSha }))
        assertFalse(AzuSourceDelete.stillSame(c, stat, { true }, { throw IllegalStateException() }))
        assertFalse("讀不到（雜湊算不出來）也不刪", AzuSourceDelete.stillSame(c, stat, { true }, { null }))
        assertFalse(AzuSourceDelete.stillSame(c, stat, { throw SecurityException() }, { photoSha }))
        // 對照：每一樣都對才可以刪
        assertTrue(AzuSourceDelete.stillSame(c, stat, { true }, { photoSha }))
    }

    // ---------------- azu27 第七輪（原則 3、7）：比雜湊之後多擋下的情況 ----------------

    @Test
    fun stillSame_bothReplacedByTheSameOtherPhoto_keepsBoth() {
        // 兩邊一起被換成同一張別的照片（一樣大、修改時間也一樣）：原本「兩邊互相比」會過，
        // 現在跟抄的時候記下的雜湊比，不會過
        val other = photo.clone().apply { this[123] = 55 }
        val d = Disk().apply {
            put(src, other, t)
            put(dst, other.clone(), t)
        }
        assertTrue("（舊的比法：兩邊互相比是一樣的）", AzuTransfer.sameContent({ d.files[src]!!.first.inputStream() }, { d.files[dst]!!.first.inputStream() }))
        assertFalse(check(d))
    }

    @Test
    fun stillSame_noRecordedHash_neverDeletes() {
        val d = copiedDisk()
        assertFalse("抄的時候沒記到雜湊：證明不了還是那一份", AzuSourceDelete.stillSame(copied(sha = ""), d::stat, d::exists, d::sha))
        assertFalse(AzuSourceDelete.stillSame(copied(sha = ""), d::stat, d::exists, { "" }))
        // 舊的寫法（只給四個值）建出來的也一樣不刪
        assertFalse(AzuSourceDelete.stillSame(AzuSourceDelete.Copied(src, dst, photo.size.toLong(), t), d::stat, d::exists, d::sha))
    }

    @Test
    fun stillSame_sourceSwappedWhileHashing_keepsBoth() {
        // 大檔算雜湊要一段時間：原檔的雜湊剛算完（還是那一份），就被換成別張
        val d = copiedDisk()
        var hashed = 0
        val ok = AzuSourceDelete.stillSame(copied(), d::stat, d::exists) { p ->
            hashed++
            val sha = d.sha(p)
            if (p == src) d.put(src, photo.clone().apply { this[7] = 1 }, t + 3000L)
            sha
        }
        assertEquals("兩邊各算一次", 2, hashed)
        assertFalse("算完再看一次原檔，變了就不刪", ok)
    }

    @Test
    fun first_verifiesRightBeforeTheFirstRealDelete() {
        val storage = FakeStorage(photos, own = photos.toSet())
        val order = ArrayList<String>()
        // 直接刪得掉的：核對完馬上刪
        assertEquals(
            Way.DELETED,
            AzuSourceDelete.first(
                photos[0], rPlus = true, plain = true,
                deleteNow = { order.add("刪"); storage.deleteNow(it) }, folderDelete = null, exists = storage::exists,
                verify = { order.add("核對"); true },
            ),
        )
        assertEquals(listOf("核對", "刪"), order)
        // 核對不過：不刪、不用資料夾權限刪、不問系統、不等授權——兩份都留
        var touched = false
        assertEquals(
            Way.KEEP,
            AzuSourceDelete.first(photos[1], rPlus = true, plain = true, deleteNow = { touched = true; true }, folderDelete = { touched = true; true }, exists = storage::exists, verify = { false }),
        )
        assertEquals(
            Way.KEEP,
            AzuSourceDelete.first(photos[1], rPlus = false, plain = true, deleteNow = { touched = true; true }, folderDelete = null, exists = storage::exists, verify = { false }),
        )
        assertFalse(touched)
        assertTrue(storage.exists(photos[1]))
        // 不直接刪的位置（隨身碟、Android/data）：這裡不核對（不用整份多讀一次），
        // 交給 deleteFileBg 在授權回來之後、真的刪之前核對（見下面 waitingForTheGrant_*）
        var verified = false
        assertEquals(
            Way.WAIT,
            AzuSourceDelete.first(photos[2], rPlus = true, plain = false, deleteNow = { error("不直接刪") }, folderDelete = null, exists = storage::exists, verify = { verified = true; true }),
        )
        assertFalse(verified)
        // 直接刪不掉、要問系統的：先核對過才排進去（送出前還會整個再核對一次，見 AzuDeleteWatchTest）
        val others = FakeStorage(photos)
        var checks = 0
        assertEquals(
            Way.ASK_SYSTEM,
            AzuSourceDelete.first(photos[3], rPlus = true, plain = true, deleteNow = others::deleteNow, folderDelete = null, exists = others::exists, verify = { checks++; true }),
        )
        assertEquals(1, checks)
    }

    // ---------------- azu27 第七輪（原則 3；Codex 第 4 項）：送系統確認之前的最後一眼 ----------------

    private fun looks(d: Disk, c: AzuSourceDelete.Copied = copied()) = AzuSourceDelete.looksSame(c, d::stat, d::exists)

    @Test
    fun looksSame_bothFilesStillLookLikeWhenTheyWereCopied() {
        assertTrue(looks(copiedDisk()))
        assertFalse("原檔的時間變了", looks(copiedDisk().apply { put(src, photo, t + 1000L) }))
        assertFalse("原檔的大小變了", looks(copiedDisk().apply { put(src, photo.copyOf(4000), t) }))
        assertFalse("原檔不見了", looks(copiedDisk().apply { files.remove(src) }))
        assertFalse("目的檔不見了", looks(copiedDisk().apply { files.remove(dst) }))
        assertFalse("目的檔的大小變了", looks(copiedDisk().apply { put(dst, photo.copyOf(4000), t) }))
        assertFalse("目的檔的時間變了", looks(copiedDisk().apply { put(dst, photo, t + 3_600_000L) }))
        // FAT 格式的記憶卡只記到 2 秒：剛寫完讀到的和過一陣子讀到的差在這個範圍內，不算變了
        assertTrue(looks(copiedDisk().apply { put(dst, photo, t - 1000L) }))
        assertTrue(looks(copiedDisk().apply { put(dst, photo, t + AzuSourceDelete.DESTINATION_TIME_SLACK_MS) }))
        assertFalse(looks(copiedDisk().apply { put(dst, photo, t + AzuSourceDelete.DESTINATION_TIME_SLACK_MS + 1L) }))
        // 原檔的時間不放寬（一點都不能變）
        assertFalse(looks(copiedDisk().apply { put(src, photo, t + 1L) }))
    }

    @Test
    fun looksSame_placesWhereTimesCannotBeRead() {
        // 原檔讀不到時間的位置：只看大小
        assertTrue(looks(copiedDisk().apply { put(src, photo, 0L) }, copied(sourceTime = 0L)))
        assertFalse(looks(copiedDisk().apply { put(src, photo.copyOf(10), 0L) }, copied(sourceTime = 0L)))
        // 目的檔在不能直接讀的位置（隨身碟、Android/data；抄的時候也讀不到它的時間）：只看還在不在
        val c = copied(destinationTime = 0L)
        val sourceOnly: (String) -> kotlin.Pair<Long, Long>? = { if (it == src) photo.size.toLong() to t else null }
        assertTrue(AzuSourceDelete.looksSame(c, sourceOnly) { true })
        assertFalse("目的檔不在了", AzuSourceDelete.looksSame(c, sourceOnly) { false })
        // 抄的時候讀得到時間、現在讀不到：當成不見了（不能只憑「還在」就放行）
        assertFalse(AzuSourceDelete.looksSame(copied(), sourceOnly) { true })
        // 看的時候出錯：不送
        assertFalse(AzuSourceDelete.looksSame(copied(), { throw SecurityException() }) { true })
        assertFalse(AzuSourceDelete.looksSame(c, sourceOnly) { throw SecurityException() })
    }

    // ---------------- azu27 第七輪（原則 3；Codex 第 3 項）：要等授權才能刪的位置 ----------------
    // 對應 Codex 第八節的 P0：「SAF 搬移等待授權期間修改來源 → 不刪來源」「等超過 60 秒之後才允許 → 不得在工作結束後繼續刪除」。

    /**
     * 假的「要等授權才能刪」，照 deleteFileBg 走記憶卡、隨身碟那條路的順序：先跳授權框、等使用者；
     * 使用者按了允許之後（可能過了很久）才在背景做「核對通過才刪」（[AzuDeleteWatch.guarded]），然後回報。
     */
    private class FakeSafDelete(private val disk: Disk, private val watch: AzuDeleteWatch, private val path: String) {
        val dialogShown = CountDownLatch(1)

        @Volatile
        private var afterGrant: (() -> Unit)? = null

        @Volatile
        var reported: Boolean? = null

        fun start(done: () -> Unit) {
            afterGrant = {
                reported = AzuDeleteWatch.guarded(watch, path) { disk.delete(path) }
                done()
            }
            dialogShown.countDown()
        }

        fun userAllows() {
            afterGrant?.invoke()
        }
    }

    /** 搬移刪來源用的 watch（同 CopyMoveTask 的 WAIT 那條路） */
    private fun moveWatch(d: Disk, c: AzuSourceDelete.Copied = copied()) =
        AzuDeleteWatch(check = { AzuSourceDelete.stillSame(c, d::stat, d::exists, d::sha) }, directTried = true)

    @Test(timeout = 60_000)
    fun waitingForTheGrant_nothingChanged_deletesAndReports() {
        val d = copiedDisk()
        val watch = moveWatch(d)
        val saf = FakeSafDelete(d, watch, src)
        val user = thread {
            saf.dialogShown.await(30, TimeUnit.SECONDS)
            saf.userAllows()
        }
        assertTrue(AzuSourceDelete.waitFor(watch, waitMs = 30_000L, closeWaitMs = 1_000L) { done -> saf.start(done) })
        user.join(30_000)
        assertEquals(true, saf.reported)
        assertFalse("搬走了", d.exists(src))
        assertTrue(d.exists(dst))
        assertFalse(watch.isClosed)
    }

    @Test(timeout = 60_000)
    fun waitingForTheGrant_sourceEditedMeanwhile_isNotDeleted() {
        val d = copiedDisk()
        val watch = moveWatch(d)
        val saf = FakeSafDelete(d, watch, src)
        val edited = photo.clone().apply { this[10] = 99 }
        val user = thread {
            saf.dialogShown.await(30, TimeUnit.SECONDS)
            // 授權框還開著的時候，別的 App 把原檔改了；之後使用者才按允許
            d.put(src, edited, t + 5000L)
            saf.userAllows()
        }
        val reported = AzuSourceDelete.waitFor(watch, waitMs = 30_000L, closeWaitMs = 1_000L) { done -> saf.start(done) }
        user.join(30_000)
        assertTrue("有等到回報", reported)
        assertEquals("回報的是沒刪", false, saf.reported)
        assertArrayEquals("改過的原檔還在", edited, d.files[src]!!.first)
        assertTrue(d.exists(dst))
        assertEquals(setOf(src), watch.skipped.toSet())
        // 結算：原檔還在，當成複製
        assertEquals(setOf(src), CopyMoveTask.keptSourcesOf(copyOnly = false, listOf(src to dst)) { d.exists(it) })
    }

    @Test(timeout = 60_000)
    fun waitingForTheGrant_destinationDeletedMeanwhile_keepsTheOnlyCopy() {
        val d = copiedDisk()
        val watch = moveWatch(d)
        val saf = FakeSafDelete(d, watch, src)
        val user = thread {
            saf.dialogShown.await(30, TimeUnit.SECONDS)
            d.delete(dst) // 授權框開著的時候，目的檔被別的 App 刪了
            saf.userAllows()
        }
        AzuSourceDelete.waitFor(watch, waitMs = 30_000L, closeWaitMs = 1_000L) { done -> saf.start(done) }
        user.join(30_000)
        assertEquals(false, saf.reported)
        assertArrayEquals("原檔是唯一剩下的一份，一定要還在", photo, d.files[src]!!.first)
    }

    @Test(timeout = 60_000)
    fun grantComesAfterTheWaitRanOut_nothingIsDeletedAfterTheTaskFinished() {
        val d = copiedDisk()
        val watch = moveWatch(d)
        val saf = FakeSafDelete(d, watch, src)
        // 沒有人按授權框：等到期限（真的程式是 60 秒，這裡用 50 毫秒）
        val reported = AzuSourceDelete.waitFor(watch, waitMs = 50L, closeWaitMs = 1_000L) { done -> saf.start(done) }
        assertFalse("沒等到：這次刪除作廢", reported)
        assertTrue(watch.isClosed)
        // 工作照「原檔還在」結算、回報完了（當成複製，收藏、標籤、日期留在原檔）
        assertEquals(setOf(src), CopyMoveTask.keptSourcesOf(copyOnly = false, listOf(src to dst)) { d.exists(it) })
        // 之後使用者才按允許。原檔、目的檔一點都沒變（核對本來會過）——但這次刪除已經作廢，不能再刪
        saf.userAllows()
        assertEquals(false, saf.reported)
        assertTrue("工作結束之後，原檔不能才被刪掉", d.exists(src))
        assertTrue(d.exists(dst))
        assertEquals(setOf(src), watch.skipped.toSet())
    }

    @Test(timeout = 60_000)
    fun waitRanOutWhileTheDeleteWasAlreadyRunning_theResultIsWhatIsOnDisk() {
        // 期限到的那一刻，核對已經過了、刪除動作正在做：作廢會等它做完，接著看原檔還在不在才是真的結果
        val d = copiedDisk()
        val watch = moveWatch(d)
        val deleting = CountDownLatch(1)
        val letDeleteFinish = CountDownLatch(1)
        var worker: Thread? = null
        // 等到「作廢」真的開始了（期限到了），才讓那一下刪除做完
        val releaser = thread {
            deleting.await(30, TimeUnit.SECONDS)
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            while (!watch.isClosed && System.nanoTime() < until) Thread.sleep(5)
            letDeleteFinish.countDown()
        }
        val reported = AzuSourceDelete.waitFor(watch, waitMs = 100L, closeWaitMs = 30_000L) { done ->
            worker = thread {
                AzuDeleteWatch.guarded(watch, src) {
                    deleting.countDown()
                    letDeleteFinish.await(30, TimeUnit.SECONDS)
                    d.delete(src)
                }
                done()
            }
            // 那一下刪除真的開始了才開始算期限（機器很忙的時候，執行緒可能還沒跑到那裡期限就到了）
            assertTrue(deleting.await(30, TimeUnit.SECONDS))
        }
        assertFalse(reported)
        assertFalse("作廢回來的時候那一下刪除已經做完：原檔不在了，照實算搬走", d.exists(src))
        assertTrue(CopyMoveTask.keptSourcesOf(copyOnly = false, listOf(src to dst)) { d.exists(it) }.isEmpty())
        worker!!.join(30_000)
        releaser.join(30_000)
    }
}
