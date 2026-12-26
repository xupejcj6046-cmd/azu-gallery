package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuHash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * azu27 第九輪：實測發現的兩個舊問題（2026-12-27 在 Android 14 模擬器用第八輪的版本重現過）。
 *
 * ① 多選旋轉什麼都不問就開始。DCIM 底下別的 App 建的 3 張、資料夾沒給過資料夾授權：3 張都寫不進去（內容、修改時間沒變），
 *    App 裡卻多了 3 份原圖備份、3 筆「編輯過」紀錄。→ 動手前把現在寫不進去的一次問完（[AzuWriteAsk.beforeRewrite]），
 *    不給就整批不做；真的沒存成的，這次才新建的備份和標記撤掉（[AzuOriginals.dropFresh]）。
 * ③ 旋轉後另存成新檔名，系統確認框問的是一筆不存在的東西（框裡沒有縮圖、沒有檔名）。
 *    → 建立新檔不問；覆寫舊檔只問媒體庫裡真的查得到的那一筆（[AzuWriteAsk.beforeSaveTo]）。
 *
 * 判斷的部分直接跑；撤備份用真的檔案、真的抄原圖（[AzuOriginals.copyOriginal]）跑；接到畫面和系統的那幾行讀原始碼釘住
 * （這個專案的單元測試沒有 Android 環境）。實機的結果記在決策紀錄。
 */
class AzuWriteAskTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private fun code(rel: String) = File(root, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n")

    private fun strings(lang: String) = File(root, "res/$lang/azu_strings.xml").readText()

    private val dir = "/storage/emulated/0/DCIM/azu27g_r9"

    private fun photo(name: String, uri: String? = "images/$name", mine: Boolean = false, granted: Boolean = false, folderWay: Boolean = false) =
        AzuWriteAsk.Photo("$dir/$name", uri, mine, granted, folderWay)

    // ---------------------------------------------------------------- ①：先拿授權再動

    @Test
    fun theCaseFromTheEmulator_photosFromAnotherAppInAFolderWithoutAccess_areAllAskedInOneRequest() {
        val three = listOf(photo("001.jpg"), photo("002.jpg"), photo("003.jpg"))
        assertEquals(
            "三張都寫不進去：三筆放在同一個請求裡（一個系統確認框），不是什麼都不問就開始",
            listOf("images/001.jpg", "images/002.jpg", "images/003.jpg"),
            AzuWriteAsk.beforeRewrite(34, allFiles = false, photos = three),
        )
    }

    @Test
    fun beforeRewrite_asksOnlyForPhotosThatCannotBeWrittenNow_inOrder_eachOnce() {
        val photos = listOf(
            photo("other.jpg"),
            photo("mine.jpg", mine = true),
            photo("allowed.jpg", granted = true),
            photo("folder.jpg", folderWay = true),
            photo("unknown.jpg", uri = null),
            photo("other2.png"),
            photo("other.jpg"),
        )
        assertEquals(
            "自己建的、這次開機已經允許過的、有資料夾授權可走的不問；媒體庫查不到的沒有東西可以問；同一筆只問一次",
            listOf("images/other.jpg", "images/other2.png"),
            AzuWriteAsk.beforeRewrite(30, allFiles = false, photos = photos),
        )
        assertEquals("都寫得進去：不用問", emptyList<String>(), AzuWriteAsk.beforeRewrite(34, false, photos.filter { it.mine || it.granted || it.folderWay }))
        assertEquals("沒有照片", emptyList<String>(), AzuWriteAsk.beforeRewrite(34, false, emptyList<AzuWriteAsk.Photo<String>>()))
    }

    @Test
    fun beforeRewrite_oldAndroidAndAllFilesAccessNeverAsk() {
        val photos = listOf(photo("a.jpg"), photo("b.jpg"))
        for (sdk in listOf(26, 28, 29)) {
            assertEquals("Android 10 以下沒有這一套（sdk $sdk）", emptyList<String>(), AzuWriteAsk.beforeRewrite(sdk, false, photos))
        }
        assertEquals("有「所有檔案」權限照路徑就寫得進去", emptyList<String>(), AzuWriteAsk.beforeRewrite(34, allFiles = true, photos = photos))
        assertEquals("Android 11 起要問", 2, AzuWriteAsk.beforeRewrite(AzuWriteAsk.SCOPED_SDK, false, photos).size)
    }

    @Test
    fun beforeRewrite_aRealisticBatch_isOnePassNotOnePassPerPhoto() {
        val many = (1..20000).map { photo("b%05d.jpg".format(it), mine = it % 4 == 0, granted = it % 4 == 1, folderWay = false) }
        val started = System.nanoTime()
        val ask = AzuWriteAsk.beforeRewrite(34, false, many)
        val ms = (System.nanoTime() - started) / 1_000_000
        assertEquals(10000, ask.size)
        assertEquals("images/b00002.jpg", ask.first())
        assertTrue("兩萬張要在一秒內挑完（實際 $ms 毫秒）；每張都重掃一次清單的寫法做不到", ms < 1000)
    }

    // ---------------------------------------------------------------- ③：建立新檔和覆寫舊檔分開

    @Test
    fun theCaseFromTheEmulator_savingUnderANewName_asksTheSystemNothing() {
        assertEquals(
            "目標還不存在（建立新檔）：不送系統寫入請求。原本拿編號 0 的網址去問，確認框問的是一筆不存在的東西",
            emptyList<String>(),
            AzuWriteAsk.beforeSaveTo(34, allFiles = false, targetExists = false, uri = null),
        )
        assertEquals(
            "檔已經不在、媒體庫還留著舊的一筆：一樣是建立新檔，不拿那一筆去問",
            emptyList<String>(),
            AzuWriteAsk.beforeSaveTo(34, false, targetExists = false, uri = "images/stale"),
        )
    }

    @Test
    fun beforeSaveTo_overwritingAsksOnlyTheRowThatIsReallyThere() {
        assertEquals("覆寫舊檔：照樣問，問的是那一張", listOf("images/004.jpg"), AzuWriteAsk.beforeSaveTo(34, false, targetExists = true, uri = "images/004.jpg"))
        assertEquals("檔在、媒體庫查不到：沒有東西可以問，不編一筆出來", emptyList<String>(), AzuWriteAsk.beforeSaveTo(34, false, targetExists = true, uri = null))
        assertEquals("Android 10 以下不問", emptyList<String>(), AzuWriteAsk.beforeSaveTo(29, false, true, "images/004.jpg"))
        assertEquals("有「所有檔案」權限不問", emptyList<String>(), AzuWriteAsk.beforeSaveTo(34, true, true, "images/004.jpg"))
    }

    // ---------------------------------------------------------------- 媒體庫查到的東西怎麼認

    @Test
    fun unique_keepsOnlyPathsWithExactlyOneRow() {
        val a = AzuWriteAsk.Row(11, 1, "com.other")
        val b = AzuWriteAsk.Row(12, 1, null)
        val found = AzuWriteAsk.unique(
            listOf(
                "$dir/a.jpg" to a,
                "$dir/b.jpg" to b,
                "$dir/twice.jpg" to AzuWriteAsk.Row(13, 1, "com.other"),
                "$dir/twice.jpg" to AzuWriteAsk.Row(14, 1, "com.other"),
                "$dir/a.jpg" to a,
            )
        )
        assertEquals(a, found["$dir/a.jpg"])
        assertEquals(b, found["$dir/b.jpg"])
        assertNull("同一個路徑有兩筆不同的：分不出哪一筆才是這個檔，不拿去問", found["$dir/twice.jpg"])
        assertNull("只差大小寫的不算同一個路徑", found["$dir/A.JPG"])
        assertEquals(2, found.size)
    }

    @Test
    fun collectionOf_onlyImagesVideoAndAudioCanBeAsked() {
        assertEquals(AzuWriteAsk.Collection.IMAGES, AzuWriteAsk.collectionOf(1))
        assertEquals(AzuWriteAsk.Collection.AUDIO, AzuWriteAsk.collectionOf(2))
        assertEquals(AzuWriteAsk.Collection.VIDEO, AzuWriteAsk.collectionOf(3))
        for (other in listOf(0, 4, 5, 6, -1, 99)) {
            assertNull("媒體庫沒把它當圖片／影片／音樂（種類 $other，例如放在 .nomedia 資料夾裡）：系統不收這種請求，不問", AzuWriteAsk.collectionOf(other))
        }
    }

    // ---------------------------------------------------------------- ①：沒存成，這次新留的備份和標記要撤掉

    /** 一張照片和 App 幫它留的原圖備份（真的抄一份、算雜湊），加上假的「偏好設定」 */
    private inner class Kept(bytes: ByteArray = ByteArray(40_000) { (it * 7 % 251).toByte() }) {
        val photo: File = tmp.newFile().apply { writeBytes(bytes) }
        private val folder = tmp.newFolder()
        var backup: File? = null
        var marks: AzuOriginals.Marks? = null
        var edited = false
        var reads = 0
        val fresh = AzuOriginals.Fresh()

        /** 這張照片在「誰新建的備份」那張表裡的鍵（正式程式用照片的路徑） */
        val key: String = photo.path

        /** 讀照片的當下發生的事（別的操作剛好在這時候動手） */
        var whileReading: () -> Unit = {}

        /**
         * 編輯前留原圖（AzuOriginals.backupOrWhy 做的事，偏好設定換成這裡的欄位）。
         * [asFresh] = false：這份備份本來就有，這次操作只是發現它在、靠著它動手
         */
        fun backUp(asFresh: Boolean = true): Kept {
            var hash: AzuHash.Copied? = null
            backup = AzuOriginals.copyOriginal(photo, folder) { hash = it }!!
            marks = AzuOriginals.Marks(hash!!, hash)
            edited = true
            if (asFresh) AzuOriginals.madeFresh(key, fresh) else AzuOriginals.noLongerFresh(key)
            return this
        }

        fun drop(token: AzuOriginals.Fresh? = fresh): Boolean = AzuOriginals.dropFreshIf(
            token,
            current = {
                reads++
                AzuOriginals.hashOf(photo).also { whileReading() }
            },
            marks = { marks },
            drop = {
                // AzuOriginals.forget 做的事
                AzuOriginals.noLongerFresh(key)
                backup!!.delete()
                backup = null
                marks = null
                edited = false
            },
        )

        fun assertKept(why: String) {
            assertTrue("$why：備份要留著", backup!!.isFile)
            assertTrue("$why：「編輯過」的紀錄要留著", edited)
        }
    }

    @Test
    fun theCaseFromTheEmulator_rotateThatCouldNotWrite_leavesNoBackupAndNoEditedMark() {
        val before = Kept().backUp()
        val untouched = before.photo.readBytes()
        assertTrue("照片一個位元組都沒變：這次才留的備份撤掉", before.drop())
        assertNull("備份檔收掉了", before.backup)
        assertFalse("不再標成「編輯過」", before.edited)
        assertNull(before.marks)
        assertTrue("照片本身不動", untouched.contentEquals(before.photo.readBytes()))
        assertFalse("撤過了，再叫一次不會再做一次", before.drop())
        assertEquals("第二次連照片都不用讀", 1, before.reads)
    }

    @Test
    fun backupThatWasAlreadyThere_isNeverTakenAway_evenIfThePhotoLooksUntouched() {
        // 以前編輯過、留著原圖；後來照片被換回一模一樣的內容。這次操作沒有新建備份，就算沒存成也不能動它
        val old = Kept().backUp(asFresh = false)
        assertFalse(old.drop())
        old.assertKept("不是這次新建的")
        assertEquals("不是這次新建的：連讀都不讀", 0, old.reads)
        assertFalse("沒有拿到這次操作的紀錄（null）", Kept().backUp().let { k -> k.drop(null).also { k.assertKept("沒有紀錄") } })
    }

    @Test
    fun onceAnotherOperationReliesOnTheBackup_itCanNoLongerBeTakenAway() {
        // 甲新建了備份、還在等授權；乙對同一張動手，發現已經有原圖（backupOrWhy 走「已經有了」那條）、靠著它要改照片。
        // 甲後來沒存成：照片這時還沒變，可是備份不能撤——乙接著改了照片，原圖就沒有了
        Kept().backUp().also { a ->
            assertTrue(a.fresh.made)
            AzuOriginals.noLongerFresh(a.key)
            assertFalse("乙靠著它動手之後，就不算甲新建、沒人用過的了", a.fresh.made)
            assertFalse(a.drop())
            a.assertKept("別的操作已經靠著這份備份")
            assertEquals("連照片都不用讀", 0, a.reads)
        }
        // 乙剛好在甲讀照片的時候動手：甲讀完、進了鎖要再看一次
        Kept().backUp().also { a ->
            a.whileReading = { AzuOriginals.noLongerFresh(a.key) }
            assertFalse(a.drop())
            a.assertKept("讀照片的期間別的操作靠著這份備份動手了")
            assertEquals(1, a.reads)
        }
        // App 把內容寫進了這張照片（AzuSafeWrite 寫完會通知，noteWritten）：之後就算又被改回一模一樣，也不撤
        Kept().backUp().also { a ->
            AzuOriginals.noLongerFresh(a.key)
            assertFalse(a.drop())
            a.assertKept("App 寫過這張")
        }
        // 別張照片的事不影響這一張
        Kept().backUp().also { a ->
            AzuOriginals.noLongerFresh(a.key + "-別張")
            assertTrue(a.fresh.made)
            assertTrue(a.drop())
        }
    }

    @Test
    fun aNewerBackupOfTheSamePhoto_voidsTheOlderOperationsClaim() {
        val key = tmp.newFile().path
        val first = AzuOriginals.Fresh()
        val second = AzuOriginals.Fresh()
        assertFalse(first.made)
        AzuOriginals.madeFresh(key, first)
        assertTrue(first.made)
        // 同一張後來又新建了一份備份（前一份已經收掉）：前一次操作手上的紀錄作廢，不能拿來撤後面這一份
        AzuOriginals.madeFresh(key, second)
        assertFalse(first.made)
        assertTrue(second.made)
        AzuOriginals.madeFresh(key, second)
        assertTrue("同一次操作重記一次不會把自己作廢", second.made)
        // 不記是誰建的操作（沒有給 Fresh）新建了備份：之前記的一樣作廢
        AzuOriginals.madeFresh(key, null)
        assertFalse(second.made)
        // 拿掉之後再拿一次、拿沒記過的：沒事
        AzuOriginals.noLongerFresh(key)
        AzuOriginals.noLongerFresh(key + "-沒記過")
    }

    @Test
    fun whenThePhotoMayHaveBeenTouched_theBackupStays() {
        // 寫到一半（只剩前面一段）：備份正好用得上
        Kept().backUp().also { k ->
            k.photo.writeBytes(k.photo.readBytes().copyOf(1234))
            assertFalse(k.drop())
            k.assertKept("寫到一半")
        }
        // 大小一樣、內容不同（寫壞了）：只認內容
        Kept().backUp().also { k ->
            val bytes = k.photo.readBytes()
            bytes[bytes.size / 2] = (bytes[bytes.size / 2] + 1).toByte()
            val time = k.photo.lastModified()
            k.photo.writeBytes(bytes)
            k.photo.setLastModified(time)
            assertFalse(k.drop())
            k.assertKept("大小、修改時間一樣但內容不同")
        }
        // 已經換成別的內容（存成功了，後面的收尾才出錯）
        Kept().backUp().also { k ->
            k.photo.writeBytes(ByteArray(9000) { 3 })
            assertFalse(k.drop())
            k.assertKept("內容已經換過")
        }
        // 讀不到（不在了、打不開）：證明不了
        Kept().backUp().also { k ->
            assertTrue(k.photo.delete())
            assertFalse(k.drop())
            k.assertKept("照片讀不到")
        }
        Kept().backUp().also { k ->
            k.photo.writeBytes(ByteArray(0))
            assertFalse(k.drop())
            k.assertKept("照片變成空檔")
        }
    }

    @Test
    fun whenTheRecordDoesNotSayTheAppLeftItAlone_theBackupStays() {
        val other = AzuHash.Copied(5, "b".repeat(64))
        // App 之後又寫進別的內容（身分紀錄記著最後寫的不是原圖）
        Kept().backUp().also { k ->
            k.marks = k.marks!!.copy(last = other)
            assertFalse(k.drop())
            k.assertKept("App 最後寫進去的不是原圖")
        }
        // 接不上了（那個位置被別的程式改過）
        Kept().backUp().also { k ->
            k.marks = k.marks!!.copy(last = null)
            assertFalse(k.drop())
            k.assertKept("身分紀錄接不上")
        }
        // 沒有身分紀錄（舊版留下的備份、紀錄讀不到）
        Kept().backUp().also { k ->
            k.marks = null
            assertFalse(k.drop())
            k.assertKept("沒有身分紀錄")
        }
        // 身分紀錄記的原圖不是現在這一張的內容（對不上）
        Kept().backUp().also { k ->
            k.marks = AzuOriginals.Marks(other, other)
            assertFalse(k.drop())
            k.assertKept("紀錄的原圖不是這一張")
        }
    }

    @Test
    fun mayDropFresh_needsAllThree_recordUntouchedAndSameContent() {
        val a = AzuHash.Copied(10, "a".repeat(64))
        val b = AzuHash.Copied(10, "b".repeat(64))
        assertTrue(AzuOriginals.mayDropFresh(AzuOriginals.Marks(a, a), a))
        assertFalse("沒有紀錄", AzuOriginals.mayDropFresh(null, a))
        assertFalse("照片讀不到", AzuOriginals.mayDropFresh(AzuOriginals.Marks(a, a), null))
        assertFalse("照片內容不是原圖", AzuOriginals.mayDropFresh(AzuOriginals.Marks(a, a), b))
        assertFalse("App 寫過別的內容", AzuOriginals.mayDropFresh(AzuOriginals.Marks(a, b), a))
        assertFalse("App 寫過別的內容，照片現在是那一份", AzuOriginals.mayDropFresh(AzuOriginals.Marks(a, b), b))
        assertFalse("接不上", AzuOriginals.mayDropFresh(AzuOriginals.Marks(a, null), a))
        assertFalse("大小一樣、雜湊不同不算", AzuOriginals.mayDropFresh(AzuOriginals.Marks(a, a), AzuHash.Copied(10, "c".repeat(64))))
        assertFalse("雜湊一樣、大小不同不算", AzuOriginals.mayDropFresh(AzuOriginals.Marks(a, a), AzuHash.Copied(11, "a".repeat(64))))
    }

    // ---------------------------------------------------------------- 接線（讀原始碼釘住）

    /**
     * azu27 第十輪（Codex 抽查 A3）換掉，比原本嚴。原本釘的是「兩個入口」：記憶卡／OTG 的資料夾授權拿到之後、系統寫入授權拿到之後。
     * 「資料夾授權那一支問完第一張那一顆就直接開始」正是這一輪要修的——選到的照片裡有 OTG 的，其餘照片都沒檢查。
     * 現在只准有一個入口，而且只能轉 azuAskWriteFirst 交回來的那幾張（原本是整批）。
     */
    @Test
    fun realCode_multiSelectRotate_asksBeforeItTouchesAnything() {
        val adapter = code("adapters/MediaAdapter.kt")
        val rotate = adapter.substringAfter("private fun rotateSelection(degrees: Int) {").substringBefore("\n    private fun ")
        assertTrue(
            "多選旋轉：先拿授權，只轉交回來、可以動手的那幾張",
            rotate.contains("activity.azuAskWriteFirst(paths) { go ->\n            if (go.isNotEmpty()) {\n                handleRotate(go, degrees)\n            }\n        }"),
        )
        assertFalse("不能再有「什麼都不問就開始」那一支", rotate.contains("} else {\n            handleRotate("))
        assertEquals("開始旋轉只有一個入口", 1, rotate.split("handleRotate(").size - 1)
        assertFalse("不能再整批照轉", rotate.contains("handleRotate(paths, degrees)"))
        assertFalse("不能再有「問完第一顆磁碟就直接開始」那一支", rotate.contains("handleSAFDialog("))
    }

    /**
     * azu27 第十輪（Codex 抽查 A3）換掉，比原本嚴。原本逐行釘 azuAskWriteFirst 的寫法，其中「查不出來就當成不用問、照樣開始」
     * （例外 → emptyList() → callback(true)）正是這一輪要修的。現在整個順序在 AzuWriteAsk.flow：這裡拿假的系統真的跑一遍
     * （查詢在背景、三筆一次問完、沒給就一張都不動而且要說一聲），再釘住畫面那邊把真的系統接上去的那幾行。
     * 其餘情境（查不到、查詢失敗、OTG 混選…）在 AzuWriteAskRound10Test。
     */
    @Test
    fun realCode_askWriteFirst_asksOnceForTheWholeBatch_andReportsARefusal() {
        val paths = listOf("$dir/001.jpg", "$dir/002.jpg", "$dir/003.jpg")
        fun run(answer: Boolean): Pair<List<String>, AzuWriteAsk.Outcome> {
            val log = ArrayList<String>()
            var where = "main"
            val results = ArrayList<AzuWriteAsk.Outcome>()
            val io = AzuWriteAsk.Io<String>(
                rootOf = { null },
                askRoot = { _, a -> a(true) },
                sdk = 34,
                allFiles = { false },
                look = { ps ->
                    log.add("look@$where")
                    ps.map { AzuWriteAsk.Photo(it, "images/" + it.substringAfterLast('/')) }
                },
                askWrite = { uris, a ->
                    log.add("write:" + uris.joinToString(",") + "@$where")
                    a(answer)
                },
                background = { block ->
                    where = "background"
                    block()
                    where = "main"
                },
                main = { block ->
                    val was = where
                    where = "main"
                    block()
                    where = was
                },
            )
            AzuWriteAsk.flow(paths, io) { results.add(it) }
            return log to results.single()
        }
        val (log, yes) = run(true)
        assertEquals("查媒體庫在背景做；三筆一次問完（一個請求）", listOf("look@background", "write:images/001.jpg,images/002.jpg,images/003.jpg@main"), log)
        assertEquals("允許了：三張都動手", paths, yes.go)
        val (_, no) = run(false)
        assertEquals("沒給：一張都不動", emptyList<String>(), no.go)
        assertEquals("沒給：要說一聲", AzuWriteAsk.Say.DENIED, AzuWriteAsk.sayOf(no))

        val act = code("extensions/Activity.kt")
        val ask = act.substringAfter("fun BaseSimpleActivity.azuAskWriteFirst(").substringBefore("\n/**")
        assertTrue("真的查詢接上去", ask.contains("look = { AzuWriteAsk.look(this, it) },"))
        assertTrue("查詢丟到背景", ask.contains("background = { block -> ensureBackgroundThread { block() } },"))
        assertTrue("一次問完（一個請求）", ask.contains("askWrite = { uris, answer -> updateSDK30Uris(uris) { answer(it) } },"))
        assertEquals(1, ask.split("updateSDK30Uris(").size - 1)
        assertFalse("不能自己回答（查不出來就當成可以開始）", ask.contains("callback("))
        val done = act.substringAfter("private fun BaseSimpleActivity.azuWriteAskDone(").substringBefore("\n/**")
        assertTrue("沒給：說一聲", done.contains("AzuWriteAsk.Say.DENIED -> toast(R.string.azu_write_ask_denied, android.widget.Toast.LENGTH_LONG)"))
        assertTrue("回報可以動手的那幾張（沒給就是空的）", done.trimEnd().endsWith("    callback(o.go)\n}"))
        for (lang in listOf("values", "values-zh-rTW")) {
            assertTrue("$lang 要有沒拿到授權的提示", strings(lang).contains("<string name=\"azu_write_ask_denied\">"))
        }
    }

    @Test
    fun realCode_look_queriesInBatches_notOncePerPhoto() {
        val ask = code("azu/AzuWriteAsk.kt")
        val look = ask.substringAfter("fun look(context: Context, paths: List<String>)").substringBefore("\n    private fun ")
        assertTrue("媒體庫一批查很多個路徑", look.contains("for (chunk in paths.distinct().chunked(CHUNK)) {"))
        assertTrue(look.contains("IN (\${chunk.joinToString(\",\") { \"?\" }})"))
        assertEquals("查媒體庫只有這一處（在分批的迴圈裡），不是每張查一次", 1, look.split("contentResolver.query(").size - 1)
        assertTrue(look.indexOf("contentResolver.query(") < look.indexOf("return paths.map { path ->"))
        assertTrue("資料夾授權一個資料夾查一次", look.contains("folders.getOrPut(path.getParentPath()) {"))
        assertTrue("只認路徑完全一樣、只有一筆的", look.contains("val found = unique(rows)"))
        assertTrue("照媒體庫記的種類組網址，不看副檔名", ask.contains("private fun itemUri(row: Row): Uri? = when (collectionOf(row.mediaType)) {"))
        assertTrue(AzuWriteAsk.CHUNK in 1..999)
    }

    @Test
    fun realCode_backupTellsWhetherItIsNew_andDropFreshChecksTheWholePhoto() {
        val orig = code("azu/AzuOriginals.kt")
        val backup = orig.substringAfter("fun backupOrWhy(").substringBefore("\n    /**")
        assertEquals("只有一個地方記「這次新建的」", 1, backup.split("madeFresh(").size - 1)
        assertTrue(
            "本來就有的不算新建，而且這次操作要靠著它動手了：建它的那次操作不能再撤",
            backup.contains("if (has(context, path)) {\n            // azu27 第九輪：本來就有原圖，這次操作要靠著它動手了：建它的那次操作不能再把它撤掉（見 noLongerFresh）\n            noLongerFresh(key(path))\n            return Backup.DONE\n        }"),
        )
        assertTrue("兩筆紀錄都寫成了才算", backup.indexOf("if (!ok) {") in 0 until backup.indexOf("madeFresh("))
        assertTrue(backup.trimEnd().endsWith("changed()\n        madeFresh(key(path), fresh)\n        Backup.DONE\n    }"))
        // App 把內容寫進去了、備份拿掉了：都不再是「新建、沒人用過」
        val noted = orig.substringAfter("fun noteWritten(context: Context, path: String").substringBefore("\n    /**")
        assertTrue(noted.indexOf("noLongerFresh(key(path))") in 0 until noted.indexOf("prefs(context).getString("))
        assertTrue(orig.substringAfter("fun forget(context: Context, path: String)").substringBefore("\n    /**").contains("val k = key(path)\n        noLongerFresh(k)"))
        val drop = orig.substringAfter("fun dropFresh(context: Context, path: String, fresh: Fresh?)").substringBefore("\n    /**")
        assertTrue("照片整份讀過算雜湊", drop.contains("current = { hashOf(File(path)) }"))
        assertTrue("備份、日期、身分紀錄、編輯過的紀錄一起拿掉", drop.contains("drop = { forget(context, path) }"))
    }

    @Test
    fun realCode_rotate_takesTheNewBackupBackOnEveryWayItCanFail() {
        val act = code("extensions/Activity.kt")
        val rotate = act.substringAfter("fun BaseSimpleActivity.saveRotatedImageToFile(").substringBefore("\nfun ")
        assertTrue(rotate.contains("AzuOriginals.backupOrWhy(this, newPath, fresh = freshBackup)"))
        assertEquals("旋轉：沒存成、記憶體不足、其他例外三個出口都撤", 3, rotate.split("AzuOriginals.dropFresh(this, newPath, freshBackup)").size - 1)
        val failed = rotate.substringAfter("if (result != AzuSafeWrite.Result.OK) {").substringBefore("onFailure()")
        assertTrue(failed.contains("AzuOriginals.dropFresh(this, newPath, freshBackup)"))
        assertTrue("存成功的那條路不能撤", !rotate.substringAfter("org.fossify.commons.helpers.AzuTakenKeep.commit(newPath, takenOp)").substringBefore("} catch (e: OutOfMemoryError) {").contains("dropFresh"))
    }

    @Test
    fun realCode_resize_takesTheNewBackupBackWhenItFails() {
        val act = code("extensions/Activity.kt")
        val resize = act.substringAfter("fun BaseSimpleActivity.resizeImage(").substringBefore("\nfun ")
        assertTrue(resize.contains("AzuOriginals.backupOrWhy(this, newPath, fresh = freshBackup)"))
        val done = resize.substringAfter("val done: (Boolean) -> Unit = { ok ->").substringBefore("callback(ok)")
        // 只在沒縮成的時候撤、只有這一處（放在 if 前面：else 區塊那幾行的原文被 AzuDateTakenFlowsTest 釘住，不能插在裡面）
        assertTrue("縮小：沒縮成才撤", done.contains("\n        if (!ok) AzuOriginals.dropFresh(this, newPath, freshBackup)\n"))
        assertEquals("縮小：撤回只有沒縮成那一處", 1, Regex("dropFresh").findAll(done).count())
    }

    @Test
    fun realCode_editor_takesTheNewBackupBackOnEveryWayItCanFail() {
        val edit = code("activities/EditActivity.kt")
        val save = edit.substringAfter("private fun saveBitmapToPath(").substringBefore("\n    private fun ")
        assertTrue(save.contains("AzuOriginals.backupOrWhy(this, path, fresh = freshBackup)"))
        assertTrue(save.contains("freshBackup = freshBackup,"))
        assertEquals("編輯器：兩個例外出口都撤", 2, save.split("AzuOriginals.dropFresh(this, path, freshBackup)").size - 1)
        val saveFailed = edit.substringAfter("private fun azuSaveFailed(file: File, job: AzuSaveJob, message: String?) {").substringBefore("\n    }")
        assertTrue("編輯器：沒存成的出口都經過這裡", saveFailed.contains("AzuOriginals.dropFresh(this, file.absolutePath, job.freshBackup)"))
    }

    @Test
    fun realCode_saveAs_doesNotInventAMediaRowForAFileThatIsNotThere() {
        val act = code("extensions/Activity.kt")
        val fn = act.substringAfter("fun BaseSimpleActivity.ensureWritablePath(").substringBefore("\nfun ")
        assertFalse(
            "getFileUrisFromFileDirItems 查不到時會拿編號 0 組一個網址出來（系統確認框問的就是它）：不能再用",
            fn.contains("getFileUrisFromFileDirItems"),
        )
        assertFalse(fn.contains("assembleContentUri"))
        assertTrue("先看目標在不在", fn.contains("val exists = getDoesFilePathExist(targetPath)"))
        assertTrue("不在就不查、不問", fn.contains("val found = if (exists) AzuWriteAsk.look(this, listOf(targetPath)).firstOrNull()?.uri else null"))
        assertTrue(fn.contains("val ask = AzuWriteAsk.beforeSaveTo(android.os.Build.VERSION.SDK_INT, isExternalStorageManager(), exists, found)"))
        assertTrue("沒有要問的直接往下走", fn.contains("if (ask.isEmpty()) {\n                proceedAfterGrants()"))
        assertTrue("要問的只送查到的那一筆", fn.contains("updateSDK30Uris(ask) { success ->\n                    if (success) proceedAfterGrants() else onCancel?.invoke()"))
        assertEquals(1, fn.split("updateSDK30Uris(").size - 1)
    }
}
