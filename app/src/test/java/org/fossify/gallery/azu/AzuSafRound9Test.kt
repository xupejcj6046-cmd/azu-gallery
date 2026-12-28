package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuHash
import org.fossify.gallery.azu.AzuDocSwap.Seen
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * azu27 第九輪（Codex 抽查第 6 項）：記憶卡（SAF）上一個檔「在不在」分三種——在、不在、查不出來。
 *
 * 原本只有在／不在：正式的 SAF 查詢出錯（授權沒了、記憶卡剛被拔掉、提供者掛了）回的是「不在」，交換和開 App 的救回就照「檔不在」處理——
 * 把還有用的暫存檔當成殘留刪掉、把交換的紀錄收掉（原檔從此停在看不到的暫存檔名上）。
 * 第八輪的測試用的假資料夾不會查詢失敗，所以抓不到。這裡的假資料夾可以指定哪些名字「現在查不出來」。
 * 查不出來的時候：不准刪、不准改名、紀錄不准收。
 *
 * 第九輪補修：上面那一版寫完之後才在 Android 8 模擬器（虛擬記憶卡）問了真的系統提供者——樹狀授權底下不存在的檔，它不是回空的結果，
 * 是丟 IllegalArgumentException（訊息裡有「Missing file for」）。那一版把例外一律算「查不出來」，所以真的手機上每個不存在的名字
 * 都查不出來：暫存檔建不了、紀錄收不掉。這裡的假資料夾原本只會乖乖回「不在」，所以整套測試照過。
 * 現在假資料夾多一種 [FakeDocs.real]：照實測抄下來的訊息回答（含記憶卡卸載之後的「No root for」），存檔、救回都用它再跑一遍。
 */
class AzuSafRound9Test {
    /**
     * 假的資料夾。[blind]：這些名字現在查不出來在不在。[exists] 是舊的問法（只有在／不在），查不出來時照正式程式原本的樣子回「不在」；
     * [seen] 才分得出來。[throws]：查不出來時 [seen] 直接丟例外（另一種出錯的樣子）。
     * 改名、刪除跟正式的 SafDocs 一樣：來源要查得到才動得了；[replacesOnRename] = 提供者改名時不看目的名字有沒有檔，直接蓋掉
     */
    private class FakeDocs : AzuDocSwap.Docs {
        val files = LinkedHashMap<String, ByteArray>()
        var blind: (String) -> Boolean = { false }
        var throws = false
        var replacesOnRename = false
        val deleted = ArrayList<String>()
        val renamed = ArrayList<Pair<String, String>>()

        /**
         * 照系統的文件提供者回答（Android 8.0 模擬器實測，訊息見 [missing]、[noRoot]）：不在的檔不是回空的，是丟「Missing file for」；
         * 記憶卡卸載（[mounted] = false）之後不管檔在不在都丟「No root for」，資料夾自己也查不到。
         * 跟正式的 SafDocs.look 一樣交給 seenBy＋saysMissing 去分（SafDocs 有沒有這樣接，另一項測試釘原始碼）
         */
        var real = false
        var mounted = true

        override fun exists(name: String) = mounted && !blind(name) && name in files

        override fun seen(name: String): Seen {
            if (real) {
                return AzuDocSwap.seenBy(
                    name,
                    child = {
                        when {
                            !mounted -> throw IllegalArgumentException(noRoot(name))
                            name in files -> name
                            else -> throw IllegalArgumentException(missing(name))
                        }
                    },
                    parentThere = { mounted },
                    missing = AzuDocSwap::saysMissing,
                )
            }
            if (blind(name)) {
                if (throws) throw IOException("查詢失敗")
                return Seen.UNKNOWN
            }
            return if (name in files) Seen.YES else Seen.NO
        }

        override fun create(name: String): OutputStream? {
            if (seen(name) != Seen.NO) return null
            files[name] = ByteArray(0)
            return object : ByteArrayOutputStream() {
                override fun close() {
                    super.close()
                    files[name] = toByteArray()
                }
            }
        }

        override fun open(name: String): InputStream? = if (mounted) files[name]?.inputStream() else null

        override fun rename(from: String, to: String): Boolean {
            if (seen(from) != Seen.YES) return false
            if (!replacesOnRename && seen(to) != Seen.NO) return false
            files[to] = files.remove(from)!!
            renamed.add(from to to)
            return true
        }

        override fun delete(name: String): Boolean {
            if (seen(name) != Seen.YES) return false
            files.remove(name)
            deleted.add(name)
            return true
        }
    }

    private companion object {
        // Android 8.0 模擬器（API 26，虛擬記憶卡 4A35-0A00）2026-12-27 實測：用 content query 問樹狀授權底下的文件網址，抄下來的原文。
        // 檔不在（記憶卡掛著）：
        fun missing(name: String) =
            "Failed to determine if 4A35-0A00:Pictures/azu4/$name is child of 4A35-0A00:: java.io.FileNotFoundException: " +
                "Missing file for 4A35-0A00:Pictures/azu4/$name at /mnt/media_rw/4A35-0A00/Pictures/azu4/$name"

        // 記憶卡卸載之後（檔還在卡上也一樣）：
        fun noRoot(name: String) =
            "Failed to determine if 4A35-0A00:Pictures/azu4/$name is child of 4A35-0A00:: java.io.FileNotFoundException: No root for 4A35-0A00"
    }

    private val names = AzuDocSwap.Names(target = "a.jpg", tmp = ".a.jpg.1.azusave.tmp", old = ".a.jpg.1.azuold.tmp")
    private val good: (AzuDocSwap.Docs, String) -> Boolean = { d, n -> (d.open(n)?.use { it.readBytes() }?.size ?: 0) > 0 }
    private val old = "old".toByteArray()
    private val new = "new".toByteArray()
    private val theirs = "someone else's".toByteArray()

    private fun write(bytes: ByteArray): (OutputStream) -> Boolean = { it.write(bytes); true }

    private fun snapshot(d: FakeDocs): Map<String, List<Byte>> = d.files.mapValues { it.value.toList() }

    private fun docs(vararg files: Pair<String, ByteArray>) = FakeDocs().apply { files.forEach { this.files[it.first] = it.second } }

    /** 照真的系統提供者回答的假資料夾（見 [FakeDocs.real]） */
    private fun realDocs(vararg files: Pair<String, ByteArray>) = docs(*files).apply { real = true }

    private val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private fun code(rel: String) = File(root, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n")

    // ---------------------------------------------------------------- 三種狀態怎麼分

    @Test
    fun seenBy_tellsThereNotThereAndCannotTellApart() {
        val name = "a.jpg"
        assertEquals(Seen.YES, AzuDocSwap.seenBy(name, { "a.jpg" }, { throw AssertionError("查到了就不用再問資料夾") }))
        // 沒有這一筆：資料夾自己查得到，才是「不在」
        assertEquals(Seen.NO, AzuDocSwap.seenBy(name, { null }, { true }))
        // 這一筆、資料夾都回空的結果：不能說成「不在」（系統的提供者其實是用例外回答的，見下面 seenBy_withTheProvidersRealAnswers）
        assertEquals(Seen.UNKNOWN, AzuDocSwap.seenBy(name, { null }, { false }))
        // 查詢出錯（授權沒了、提供者掛了）：原本被吞掉、當成「不在」
        assertEquals(Seen.UNKNOWN, AzuDocSwap.seenBy(name, { throw SecurityException("授權沒了") }, { true }))
        assertEquals(Seen.UNKNOWN, AzuDocSwap.seenBy(name, { null }, { throw IllegalStateException("提供者掛了") }))
        // 查到的是別的名字、沒有檔名：不確定是不是它
        assertEquals(Seen.UNKNOWN, AzuDocSwap.seenBy(name, { "A.JPG" }, { true }))
        assertEquals(Seen.UNKNOWN, AzuDocSwap.seenBy(name, { "" }, { true }))
    }

    @Test
    fun docsThatOnlyAnswerYesOrNo_keepWorking_andOneThatThrowsCountsAsCannotTell() {
        // 只會回在／不在的實作（第八輪測試的假資料夾）照舊；查的時候丟例外的算查不出來
        var broken = false
        val plain = object : AzuDocSwap.Docs {
            override fun exists(name: String): Boolean = if (broken) throw IllegalStateException("查不到") else name == "a.jpg"

            override fun create(name: String): OutputStream? = null

            override fun open(name: String): InputStream? = null

            override fun rename(from: String, to: String) = false

            override fun delete(name: String) = false
        }
        assertEquals(Seen.YES, AzuDocSwap.seenOf(plain, "a.jpg"))
        assertEquals(Seen.NO, AzuDocSwap.seenOf(plain, "b.jpg"))
        broken = true
        assertEquals(Seen.UNKNOWN, AzuDocSwap.seenOf(plain, "a.jpg"))
    }

    @Test
    fun realSafDocs_noLongerTurnsAFailedQueryIntoNotThere() {
        // 正式的 SafDocs 要 Android 才跑得起來：這裡釘住它用的是上面測過的 seenBy、查詢的那兩個函式自己不吞例外
        val all = code("azu/AzuSafeWrite.kt")
        val saf = all.substringAfter("private class SafDocs(").substringBefore("    /** 把 [source] 的內容整份複製到 [target]")
        // 第九輪補修：這一行原本釘的是不帶 missing 的寫法——那一版在真的手機上每個不存在的名字都查不出來。
        // 換成更嚴的：還要把「哪一種例外算沒有這一筆」交給 saysMissing（下面直接跑過）
        assertTrue(saf.contains("val seen = AzuDocSwap.seenBy(name, child = { queryName(uri) }, parentThere = { dirThere() }, missing = AzuDocSwap::saysMissing)"))
        for (fn in listOf("private fun queryName(", "private fun dirThere(")) {
            val body = saf.substringAfter(fn).substringBefore("\n\n")
            assertTrue(fn, body.contains("resolver.query("))
            assertFalse("$fn 不能自己接住例外（接住就分不出「不在」和「查不到」）", body.contains("catch"))
        }
        assertTrue(saf.contains("override fun seen(name: String): AzuDocSwap.Seen = look(name).first"))
        assertTrue(saf.contains("override fun exists(name: String) = seen(name) == AzuDocSwap.Seen.YES"))
        // 建檔、改名的目的名字要確定沒有檔才做
        assertTrue(saf.substringAfter("override fun create(").substringBefore("override fun open(").contains("if (seen(name) != AzuDocSwap.Seen.NO) return null"))
        assertTrue(saf.substringAfter("override fun rename(").substringBefore("override fun delete(").contains("if (seen(to) != AzuDocSwap.Seen.NO) return false"))
        // 不再用查詢失敗時會回「找不到」的 DocumentFile.findFile
        assertFalse(saf.contains("findFile("))
    }

    // 下面四項是故意改壞驗證補的：把 look 裡「出錯就回查不出來」改回「不在」，原本整套測試照過（上面那一項只釘了它用 seenBy、
    // 兩個查詢函式自己不接例外，沒有釘 look 自己的出口）。別家提供者那一條（自己列資料夾）沒有 seenBy 可以靠，三個出口都在 look 裡
    private fun realLook(): String =
        code("azu/AzuSafeWrite.kt").substringAfter("private fun look(name: String)").substringBefore("private fun find(name: String)")

    @Test
    fun realSafDocs_anErrorWhileLooking_isCannotTell_notNotThere() {
        // 組網址、列資料夾、讀游標，哪一步丟例外都一樣：查不出來。這就是審查說的「查詢遇到例外時回傳不存在」
        assertTrue(realLook().contains("            } catch (_: Exception) {\n                return AzuDocSwap.Seen.UNKNOWN to null\n            }\n"))
    }

    @Test
    fun realSafDocs_aProviderThatGivesNoAnswer_isCannotTell_notNotThere() {
        // 列資料夾沒拿到游標：提供者沒有回答，不是「空資料夾」
        assertTrue(realLook().contains("                ) ?: return AzuDocSwap.Seen.UNKNOWN to null\n"))
    }

    @Test
    fun realSafDocs_aListThatIsStillLoading_isCannotTell_notNotThere() {
        // 清單還在載入就是不完整：沒看到不等於不在。先看有沒有找到、再看是不是還在載入，最後才說不在
        val look = realLook()
        assertTrue(look.contains("val loading = it.extras?.getBoolean(android.provider.DocumentsContract.EXTRA_LOADING, false) == true\n"))
        assertTrue(
            look.contains(
                "                    when {\n" +
                    "                        hit != null -> AzuDocSwap.Seen.YES to hit\n" +
                    "                        loading -> AzuDocSwap.Seen.UNKNOWN to null\n" +
                    "                        else -> AzuDocSwap.Seen.NO to null\n" +
                    "                    }\n",
            ),
        )
    }

    @Test
    fun realSafDocs_saysNotThereInExactlyOnePlace_afterTheWholeFolderWasListed() {
        val look = realLook()
        assertEquals("整段只有一個地方回「不在」：整個資料夾列完、不是還在載入、也沒看到這個名字", 1, look.split("AzuDocSwap.Seen.NO").size - 1)
        assertEquals("回「查不出來」的有三個：沒拿到游標、還在載入、出錯", 3, look.split("AzuDocSwap.Seen.UNKNOWN to null").size - 1)
        // 系統提供者那一條不自己下結論，交給 seenBy（上面直接跑過的那個函式）
        assertEquals(1, look.split("AzuDocSwap.seenBy(").size - 1)
    }

    // ---------------------------------------------------------------- 系統的提供者其實怎麼回答（第九輪補修）

    @Test
    fun saysMissing_recognisesOnlyTheProvidersOwnNoSuchFile() {
        assertTrue(AzuDocSwap.saysMissing(IllegalArgumentException(missing("a.jpg"))))
        // 記憶卡卸載之後，還在卡上的檔查起來也是同一種例外、裡面也有 FileNotFoundException，但說的是「沒有這個儲存空間」
        assertFalse(AzuDocSwap.saysMissing(IllegalArgumentException(noRoot("a.jpg"))))
        // 讀卡出錯、授權沒了、別種例外、沒有訊息：都不是「不在」
        assertFalse(
            AzuDocSwap.saysMissing(
                IllegalArgumentException("Failed to determine if 4A35-0A00:a.jpg is child of 4A35-0A00:: java.io.IOException: Input/output error"),
            ),
        )
        assertFalse(AzuDocSwap.saysMissing(SecurityException(missing("a.jpg"))))
        assertFalse(AzuDocSwap.saysMissing(IllegalStateException(missing("a.jpg"))))
        assertFalse(AzuDocSwap.saysMissing(java.io.FileNotFoundException("Missing file for 4A35-0A00:a.jpg")))
        assertFalse(AzuDocSwap.saysMissing(IllegalArgumentException()))
    }

    @Test
    fun seenBy_withTheProvidersRealAnswers() {
        val says = AzuDocSwap::saysMissing
        val gone = { throw IllegalArgumentException(missing("a.jpg")) }
        // 檔不在：提供者丟「Missing file for」，資料夾查得到 → 不在
        assertEquals(Seen.NO, AzuDocSwap.seenBy("a.jpg", gone, { true }, says))
        // 資料夾也查不到（整個資料夾不見了、提供者剛好出狀況）→ 查不出來
        assertEquals(Seen.UNKNOWN, AzuDocSwap.seenBy("a.jpg", gone, { false }, says))
        assertEquals(Seen.UNKNOWN, AzuDocSwap.seenBy("a.jpg", gone, { throw IllegalArgumentException(missing("azu4")) }, says))
        // 記憶卡卸載：檔其實還在，絕不能說成不在——就算資料夾那一問剛好答得出來
        assertEquals(Seen.UNKNOWN, AzuDocSwap.seenBy("a.jpg", { throw IllegalArgumentException(noRoot("a.jpg")) }, { true }, says))
        // 授權沒了
        assertEquals(Seen.UNKNOWN, AzuDocSwap.seenBy("a.jpg", { throw SecurityException("Permission Denial") }, { true }, says))
        // 沒說哪一種例外算「沒有這一筆」的呼叫：照舊，例外一律查不出來
        assertEquals(Seen.UNKNOWN, AzuDocSwap.seenBy("a.jpg", gone, { true }))
        // 查到了就是在，不用問別的
        assertEquals(Seen.YES, AzuDocSwap.seenBy("a.jpg", { "a.jpg" }, { throw AssertionError("不用問資料夾") }, { throw AssertionError("沒有例外要認") }))
    }

    // ---------------------------------------------------------------- 開 App 的救回：有一個查不出來就什麼都不做

    /** 換到一半被砍掉之後可能留下的樣子 */
    private val ONLY_TMP_OF_A_PHOTO = "只剩暫存檔（紀錄記著原本有檔）"

    private fun leftovers(): Map<String, () -> FakeDocs> = linkedMapOf(
        "原檔已經改成舊檔名、新內容還在暫存檔名" to { docs(names.tmp to new, names.old to old) },
        "已經換上、舊檔還沒刪" to { docs(names.target to new, names.old to old) },
        "還沒開始換、多了暫存檔" to { docs(names.target to old, names.tmp to new) },
        "三個都在（原本的位置後來有了別的檔）" to { docs(names.target to theirs, names.tmp to new, names.old to old) },
        "只剩舊檔名的原檔" to { docs(names.old to old) },
        "只剩暫存檔" to { docs(names.tmp to new) },
        // azu27 第十一輪（Codex 抽查 A-1）多一種：一樣只剩暫存檔，但紀錄記著這個位置原本有檔（原檔兩個名字都不在了）
        ONLY_TMP_OF_A_PHOTO to { docs(names.tmp to new) },
    )

    /**
     * azu27 第十一輪（Codex 抽查 A-1）：救回要先認內容才換上、才刪原檔，[AzuDocSwap.recover] 多了一個沒有預設值的參數。
     * 這個檔的情境裡，那次存檔確認過的新內容都是 [new]；資料夾裡的檔照實讀。
     * [label]：[leftovers] 的哪一種——只有「只剩暫存檔」是另存成新檔名（紀錄記的是原本沒有檔），其餘都記著原本有檔
     */
    private fun proofOf(d: AzuDocSwap.Docs, label: String = ""): AzuDocSwap.Proof {
        val hadTarget = label != "只剩暫存檔"
        return AzuDocSwap.Proof(AzuDocSwap.Meta(if (hadTarget) 1000L else 0L, 2000L, "-", "-", new.size.toLong(), AzuHash.sha256(new))) { name ->
            d.open(name)?.use { it.readBytes() }?.let { AzuHash.Copied(it.size.toLong(), AzuHash.sha256(it)) }
        }
    }

    @Test
    fun recover_whenAnyOfTheThreeCannotBeSeen_touchesNothing_andTheRecordStays() {
        for ((label, make) in leftovers()) {
            for (unseen in listOf(names.target, names.tmp, names.old)) {
                for (throws in listOf(false, true)) {
                    val d = make().apply {
                        blind = { it == unseen }
                        this.throws = throws
                    }
                    val before = snapshot(d)
                    val did = AzuDocSwap.recover(d, names, proofOf(d, label), kept = { _, _ -> throw AssertionError("$label：不該改名") }) { _, _ ->
                        throw AssertionError("$label：不該改名")
                    }
                    val what = "$label／查不到 $unseen／丟例外=$throws"
                    assertEquals(what, AzuDocSwap.UNSURE, did)
                    assertEquals("$what：一個都沒刪、沒改名", before, snapshot(d))
                    assertTrue(what, d.deleted.isEmpty() && d.renamed.isEmpty())
                    assertFalse("$what：交換的紀錄要留著", AzuDocSwap.settled(d, names))
                }
            }
        }
    }

    @Test
    fun theCaseFromTheReview_oldNameCannotBeSeen_theNewContentIsNotDeletedAsALeftover() {
        // 原檔已經改成舊檔名、新內容還在暫存檔名時被砍掉；重開 App 時舊檔名剛好查不到。
        // 原本：看到的是「只有暫存檔」→ 當成沒存完的新檔刪掉；接著暫存檔、舊檔名都「查不到」→ 紀錄收掉。
        // 原檔從此停在看不到的舊檔名上，那次編輯的結果也沒了
        val d = docs(names.tmp to new, names.old to old).apply { blind = { it == names.old } }
        assertTrue("舊的問法這時候回的是「不在」", !d.exists(names.old))
        assertEquals(AzuDocSwap.UNSURE, AzuDocSwap.recover(d, names, proofOf(d)))
        assertArrayEquals("新內容沒被刪", new, d.files[names.tmp])
        assertArrayEquals(old, d.files[names.old])
        assertFalse(AzuDocSwap.settled(d, names))
        // 下次開 App 查得到了：照原本的規則換上新內容，紀錄才收得掉
        d.blind = { false }
        assertEquals("換上新內容", AzuDocSwap.recover(d, names, proofOf(d)))
        assertArrayEquals(new, d.files["a.jpg"])
        assertEquals(setOf("a.jpg"), d.files.keys)
        assertTrue(AzuDocSwap.settled(d, names))
    }

    @Test
    fun record_isOnlyClosedWhenBothLeftoverNamesAreSurelyGone() {
        val d = docs(names.target to new)
        assertTrue("兩個都確定不在：可以收", AzuDocSwap.settled(d, names))
        for (n in listOf(names.tmp, names.old)) {
            for (throws in listOf(false, true)) {
                d.blind = { it == n }
                d.throws = throws
                assertFalse("$n 查不出來：不能收", AzuDocSwap.settled(d, names))
            }
            d.blind = { false }
            d.throws = false
            d.files[n] = old
            assertFalse("$n 還在：不能收", AzuDocSwap.settled(d, names))
            d.files.remove(n)
        }
        // 正式程式原本就是用「兩個都查不到」收紀錄的：查詢失敗時這個條件是成立的
        d.blind = { true }
        assertTrue(!d.exists(names.tmp) && !d.exists(names.old))
        assertFalse(AzuDocSwap.settled(d, names))
        // 接線（要 Android 才跑得到）：存檔那一次、開 App 救回，兩個地方都用同一個判斷收紀錄
        val all = code("azu/AzuSafeWrite.kt")
        val viaSaf = all.substringAfter("fun replaceViaSaf(").substringBefore("internal fun writeSafRecord(")
        // azu27 第十六輪（Codex 抽查第十五輪 A1）換成更嚴的：多一個條件——待確認的一律不收（另存新檔換上了卻核對不了，
        // 兩個暫存的名字都空了，紀錄還是要留給救回）
        assertTrue(viaSaf.contains("if (result != Result.PENDING && AzuDocSwap.settled(docs, names)) journal?.delete()"))
        assertEquals("存檔那一次收紀錄只有這一處", 1, viaSaf.split("journal?.delete()").size - 1)
        val recover = all.substringAfter("fun recoverSaf(").substringBefore("private fun decodes(")
        // azu27 第十四輪（Codex 抽查第十三輪 B）：收紀錄搬到收尾之後（locked 的 drop），判斷照舊是同一個 settled。
        // azu27 第十五輪換寫法、更嚴：收尾和收紀錄都寫在同一段裡——同一個 settled，而且沒有延後（讀不到、收尾出錯）才收，
        // 延後次數到了才照樣收（行為見 AzuSafRound15Test 的「每次開 App 都…」）；記不下來救回計畫的也整筆留著
        assertTrue(recover.contains("if (AzuDocSwap.settled(docs, names) && (!deferred || final)) {\n                        entry.delete()"))
        assertTrue(recover.contains("val deferred = later || !settled\n"))
        assertTrue(recover.contains("if (did == AzuDocSwap.UNSURE || did == AzuDocSwap.NOT_SAVED) {"))
        assertFalse(all.contains("!docs.exists(names.tmp) && !docs.exists(names.old)"))
    }

    @Test
    fun setAsideName_thatCannotBeSeen_isNotUsed_evenIfTheProviderWouldOverwrite() {
        // 三個都在、要把原檔改成看得到的名字：想用的名字查不出來有沒有被佔（其實有），就不用它，換下一個。
        // 原本用舊的問法（查不到＝沒被佔）就改過去；遇到改名會直接蓋掉同名檔的提供者，使用者原本那個檔就被蓋掉了
        val d = docs(names.target to theirs, names.tmp to new, names.old to old, "a-原圖.jpg" to "user's own".toByteArray()).apply {
            blind = { it == "a-原圖.jpg" }
            replacesOnRename = true
        }
        val aside = ArrayList<Pair<String, String?>>()
        AzuDocSwap.recover(d, names, proofOf(d)) { original, edited -> aside.add(original to edited) }
        assertArrayEquals("查不出來的名字沒有被拿來用", "user's own".toByteArray(), d.files["a-原圖.jpg"])
        assertArrayEquals(old, d.files["a-原圖(1).jpg"])
        assertArrayEquals(new, d.files["a-編輯後.jpg"])
        assertEquals(listOf<Pair<String, String?>>("a-原圖(1).jpg" to "a-編輯後.jpg"), aside)
        assertArrayEquals(theirs, d.files["a.jpg"])
    }

    // ---------------------------------------------------------------- 存檔那一次

    @Test
    fun replace_doesNotStart_whenTheTargetCannotBeSeen() {
        for (throws in listOf(false, true)) {
            val d = docs(names.target to old).apply {
                blind = { it == "a.jpg" }
                this.throws = throws
            }
            var recorded = false
            var wrote = false
            val r = AzuDocSwap.replace(
                d, names, verify = good, prepare = { true },
                write = {
                    wrote = true
                    it.write(new)
                    true
                },
                record = {
                    recorded = true
                    true
                },
            )
            // 目標沒動，讓呼叫的人走原本的寫法；連紀錄、暫存檔都還沒建
            assertEquals(AzuSafeWrite.Result.NO_DIRECT_ACCESS, r)
            assertFalse(recorded)
            assertFalse(wrote)
            assertEquals(mapOf("a.jpg" to old.toList()), snapshot(d))
            assertTrue(d.renamed.isEmpty() && d.deleted.isEmpty())
        }
    }

    @Test
    fun replace_oneFailedLookAtTheStart_doesNotBlockTheSave() {
        // 只有第一次查不到（一時的）：再查一次查到了，照常換上
        val d = docs(names.target to old)
        var looks = 0
        d.blind = { it == "a.jpg" && looks++ == 0 }
        val r = AzuDocSwap.replace(d, names, verify = good, prepare = { true }, write = write(new), appeared = { throw AssertionError("不該叫") })
        assertEquals(AzuSafeWrite.Result.OK, r)
        assertArrayEquals(new, d.files["a.jpg"])
        assertEquals(setOf("a.jpg"), d.files.keys)
        assertTrue("真的有先查不到一次", looks >= 2)
    }

    @Test
    fun replace_whenTheTargetCannotBeSeenAtSwapTime_doesNotSwap() {
        // 新內容準備好、要換上的那一刻目標查不出來。原本：查不到算「不在」→ 直接把暫存檔改成目標的名字
        // （目標其實在的話，提供者會自己改名字、或直接蓋掉它）
        for (wasThere in listOf(true, false)) {
            for (throws in listOf(false, true)) {
                val d = if (wasThere) docs(names.target to old) else docs()
                d.replacesOnRename = true
                d.throws = throws
                var told = 0
                val r = AzuDocSwap.replace(
                    d, names, verify = good,
                    prepare = {
                        d.blind = { it == "a.jpg" }
                        true
                    },
                    write = write(new), appeared = { told++ },
                )
                assertEquals(AzuSafeWrite.Result.FAILED, r)
                // azu27 第十六輪（Codex 抽查第十五輪 A2）換成更嚴的：原本釘「自己的暫存檔收掉了」。驗證過的編輯成果不在失敗分支刪，
                // 留在暫存檔名上、內容不變（有紀錄指著，下次開 App 改名留著）
                d.blind = { false }
                d.throws = false
                val kept = mapOf(names.tmp to new.toList())
                assertEquals("目標沒動，驗證過的暫存檔留著", if (wasThere) mapOf("a.jpg" to old.toList()) + kept else kept, snapshot(d))
                assertTrue("沒有改過任何檔名", d.renamed.isEmpty())
                assertEquals(0, told)
            }
        }
    }

    @Test
    fun replace_cannotSwap_andCannotRemoveItsOwnTemp_theRecordStays_andRecoveryKeepsTheEditLater() {
        val d = docs(names.target to old)
        val r = AzuDocSwap.replace(
            d, names, verify = good,
            prepare = {
                d.blind = { true }
                true
            },
            write = write(new),
        )
        assertEquals(AzuSafeWrite.Result.FAILED, r)
        // 什麼都查不到：暫存檔收不掉，留著；交換的紀錄不能收（AzuSafeWrite.replaceViaSaf 存完就是用 settled 判斷）
        assertEquals(setOf("a.jpg", names.tmp), d.files.keys)
        assertArrayEquals(old, d.files["a.jpg"])
        assertFalse(AzuDocSwap.settled(d, names))
        // 下次開 App 查得到了。
        // azu27 第十二輪（Codex 抽查 A-1）：這裡原本釘的是「把沒用到的暫存檔刪掉」。可是「目標在、暫存檔也在」不只這一種來路——
        // 救回時原檔救出來了、暫存檔自己改名失敗的，下次開 App 也是這個樣子，那次編輯唯一的一份就被刪了。
        // 現在目標證明不了是那次的新內容就不刪：改成看得到的名字留著、告訴使用者，原檔沒動，紀錄才收。
        // 換成更嚴的：那一份的內容要原封不動留在新名字上，而且有通知
        d.blind = { false }
        val kept = ArrayList<Pair<String, Boolean>>()
        assertEquals(AzuDocSwap.DID_KEEP_EDITED, AzuDocSwap.recover(d, names, proofOf(d), kept = { name, gone -> kept.add(name to gone) }))
        assertEquals(mapOf("a.jpg" to old.toList(), "a-編輯後.jpg" to new.toList()), snapshot(d))
        assertEquals(listOf("a-編輯後.jpg" to false), kept)
        assertTrue(AzuDocSwap.settled(d, names))
    }

    @Test
    fun ordinarySaves_andOrdinaryRecovery_areUnchanged() {
        // 查得到的時候跟原本一樣：換上、存成新檔、放回、收殘留。
        // azu27 第十二輪（Codex 抽查 A-1）：「還沒開始換、多了暫存檔」那一種原本釘的是刪掉暫存檔；現在目標證明不了是那次的新內容
        // 就不刪，改成看得到的名字留著（理由見 replace_cannotSwap_andCannotRemoveItsOwnTemp_theRecordStays_andRecoveryKeepsTheEditLater）。
        // 下面兩張表的那一行跟著換：多比那一份的內容還在
        val there = docs(names.target to old)
        assertEquals(AzuSafeWrite.Result.OK, AzuDocSwap.replace(there, names, verify = good, prepare = { true }, write = write(new)))
        assertEquals(mapOf("a.jpg" to new.toList()), snapshot(there))
        assertTrue(AzuDocSwap.settled(there, names))
        val free = docs()
        assertEquals(AzuSafeWrite.Result.OK, AzuDocSwap.replace(free, names, verify = good, prepare = { true }, write = write(new)))
        assertEquals(mapOf("a.jpg" to new.toList()), snapshot(free))
        val expected: Map<String, Pair<String, Map<String, List<Byte>>>> = mapOf(
            "原檔已經改成舊檔名、新內容還在暫存檔名" to ("換上新內容" to mapOf("a.jpg" to new.toList())),
            "已經換上、舊檔還沒刪" to ("刪掉換下來的舊檔" to mapOf("a.jpg" to new.toList())),
            "還沒開始換、多了暫存檔" to (AzuDocSwap.DID_KEEP_EDITED to mapOf("a.jpg" to old.toList(), "a-編輯後.jpg" to new.toList())),
            "只剩舊檔名的原檔" to ("放回原檔" to mapOf("a.jpg" to old.toList())),
            // azu27 第十五輪（Codex 抽查第十四輪 B2，規則 (b)）改嚴：原本刪掉。只剩暫存檔一律不刪——紀錄完好、記著原本沒有這個檔、
            // 暫存檔就是確認過的新內容（這裡的情況），把另存做完（換上目標）；其他改名留著（AzuDocSwapTest、AzuSafRound15Test）
            "只剩暫存檔" to ("做完另存" to mapOf("a.jpg" to new.toList())),
            ONLY_TMP_OF_A_PHOTO to ("原檔不在了，那次編輯的結果改名留著" to mapOf("a-編輯後.jpg" to new.toList())),
        )
        for ((label, make) in leftovers()) {
            val want = expected[label] ?: continue
            val d = make()
            assertEquals(label, want.first, AzuDocSwap.recover(d, names, proofOf(d, label)))
            assertEquals(label, want.second, snapshot(d))
            assertTrue("$label：做完之後紀錄可以收", AzuDocSwap.settled(d, names))
        }
    }

    // ---------------------------------------------------------------- 照真的系統提供者的回答，整條再跑一遍（第九輪補修）

    @Test
    fun onTheRealProvider_ordinarySavesGoThroughTheSwap_andTheRecordIsClosed() {
        // 真的手機上：暫存檔名、舊檔名本來就不存在，提供者對它們丟的是例外。
        // 補修之前：例外一律算查不出來 → 暫存檔建不了 → 每次都回 NO_DIRECT_ACCESS（退回直接寫），紀錄已經記了、永遠收不掉
        val d = realDocs(names.target to old)
        var recorded = 0
        val r = AzuDocSwap.replace(
            d, names, verify = good, prepare = { true }, write = write(new),
            record = {
                recorded++
                true
            },
        )
        assertEquals(AzuSafeWrite.Result.OK, r)
        assertEquals(mapOf("a.jpg" to new.toList()), snapshot(d))
        assertEquals(listOf("a.jpg" to names.old, names.tmp to "a.jpg"), d.renamed)
        assertEquals(1, recorded)
        assertTrue("存完，紀錄要收得掉", AzuDocSwap.settled(d, names))
        // 另存成新檔名（原本沒有這個檔）
        val free = realDocs()
        assertEquals(AzuSafeWrite.Result.OK, AzuDocSwap.replace(free, names, verify = good, prepare = { true }, write = write(new)))
        assertEquals(mapOf("a.jpg" to new.toList()), snapshot(free))
        assertTrue(AzuDocSwap.settled(free, names))
    }

    @Test
    fun onTheRealProvider_recoveryStillFixesEveryLeftover_andClosesTheRecord() {
        val expected: Map<String, Pair<String, Map<String, List<Byte>>>> = mapOf(
            "原檔已經改成舊檔名、新內容還在暫存檔名" to ("換上新內容" to mapOf("a.jpg" to new.toList())),
            "已經換上、舊檔還沒刪" to ("刪掉換下來的舊檔" to mapOf("a.jpg" to new.toList())),
            "還沒開始換、多了暫存檔" to (AzuDocSwap.DID_KEEP_EDITED to mapOf("a.jpg" to old.toList(), "a-編輯後.jpg" to new.toList())),
            "三個都在（原本的位置後來有了別的檔）" to
                ("原本的位置有別的檔，原檔改名留著" to mapOf("a.jpg" to theirs.toList(), "a-原圖.jpg" to old.toList(), "a-編輯後.jpg" to new.toList())),
            "只剩舊檔名的原檔" to ("放回原檔" to mapOf("a.jpg" to old.toList())),
            // azu27 第十五輪改嚴（同上）：原本刪掉，現在把確認過的另存做完
            "只剩暫存檔" to ("做完另存" to mapOf("a.jpg" to new.toList())),
            ONLY_TMP_OF_A_PHOTO to ("原檔不在了，那次編輯的結果改名留著" to mapOf("a-編輯後.jpg" to new.toList())),
        )
        assertEquals("每一種殘留都要有答案", leftovers().keys, expected.keys)
        for ((label, make) in leftovers()) {
            val want = expected.getValue(label)
            val d = make().apply { real = true }
            assertEquals(label, want.first, AzuDocSwap.recover(d, names, proofOf(d, label)))
            assertEquals(label, want.second, snapshot(d))
            assertTrue("$label：做完之後紀錄可以收", AzuDocSwap.settled(d, names))
        }
    }

    @Test
    fun onTheRealProvider_withTheCardUnmounted_nothingIsTouched_andTheRecordStays() {
        // 記憶卡卸載之後，檔都還在卡上，提供者卻每一個都答不出來（丟的是「No root for」，不是「Missing file for」）
        for ((label, make) in leftovers()) {
            val d = make().apply {
                real = true
                mounted = false
            }
            val before = d.files.mapValues { it.value.toList() }
            assertEquals(
                label, AzuDocSwap.UNSURE,
                AzuDocSwap.recover(d, names, proofOf(d, label), kept = { _, _ -> throw AssertionError("$label：不該改名") }) { _, _ ->
                    throw AssertionError("$label：不該改名")
                },
            )
            assertFalse("$label：紀錄不能收", AzuDocSwap.settled(d, names))
            assertEquals("$label：一個都沒刪、沒改名", before, snapshot(d))
            assertTrue(label, d.renamed.isEmpty() && d.deleted.isEmpty())
            // 卡掛回來：照常修好，紀錄收得掉
            d.mounted = true
            assertTrue(label, AzuDocSwap.recover(d, names, proofOf(d, label)) != AzuDocSwap.UNSURE)
            assertTrue("$label：掛回來之後紀錄可以收", AzuDocSwap.settled(d, names))
        }
        // 存檔當下卡不在：不開始、不留紀錄、目標沒動
        val d = realDocs(names.target to old).apply { mounted = false }
        var recorded = false
        val r = AzuDocSwap.replace(
            d, names, verify = good, prepare = { true }, write = write(new),
            record = {
                recorded = true
                true
            },
        )
        assertEquals(AzuSafeWrite.Result.NO_DIRECT_ACCESS, r)
        assertFalse(recorded)
        assertEquals(mapOf("a.jpg" to old.toList()), snapshot(d))
        assertTrue(d.renamed.isEmpty() && d.deleted.isEmpty())
    }

    @Test
    fun replace_doesNotStart_whenTheTempNameCannotBeSeen() {
        // 要建的暫存檔名查不出來在不在（分不出「不在」的提供者、記憶卡剛卸載）：不開始，連紀錄都不記。
        // 補修之前：先記了紀錄才發現暫存檔建不了——什麼都沒建，紀錄卻收不掉（收紀錄也要「確定不在」），每存一次多一筆
        for (throws in listOf(false, true)) {
            val d = docs(names.target to old).apply {
                blind = { it == names.tmp }
                this.throws = throws
            }
            var recorded = false
            var wrote = false
            val r = AzuDocSwap.replace(
                d, names, verify = good, prepare = { true },
                write = {
                    wrote = true
                    it.write(new)
                    true
                },
                record = {
                    recorded = true
                    true
                },
            )
            assertEquals(AzuSafeWrite.Result.NO_DIRECT_ACCESS, r)
            assertFalse("還沒記紀錄", recorded)
            assertFalse(wrote)
            assertEquals(mapOf("a.jpg" to old.toList()), snapshot(d))
            assertTrue(d.renamed.isEmpty() && d.deleted.isEmpty())
        }
    }

    @Test
    fun replace_oneFailedLookAtTheTempName_doesNotBlockTheSave() {
        // 只有第一次查不到（一時的）：再查一次查到了，照常換上
        val d = docs(names.target to old)
        var looks = 0
        d.blind = { it == names.tmp && looks++ == 0 }
        assertEquals(AzuSafeWrite.Result.OK, AzuDocSwap.replace(d, names, verify = good, prepare = { true }, write = write(new)))
        assertArrayEquals(new, d.files["a.jpg"])
        assertEquals(setOf("a.jpg"), d.files.keys)
        assertTrue("真的有先查不到一次", looks >= 2)
    }
}
