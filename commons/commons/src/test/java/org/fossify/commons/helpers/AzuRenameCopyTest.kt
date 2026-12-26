package org.fossify.commons.helpers

import org.fossify.commons.helpers.AzuRenameCopy.Result
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * azu27 第八輪（Codex 第 3、4 項）：Android 11 以上「改名改用複製」抄好之後的收尾（[AzuRenameCopy.run]）。
 *
 * 行為測試：假的磁碟（路徑 → 內容＋修改時間），照正式程式 azuRenameCopyThenDelete 的接法把每一步接到假磁碟上，直接跑 [AzuRenameCopy.run]
 * ——單張改名、批次加字、批次套格式三個呼叫點都走這個函式（接線在最後一個測試釘住）。
 * 每個情境都核對：照片有沒有少、原檔該不該刪、抄的那一份該不該留、回報的結果對不對。
 */
class AzuRenameCopyTest {
    private class Disk {
        val files = LinkedHashMap<String, Pair<ByteArray, Long>>()
        val log = ArrayList<String>()

        /** 刪原檔時發生的事：true = 真的刪掉；false = 系統回報沒刪（0 筆）；丟例外 = 沒權限 */
        var deleteWorks: () -> Boolean = { true }

        /** 讀原檔算雜湊之前發生的事（別的 App 剛好在這時動它） */
        var beforeHash: () -> Unit = {}
        var unreadable = HashSet<String>()

        fun put(p: String, bytes: ByteArray, time: Long) {
            files[p] = bytes to time
        }

        fun stat(p: String): Pair<Long, Long>? = files[p]?.let { it.first.size.toLong() to it.second }
        fun sha(p: String): String? = if (p in unreadable) null else files[p]?.let { AzuHash.sha256(it.first) }
        fun bytes(p: String): ByteArray? = files[p]?.first
    }

    private val t = 1684030830000L
    private val old = "/storage/emulated/0/Download/azu27g_old.jpg"
    private val new = "/storage/emulated/0/Download/azu27g_new.jpg"
    private val temp = "/storage/emulated/0/Download/temp1766700000000"
    private fun photo(seed: Int, size: Int = 4000) = ByteArray(size) { ((it * 13 + seed) % 251).toByte() }

    /**
     * 照 azuRenameCopyThenDelete 的接法：抄到 [dest]（抄的那一份跟正式程式一樣記下自己寫了什麼，收掉之前要對得上才刪）、
     * 刪原檔、原檔不在了之後 [finishName]
     */
    private fun rename(
        d: Disk,
        dest: String,
        copyWorks: Boolean = true,
        dropWorks: Boolean = true,
        finishName: (() -> Boolean)? = null,
    ): Result {
        var wrote: String? = null
        return AzuRenameCopy.run(
            copy = {
                d.log.add("copy")
                val src = d.files[old]
                if (!copyWorks || src == null) {
                    null
                } else {
                    d.put(dest, src.first.copyOf(), src.second)
                    wrote = AzuHash.sha256(src.first)
                    AzuRenameCopy.Copied(src.first.size.toLong(), src.second, AzuHash.sha256(src.first))
                }
            },
            sourceStat = { d.stat(old) },
            sourceSha = {
                d.beforeHash()
                d.log.add("hash")
                d.sha(old)
            },
            deleteSource = {
                d.log.add("delete")
                if (d.deleteWorks()) d.files.remove(old)
            },
            sourceExists = { d.files.containsKey(old) },
            dropCopy = {
                d.log.add("drop")
                // 同 azuRemoveOwnPartial：現在那個檔還是這次寫的那一份才刪
                if (dropWorks && d.sha(dest) == wrote) d.files.remove(dest)
                !d.files.containsKey(dest)
            },
            finishName = finishName ?: { true },
        )
    }

    private fun diskWithPhoto() = Disk().apply { put(old, photo(1), t) }

    @Test
    fun normalRename_sourceIsVerifiedThenDeleted() {
        val d = diskWithPhoto()
        assertEquals(Result.DONE, rename(d, new))
        assertFalse(d.files.containsKey(old))
        assertArrayEquals(photo(1), d.bytes(new))
        assertEquals("先整份核對原檔，才刪", listOf("copy", "hash", "delete"), d.log)
    }

    @Test
    fun copyFailed_nothingIsDeleted() {
        val d = diskWithPhoto()
        assertEquals(Result.NOT_COPIED, rename(d, new, copyWorks = false))
        assertArrayEquals(photo(1), d.bytes(old))
        assertEquals("沒抄成：不核對、不刪、不收", listOf("copy"), d.log)
    }

    /** Codex 第 3 項：抄好之後、刪除之前，別的 App 改了原檔——大小和修改時間剛好都一樣。原本照當初的網址直接刪 */
    @Test
    fun sourceEditedAfterTheCopy_sameSizeAndTime_isNotDeleted() {
        val d = diskWithPhoto()
        val edited = photo(77)
        d.beforeHash = { if ("delete" !in d.log) d.put(old, edited, t) }
        assertEquals(Result.SOURCE_CHANGED, rename(d, new))
        assertArrayEquals("改過的原檔一定要留著", edited, d.bytes(old))
        assertFalse("沒有叫過刪除", "delete" in d.log)
        assertNull("抄的那一份是改之前的內容：收掉，不留一個舊內容的新檔名", d.bytes(new))
    }

    @Test
    fun sourceEditedAfterTheCopy_sizeOrTimeChanged_isNotDeleted_withoutReadingItAll() {
        val d = diskWithPhoto()
        val edited = photo(5, size = 5000)
        // 抄完的那一刻就被改了（大小變了）
        val result = AzuRenameCopy.run(
            copy = {
                val src = d.files[old]!!
                d.put(new, src.first.copyOf(), src.second)
                AzuRenameCopy.Copied(src.first.size.toLong(), src.second, AzuHash.sha256(src.first)).also { d.put(old, edited, t + 5000L) }
            },
            sourceStat = { d.stat(old) },
            sourceSha = { throw AssertionError("大小、時間已經不一樣：不用再整份讀") },
            deleteSource = { throw AssertionError("被改過的原檔不能刪") },
            sourceExists = { d.files.containsKey(old) },
            dropCopy = { d.files.remove(new); true },
        )
        assertEquals(Result.SOURCE_CHANGED, result)
        assertArrayEquals(edited, d.bytes(old))
        assertNull(d.bytes(new))
    }

    @Test
    fun sourceCannotBeReadBack_bothAreKept() {
        // 抄好了，可是原檔現在讀不到（儲存空間出錯）：不知道原檔好不好，抄的那一份可能是唯一完好的，兩份都不動
        val d = diskWithPhoto()
        d.unreadable.add(old)
        assertEquals(Result.BOTH_KEPT, rename(d, new))
        assertTrue(d.files.containsKey(old))
        assertArrayEquals(photo(1), d.bytes(new))
        assertFalse("delete" in d.log)
        assertFalse("讀不到原檔時絕不能收掉抄的那一份", "drop" in d.log)
    }

    @Test
    fun sourceChanged_butTheCopyCannotBeRemoved_bothAreKept() {
        val d = diskWithPhoto()
        val edited = photo(77)
        d.beforeHash = { d.put(old, edited, t) }
        assertEquals(Result.BOTH_KEPT, rename(d, new, dropWorks = false))
        assertArrayEquals(edited, d.bytes(old))
        assertArrayEquals(photo(1), d.bytes(new))
    }

    /** 原本刪除不看結果：沒刪掉也回報改名成功（留下兩份，媒體庫的路徑還被改掉） */
    @Test
    fun deleteDidNothing_isNotReportedAsRenamed_andTheCopyIsRemoved() {
        for (failure in listOf<() -> Boolean>({ false }, { throw SecurityException("沒有刪除的權限") })) {
            val d = diskWithPhoto()
            d.deleteWorks = failure
            var named = false
            assertEquals(Result.SOURCE_KEPT, rename(d, new, finishName = { named = true; true }))
            assertArrayEquals("照片還在原本的名字", photo(1), d.bytes(old))
            assertNull("抄的那一份收掉了（回到改名前的樣子）", d.bytes(new))
            assertFalse("原檔還在就不能去動新名字", named)
            assertEquals("收掉之前要再核對一次原檔是完好的", listOf("copy", "hash", "delete", "hash", "drop"), d.log)
        }
    }

    @Test
    fun deleteDidNothing_andTheSourceCanNoLongerBeVerified_bothAreKept() {
        // 刪除沒成功，之後原檔讀不到了、或又被改了：證明不了原檔完好，抄的那一份絕不能收掉
        val unreadableAfter = diskWithPhoto()
        unreadableAfter.deleteWorks = { unreadableAfter.unreadable.add(old); false }
        assertEquals(Result.BOTH_KEPT, rename(unreadableAfter, new))
        assertArrayEquals(photo(1), unreadableAfter.bytes(new))
        assertFalse("drop" in unreadableAfter.log)

        val changedAfter = diskWithPhoto()
        val edited = photo(42)
        changedAfter.deleteWorks = { changedAfter.put(old, edited, t); false }
        assertEquals(Result.BOTH_KEPT, rename(changedAfter, new))
        assertArrayEquals(edited, changedAfter.bytes(old))
        assertArrayEquals(photo(1), changedAfter.bytes(new))
        assertFalse("drop" in changedAfter.log)
    }

    @Test
    fun deleteDidNothing_andTheCopyCannotBeRemoved_bothAreKept() {
        val d = diskWithPhoto()
        d.deleteWorks = { false }
        assertEquals(Result.BOTH_KEPT, rename(d, new, dropWorks = false))
        assertArrayEquals(photo(1), d.bytes(old))
        assertArrayEquals(photo(1), d.bytes(new))
    }

    @Test
    fun sourceTakenAwayByAnotherAppAfterTheCopy_theCopyIsTheOnlyOneLeft_andIsKept() {
        val d = diskWithPhoto()
        val result = AzuRenameCopy.run(
            copy = {
                val src = d.files.remove(old)!! // 抄完的那一刻原檔被別的 App 搬走
                d.put(new, src.first, src.second)
                AzuRenameCopy.Copied(src.first.size.toLong(), src.second, AzuHash.sha256(src.first))
            },
            sourceStat = { d.stat(old) },
            sourceSha = { d.sha(old) },
            deleteSource = { throw AssertionError("原檔已經不在了，不用刪") },
            sourceExists = { d.files.containsKey(old) },
            dropCopy = { throw AssertionError("照片只剩抄的那一份，絕不能收掉") },
        )
        assertEquals(Result.DONE, result)
        assertArrayEquals(photo(1), d.bytes(new))
    }

    /** 只改大小寫：抄到暫存名、刪原檔、暫存名改成新名字。原本最後一步失敗也回報成功 */
    @Test
    fun caseOnlyRename_tempIsRenamedOnlyAfterTheSourceIsGone() {
        val d = diskWithPhoto()
        val upper = "/storage/emulated/0/Download/AZU27G_OLD.JPG"
        var sawSourceWhenNaming = true
        val result = rename(d, temp, finishName = {
            sawSourceWhenNaming = d.files.containsKey(old)
            d.put(upper, d.files.remove(temp)!!.first, t)
            true
        })
        assertEquals(Result.DONE, result)
        assertFalse("原檔還在的時候不能把暫存名改過去（會蓋掉原檔）", sawSourceWhenNaming)
        assertArrayEquals(photo(1), d.bytes(upper))
        assertTrue(AzuRenameCopy.journalDone(result))
    }

    @Test
    fun caseOnlyRename_tempCannotBeRenamed_isReported_andTheRecordStays() {
        for (failure in listOf<() -> Boolean>({ false }, { throw SecurityException("改不了名") })) {
            val d = diskWithPhoto()
            val result = rename(d, temp, finishName = failure)
            assertEquals(Result.STUCK_ON_TEMP, result)
            assertArrayEquals("照片還在（停在暫存名）", photo(1), d.bytes(temp))
            assertFalse("抄的那一份是唯一的一份，不能收掉", "drop" in d.log)
            assertFalse("改名紀錄要留著，下次開 App 才補得完", AzuRenameCopy.journalDone(result))
        }
    }

    @Test
    fun cannotTellWhetherTheSourceIsGone_neverCountsAsDeleted() {
        // 看原檔還在不在這一步自己出錯：當成還在。刪除其實成功了的話，原檔讀不到 → 證明不了 → 兩份（其實只剩抄的那份）都不動
        val d = diskWithPhoto()
        var named = false
        val result = AzuRenameCopy.run(
            copy = {
                val src = d.files[old]!!
                d.put(new, src.first.copyOf(), src.second)
                AzuRenameCopy.Copied(src.first.size.toLong(), src.second, AzuHash.sha256(src.first))
            },
            sourceStat = { d.stat(old) },
            sourceSha = { d.sha(old) },
            deleteSource = { d.files.remove(old) },
            sourceExists = { throw IllegalStateException("查不到") },
            dropCopy = { throw AssertionError("證明不了原檔完好：不能收掉抄的那一份") },
            finishName = { named = true; true },
        )
        assertEquals(Result.BOTH_KEPT, result)
        assertArrayEquals(photo(1), d.bytes(new))
        assertFalse(named)
    }

    @Test
    fun noOutcomeEverLosesThePhoto() {
        // 每一步各種成敗的組合都跑一遍：不管怎樣，原本那張照片的內容至少還有一份在；回報 DONE 的時候原檔一定不在了
        val outcomes = HashSet<Result>()
        for (copyWorks in listOf(true, false)) for (deleteMode in 0..2) for (dropWorks in listOf(true, false))
            for (nameWorks in listOf(true, false)) for (editAt in 0..2) for (unreadableAt in 0..2) {
                val d = diskWithPhoto()
                val edited = photo(99)
                var hashes = 0
                d.beforeHash = {
                    hashes++
                    if (editAt == hashes) d.put(old, edited, t)
                    if (unreadableAt == hashes) d.unreadable.add(old)
                }
                d.deleteWorks = {
                    when (deleteMode) {
                        0 -> true
                        1 -> false
                        else -> throw SecurityException("不能刪")
                    }
                }
                val result = rename(d, new, copyWorks = copyWorks, dropWorks = dropWorks, finishName = { nameWorks })
                outcomes.add(result)
                val left = d.files.values.map { AzuHash.sha256(it.first) }
                val original = AzuHash.sha256(photo(1))
                val wasEdited = d.bytes(old)?.contentEquals(edited) == true
                assertTrue("照片不見了：$result", original in left || wasEdited)
                if (wasEdited) assertTrue("改過的原檔被刪了：$result", d.files.containsKey(old))
                if (result == Result.DONE) {
                    assertFalse(d.files.containsKey(old))
                    assertArrayEquals(photo(1), d.bytes(new))
                }
                if (result == Result.NOT_COPIED || result == Result.SOURCE_CHANGED || result == Result.SOURCE_KEPT) {
                    assertTrue("回報「還在原本的名字」：$result", d.files.containsKey(old))
                    assertNull("回報沒留下東西：$result", d.bytes(new))
                }
            }
        assertEquals("每一種結果都跑到了", Result.values().toSet(), outcomes)
    }

    // ───────────────────────── Codex 第 4 項：已經在那裡的空檔 ─────────────────────────

    @Test
    fun existingEmptyFile_isOnlyWrittenIntoWhenTheCallerMadeIt() {
        // 別的 App 正在建立的照片，暫時還是空的：一般改名、批次改名（ownTemp = false）不能把它當成自己的暫存檔
        assertFalse(AzuRenameCopy.mayWriteInto(ownTemp = false, isFile = true, length = 0L))
        // 只改大小寫時自己剛建的空白暫存檔
        assertTrue(AzuRenameCopy.mayWriteInto(ownTemp = true, isFile = true, length = 0L))
        // 有內容的、不是檔案的，誰說都不行
        assertFalse(AzuRenameCopy.mayWriteInto(ownTemp = true, isFile = true, length = 1L))
        assertFalse(AzuRenameCopy.mayWriteInto(ownTemp = true, isFile = false, length = 0L))
    }

    @Test
    fun tally_groupsWhatTheUserIsTold() {
        val all = listOf(Result.DONE, Result.DONE, Result.NOT_COPIED, Result.SOURCE_CHANGED, Result.SOURCE_KEPT, Result.BOTH_KEPT, Result.STUCK_ON_TEMP, Result.STUCK_ON_TEMP)
        val tally = AzuRenameCopy.tally(all)
        assertEquals(3, tally.notRenamed)
        assertEquals(1, tally.bothKept)
        assertEquals(2, tally.stuck)
        assertFalse(tally.nothingToSay)
        assertTrue(AzuRenameCopy.tally(listOf(Result.DONE, Result.DONE)).nothingToSay)
        assertTrue(AzuRenameCopy.tally(emptyList()).nothingToSay)
        assertEquals("照片停在暫存名、兩份都留著的：改名紀錄不能結案", setOf(Result.STUCK_ON_TEMP, Result.BOTH_KEPT), Result.values().filter { !AzuRenameCopy.journalDone(it) }.toSet())
    }

    // ───────────────────────── azu27 第九輪（Codex 抽查第 7 項）：改名紀錄建不起來就不開始 ─────────────────────────

    @get:org.junit.Rule
    val tmp = org.junit.rules.TemporaryFolder()

    private val newCase = "/storage/emulated/0/Download/AZU27G_OLD.jpg"

    /**
     * 讓真的改名紀錄（AzuRenameJournal）建不起來：紀錄資料夾的位置上是一個檔案。
     * 實際會遇到的是手機儲存空間滿了、寫不進去——對呼叫的人來說一樣是 begin() 回 null
     */
    private fun blockedJournal() {
        val files = tmp.newFolder()
        File(files, "azu_rename_journal").writeText("不是資料夾")
        AzuRenameJournal.init(files)
    }

    private fun workingJournal(): File {
        val files = tmp.newFolder()
        AzuRenameJournal.init(files, session = "run-9")
        return File(files, "azu_rename_journal")
    }

    /**
     * 照 azuRenameByCopy 只改大小寫那條路的接法（接線在最後一個測試釘住）：真的改名紀錄、真的空白暫存檔；
     * 抄、核對、刪原檔、改名字接到假磁碟。[onStart]：開始抄之前看一眼
     */
    private fun caseOnly(
        d: Disk,
        placeholder: File,
        copyWorks: Boolean = true,
        finishName: () -> Boolean = { true },
        onStart: () -> Unit = {},
    ): Result? = AzuRenameCopy.viaTemp(
        begin = { AzuRenameJournal.begin(old, placeholder.absolutePath, newCase) },
        dropTemp = { AzuRenameJournal.dropPlaceholder(placeholder) },
        work = {
            onStart()
            rename(d, temp, copyWorks = copyWorks, finishName = finishName)
        },
        end = { AzuRenameJournal.end(it) },
    )

    @Test
    fun caseOnly_whenTheRecordCannotBeWritten_nothingIsCopiedOrDeleted() {
        blockedJournal()
        try {
            val d = diskWithPhoto()
            val placeholder = tmp.newFile("temp1766700000000")
            var started = false
            // 原本：紀錄沒建成照樣抄到暫存名、刪掉原檔、再改名字——刪掉原檔之後被砍掉，照片就停在沒有副檔名的暫存名上，沒有紀錄可以修
            val result = caseOnly(d, placeholder, onStart = { started = true })
            assertNull("沒有開始", result)
            assertFalse(started)
            assertTrue("沒抄、沒核對、沒刪", d.log.isEmpty())
            assertArrayEquals("原檔沒動", photo(1), d.bytes(old))
            assertEquals(setOf(old), d.files.keys)
            assertFalse("剛建的空白暫存檔收掉了", placeholder.exists())
        } finally {
            workingJournal()   // AzuRenameJournal 是整個程序共用的：換回建得起來的，免得影響後面的測試
        }
    }

    @Test
    fun caseOnly_theRecordIsWrittenBeforeAnythingIsCopied_andStaysWhileThePhotoIsHalfway() {
        val journal = workingJournal()
        fun records() = journal.listFiles()?.toList().orEmpty()
        // 改好了：開始抄之前紀錄已經在（原名、暫存名、新名字都記著），做完結案
        run {
            val d = diskWithPhoto()
            val placeholder = tmp.newFile()
            var seen: List<String>? = null
            assertEquals(Result.DONE, caseOnly(d, placeholder, onStart = { seen = records().single().readLines() }))
            assertEquals(listOf("run-9", old, placeholder.absolutePath, newCase), seen)
            assertTrue(records().isEmpty())
            assertFalse(d.files.containsKey(old))
        }
        // 原檔刪掉了、暫存名改不成新名字：照片停在暫存名，紀錄要留著（下次開 App 照它補完）
        run {
            val d = diskWithPhoto()
            val placeholder = tmp.newFile()
            assertEquals(Result.STUCK_ON_TEMP, caseOnly(d, placeholder, finishName = { false }))
            assertEquals(listOf("run-9", old, placeholder.absolutePath, newCase), records().single().readLines())
            records().forEach { it.delete() }
        }
        // 兩份都留著（原檔讀不回來）：紀錄留著
        run {
            val d = diskWithPhoto().apply { unreadable.add(old) }
            assertEquals(Result.BOTH_KEPT, caseOnly(d, tmp.newFile()))
            assertEquals(1, records().size)
            records().forEach { it.delete() }
        }
        // 沒抄成：沒有東西停在半路，結案
        run {
            val d = diskWithPhoto()
            assertEquals(Result.NOT_COPIED, caseOnly(d, tmp.newFile(), copyWorks = false))
            assertTrue(records().isEmpty())
            assertArrayEquals(photo(1), d.bytes(old))
        }
    }

    @Test
    fun caseOnly_recordThatThrows_countsAsNoRecord_andAPlaceholderWithContentIsNeverRemoved() {
        var worked = false
        var ended = false
        val placeholder = tmp.newFile().apply { writeText("不是空的") }
        val result = AzuRenameCopy.viaTemp<File>(
            begin = { throw java.io.IOException("儲存空間滿了") },
            dropTemp = { AzuRenameJournal.dropPlaceholder(placeholder) },
            work = {
                worked = true
                Result.DONE
            },
            end = { ended = true },
        )
        assertNull(result)
        assertFalse(worked)
        assertFalse(ended)
        assertEquals("有內容的不是自己剛建的空白暫存檔：不刪", "不是空的", placeholder.readText())
        // 收暫存檔的時候出錯，也不會變成「開始做」
        val again = AzuRenameCopy.viaTemp<File>(
            begin = { null },
            dropTemp = { throw IllegalStateException("收不掉") },
            work = {
                worked = true
                Result.DONE
            },
            end = { ended = true },
        )
        assertNull(again)
        assertFalse(worked)
        assertFalse(ended)
    }

    // ───────────────────────── 正式程式有照這個接 ─────────────────────────

    private fun code(rel: String): String =
        listOf(File("src/main/kotlin/$rel"), File("commons/src/main/kotlin/$rel"), File("commons/commons/src/main/kotlin/$rel"))
            .first { it.isFile }.readText().replace("\r\n", "\n")

    private fun res(dir: String): String =
        listOf(File("src/main/res"), File("commons/src/main/res"), File("commons/commons/src/main/res")).first { it.isDirectory }
            .let { File(it, "$dir/azu_commons.xml").readText() }

    @Test
    fun realCode_allThreeRenameByCopyPathsGoThroughRun() {
        val sdk30 = code("org/fossify/commons/extensions/Activity-sdk30.kt")
        val whole = sdk30.substringAfter("internal fun BaseSimpleActivity.azuRenameCopyThenDelete(").substringBefore("\n}\n")
        // 接線跟上面的假磁碟一樣：每一步都交給 AzuRenameCopy.run
        assertTrue(whole.contains("return AzuRenameCopy.run("))
        assertTrue(whole.contains("copy = { azuCopyForRename(source, destination, ownTemp, trace) },"))
        assertTrue(whole.contains("sourceStat = { if (original.exists()) original.length() to original.lastModified() else null },"))
        assertTrue(whole.contains("sourceSha = { AzuHash.sha256({ getFileInputStreamSync(source.path) }) },"))
        assertTrue(whole.contains("deleteSource = { contentResolver.delete(sourceUri, null) },"))
        assertTrue(whole.contains("sourceExists = { getDoesFilePathExist(source.path) },"))
        assertTrue(whole.contains("val cleaned = azuRemoveOwnPartial(source.path, destination.path, trace)"))
        assertTrue(whole.contains("finishName = finishName,"))
        // 刪原檔整個改名流程只有這一處
        val act = code("org/fossify/commons/extensions/Activity.kt")
        val byCopy = act.substringAfter("private fun BaseSimpleActivity.azuRenameByCopy(").substringBefore("\nfun Activity.createTempFile(")
        val tabs = listOf("org/fossify/commons/views/RenamePatternTab.kt", "org/fossify/commons/views/RenameSimpleTab.kt").map { code(it) }
        assertEquals(1, Regex("""contentResolver\.delete\(""").findAll(sdk30).count())
        (tabs + byCopy).forEach { assertFalse("呼叫端不能自己刪原檔", it.contains("contentResolver.delete(")) }
        // 已經在那裡的空檔：只有只改大小寫那條路說是自己的暫存檔
        assertEquals(1, Regex("""ownTemp = true""").findAll(act).count())
        // azu27 第九輪（Codex 抽查第 7 項）：下面兩處換成新的寫法。原本釘的是這兩行直接寫在 azuRenameByCopy 裡：
        //   azuRenameCopyThenDelete(…, ownTemp = true) { tempDestination.renameTo(File(newPath)) }
        //   if (…AzuRenameCopy.journalDone(result)) …AzuRenameJournal.end(azuJournal)
        // ——改名紀錄建不起來（azuJournal 是 null）也照樣往下抄、往下刪，這兩行釘不出這個問題。現在整段交給 AzuRenameCopy.viaTemp：
        // 「紀錄建好了才做」「照結果決定結不結案」改由上面的行為測試檢查（真的 AzuRenameJournal，caseOnly_ 開頭的三項）。
        // 這裡照樣釘住接線：同一個呼叫（含 ownTemp、暫存名改成新名字）、結案只有一處，只是包在 viaTemp 裡；
        // 另外多釘三件事：紀錄只在 viaTemp 的 begin 裡建、沒開始的時候收的是剛建的暫存檔、沒開始就說一聲並回報沒成功
        assertTrue(byCopy.contains("val result = org.fossify.commons.helpers.AzuRenameCopy.viaTemp(\n                begin = { org.fossify.commons.helpers.AzuRenameJournal.begin(oldPath, tempDestination.absolutePath, newPath) },\n                dropTemp = { org.fossify.commons.helpers.AzuRenameJournal.dropPlaceholder(tempDestination) },\n                work = {\n"))
        assertTrue(byCopy.contains("azuRenameCopyThenDelete(sourceFile, tempDestination.toFileDirItem(this), sourceUri, ownTemp = true) {\n                        tempDestination.renameTo(File(newPath))\n                    }\n                },\n                end = { org.fossify.commons.helpers.AzuRenameJournal.end(it) },\n            )\n            if (result == null) {\n                toast(R.string.azu_rename_no_record, Toast.LENGTH_LONG)\n                done(false)\n            } else {\n                finish(result)\n            }"))
        tabs.forEach { assertFalse(it.contains("ownTemp")) }
        // 改名紀錄：只在 viaTemp 裡建、裡面結案，各一處；不能再有不經過 viaTemp 的紀錄
        assertEquals(1, Regex("""AzuRenameJournal\.begin\(""").findAll(byCopy).count())
        assertEquals(1, Regex("""AzuRenameJournal\.end\(""").findAll(byCopy).count())
        assertFalse(byCopy.contains("val azuJournal"))
        listOf("values", "values-zh-rTW").forEach { assertTrue(it, res(it).contains("name=\"azu_rename_no_record\">")) }
        // 沒改成的說一句：三個呼叫點都有，字串中英文都有
        assertTrue(byCopy.contains("azuTellRenameCopy(listOf(result))"))
        tabs.forEach { assertEquals(2, Regex("""activity\.azuTellRenameCopy\(copyResults\)""").findAll(it).count()) }
        listOf("values", "values-zh-rTW").forEach { dir ->
            listOf("azu_rename_copy_not_renamed", "azu_rename_copy_both_kept", "azu_rename_copy_stuck").forEach { name ->
                assertTrue("$dir $name", res(dir).contains("name=\"$name\">"))
                assertTrue("$name 要帶數量", Regex("""name="$name">[^<]*%1\${'$'}d""").containsMatchIn(res(dir)))
            }
        }
    }
}
