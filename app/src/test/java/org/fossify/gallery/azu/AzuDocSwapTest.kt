package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuHash
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

/** 記憶卡（SAF）上存回原檔：先寫暫存檔、確認好，再用 renameDocument 換上 */
class AzuDocSwapTest {

    /** 假的資料夾：檔名 → 內容。canRename=false 模擬不支援改名的檔案系統；failAt 模擬第幾次改名時被砍掉；refuse = 這個檔就是改不了名 */
    private class FakeDocs(var canRename: Boolean = true, var killAtRename: Int = -1) : AzuDocSwap.Docs {
        val files = LinkedHashMap<String, ByteArray>()
        var renames = 0
        var refuse: (String) -> Boolean = { false }

        /** 有的文件提供者改名時會直接蓋掉同名的檔（預設不會） */
        var replacesOnRename = false

        override fun exists(name: String) = name in files
        override fun create(name: String): OutputStream? {
            if (name in files) return null
            files[name] = ByteArray(0)
            return object : ByteArrayOutputStream() {
                override fun close() {
                    super.close()
                    files[name] = toByteArray()
                }
            }
        }

        override fun open(name: String): InputStream? = files[name]?.inputStream()
        override fun rename(from: String, to: String): Boolean {
            if (!canRename || from !in files || (to in files && !replacesOnRename) || refuse(from)) return false
            renames++
            if (renames == killAtRename) throw Killed()
            files[to] = files.remove(from)!!
            return true
        }

        override fun delete(name: String) = files.remove(name) != null
    }

    // 模擬整個程式被砍掉：用 Error，程式裡的 try/catch(Exception) 接不到
    private class Killed : Error()

    private val names = AzuDocSwap.Names(target = "a.jpg", tmp = ".a.jpg.1.azusave.tmp", old = ".a.jpg.1.azuold.tmp")
    private val good: (AzuDocSwap.Docs, String) -> Boolean = { d, n -> (d.open(n)?.use { it.readBytes() }?.size ?: 0) > 0 }

    private fun write(bytes: ByteArray): (OutputStream) -> Boolean = { it.write(bytes); true }

    /**
     * azu27 第十一輪（Codex 抽查 A-1）：救回要先認內容才換上、才刪原檔，[AzuDocSwap.recover] 多了一個沒有預設值的參數。
     * 這個檔的情境裡，那次存檔確認過的新內容都是 "new"；資料夾裡的檔照實讀。[hadTarget]：紀錄記著這個位置原本有沒有檔
     */
    private fun proofOf(d: AzuDocSwap.Docs, hadTarget: Boolean = true): AzuDocSwap.Proof {
        val recorded = "new".toByteArray()
        return AzuDocSwap.Proof(AzuDocSwap.Meta(if (hadTarget) 1000L else 0L, 2000L, "-", "-", recorded.size.toLong(), AzuHash.sha256(recorded))) { name ->
            d.open(name)?.use { it.readBytes() }?.let { AzuHash.Copied(it.size.toLong(), AzuHash.sha256(it)) }
        }
    }

    @Test
    fun swapsInNewContent() {
        val docs = FakeDocs().apply { files["a.jpg"] = "old".toByteArray() }
        val r = AzuDocSwap.replace(docs, names, verify = good, prepare = { true }, write = write("new".toByteArray()))
        assertEquals(AzuSafeWrite.Result.OK, r)
        assertArrayEquals("new".toByteArray(), docs.files["a.jpg"])
        assertEquals(setOf("a.jpg"), docs.files.keys)
    }

    @Test
    fun failedWriteLeavesOriginalAndNoTemp() {
        val docs = FakeDocs().apply { files["a.jpg"] = "old".toByteArray() }
        val r = AzuDocSwap.replace(docs, names, verify = good, prepare = { true }, write = { false })
        assertEquals(AzuSafeWrite.Result.FAILED, r)
        assertArrayEquals("old".toByteArray(), docs.files["a.jpg"])
        assertEquals(setOf("a.jpg"), docs.files.keys)
    }

    @Test
    fun brokenOutputIsNeverSwappedIn() {
        val docs = FakeDocs().apply { files["a.jpg"] = "old".toByteArray() }
        val r = AzuDocSwap.replace(docs, names, verify = good, prepare = { true }, write = { true })  // 寫了 0 bytes
        assertEquals(AzuSafeWrite.Result.FAILED, r)
        assertArrayEquals("old".toByteArray(), docs.files["a.jpg"])
    }

    @Test
    fun noRenameSupport_fallsBackWithOriginalUntouched() {
        // 檔案系統不支援改名：回 NO_DIRECT_ACCESS 讓呼叫的人走原本的做法（已先備份），原檔沒動、暫存檔清掉
        val docs = FakeDocs(canRename = false).apply { files["a.jpg"] = "old".toByteArray() }
        val r = AzuDocSwap.replace(docs, names, verify = good, prepare = { true }, write = write("new".toByteArray()))
        assertEquals(AzuSafeWrite.Result.NO_DIRECT_ACCESS, r)
        assertArrayEquals("old".toByteArray(), docs.files["a.jpg"])
        assertEquals(setOf("a.jpg"), docs.files.keys)
    }

    @Test
    fun cannotCreateTemp_fallsBack() {
        val docs = object : AzuDocSwap.Docs by FakeDocs() {
            override fun create(name: String): OutputStream? = null
        }
        assertEquals(AzuSafeWrite.Result.NO_DIRECT_ACCESS, AzuDocSwap.replace(docs, names, good, { true }, write("x".toByteArray())))
    }

    @Test
    fun killedBetweenTheTwoRenames_recoveryFinishes() {
        // 原檔已改成 .azuold、新內容還在暫存名時被砍：下次開 App 換上新內容、刪掉舊的（舊的已在 App 裡備份）
        val docs = FakeDocs(killAtRename = 2).apply { files["a.jpg"] = "old".toByteArray() }
        try {
            AzuDocSwap.replace(docs, names, good, { true }, write("new".toByteArray()))
        } catch (e: Killed) {
        }
        assertFalse(docs.exists("a.jpg"))
        docs.killAtRename = -1
        AzuDocSwap.recover(docs, names, proofOf(docs))
        assertArrayEquals("new".toByteArray(), docs.files["a.jpg"])
        assertEquals(setOf("a.jpg"), docs.files.keys)
    }

    @Test
    fun killedBeforeSwap_recoveryRemovesTempOnly() {
        val docs = FakeDocs(killAtRename = 1).apply { files["a.jpg"] = "old".toByteArray() }
        try {
            AzuDocSwap.replace(docs, names, good, { true }, write("new".toByteArray()))
        } catch (e: Killed) {
        }
        AzuDocSwap.recover(docs, names, proofOf(docs))
        assertArrayEquals("old".toByteArray(), docs.files["a.jpg"])
        assertEquals(setOf("a.jpg"), docs.files.keys)
    }

    @Test
    fun killedWithOnlyOldLeft_recoveryPutsOriginalBack() {
        // 暫存檔不見了（例如被別的 App 清掉），只剩改了名的原檔：放回原名
        val docs = FakeDocs().apply { files[names.old] = "old".toByteArray() }
        AzuDocSwap.recover(docs, names, proofOf(docs))
        assertArrayEquals("old".toByteArray(), docs.files["a.jpg"])
        assertTrue(docs.files.keys == setOf("a.jpg"))
    }

    @Test
    fun killedWhileSavingANewFile_recoveryRemovesUnfinishedTemp() {
        // 另存成新檔名（原本沒有這個檔）時被砍：暫存檔一定是沒完成的新檔，刪掉
        val docs = FakeDocs().apply { files[names.tmp] = "half".toByteArray() }
        AzuDocSwap.recover(docs, names, proofOf(docs, hadTarget = false))
        assertTrue(docs.files.isEmpty())
    }

    // ---------------------------------------------------------------- azu27 第八輪（Codex 第 17 項）

    @Test
    fun recordThatCannotBeWritten_nothingIsStarted() {
        // 原本：交換的紀錄寫不進去（App 的空間滿了…）照樣交換——換到一半被砍掉，原檔就停在看不到的暫存檔名上，沒有紀錄可以救。
        // 現在記不下來（回傳 false、丟例外）就什麼都不做：連暫存檔都不建，原檔沒動，回傳 NO_DIRECT_ACCESS 讓呼叫的人走原本的寫法
        for (record in listOf<() -> Boolean>({ false }, { throw java.io.IOException("App 的空間滿了") })) {
            val docs = FakeDocs().apply { files["a.jpg"] = "old".toByteArray() }
            var wrote = false
            val r = AzuDocSwap.replace(
                docs, names, verify = good, prepare = { true },
                write = {
                    wrote = true
                    it.write("new".toByteArray())
                    true
                },
                record = record,
            )
            assertEquals(AzuSafeWrite.Result.NO_DIRECT_ACCESS, r)
            assertFalse("連暫存檔都還沒建", wrote)
            assertEquals(setOf("a.jpg"), docs.files.keys)
            assertArrayEquals("old".toByteArray(), docs.files["a.jpg"])
            assertEquals(0, docs.renames)
        }
    }

    @Test
    fun recordIsWrittenBeforeAnythingIsCreated() {
        val docs = FakeDocs().apply { files["a.jpg"] = "old".toByteArray() }
        var seenAtRecord: Set<String>? = null
        val r = AzuDocSwap.replace(
            docs, names, verify = good, prepare = { true }, write = write("new".toByteArray()),
            record = {
                seenAtRecord = docs.files.keys.toSet()
                true
            },
        )
        assertEquals(AzuSafeWrite.Result.OK, r)
        assertEquals("記的時候暫存檔還沒建、原檔還沒改名", setOf("a.jpg"), seenAtRecord)
        assertArrayEquals("new".toByteArray(), docs.files["a.jpg"])
    }

    @Test
    fun killedBetweenTheRenames_thenSomethingElseAppearsAtTheTarget_nothingIsDeleted() {
        // 原檔已經改成 .azuold、新內容還在暫存名時被砍；重開 App 之前，原本的位置又有了別的檔
        // （照片「不見了」，使用者從電腦再複製一張同名的進來；或別的 App 存了同名的檔）
        val docs = FakeDocs(killAtRename = 2).apply { files["a.jpg"] = "old".toByteArray() }
        try {
            AzuDocSwap.replace(docs, names, good, { true }, write("new".toByteArray()))
        } catch (e: Killed) {
        }
        docs.killAtRename = -1
        docs.files["a.jpg"] = "someone else's".toByteArray()
        val aside = ArrayList<Pair<String, String?>>()
        val did = AzuDocSwap.recover(docs, names, proofOf(docs)) { original, edited -> aside.add(original to edited) }
        // 原本：走到「已經換上了，只剩舊的沒刪」，把原檔和新內容都刪掉——原本那張照片就沒了
        assertArrayEquals("別人放的不動", "someone else's".toByteArray(), docs.files["a.jpg"])
        assertArrayEquals("原檔還在，改成看得到的名字", "old".toByteArray(), docs.files["a-原圖.jpg"])
        assertArrayEquals("那次編輯的結果也還在", "new".toByteArray(), docs.files["a-編輯後.jpg"])
        assertEquals("一個都沒刪", setOf("a.jpg", "a-原圖.jpg", "a-編輯後.jpg"), docs.files.keys)
        assertEquals("要告訴使用者改成了什麼名字", listOf<Pair<String, String?>>("a-原圖.jpg" to "a-編輯後.jpg"), aside)
        assertTrue(did.isNotEmpty())
        // 兩個暫存檔名都不在了，紀錄可以收掉（AzuSafeWrite.recoverSaf 看這兩個）；再跑一次也不會再動
        assertFalse(docs.exists(names.tmp) || docs.exists(names.old))
        assertEquals("", AzuDocSwap.recover(docs, names, proofOf(docs)) { _, _ -> throw AssertionError("不該再叫") })
        assertEquals(3, docs.files.size)
    }

    @Test
    fun setAsideNames_neverOverwriteWhatIsAlreadyThere() {
        val docs = FakeDocs().apply {
            files["a.jpg"] = "someone else's".toByteArray()
            files[names.tmp] = "new".toByteArray()
            files[names.old] = "old".toByteArray()
            files["a-原圖.jpg"] = "user's own".toByteArray()
        }
        val aside = ArrayList<Pair<String, String?>>()
        AzuDocSwap.recover(docs, names, proofOf(docs)) { original, edited -> aside.add(original to edited) }
        assertArrayEquals("原本就叫這個名字的不能被蓋掉", "user's own".toByteArray(), docs.files["a-原圖.jpg"])
        assertArrayEquals("old".toByteArray(), docs.files["a-原圖(1).jpg"])
        assertArrayEquals("new".toByteArray(), docs.files["a-編輯後.jpg"])
        assertEquals(listOf<Pair<String, String?>>("a-原圖(1).jpg" to "a-編輯後.jpg"), aside)
        assertEquals(4, docs.files.size)
    }

    @Test
    fun allThreeThere_butTheOriginalCannotBeRenamed_nothingMoves_andItIsTriedAgainNextTime() {
        val docs = FakeDocs(canRename = false).apply {
            files["a.jpg"] = "someone else's".toByteArray()
            files[names.tmp] = "new".toByteArray()
            files[names.old] = "old".toByteArray()
        }
        var told = false
        AzuDocSwap.recover(docs, names, proofOf(docs)) { _, _ -> told = true }
        assertEquals(setOf("a.jpg", names.tmp, names.old), docs.files.keys)
        assertArrayEquals("old".toByteArray(), docs.files[names.old])
        assertArrayEquals("new".toByteArray(), docs.files[names.tmp])
        assertFalse("沒改成就不能說改好了", told)
        // 兩個暫存檔名都還在：紀錄會留著，下次開 App 再試。這次改得了名了
        docs.canRename = true
        AzuDocSwap.recover(docs, names, proofOf(docs)) { _, _ -> told = true }
        assertTrue(told)
        assertEquals(setOf("a.jpg", "a-原圖.jpg", "a-編輯後.jpg"), docs.files.keys)
    }

    @Test
    fun allThreeThere_onlyTheOriginalCannotBeRenamed_theEditedCopyIsNotMovedEither_andNothingIsDeletedLater() {
        // 只有原檔改不了名（新內容改得了）：新內容也不能先改名。
        // 先改了的話，下次看到的是「目標＋換下來的舊檔」，會被當成「已經換上了、只剩舊的沒刪」把原檔刪掉
        val docs = FakeDocs().apply {
            files["a.jpg"] = "someone else's".toByteArray()
            files[names.tmp] = "new".toByteArray()
            files[names.old] = "old".toByteArray()
            refuse = { it == names.old }
        }
        var told = false
        AzuDocSwap.recover(docs, names, proofOf(docs)) { _, _ -> told = true }
        assertEquals("原檔沒改成名字，新內容也留在原地", setOf("a.jpg", names.tmp, names.old), docs.files.keys)
        assertFalse("沒改成就不能說改好了", told)
        // 下次再開（原檔還是改不了名）：一樣一個都不刪
        AzuDocSwap.recover(docs, names, proofOf(docs)) { _, _ -> told = true }
        assertEquals(setOf("a.jpg", names.tmp, names.old), docs.files.keys)
        assertArrayEquals("原檔還在", "old".toByteArray(), docs.files[names.old])
        assertArrayEquals("new".toByteArray(), docs.files[names.tmp])
        assertArrayEquals("別人放的不動", "someone else's".toByteArray(), docs.files["a.jpg"])
        assertFalse(told)
        // 改得了名了：兩份都改成看得到的名字
        docs.refuse = { false }
        AzuDocSwap.recover(docs, names, proofOf(docs)) { _, _ -> told = true }
        assertTrue(told)
        assertEquals(setOf("a.jpg", "a-原圖.jpg", "a-編輯後.jpg"), docs.files.keys)
        assertArrayEquals("old".toByteArray(), docs.files["a-原圖.jpg"])
        assertArrayEquals("new".toByteArray(), docs.files["a-編輯後.jpg"])
    }

    @Test
    fun setAsideNames_neverOverwrite_evenWhenTheProviderWouldReplaceOnRename() {
        // 有的文件提供者改名時會直接蓋掉同名的檔：改名之前自己先看名字有沒有被佔，不靠提供者擋
        val docs = FakeDocs().apply {
            replacesOnRename = true
            files["a.jpg"] = "someone else's".toByteArray()
            files[names.tmp] = "new".toByteArray()
            files[names.old] = "old".toByteArray()
            files["a-原圖.jpg"] = "user's own".toByteArray()
            files["a-編輯後.jpg"] = "user's own edit".toByteArray()
        }
        val aside = ArrayList<Pair<String, String?>>()
        AzuDocSwap.recover(docs, names, proofOf(docs)) { original, edited -> aside.add(original to edited) }
        assertArrayEquals("原本就叫這個名字的不能被蓋掉", "user's own".toByteArray(), docs.files["a-原圖.jpg"])
        assertArrayEquals("原本就叫這個名字的不能被蓋掉", "user's own edit".toByteArray(), docs.files["a-編輯後.jpg"])
        assertArrayEquals("old".toByteArray(), docs.files["a-原圖(1).jpg"])
        assertArrayEquals("new".toByteArray(), docs.files["a-編輯後(1).jpg"])
        assertArrayEquals("別人放的不動", "someone else's".toByteArray(), docs.files["a.jpg"])
        assertEquals(listOf<Pair<String, String?>>("a-原圖(1).jpg" to "a-編輯後(1).jpg"), aside)
        assertEquals("一個都沒少、也沒有留在暫存檔名上的", setOf("a.jpg", "a-原圖.jpg", "a-編輯後.jpg", "a-原圖(1).jpg", "a-編輯後(1).jpg"), docs.files.keys)
    }

    @Test
    fun allThreeThere_theOriginalIsMovedFirst_andReportedEvenIfTheEditedCopyCannotBe() {
        // 新內容改不了名：原檔照樣要改成看得到的名字（它才是不能丟的那一份），回報時不說新內容改成了什麼
        val docs = FakeDocs().apply {
            files["a.jpg"] = "someone else's".toByteArray()
            files[names.tmp] = "new".toByteArray()
            files[names.old] = "old".toByteArray()
            refuse = { it == names.tmp }
        }
        val aside = ArrayList<Pair<String, String?>>()
        AzuDocSwap.recover(docs, names, proofOf(docs)) { original, edited -> aside.add(original to edited) }
        assertArrayEquals("old".toByteArray(), docs.files["a-原圖.jpg"])
        assertEquals(listOf<Pair<String, String?>>("a-原圖.jpg" to null), aside)
        assertArrayEquals("別人放的不動", "someone else's".toByteArray(), docs.files["a.jpg"])
        assertArrayEquals("新內容沒被刪", "new".toByteArray(), docs.files[names.tmp])
    }

    @Test
    fun ordinaryLeftovers_areStillHandledAsBefore() {
        // 沒有放寬也沒有改到原本的情況：換好了、只剩舊檔沒刪（沒有暫存檔）照舊刪掉舊檔，不改名、不通知
        val docs = FakeDocs().apply {
            files["a.jpg"] = "new".toByteArray()
            files[names.old] = "old".toByteArray()
        }
        AzuDocSwap.recover(docs, names, proofOf(docs)) { _, _ -> throw AssertionError("不該叫") }
        assertEquals(setOf("a.jpg"), docs.files.keys)
        assertArrayEquals("new".toByteArray(), docs.files["a.jpg"])
    }

    // ---------------------------------------------------------------- azu27 第八輪（Codex 第 12 項）：準備期間冒出來的同名檔

    @Test
    fun targetThatAppearsWhileTheNewContentIsBeingPrepared_isNotReplaced() {
        // 另存成新檔名：一開始沒有這個檔。寫暫存檔、抄 EXIF 的這段時間別的 App 存了同名的檔——
        // 原本：把它改成舊檔名、換上新內容，再把它刪掉
        val docs = FakeDocs()
        var told = 0
        val r = AzuDocSwap.replace(
            docs, names, verify = good,
            prepare = {
                docs.files["a.jpg"] = "someone else's".toByteArray()
                true
            },
            write = write("new".toByteArray()), appeared = { told++ },
        )
        assertEquals(AzuSafeWrite.Result.FAILED, r)
        assertEquals("別人的檔原封不動，暫存檔收掉了，沒有留下舊檔名", setOf("a.jpg"), docs.files.keys)
        assertArrayEquals("someone else's".toByteArray(), docs.files["a.jpg"])
        assertEquals("讓呼叫的人知道原因", 1, told)
        assertEquals("沒有改過任何檔名", 0, docs.renames)
        // 正式程式把原因記下來，提示才會照「準備的期間有變動」說
        val safe = java.io.File(listOf(java.io.File("src/main"), java.io.File("app/src/main")).first { it.isDirectory }, "kotlin/org/fossify/gallery/azu/AzuSafeWrite.kt")
            .readText().replace("\r\n", "\n")
        val viaSaf = safe.substringAfter("fun replaceViaSaf(").substringBefore("internal fun writeSafRecord(")
        assertTrue(viaSaf.contains("appeared = { stamp?.direct = DirectResult(Direct.FAILED, Why.CHANGED) },"))
    }

    @Test
    fun appearedCheck_doesNotGetInTheWayOfOrdinarySaves() {
        // 一開始就有的檔：照常換上，不叫 appeared
        val there = FakeDocs().apply { files["a.jpg"] = "old".toByteArray() }
        assertEquals(
            AzuSafeWrite.Result.OK,
            AzuDocSwap.replace(there, names, verify = good, prepare = { true }, write = write("new".toByteArray()), appeared = { throw AssertionError("不該叫") }),
        )
        assertArrayEquals("new".toByteArray(), there.files["a.jpg"])
        // 一直沒有的檔：照常存成新檔
        val free = FakeDocs()
        assertEquals(
            AzuSafeWrite.Result.OK,
            AzuDocSwap.replace(free, names, verify = good, prepare = { true }, write = write("new".toByteArray()), appeared = { throw AssertionError("不該叫") }),
        )
        assertEquals(setOf("a.jpg"), free.files.keys)
        // 一開始看不出來在不在（查詢出錯）：照原本的做法走，不會因此不能存
        var first = true
        val flaky = object : AzuDocSwap.Docs by there {
            override fun exists(name: String): Boolean {
                if (first && name == "a.jpg") {
                    first = false
                    throw IllegalStateException("查不到")
                }
                return there.exists(name)
            }

            // azu27 第九輪：現在問的是 seen（三種狀態）。不補這一行的話，委派會直接問到 there 自己的 seen，
            // 上面那個會出錯的 exists 根本不會被叫到，這一段就測不到「一開始查詢出錯」了
            override fun seen(name: String): AzuDocSwap.Seen = if (exists(name)) AzuDocSwap.Seen.YES else AzuDocSwap.Seen.NO
        }
        assertEquals(AzuSafeWrite.Result.OK, AzuDocSwap.replace(flaky, names, verify = good, prepare = { true }, write = write("newer".toByteArray())))
        assertArrayEquals("newer".toByteArray(), there.files["a.jpg"])
        assertFalse("真的有先查詢出錯一次", first)
        // appeared 自己出錯也不影響結果
        val docs = FakeDocs()
        val r = AzuDocSwap.replace(
            docs, names, verify = good,
            prepare = {
                docs.files["a.jpg"] = "x".toByteArray()
                true
            },
            write = write("new".toByteArray()), appeared = { throw IllegalStateException() },
        )
        assertEquals(AzuSafeWrite.Result.FAILED, r)
        assertEquals(setOf("a.jpg"), docs.files.keys)
    }
}
