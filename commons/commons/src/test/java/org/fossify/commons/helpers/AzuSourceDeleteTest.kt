package org.fossify.commons.helpers

import org.fossify.commons.asynctasks.CopyMoveTask
import org.fossify.commons.helpers.AzuSourceDelete.Way
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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

    /** 假的檔案：路徑 → (內容, 修改時間) */
    private class Disk {
        val files = HashMap<String, kotlin.Pair<ByteArray, Long>>()
        fun put(p: String, bytes: ByteArray, time: Long) {
            files[p] = bytes to time
        }

        fun stat(p: String): kotlin.Pair<Long, Long>? = files[p]?.let { it.first.size.toLong() to it.second }
        fun exists(p: String) = p in files
        fun same(a: String, b: String): Boolean = AzuTransfer.sameContent({ files[a]?.first?.inputStream() }, { files[b]?.first?.inputStream() })
    }

    private val src = "/storage/emulated/0/DCIM/Camera/azu27f_1.jpg"
    private val dst = "/storage/emulated/0/Pictures/azu27f/azu27f_1.jpg"
    private val photo = ByteArray(5000) { (it % 13).toByte() }
    private val t = 1684030830000L

    /** 抄好、核對好的那一刻 */
    private fun copiedDisk() = Disk().apply {
        put(src, photo, t)
        put(dst, photo.clone(), t)
    }

    private fun check(d: Disk, sourceTime: Long = t) =
        AzuSourceDelete.stillSame(AzuSourceDelete.Copied(src, dst, photo.size.toLong(), sourceTime), d::stat, d::exists, d::same)

    @Test
    fun stillSame_untouched_mayDelete() {
        assertTrue(check(copiedDisk()))
    }

    @Test
    fun stillSame_sourceEditedAfterTheCopy_keepsBoth() {
        // 500 張搬到一半，第一張的原檔又被編輯（時間變了）
        val d = copiedDisk().apply { put(src, photo.clone().apply { this[10] = 99 }, t + 1000L) }
        assertFalse(check(d))
        // 被同大小、同時間的別張換掉（只有內容不一樣）：逐位元組比對抓得到
        val same = copiedDisk().apply { put(src, photo.clone().apply { this[4999] = 77 }, t) }
        assertFalse(check(same))
    }

    @Test
    fun stillSame_copyGoneOrBroken_keepsTheSource() {
        assertFalse("目的檔被刪掉：原檔絕對不能刪", check(copiedDisk().apply { files.remove(dst) }))
        assertFalse("目的檔被改壞", check(copiedDisk().apply { put(dst, photo.copyOf(100), t) }))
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
        val c = AzuSourceDelete.Copied(src, dst, photo.size.toLong(), t)
        assertFalse(AzuSourceDelete.stillSame(c, { throw SecurityException("沒有權限") }, { true }, { _, _ -> true }))
        assertFalse(AzuSourceDelete.stillSame(c, { photo.size.toLong() to t }, { true }, { _, _ -> throw IllegalStateException() }))
    }
}

