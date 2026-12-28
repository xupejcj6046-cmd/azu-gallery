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
        // 檔案系統不支援改名：回 NO_DIRECT_ACCESS 讓呼叫的人走原本的做法（已先備份），原檔沒動。
        // azu27 第十六輪（Codex 抽查第十五輪 A2）換成更嚴的：原本釘「暫存檔清掉」——那是那次編輯唯一一份驗證過的成果，
        // 別的寫法還沒寫成就刪了。現在要留著、內容一個位元組都不差（別的寫法寫成、內容對得上才收，見 AzuSafRound16CasesTest）
        val docs = FakeDocs(canRename = false).apply { files["a.jpg"] = "old".toByteArray() }
        val r = AzuDocSwap.replace(docs, names, verify = good, prepare = { true }, write = write("new".toByteArray()))
        assertEquals(AzuSafeWrite.Result.NO_DIRECT_ACCESS, r)
        assertArrayEquals("old".toByteArray(), docs.files["a.jpg"])
        assertEquals(setOf("a.jpg", names.tmp), docs.files.keys)
        assertArrayEquals("new".toByteArray(), docs.files[names.tmp])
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
    fun killedBeforeSwap_recoveryLeavesTheOriginalAlone_andKeepsTheFinishedEditUnderAVisibleName() {
        // azu27 第十二輪（Codex 抽查 A-1）：換掉原本的 killedBeforeSwap_recoveryRemovesTempOnly，換成更嚴的。
        // 原本釘的是「目標在、暫存檔也在就刪掉暫存檔」。同一個樣子（目標在、暫存檔在、舊檔不在）也可能是上一次開 App 把原檔放回原位、
        // 暫存檔卻沒改成名字留下來的——那時暫存檔是那次編輯唯一的一份。兩種從檔案分不出來，所以證明不了目標就是那次的新內容就不刪：
        // 原檔照樣不動（原本釘的那一半還在），寫好的那一份改成看得到的名字留著、要告訴使用者，而且什麼都沒刪
        val docs = FakeDocs(killAtRename = 1).apply { files["a.jpg"] = "old".toByteArray() }
        try {
            AzuDocSwap.replace(docs, names, good, { true }, write("new".toByteArray()))
        } catch (e: Killed) {
        }
        docs.killAtRename = -1
        assertEquals(setOf("a.jpg", names.tmp), docs.files.keys)
        assertEquals(AzuDocSwap.DID_KEEP_EDITED, launch(docs))
        assertArrayEquals("原檔沒動", "old".toByteArray(), docs.files["a.jpg"])
        assertArrayEquals("寫好的那一份還在", "new".toByteArray(), docs.files[asideEdited])
        assertEquals("沒有少、也沒有多", setOf("a.jpg", asideEdited), docs.files.keys)
        assertEquals("要告訴使用者（原檔還在）", listOf(asideEdited to false), keptNames)
        assertTrue("處理完了：紀錄可以收", AzuDocSwap.settled(docs, names))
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
    fun killedWhileSavingANewFile_theUnfinishedTempIsKeptAside_notDeleted() {
        // 另存成新檔名（原本沒有這個檔）時被砍。原本：暫存檔一定是沒完成的新檔，刪掉。
        // azu27 第十五輪（Codex 抽查第十四輪 B2，規則 (b)）改嚴：沒有另一份核對過的就不刪——改成看得到的名字留著，標「可能不完整」
        val docs = FakeDocs().apply { files[names.tmp] = "half".toByteArray() }
        val kept = ArrayList<String>()
        AzuDocSwap.recover(docs, names, proofOf(docs, hadTarget = false), kept = { name, _ -> kept.add(name) })
        assertEquals(setOf("a-編輯後-可能不完整.jpg"), docs.files.keys)
        assertArrayEquals("half".toByteArray(), docs.files["a-編輯後-可能不完整.jpg"])
        assertEquals("要告訴使用者", listOf("a-編輯後-可能不完整.jpg"), kept)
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
        // azu27 第十六輪（Codex 抽查第十五輪 A2）換成更嚴的：原本釘「暫存檔收掉了」。驗證過的編輯成果不在失敗分支刪：
        // 留在暫存檔名上、內容不變（有紀錄指著，下次開 App 改名成「-編輯後」留著；使用者再存一次同樣的內容就收掉）
        assertEquals("別人的檔原封不動，沒有留下舊檔名；驗證過的暫存檔留著", setOf("a.jpg", names.tmp), docs.files.keys)
        assertArrayEquals("new".toByteArray(), docs.files[names.tmp])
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
        // azu27 第十六輪（A2）：驗證過的暫存檔留著（見上一個測試）
        assertEquals(setOf("a.jpg", names.tmp), docs.files.keys)
        assertArrayEquals("new".toByteArray(), docs.files[names.tmp])
        assertArrayEquals("x".toByteArray(), docs.files["a.jpg"])
    }

    // ---------------------------------------------------------------- azu27 第十二輪（Codex 抽查 A-1）：目標在、暫存檔也在（舊檔不在）

    private val keptNames = ArrayList<Pair<String, Boolean>>()

    /** 開一次 App */
    private fun launch(docs: FakeDocs, proof: AzuDocSwap.Proof = proofOf(docs)): String =
        AzuDocSwap.recover(docs, names, proof, kept = { name, gone -> keptNames.add(name to gone) }) { _, _ -> }

    private val asideEdited = "a-編輯後.jpg"
    private val asideUnsure = "a-編輯後-可能不完整.jpg"

    @Test
    fun twoLaunches_originalPutBack_tempCouldNotBeRenamed_theNextLaunchDoesNotDeleteIt() {
        // 兩次改名中間被砍掉，之後暫存檔壞了。第一次開 App：原檔放回原位，暫存檔要改名留著卻改不了
        val docs = FakeDocs().apply {
            files[names.tmp] = "damaged".toByteArray()
            files[names.old] = "old".toByteArray()
            refuse = { it == names.tmp }
        }
        assertEquals(AzuDocSwap.DID_PUT_BACK, launch(docs))
        assertEquals(setOf("a.jpg", names.tmp), docs.files.keys)
        assertTrue(keptNames.isEmpty())
        assertFalse("暫存檔還在：紀錄不能收", AzuDocSwap.settled(docs, names))
        // 第二次開 App，改得了名了（原本：目標在、暫存檔在 → 直接刪掉暫存檔）
        docs.refuse = { false }
        assertEquals(AzuDocSwap.DID_KEEP_EDITED, launch(docs))
        assertEquals(setOf("a.jpg", asideUnsure), docs.files.keys)
        assertArrayEquals("那次編輯唯一的一份還在", "damaged".toByteArray(), docs.files[asideUnsure])
        assertArrayEquals("old".toByteArray(), docs.files["a.jpg"])
        assertEquals(listOf(asideUnsure to false), keptNames)
        assertTrue("都收好了，紀錄才收", AzuDocSwap.settled(docs, names))
    }

    @Test
    fun twoLaunches_tempStillCannotBeRenamed_isLeftAlone_andTheRecordStays_untilItCan() {
        val docs = FakeDocs().apply {
            files[names.tmp] = "damaged".toByteArray()
            files[names.old] = "old".toByteArray()
            refuse = { it == names.tmp }
        }
        launch(docs)
        // 第二次還是改不了：不刪、不說，紀錄留著
        assertEquals(AzuDocSwap.DID_NOT_MOVE_EDITED, launch(docs))
        assertArrayEquals("damaged".toByteArray(), docs.files[names.tmp])
        assertArrayEquals("old".toByteArray(), docs.files["a.jpg"])
        assertEquals(setOf("a.jpg", names.tmp), docs.files.keys)
        assertTrue(keptNames.isEmpty())
        assertFalse(AzuDocSwap.settled(docs, names))
        // 第三次改得了
        docs.refuse = { false }
        assertEquals(AzuDocSwap.DID_KEEP_EDITED, launch(docs))
        assertArrayEquals("damaged".toByteArray(), docs.files[asideUnsure])
        assertEquals(listOf(asideUnsure to false), keptNames)
        assertTrue(AzuDocSwap.settled(docs, names))
    }

    @Test
    fun twoLaunches_placeTaken_originalSetAside_tempCouldNotBeRenamed_theNextLaunchKeepsTheEditToo() {
        // 三個都在（原本的位置後來有了別的檔）。第一次開 App：原檔改名留著，暫存檔改不了名
        val docs = FakeDocs().apply {
            files["a.jpg"] = "someone else's".toByteArray()
            files[names.tmp] = "new".toByteArray()
            files[names.old] = "old".toByteArray()
            refuse = { it == names.tmp }
        }
        launch(docs)
        assertEquals(setOf("a.jpg", "a-原圖.jpg", names.tmp), docs.files.keys)
        // 第二次開 App（原本：別人的檔在、暫存檔在 → 直接刪掉暫存檔）
        docs.refuse = { false }
        assertEquals(AzuDocSwap.DID_KEEP_EDITED, launch(docs))
        assertEquals(setOf("a.jpg", "a-原圖.jpg", asideEdited), docs.files.keys)
        assertArrayEquals("認得出是確認過的那一份：檔名不標可能不完整", "new".toByteArray(), docs.files[asideEdited])
        assertArrayEquals("別人放的不動", "someone else's".toByteArray(), docs.files["a.jpg"])
        assertArrayEquals("old".toByteArray(), docs.files["a-原圖.jpg"])
        assertEquals(listOf(asideEdited to false), keptNames)
        assertTrue(AzuDocSwap.settled(docs, names))
    }

    @Test
    fun twoLaunches_verifiedTempThatCouldNotBeSwappedIn_isKeptAsTheEdit() {
        // 暫存檔就是確認過的新內容，可是換不上（改不了名）：第一次開 App 把原檔放回原位
        val docs = FakeDocs().apply {
            files[names.tmp] = "new".toByteArray()
            files[names.old] = "old".toByteArray()
            refuse = { it == names.tmp }
        }
        assertEquals(AzuDocSwap.DID_PUT_BACK, launch(docs))
        assertEquals(setOf("a.jpg", names.tmp), docs.files.keys)
        docs.refuse = { false }
        assertEquals(AzuDocSwap.DID_KEEP_EDITED, launch(docs))
        assertArrayEquals("new".toByteArray(), docs.files[asideEdited])
        assertArrayEquals("原檔沒有被換掉", "old".toByteArray(), docs.files["a.jpg"])
        assertEquals(setOf("a.jpg", asideEdited), docs.files.keys)
    }

    @Test
    fun targetAndTemp_evenIfTheTargetLooksLikeTheNewContent_theTempIsNeverDeleted() {
        // 原本：目標證明得了是新內容（暫存檔是多的一份）就刪暫存檔。
        // azu27 第十五輪（Codex 抽查第十四輪 A3）改嚴：目標和暫存檔都在＝目標不是這次換上的（自己的交換換上之後暫存檔就不在了），
        // 內容剛好一樣也可能是別人放的——暫存檔改成看得到的名字留著，目標不碰
        val docs = FakeDocs().apply {
            files["a.jpg"] = "new".toByteArray()
            files[names.tmp] = "new".toByteArray()
        }
        var plan = AzuDocSwap.Plan()
        assertEquals(
            AzuDocSwap.DID_KEEP_EDITED,
            AzuDocSwap.recover(docs, names, proofOf(docs), kept = { name, gone -> keptNames.add(name to gone) }, plan = plan, save = { plan = it; true }),
        )
        assertEquals(setOf("a.jpg", asideEdited), docs.files.keys)
        assertArrayEquals("new".toByteArray(), docs.files["a.jpg"])
        assertEquals("要告訴使用者", listOf(asideEdited to false), keptNames)
        assertTrue("記下目標不是這次換上的（之後不碰、不收尾）", plan.hold)
        assertEquals(asideEdited, plan.edited)
        assertTrue(AzuDocSwap.settled(docs, names))
    }

    @Test
    fun targetAndTemp_targetCannotBeProven_theTempIsNeverDeleted() {
        // 目標是別的內容、現在讀不到、舊紀錄沒記那次的新內容：三種都證明不了，暫存檔都不刪
        fun docs() = FakeDocs().apply {
            files["a.jpg"] = "new".toByteArray()
            files[names.tmp] = "the edit".toByteArray()
        }
        val other = docs().apply { files["a.jpg"] = "not the new content".toByteArray() }
        assertEquals(AzuDocSwap.DID_KEEP_EDITED, launch(other))
        assertArrayEquals("the edit".toByteArray(), other.files[asideUnsure])
        // 目標現在讀不到（暫存檔讀得到）
        val unreadable = docs()
        val recorded = "new".toByteArray()
        val cannotReadTarget = AzuDocSwap.Proof(AzuDocSwap.Meta(1000L, 2000L, "-", "-", recorded.size.toLong(), AzuHash.sha256(recorded))) { name ->
            if (name == "a.jpg") null else unreadable.open(name)?.use { it.readBytes() }?.let { AzuHash.Copied(it.size.toLong(), AzuHash.sha256(it)) }
        }
        assertEquals(AzuDocSwap.DID_KEEP_EDITED, launch(unreadable, cannotReadTarget))
        assertArrayEquals("the edit".toByteArray(), unreadable.files[asideUnsure])
        assertArrayEquals("目標沒動", "new".toByteArray(), unreadable.files["a.jpg"])
        // 舊紀錄（沒有多記的那一行）
        val legacy = docs()
        assertEquals(AzuDocSwap.DID_KEEP_EDITED, launch(legacy, AzuDocSwap.Proof(null) { throw AssertionError("舊紀錄沒得比，不用讀") }))
        assertArrayEquals("the edit".toByteArray(), legacy.files[asideUnsure])
        assertEquals(3, keptNames.size)
    }

    @Test
    fun targetAndTemp_theVisibleNameIsNeverTakenFromAnotherFile() {
        val docs = FakeDocs().apply {
            replacesOnRename = true
            files["a.jpg"] = "old".toByteArray()
            files[names.tmp] = "new".toByteArray()
            files[asideEdited] = "user's own".toByteArray()
        }
        assertEquals(AzuDocSwap.DID_KEEP_EDITED, launch(docs))
        assertArrayEquals("原本就叫這個名字的不能被蓋掉", "user's own".toByteArray(), docs.files[asideEdited])
        assertArrayEquals("new".toByteArray(), docs.files["a-編輯後(1).jpg"])
        assertEquals(listOf("a-編輯後(1).jpg" to false), keptNames)
    }

    @Test
    fun targetAndTemp_whenTheTempCannotBeSeen_nothingIsTouched() {
        // 暫存檔查不出來在不在：這次什麼都不做（不會因為「看起來只有目標」就把紀錄收掉）
        val docs = FakeDocs().apply {
            files["a.jpg"] = "old".toByteArray()
            files[names.tmp] = "new".toByteArray()
        }
        val blind = object : AzuDocSwap.Docs by docs {
            override fun seen(name: String): AzuDocSwap.Seen = if (name == names.tmp) AzuDocSwap.Seen.UNKNOWN else docs.seen(name)
        }
        assertEquals(AzuDocSwap.UNSURE, AzuDocSwap.recover(blind, names, proofOf(docs), kept = { _, _ -> throw AssertionError("不該叫") }) { _, _ -> })
        assertEquals(setOf("a.jpg", names.tmp), docs.files.keys)
        assertFalse(AzuDocSwap.settled(blind, names))
    }
}
