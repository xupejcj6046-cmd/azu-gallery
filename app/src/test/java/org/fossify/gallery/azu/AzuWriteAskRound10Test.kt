package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * azu27 第十輪（Codex 抽查 A3）：多選旋轉查不到授權對象，還是直接開始。
 *
 * 情境（Android 11 以上、沒有「所有檔案」權限）：媒體庫查詢失敗、同一個路徑查到不只一筆、找不到可用的網址，
 * 或 OTG 和一般照片混選。原本：查不到的當成不用問、照樣動手；選到的照片裡有 OTG 的，問完第一張那一顆的資料夾授權就直接開始。
 * 現在：每一張分成已可寫／需要授權／無法確認；無法確認的動手前略過並回報；要資料夾授權的磁碟一顆一顆問完，其餘照片照樣檢查。
 *
 * 整個順序在 [AzuWriteAsk.flow]，這裡拿假的系統（[World]）照情境真的跑一遍：誰被問了什麼、照什麼順序、在背景還是主執行緒、
 * 最後交回哪幾張。畫面那邊只剩把真的系統接上去的幾行，讀原始碼釘住（這個專案的單元測試沒有 Android 環境）。
 * 一項測試只看一件事（故意改壞時才看得出是哪一個判斷沒有測試顧著）。
 */
class AzuWriteAskRound10Test {
    private val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private fun code(rel: String) = File(root, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n")

    private fun strings(lang: String) = File(root, "res/$lang/azu_strings.xml").readText()

    private val inner = "/storage/emulated/0/DCIM/azu27g_r10"
    private val sd = "/storage/4A35-0A00/Pictures/azu27g_r10"
    private val otg = "/storage/1234-ABCD/DCIM/azu27g_r10"
    private val me = "com.azucat.gallery.debug"

    private val sdRoot = AzuWriteAsk.ROOT_SD
    private val otgRoot = AzuWriteAsk.ROOT_OTG

    private fun uriOf(path: String) = "images/" + path.substringAfterLast('/')

    /** 別的 App 建的、媒體庫查得到：可以跟系統要寫入授權 */
    private fun others(path: String) = AzuWriteAsk.Photo(path, uriOf(path))

    /** 這個 App 自己建的 */
    private fun mine(path: String) = AzuWriteAsk.Photo(path, uriOf(path), mine = true)

    /** 這次開機已經允許過 */
    private fun allowed(path: String) = AzuWriteAsk.Photo(path, uriOf(path), granted = true)

    /** 所在資料夾給過資料夾授權 */
    private fun viaFolder(path: String) = AzuWriteAsk.Photo<String>(path, null, folderWay = true)

    /** 媒體庫查不到，照路徑探過寫得進去（App 自己的資料夾、回收桶） */
    private fun probedWritable(path: String) = AzuWriteAsk.Photo<String>(path, null, writable = true)

    /** 媒體庫查不到，也寫不進去 */
    private fun unknown(path: String) = AzuWriteAsk.Photo<String>(path, null)

    /**
     * 照 [AzuWriteAsk.look] 的做法，從媒體庫查到的列組出一張照片的狀況：只認只有一筆的、照媒體庫記的種類組網址、
     * 沒有東西可以問又不是已經知道可寫的才看探到的結果（look 本身要碰系統，它那幾行另外讀原始碼釘住）
     */
    private fun looked(path: String, rows: List<Pair<String, AzuWriteAsk.Row>>, canWrite: Boolean = false): AzuWriteAsk.Photo<String> {
        val row = AzuWriteAsk.unique(rows)[path]
        val uri = row?.let { r -> AzuWriteAsk.collectionOf(r.mediaType)?.let { c -> "$c/${r.id}" } }
        val mine = row?.owner == me
        val writable = AzuWriteAsk.needsProbe(uri != null, mine, granted = false, folderWay = false) && canWrite
        return AzuWriteAsk.Photo(path, uri, mine = mine, writable = writable)
    }

    /**
     * 假的系統：照情境回答，記下誰被問了什麼（[log]）、每一步當時在背景還是主執行緒（[places]）。
     * [roots]：路徑 → 在哪一顆要資料夾授權的磁碟上；[rootAnswers]：哪一顆會不會給（沒列＝給）；
     * [photos]：媒體庫查得到狀況的照片（沒列的＝查不到、也寫不進去）；[lookFails]：查的時候丟例外；[writeAnswer]：系統寫入授權給不給
     */
    private class World(
        val sdk: Int = 34,
        val allFiles: Boolean = false,
        val roots: Map<String, String> = emptyMap(),
        val rootAnswers: Map<String, Boolean> = emptyMap(),
        photos: List<AzuWriteAsk.Photo<String>> = emptyList(),
        val lookFails: Boolean = false,
        val writeAnswer: Boolean = true,
    ) {
        private val known = photos.associateBy { it.path }
        val log = ArrayList<String>()
        val places = ArrayList<String>()
        private var where = "main"
        private val outcomes = ArrayList<AzuWriteAsk.Outcome>()

        private fun <T> inside(place: String, block: () -> T): T {
            val was = where
            where = place
            try {
                return block()
            } finally {
                where = was
            }
        }

        private fun io() = AzuWriteAsk.Io<String>(
            rootOf = { roots[it] },
            askRoot = { sample, answer ->
                log.add("root:${roots[sample]}:$sample")
                places.add("root@$where")
                answer(rootAnswers[roots[sample]] ?: true)
            },
            sdk = sdk,
            allFiles = { allFiles },
            look = { paths ->
                log.add("look:${paths.size}")
                places.add("look@$where")
                if (lookFails) throw IllegalStateException("媒體庫沒有回應")
                paths.map { known[it] ?: AzuWriteAsk.Photo<String>(it, null) }
            },
            askWrite = { uris, answer ->
                log.add("write:${uris.joinToString(",")}")
                places.add("write@$where")
                answer(writeAnswer)
            },
            background = { block -> inside("background") { block() } },
            main = { block -> inside("main") { block() } },
        )

        fun run(paths: List<String>): AzuWriteAsk.Outcome {
            AzuWriteAsk.flow(paths, io()) {
                outcomes.add(it)
                log.add("done")
                places.add("done@$where")
            }
            assertEquals("結果只會交回一次", 1, outcomes.size)
            return outcomes.single()
        }
    }

    // ---------------------------------------------------------------- Codex 的情境：照情境跑整個流程

    @Test
    fun theCaseFromCodex_otgAndOrdinaryPhotosTogether_theOrdinaryOnesAreCheckedToo() {
        val o = "$otg/o1.jpg"
        val a = "$inner/a.jpg"
        val m = "$inner/mine.jpg"
        val w = World(sdk = 34, roots = mapOf(o to otgRoot), photos = listOf(others(o), others(a), mine(m)))
        val out = w.run(listOf(o, a, m))
        assertEquals(
            "OTG 的資料夾授權問完之後，其餘照片也要查，要問的一次問完（原本問完 OTG 就直接開始，後面兩步整個跳過）",
            listOf("root:otg:$o", "look:3", "write:images/o1.jpg,images/a.jpg", "done"),
            w.log,
        )
        assertEquals(listOf(o, a, m), out.go)
    }

    @Test
    fun theCaseFromCodex_otgAndOrdinaryPhotosTogether_theSystemRequestRefused_touchesNothing() {
        val o = "$otg/o1.jpg"
        val a = "$inner/a.jpg"
        val w = World(sdk = 34, roots = mapOf(o to otgRoot), photos = listOf(others(o), others(a)), writeAnswer = false)
        val out = w.run(listOf(o, a))
        assertEquals("OTG 授權拿到了，但其餘照片的寫入授權沒給：一張都不動（原本照樣開始）", emptyList<String>(), out.go)
    }

    @Test
    fun theCaseFromCodex_theMediaQueryFails_nothingIsTouched() {
        val paths = listOf("$inner/a.jpg", "$inner/b.jpg", "$inner/c.png")
        val out = World(sdk = 34, lookFails = true).run(paths)
        assertEquals("整個查不出來：一張都不動（原本當成不用問，三張照樣開始）", emptyList<String>(), out.go)
    }

    @Test
    fun theCaseFromCodex_theMediaQueryFails_everyPhotoIsReportedAsSkipped() {
        val paths = listOf("$inner/a.jpg", "$inner/b.jpg", "$inner/c.png")
        val w = World(sdk = 34, lookFails = true)
        val out = w.run(paths)
        assertEquals("每一張都要回報成無法確認", paths, out.skipped)
        assertFalse("不是使用者拒絕", out.denied)
        assertEquals("沒有東西可以問：不跳系統確認框", listOf("look:3", "done"), w.log)
    }

    @Test
    fun theCaseFromCodex_aPhotoTheMediaLibraryCannotFind_isSkipped_theRestGoOn() {
        val a = "$inner/a.jpg"
        val gone = "$inner/gone.jpg"
        val m = "$inner/mine.jpg"
        val w = World(sdk = 34, photos = listOf(others(a), mine(m)))
        val out = w.run(listOf(a, gone, m))
        assertEquals("查不到、又寫不進去的那一張不動（原本照樣開始，輪到它才寫不進去）；其餘照做", listOf(a, m), out.go)
        assertEquals("略過的要回報", listOf(gone), out.skipped)
        assertEquals("只問查得到的那一筆", listOf("look:3", "write:images/a.jpg", "done"), w.log)
    }

    @Test
    fun theCaseFromCodex_moreThanOneRowForTheSamePath_cannotBeAsked_soItIsSkipped() {
        val twice = "$inner/twice.jpg"
        val ok = "$inner/ok.jpg"
        val rows = listOf(
            twice to AzuWriteAsk.Row(11, 1, "com.other"), twice to AzuWriteAsk.Row(12, 1, "com.other"),
            ok to AzuWriteAsk.Row(14, 1, "com.other"),
        )
        val w = World(sdk = 34, photos = listOf(twice, ok).map { looked(it, rows) })
        val out = w.run(listOf(twice, ok))
        assertEquals("同一個路徑查到兩筆：分不出哪一筆才是這個檔，沒有東西可以問 → 略過", listOf(twice), out.skipped)
        assertEquals(listOf(ok), out.go)
        assertEquals(listOf("look:2", "write:IMAGES/14", "done"), w.log)
    }

    @Test
    fun theCaseFromCodex_aRowThatIsNotAPictureVideoOrMusic_hasNoUsableAddress_soItIsSkipped() {
        val doc = "$inner/notmedia.jpg"
        val ownDoc = "$inner/own.jpg"
        val rows = listOf(doc to AzuWriteAsk.Row(13, 0, "com.other"), ownDoc to AzuWriteAsk.Row(15, 0, me))
        val w = World(sdk = 34, photos = listOf(doc, ownDoc).map { looked(it, rows) })
        val out = w.run(listOf(doc, ownDoc))
        assertEquals("媒體庫沒把它當成圖片／影片／音樂：系統不收它的寫入請求，又不是自己的 → 略過", listOf(doc), out.skipped)
        assertEquals("自己建的不管哪一種都寫得進去", listOf(ownDoc), out.go)
        assertEquals("沒有東西可以問", listOf("look:2", "done"), w.log)
    }

    @Test
    fun aPhotoWithoutARow_thatCanBeWrittenByPath_goesAhead() {
        val bin = "/data/user/0/$me/files/recycle_bin$inner/t.jpg"
        val w = World(sdk = 34, photos = listOf(looked(bin, emptyList(), canWrite = true)))
        val out = w.run(listOf(bin))
        assertEquals("回收桶、App 自己資料夾裡的檔不在媒體庫，照路徑就寫得進去：照做，不算無法確認", listOf(bin), out.go)
        assertEquals(emptyList<String>(), out.skipped)
    }

    // ---------------------------------------------------------------- 要資料夾授權的磁碟

    @Test
    fun aRefusedFolderPermission_stopsEverything_beforeAnythingIsLookedUp() {
        val o = "$otg/o1.jpg"
        val a = "$inner/a.jpg"
        val w = World(sdk = 34, roots = mapOf(o to otgRoot), rootAnswers = mapOf(otgRoot to false), photos = listOf(others(o), others(a)))
        val out = w.run(listOf(a, o))
        assertEquals(emptyList<String>(), out.go)
        assertEquals("資料夾授權沒給：後面什麼都不查、不問", listOf("root:otg:$o", "done"), w.log)
    }

    @Test
    fun aRefusedFolderPermission_isNotReportedAsADenial_orAsSkipped() {
        val o = "$otg/o1.jpg"
        val out = World(sdk = 34, roots = mapOf(o to otgRoot), rootAnswers = mapOf(otgRoot to false)).run(listOf(o))
        assertEquals(
            "使用者自己在資料夾選擇畫面按了取消：不另外提示（跟原本一樣）",
            listOf(false, emptyList<String>(), AzuWriteAsk.Say.NOTHING),
            listOf(out.denied, out.skipped, AzuWriteAsk.sayOf(out)),
        )
    }

    private val s1 = "$sd/s1.jpg"
    private val s2 = "$sd/s2.jpg"
    private val o1 = "$otg/o1.jpg"
    private val o2 = "$otg/o2.jpg"
    private val twoDrives = mapOf(s1 to sdRoot, s2 to sdRoot, o1 to otgRoot, o2 to otgRoot)

    @Test
    fun sdCardAndOtgTogether_onAndroid9_eachDriveIsAsked_oneAfterTheOther() {
        val paths = listOf("$inner/a.jpg", s1, o1, s2, o2)
        val w = World(sdk = 28, roots = twoDrives)
        val out = w.run(paths)
        assertEquals(
            "記憶卡、OTG 各問一次（原本只問第一張那一顆，另一顆沒問就開始）",
            listOf("root:sd:$s1", "root:otg:$o1", "done"),
            w.log,
        )
        assertEquals(paths, out.go)
    }

    @Test
    fun sdCardAndOtgTogether_theSecondDriveRefused_nothingStarts() {
        val w = World(sdk = 28, roots = twoDrives, rootAnswers = mapOf(otgRoot to false))
        val out = w.run(listOf(s1, o1, s2, o2))
        assertEquals("第二顆沒給：整批不做", emptyList<String>(), out.go)
        assertEquals(listOf("root:sd:$s1", "root:otg:$o1", "done"), w.log)
    }

    @Test
    fun sdCardAndOtgTogether_theFirstDriveRefused_theSecondIsNotEvenAsked() {
        val w = World(sdk = 28, roots = twoDrives, rootAnswers = mapOf(sdRoot to false))
        val out = w.run(listOf(s1, o1, s2, o2))
        assertEquals(emptyList<String>(), out.go)
        assertEquals("第一顆就沒給：不用再問第二顆", listOf("root:sd:$s1", "done"), w.log)
    }

    // ---------------------------------------------------------------- 哪些情況不用查

    @Test
    fun android10AndBelow_goStraightAhead_withoutLookingAnythingUp() {
        val paths = listOf("$inner/a.jpg", "$inner/b.jpg")
        for (sdk in listOf(26, 28, 29)) {
            val w = World(sdk = sdk)
            val out = w.run(paths)
            assertEquals("sdk $sdk：照路徑就寫得進去", paths, out.go)
            assertEquals("sdk $sdk：不查媒體庫、不問系統", listOf("done"), w.log)
        }
    }

    @Test
    fun allFilesAccess_goesStraightAhead_withoutLookingAnythingUp() {
        val paths = listOf("$inner/a.jpg", "$inner/b.jpg")
        val w = World(sdk = 34, allFiles = true)
        val out = w.run(paths)
        assertEquals("有「所有檔案」權限照路徑就寫得進去", paths, out.go)
        assertEquals("不查媒體庫、不問系統", listOf("done"), w.log)
    }

    @Test
    fun android11_isTheFirstVersionThatLooks() {
        val a = "$inner/a.jpg"
        val w = World(sdk = AzuWriteAsk.SCOPED_SDK, photos = listOf(others(a)))
        w.run(listOf(a))
        assertEquals(listOf("look:1", "write:images/a.jpg", "done"), w.log)
    }

    // ---------------------------------------------------------------- 系統寫入授權

    @Test
    fun theSystemRequestIsRefused_nothingIsTouched_evenPhotosThatNeededNoAsking() {
        val a = "$inner/a.jpg"
        val m = "$inner/mine.jpg"
        val out = World(sdk = 34, photos = listOf(others(a), mine(m)), writeAnswer = false).run(listOf(a, m))
        assertEquals("不給就整批不做（跟第九輪一樣），自己建的那一張也不動", emptyList<String>(), out.go)
    }

    @Test
    fun theSystemRequestIsRefused_isReportedAsADenial_notAsSkipped() {
        val a = "$inner/a.jpg"
        val gone = "$inner/gone.jpg"
        val out = World(sdk = 34, photos = listOf(others(a)), writeAnswer = false).run(listOf(a, gone))
        assertEquals(
            "整批都沒做：只說沒拿到授權，不另外說略過了哪幾張",
            listOf(true, emptyList<String>(), AzuWriteAsk.Say.DENIED),
            listOf(out.denied, out.skipped, AzuWriteAsk.sayOf(out)),
        )
    }

    @Test
    fun nothingNeedsAsking_noSystemDialogAtAll() {
        val a = "$inner/mine.jpg"
        val b = "$inner/allowed.jpg"
        val c = "$inner/folder.jpg"
        val d = "/data/user/0/$me/files/recycle_bin$inner/t.jpg"
        val w = World(sdk = 34, photos = listOf(mine(a), allowed(b), viaFolder(c), probedWritable(d)))
        val out = w.run(listOf(a, b, c, d))
        assertEquals("都寫得進去：不跳系統確認框", listOf("look:4", "done"), w.log)
        assertEquals(listOf(a, b, c, d), out.go)
    }

    @Test
    fun theOrderOfTheSelectionIsKept_inWhatGoesAndInWhatIsSkipped() {
        val names = listOf("g1.jpg", "u1.jpg", "g2.jpg", "u2.jpg", "g3.jpg", "g4.jpg")
        val paths = names.map { "$inner/$it" }
        val photos = listOf(mine(paths[0]), others(paths[2]), allowed(paths[4]), others(paths[5]))
        val out = World(sdk = 34, photos = photos).run(paths)
        assertEquals(listOf(paths[0], paths[2], paths[4], paths[5]), out.go)
        assertEquals(listOf(paths[1], paths[3]), out.skipped)
    }

    // ---------------------------------------------------------------- 在哪個執行緒做

    @Test
    fun theLookRunsInTheBackground() {
        val a = "$inner/a.jpg"
        val w = World(sdk = 34, photos = listOf(others(a)))
        w.run(listOf(a))
        assertEquals("查媒體庫、查授權要在背景做（多選可能上千張）", listOf("look@background"), w.places.filter { it.startsWith("look") })
    }

    @Test
    fun theAskingAndTheResult_areBackOnTheMainThread() {
        val o = "$otg/o1.jpg"
        val a = "$inner/a.jpg"
        val w = World(sdk = 34, roots = mapOf(o to otgRoot), photos = listOf(others(o), others(a)))
        w.run(listOf(o, a))
        assertEquals(
            "問資料夾授權、送系統確認框、交回結果都要在主執行緒",
            listOf("root@main", "write@main", "done@main"),
            w.places.filter { !it.startsWith("look") },
        )
    }

    // ---------------------------------------------------------------- 回答晚一點才來

    @Test
    fun answersThatComeLater_theSecondDriveIsAskedOnlyAfterTheFirstSaidYes() {
        val rootAnswers = ArrayList<(Boolean) -> Unit>()
        val outcomes = ArrayList<AzuWriteAsk.Outcome>()
        val io = AzuWriteAsk.Io<String>(
            rootOf = { twoDrives[it] },
            askRoot = { _, answer -> rootAnswers.add(answer) },
            sdk = 28,
            allFiles = { false },
            look = { throw AssertionError("Android 9 不查媒體庫") },
            askWrite = { _, _ -> throw AssertionError("Android 9 不問系統寫入授權") },
            background = { it() },
            main = { it() },
        )
        AzuWriteAsk.flow(listOf(s1, o1), io) { outcomes.add(it) }
        assertEquals("第一顆還沒回答：第二顆還沒問，也還沒有結果", listOf(1, 0), listOf(rootAnswers.size, outcomes.size))
        rootAnswers[0](true)
        assertEquals("第一顆給了：問第二顆，還沒有結果", listOf(2, 0), listOf(rootAnswers.size, outcomes.size))
        rootAnswers[1](true)
        assertEquals("兩顆都給了才交回", listOf(listOf(s1, o1)), outcomes.map { it.go })
    }

    @Test
    fun answersThatComeLater_nothingIsHandedOverBeforeTheSystemAnswers() {
        val o = "$otg/o1.jpg"
        val a = "$inner/a.jpg"
        val rootAnswers = ArrayList<(Boolean) -> Unit>()
        val writeAnswers = ArrayList<(Boolean) -> Unit>()
        val outcomes = ArrayList<AzuWriteAsk.Outcome>()
        var looks = 0
        val io = AzuWriteAsk.Io<String>(
            rootOf = { if (it == o) otgRoot else null },
            askRoot = { _, answer -> rootAnswers.add(answer) },
            sdk = 34,
            allFiles = { false },
            look = { paths ->
                looks++
                paths.map { others(it) }
            },
            askWrite = { _, answer -> writeAnswers.add(answer) },
            background = { it() },
            main = { it() },
        )
        AzuWriteAsk.flow(listOf(o, a), io) { outcomes.add(it) }
        assertEquals("資料夾授權還沒回答：還沒查、還沒問系統、沒有結果", listOf(0, 0, 0), listOf(looks, writeAnswers.size, outcomes.size))
        rootAnswers.single()(true)
        assertEquals("資料夾授權給了：查了、問了系統，還沒有結果", listOf(1, 1, 0), listOf(looks, writeAnswers.size, outcomes.size))
        writeAnswers.single()(true)
        assertEquals("系統也給了才交回", listOf(listOf(o, a)), outcomes.map { it.go })
    }

    // ---------------------------------------------------------------- 一張照片是哪一種

    @Test
    fun stateOf_anotherAppsPhotoTheLibraryKnows_needsAsking() {
        assertEquals(AzuWriteAsk.State.ASK, AzuWriteAsk.stateOf(others("$inner/a.jpg")))
    }

    @Test
    fun stateOf_myOwnPhoto_isReady_evenThoughItCouldBeAsked() {
        assertEquals("自己建的照路徑就寫得進去，不用問", AzuWriteAsk.State.READY, AzuWriteAsk.stateOf(mine("$inner/a.jpg")))
    }

    @Test
    fun stateOf_aPhotoAlreadyAllowedThisBoot_isReady() {
        assertEquals("這次開機問過、允許了：不再問", AzuWriteAsk.State.READY, AzuWriteAsk.stateOf(allowed("$inner/a.jpg")))
    }

    @Test
    fun stateOf_aPhotoInAFolderWithFolderPermission_isReady_withOrWithoutARow() {
        assertEquals(
            "有資料夾授權可走：不問，查不到那一筆也一樣",
            listOf(AzuWriteAsk.State.READY, AzuWriteAsk.State.READY),
            listOf(
                AzuWriteAsk.stateOf(viaFolder("$inner/a.jpg")),
                AzuWriteAsk.stateOf(AzuWriteAsk.Photo("$inner/a.jpg", "images/a.jpg", folderWay = true)),
            ),
        )
    }

    @Test
    fun stateOf_noRow_butWritableByPath_isReady() {
        assertEquals(AzuWriteAsk.State.READY, AzuWriteAsk.stateOf(probedWritable("$inner/a.jpg")))
    }

    @Test
    fun stateOf_noRow_andNotWritable_isUnsure() {
        assertEquals("沒有東西可以問、現在又寫不進去：無法確認（原本當成不用問）", AzuWriteAsk.State.UNSURE, AzuWriteAsk.stateOf(unknown("$inner/a.jpg")))
    }

    @Test
    fun stateOf_aRowThatCanBeAsked_isAlwaysAsked_whateverTheProbeSaid() {
        assertEquals(
            "有東西可以問的一律問（跟第九輪一樣），不看探到的結果",
            AzuWriteAsk.State.ASK,
            AzuWriteAsk.stateOf(AzuWriteAsk.Photo("$inner/a.jpg", "images/a.jpg", writable = true)),
        )
    }

    @Test
    fun needsProbe_onlyWhenThereIsNothingToAsk_andNothingSaysItIsWritable() {
        assertTrue("查不到、也不知道可不可以寫：探一次", AzuWriteAsk.needsProbe(hasUri = false, mine = false, granted = false, folderWay = false))
        val wrong = ArrayList<String>()
        if (AzuWriteAsk.needsProbe(hasUri = true, mine = false, granted = false, folderWay = false)) wrong.add("有東西可以問的不用探")
        if (AzuWriteAsk.needsProbe(hasUri = false, mine = true, granted = false, folderWay = false)) wrong.add("自己建的不用探")
        if (AzuWriteAsk.needsProbe(hasUri = false, mine = false, granted = true, folderWay = false)) wrong.add("已經允許過的不用探")
        if (AzuWriteAsk.needsProbe(hasUri = false, mine = false, granted = false, folderWay = true)) wrong.add("有資料夾授權可走的不用探")
        assertEquals(emptyList<String>(), wrong)
    }

    // ---------------------------------------------------------------- 動手之前的打算

    private val mixed = listOf(
        others("$inner/other.jpg"), mine("$inner/mine.jpg"), unknown("$inner/gone.jpg"), allowed("$inner/allowed.jpg"),
        viaFolder("$inner/folder.jpg"), probedWritable("$inner/bin.jpg"), others("$inner/other2.png"), unknown("$inner/gone2.jpg"),
    )

    @Test
    fun plan_readyPhotosGo_withoutBeingAsked() {
        val ready = listOf(mine("$inner/mine.jpg"), allowed("$inner/allowed.jpg"), viaFolder("$inner/folder.jpg"), probedWritable("$inner/bin.jpg"))
        val p = AzuWriteAsk.plan(34, false, ready)
        assertEquals(ready.map { it.path }, p.go)
        assertEquals(emptyList<String>(), p.ask)
    }

    @Test
    fun plan_photosThatNeedAsking_areAsked() {
        val p = AzuWriteAsk.plan(34, false, mixed)
        assertEquals(listOf("images/other.jpg", "images/other2.png"), p.ask)
    }

    @Test
    fun plan_photosThatNeedAsking_goOnceThePermissionIsThere() {
        val p = AzuWriteAsk.plan(34, false, listOf(others("$inner/other.jpg"), others("$inner/other2.png")))
        assertEquals("問到了就可以動手：要在可以動手的那一邊", listOf("$inner/other.jpg", "$inner/other2.png"), p.go)
    }

    @Test
    fun plan_unsurePhotos_areSetAside_notStarted() {
        val p = AzuWriteAsk.plan(34, false, mixed)
        assertFalse("無法確認的不能在可以動手的那一邊（原本照樣開始）", p.go.any { it.endsWith("gone.jpg") || it.endsWith("gone2.jpg") })
    }

    @Test
    fun plan_unsurePhotos_areListed_soTheUserCanBeTold() {
        val p = AzuWriteAsk.plan(34, false, mixed)
        assertEquals("略過的要列出來（不能悄悄不做）", listOf("$inner/gone.jpg", "$inner/gone2.jpg"), p.unsure)
    }

    @Test
    fun plan_everyPhotoIsOnExactlyOneSide_inTheOriginalOrder() {
        val p = AzuWriteAsk.plan(34, false, mixed)
        assertEquals(mixed.map { it.path }.filter { it !in p.unsure }, p.go)
        assertEquals(mixed.map { it.path }.sorted(), (p.go + p.unsure).sorted())
    }

    @Test
    fun plan_theSameRowIsAskedOnlyOnce() {
        val p = AzuWriteAsk.plan(34, false, listOf(others("$inner/a.jpg"), others("$inner/b.jpg"), others("$inner/a.jpg")))
        assertEquals(listOf("images/a.jpg", "images/b.jpg"), p.ask)
    }

    @Test
    fun plan_android10AndBelow_everythingGoes_nothingIsAskedOrSetAside() {
        for (sdk in listOf(26, 28, 29)) {
            val p = AzuWriteAsk.plan(sdk, false, mixed)
            assertEquals("sdk $sdk", listOf(emptyList<String>(), mixed.map { it.path }, emptyList<String>()), listOf(p.ask, p.go, p.unsure))
        }
    }

    @Test
    fun plan_android11_isTheFirstVersionThatSorts() {
        val p = AzuWriteAsk.plan(AzuWriteAsk.SCOPED_SDK, false, mixed)
        assertEquals("Android 11 起要分：無法確認的有兩張", 2, p.unsure.size)
    }

    @Test
    fun plan_allFilesAccess_everythingGoes_nothingIsAskedOrSetAside() {
        val p = AzuWriteAsk.plan(34, true, mixed)
        assertEquals(listOf(emptyList<String>(), mixed.map { it.path }, emptyList<String>()), listOf(p.ask, p.go, p.unsure))
    }

    @Test
    fun plan_aRealisticBatch_isOnePass() {
        val many = (1..20000).map {
            val path = "$inner/b%05d.jpg".format(it)
            when (it % 4) {
                0 -> mine(path)
                1 -> others(path)
                2 -> unknown(path)
                else -> probedWritable(path)
            }
        }
        val started = System.nanoTime()
        val p = AzuWriteAsk.plan(34, false, many)
        val ms = (System.nanoTime() - started) / 1_000_000
        assertEquals(listOf(5000, 15000, 5000), listOf(p.ask.size, p.go.size, p.unsure.size))
        assertTrue("兩萬張要在一秒內分完（實際 $ms 毫秒）", ms < 1000)
    }

    @Test
    fun unknown_meansNothingMayStart_andEveryPhotoIsUnsure() {
        val paths = listOf("$inner/a.jpg", "$inner/b.jpg")
        val p = AzuWriteAsk.unknown<String>(paths)
        assertEquals(listOf(emptyList<String>(), emptyList<String>(), paths), listOf(p.ask, p.go, p.unsure))
    }

    // ---------------------------------------------------------------- 問完之後要做什麼

    private val asked = AzuWriteAsk.Plan(listOf("images/a.jpg"), listOf("$inner/a.jpg", "$inner/mine.jpg"), listOf("$inner/gone.jpg"))
    private val nothingToAsk = AzuWriteAsk.Plan(emptyList<String>(), listOf("$inner/mine.jpg"), listOf("$inner/gone.jpg"))

    @Test
    fun outcome_permissionGiven_theReadyAndTheAskedPhotosGo() {
        assertEquals(listOf("$inner/a.jpg", "$inner/mine.jpg"), AzuWriteAsk.outcome(asked, true).go)
    }

    @Test
    fun outcome_permissionGiven_theSkippedOnesAreReported() {
        assertEquals(listOf("$inner/gone.jpg"), AzuWriteAsk.outcome(asked, true).skipped)
    }

    @Test
    fun outcome_permissionRefused_nothingGoes() {
        assertEquals(emptyList<String>(), AzuWriteAsk.outcome(asked, false).go)
    }

    @Test
    fun outcome_permissionRefused_isADenial() {
        assertTrue(AzuWriteAsk.outcome(asked, false).denied)
    }

    @Test
    fun outcome_noAnswerToARequestThatWasNeeded_countsAsRefused() {
        val o = AzuWriteAsk.outcome(asked, null)
        assertEquals("要問卻沒有答案（確認框跳不出來）：不能當成拿到了", listOf(emptyList<String>(), true), listOf(o.go, o.denied))
    }

    @Test
    fun outcome_nothingToAsk_goesWithoutAnAnswer() {
        val o = AzuWriteAsk.outcome(nothingToAsk, null)
        assertEquals(listOf(listOf("$inner/mine.jpg"), false), listOf(o.go, o.denied))
    }

    @Test
    fun outcome_nothingToAsk_stillReportsWhatWasSkipped() {
        assertEquals(listOf("$inner/gone.jpg"), AzuWriteAsk.outcome(nothingToAsk, null).skipped)
    }

    @Test
    fun sayOf_tellsTheUserWhatHappened() {
        val go = listOf("$inner/a.jpg")
        val skipped = listOf("$inner/gone.jpg")
        val said = listOf(
            AzuWriteAsk.sayOf(AzuWriteAsk.Outcome(go, emptyList(), denied = false)),
            AzuWriteAsk.sayOf(AzuWriteAsk.Outcome(emptyList(), emptyList(), denied = false)),
            AzuWriteAsk.sayOf(AzuWriteAsk.Outcome(emptyList(), emptyList(), denied = true)),
            AzuWriteAsk.sayOf(AzuWriteAsk.Outcome(go, skipped, denied = false)),
            AzuWriteAsk.sayOf(AzuWriteAsk.Outcome(emptyList(), skipped, denied = false)),
        )
        assertEquals(
            "都可以動手／資料夾授權自己按取消：不用說；沒拿到授權；略過幾張其餘照做；全部無法確認",
            listOf(AzuWriteAsk.Say.NOTHING, AzuWriteAsk.Say.NOTHING, AzuWriteAsk.Say.DENIED, AzuWriteAsk.Say.UNSURE_SOME, AzuWriteAsk.Say.UNSURE_ALL),
            said,
        )
    }

    @Test
    fun sayOf_aDenialWins_evenIfSomethingWasAlsoSkipped() {
        assertEquals(AzuWriteAsk.Say.DENIED, AzuWriteAsk.sayOf(AzuWriteAsk.Outcome(emptyList(), listOf("$inner/gone.jpg"), denied = true)))
    }

    // ---------------------------------------------------------------- 哪一顆磁碟、一顆問一次

    @Test
    fun treeRoot_onlyDrivesThatNeedFolderPermission_countAsARoot() {
        assertEquals(
            "不用資料夾授權的不算（手機內部、Android 11 以上的記憶卡）",
            listOf(null, null),
            listOf(AzuWriteAsk.treeRoot(needsTree = false, onOtg = false), AzuWriteAsk.treeRoot(needsTree = false, onOtg = true)),
        )
    }

    @Test
    fun treeRoot_sdCardAndOtg_areDifferentDrives() {
        assertEquals(
            "記憶卡、OTG 各有各的授權：要各算一顆",
            listOf(AzuWriteAsk.ROOT_SD, AzuWriteAsk.ROOT_OTG, true),
            listOf(
                AzuWriteAsk.treeRoot(needsTree = true, onOtg = false), AzuWriteAsk.treeRoot(needsTree = true, onOtg = true),
                AzuWriteAsk.ROOT_SD != AzuWriteAsk.ROOT_OTG,
            ),
        )
    }

    @Test
    fun rootSamples_oneSamplePerDrive_inTheOrderOfTheSelection() {
        val paths = listOf("$inner/a.jpg", o1, s1, o2, s2, "$inner/b.jpg")
        assertEquals(listOf(o1, s1), AzuWriteAsk.rootSamples(paths) { twoDrives[it] })
    }

    @Test
    fun rootSamples_noDriveNeedsFolderPermission_nothingToAsk() {
        assertEquals(emptyList<String>(), AzuWriteAsk.rootSamples(listOf("$inner/a.jpg", "$inner/b.jpg")) { twoDrives[it] })
    }

    @Test
    fun rootSamples_aRealisticBatch_isOnePass() {
        val many = (1..20000).map { if (it % 2 == 0) "$sd/s%05d.jpg".format(it) else "$otg/o%05d.jpg".format(it) }
        val started = System.nanoTime()
        val samples = AzuWriteAsk.rootSamples(many) { if (it.startsWith(sd)) sdRoot else otgRoot }
        val ms = (System.nanoTime() - started) / 1_000_000
        assertEquals(listOf(many[0], many[1]), samples)
        assertTrue("兩萬張要在一秒內挑完（實際 $ms 毫秒）", ms < 1000)
    }

    @Test
    fun askEach_nothingToAsk_isAYes_withoutAskingAnyone() {
        val results = ArrayList<Boolean>()
        AzuWriteAsk.askEach(emptyList<String>(), { _, _ -> throw AssertionError("沒有東西要問") }) { results.add(it) }
        assertEquals(listOf(true), results)
    }

    @Test
    fun askEach_everyoneSaysYes_eachIsAskedOnce_inOrder_thenYes() {
        val askedItems = ArrayList<String>()
        val results = ArrayList<Boolean>()
        AzuWriteAsk.askEach(listOf("a", "b", "c"), { item, answer ->
            askedItems.add(item)
            answer(true)
        }) { results.add(it) }
        assertEquals(listOf("a", "b", "c"), askedItems)
        assertEquals(listOf(true), results)
    }

    @Test
    fun askEach_aNo_isANo() {
        val results = ArrayList<Boolean>()
        AzuWriteAsk.askEach(listOf("a", "b", "c"), { item, answer -> answer(item != "b") }) { results.add(it) }
        assertEquals("有一個沒答應就是沒拿齊", listOf(false), results)
    }

    @Test
    fun askEach_aNo_stopsTheAsking() {
        val askedItems = ArrayList<String>()
        AzuWriteAsk.askEach(listOf("a", "b", "c"), { item, answer ->
            askedItems.add(item)
            answer(item != "b")
        }) { }
        assertEquals("後面的不再問", listOf("a", "b"), askedItems)
    }

    // ---------------------------------------------------------------- 接線（讀原始碼釘住）

    /** [body] 裡沒有的那幾段（空的＝都在） */
    private fun missing(body: String, vararg parts: String) = parts.filter { !body.contains(it) }

    @Test
    fun realCode_askWriteFirst_handsTheRealSystemToTheFlow() {
        val act = code("extensions/Activity.kt")
        val ask = act.substringAfter("fun BaseSimpleActivity.azuAskWriteFirst(").substringBefore("\n/**")
        assertEquals(
            "畫面那邊把真的系統接到 AzuWriteAsk.flow 的每一行",
            emptyList<String>(),
            missing(
                ask,
                "paths: List<String>, callback: (go: List<String>) -> Unit) {",
                "AzuWriteAsk.flow(\n        paths,\n        AzuWriteAsk.Io<Uri>(",
                "rootOf = { AzuWriteAsk.treeRoot(needsStupidWritePermissions(it), isPathOnOTG(it)) },",
                "askRoot = { sample, answer -> handleSAFDialog(sample) { answer(it) } },",
                "sdk = android.os.Build.VERSION.SDK_INT,",
                "allFiles = { isExternalStorageManager() },",
                "look = { AzuWriteAsk.look(this, it) },",
                "askWrite = { uris, answer -> updateSDK30Uris(uris) { answer(it) } },",
                "background = { block -> ensureBackgroundThread { block() } },",
                "main = { block -> runOnUiThread { block() } },",
                ") { outcome -> azuWriteAskDone(outcome, callback) }",
            ),
        )
    }

    @Test
    fun realCode_askWriteFirst_neverAnswersByItself() {
        val act = code("extensions/Activity.kt")
        val ask = act.substringAfter("fun BaseSimpleActivity.azuAskWriteFirst(").substringBefore("\n/**")
        assertEquals(
            "結果只從 flow 交回來的那一條路出去：自己不叫 callback、不另外判斷版本和權限",
            listOf(0, 1, 1, 1, 0),
            listOf(
                ask.split("callback(").size - 1, ask.split("azuWriteAskDone(").size - 1, ask.split("updateSDK30Uris(").size - 1,
                ask.split("handleSAFDialog(").size - 1, ask.split("isRPlus()").size - 1,
            ),
        )
    }

    @Test
    fun realCode_afterAsking_saysWhatHappened_thenHandsOverOnlyWhatMayStart() {
        val act = code("extensions/Activity.kt")
        val done = act.substringAfter("private fun BaseSimpleActivity.azuWriteAskDone(").substringBefore("\n/**")
        assertEquals(
            "照 AzuWriteAsk.sayOf 說話：沒拿到授權、略過幾張、全部無法確認",
            emptyList<String>(),
            missing(
                done,
                "val example = o.skipped.firstOrNull()?.getFilenameFromPath().orEmpty()",
                "when (AzuWriteAsk.sayOf(o)) {",
                "AzuWriteAsk.Say.NOTHING -> {}",
                "AzuWriteAsk.Say.DENIED -> toast(R.string.azu_write_ask_denied, android.widget.Toast.LENGTH_LONG)",
                "AzuWriteAsk.Say.UNSURE_SOME ->\n            org.fossify.gallery.azu.AzuNotice.postDialog(getString(R.string.azu_write_unsure_skipped, o.skipped.size, example, o.go.size))",
                "AzuWriteAsk.Say.UNSURE_ALL ->\n            org.fossify.gallery.azu.AzuNotice.postDialog(getString(R.string.azu_write_unsure_all, o.skipped.size, example))",
                // 最後只把可以動手的那幾張交出去
                "    }\n    callback(o.go)\n}",
            ),
        )
        assertEquals("交出去只有這一處", 1, done.split("callback(").size - 1)
    }

    @Test
    fun realCode_multiSelectRotate_rotatesOnlyWhatCameBack() {
        val adapter = code("adapters/MediaAdapter.kt")
        val rotate = adapter.substringAfter("private fun rotateSelection(degrees: Int) {").substringBefore("\n    private fun ")
        assertEquals(
            "先拿授權；一張都沒有交回來就不開始；只轉交回來、可以動手的那幾張",
            emptyList<String>(),
            missing(
                rotate,
                "        activity.azuAskWriteFirst(paths) { go ->\n",
                "            if (go.isNotEmpty()) {\n",
                "                handleRotate(go, degrees)\n            }\n        }\n    }",
            ),
        )
    }

    @Test
    fun realCode_multiSelectRotate_hasOneWayIn() {
        val adapter = code("adapters/MediaAdapter.kt")
        val rotate = adapter.substringAfter("private fun rotateSelection(degrees: Int) {").substringBefore("\n    private fun ")
        assertEquals(
            "開始旋轉只有一個入口；不能再有「問完第一顆磁碟就直接開始」那一支",
            listOf(1, 1, 0, 0),
            listOf(
                rotate.split("handleRotate(").size - 1, rotate.split("azuAskWriteFirst(").size - 1, rotate.split("handleSAFDialog(").size - 1,
                rotate.split("needsStupidWritePermissions(").size - 1,
            ),
        )
    }

    @Test
    fun realCode_look_probesWritingOnlyWhenThereIsNothingToAsk() {
        val ask = code("azu/AzuWriteAsk.kt")
        val look = ask.substringAfter("fun look(context: Context, paths: List<String>)").substringBefore("\n    private fun itemUri(")
        assertEquals(
            "查不到那一筆、也不是已經知道可寫的，才照路徑探一次；探到的結果要放進照片的狀況",
            emptyList<String>(),
            missing(
                look,
                "val mine = row?.owner == me",
                "val writable = needsProbe(uri != null, mine, granted, folderWay) && canWriteNow(path)",
                "Photo(path, uri, mine = mine, granted = granted, folderWay = folderWay, writable = writable)",
                "private fun canWriteNow(path: String): Boolean = try {\n        java.io.File(path).canWrite()\n    } catch (e: Exception) {\n        false\n    }",
            ),
        )
        assertEquals("探寫入只有這一處", 1, look.split(".canWrite()").size - 1)
    }

    private fun stringOf(lang: String, name: String): String =
        strings(lang).substringAfter("<string name=\"$name\">", "").substringBefore("</string>")

    @Test
    fun theNotices_existInBothLanguages_andTakeTheNumbersTheCodeGives() {
        val wrong = ArrayList<String>()
        for (lang in listOf("values", "values-zh-rTW")) {
            val some = stringOf(lang, "azu_write_unsure_skipped").replace("\\'", "'").replace("\\\"", "\"")
            val all = stringOf(lang, "azu_write_unsure_all").replace("\\'", "'").replace("\\\"", "\"")
            if (some.isEmpty()) wrong.add("$lang 沒有 azu_write_unsure_skipped")
            if (all.isEmpty()) wrong.add("$lang 沒有 azu_write_unsure_all")
            // 照程式給的參數真的套一次：略過幾張、舉一個檔名、其餘幾張
            val someText = String.format(some, 2, "gone.jpg", 7)
            if (!(someText.contains("2") && someText.contains("gone.jpg") && someText.contains("7"))) wrong.add("$lang 略過的那一句少了數字或檔名：$someText")
            val allText = String.format(all, 3, "gone.jpg")
            if (!(allText.contains("3") && allText.contains("gone.jpg"))) wrong.add("$lang 全部無法確認的那一句少了數字或檔名：$allText")
            if (all.contains("%3$")) wrong.add("$lang 全部無法確認的那一句只有兩個參數")
        }
        assertEquals(emptyList<String>(), wrong)
    }
}
