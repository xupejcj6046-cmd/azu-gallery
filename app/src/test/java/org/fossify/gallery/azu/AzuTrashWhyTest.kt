package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuHash
import org.fossify.gallery.R
import org.fossify.gallery.azu.AzuTrashBatch.Presence
import org.fossify.gallery.azu.AzuTrashJournal.Pause
import org.fossify.gallery.azu.AzuTrashJournal.State
import org.fossify.gallery.azu.AzuTrashWhy.Why
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * azu27 第八輪（Codex 第 28 項、Claude 建議修 1）：回收桶裡某一份動不了的時候，提示要照實際原因講。
 * 原本一律說「還在處理中，請稍後再試」／「重新開機後會恢復」：有的原因等多久、重開幾次都不會好。
 * 這裡用真的處理中紀錄、請求檔跑 App 判斷原因的那個函式（AzuTrashWhy.of；Activity 那邊接的是同一個，
 * 只是開機次數、原檔在不在換成真的），再核對每個原因講的那一句。
 */
class AzuTrashWhyTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var bin: File
    private lateinit var dir: File
    private lateinit var sd: File
    private var boot = 5

    /** 看不出在不在的原檔（只允許存取部分相片、記憶卡拔了） */
    private val unseen = HashSet<String>()
    private var bootAsked = 0
    private var presenceAsked = 0

    @Before
    fun setUp() {
        bin = tmp.newFolder("files")
        dir = tmp.newFolder("azu_trash_pending")
        sd = tmp.newFolder("sd")
        launch()
    }

    @After
    fun tearDown() {
        AzuTrashJournal.resetForTest(null)
        AzuTrashLock.resetForTest()
        AzuTrashReconcile.resetForTest()
    }

    /** 像 App 啟動（跟 AzuTempFiles 一樣叫 start） */
    private fun launch() {
        AzuTrashLock.resetForTest()
        AzuTrashReconcile.resetForTest()
        AzuTrashJournal.resetForTest(null)
        AzuTrashJournal.start({ dir }, { bin }, { boot })
    }

    private fun photo(name: String): File =
        File(sd, "DCIM/$name").apply { parentFile!!.mkdirs(); writeBytes(name.toByteArray()); setLastModified(1_690_000_000_000L) }

    /** 抄進回收桶，回傳要記的處理中紀錄（[mine] 這個行程自己的流程；[sha] false＝第六輪測試版那種沒有雜湊的） */
    private fun entryOf(src: File, state: State = State.UNKNOWN, mine: Boolean = false, sha: Boolean = true): AzuTrashJournal.Entry {
        val trash = File(bin, "storage/emulated/0/DCIM/" + src.name)
        trash.parentFile!!.mkdirs()
        src.copyTo(trash, overwrite = true)
        return AzuTrashJournal.Entry(
            AzuTrashBatch.newOp(), src.path, trash.path, src.length(), src.lastModified(), state,
            if (mine) AzuSafeWrite.processToken else "上一個行程", 1_700_000_000_000L, if (sha) AzuHash.sha256(src.readBytes()) else "",
        )
    }

    private fun why(trashPath: String): Why? = AzuTrashWhy.of(
        trashPath,
        bootNow = { bootAsked++; boot },
        presence = { presenceAsked++; if (File(it).exists()) Presence.PRESENT else if (it in unseen) Presence.UNKNOWN else Presence.ABSENT },
    )

    @Test
    fun eachBlockedCopy_isExplainedByItsActualReason() {
        // 沒有東西擋著
        assertNull(why(File(bin, "storage/emulated/0/DCIM/free.jpg").path))

        // 這次丟的流程還在跑（剛抄好、在等系統刪除確認的結果）
        val flying = entryOf(photo("flying.jpg"), State.WAITING, mine = true)
        assertTrue(AzuTrashLock.markPending(flying))
        assertTrue(AzuTrashJournal.openRequest(21, boot = 5, task = 12, ops = listOf(flying.op)))
        assertEquals(Why.IN_FLIGHT, why(flying.trash))

        // 結果沒收到，送出的畫面在自己的工作裡：那個畫面關了、過一陣子就會整理好
        val screen = entryOf(photo("screen.jpg"))
        assertTrue(AzuTrashJournal.put(screen))
        assertTrue(AzuTrashJournal.openRequest(22, boot = 5, task = 12, ops = listOf(screen.op)))
        assertEquals(Why.WAIT_SCREEN, why(screen.trash))

        // 結果沒收到，送出的畫面是從別的 App 開進來的（相簿看不到那個工作）：等多久都不會好，要重新開機
        val other = entryOf(photo("other.jpg"))
        assertTrue(AzuTrashJournal.put(other))
        assertTrue(AzuTrashJournal.openRequest(23, boot = 5, task = -1, ops = listOf(other.op)))
        assertEquals(Why.WAIT_REBOOT, why(other.trash))

        // 原檔不在了、回收桶那份對不上：只能還原（就算還有請求掛著也照這個講）
        val damaged = entryOf(photo("damaged.jpg"), State.DAMAGED)
        assertTrue(AzuTrashJournal.put(damaged))
        assertTrue(AzuTrashJournal.openRequest(24, boot = 5, task = 12, ops = listOf(damaged.op)))
        assertEquals(Why.DAMAGED, why(damaged.trash))

        // 看不出原檔還在不在（只允許存取部分相片、記憶卡沒插著）：要給權限，等也沒用
        val hidden = photo("hidden.jpg")
        val blind = entryOf(hidden)
        assertTrue(AzuTrashJournal.put(blind))
        hidden.delete()
        unseen.add(hidden.path)
        assertEquals(Why.UNSEEN, why(blind.trash))
        // ……但系統自己說過這一張刪了（晚到的結果是「允許」）：可以結算
        assertTrue(AzuTrashJournal.setGone(blind.op))
        assertEquals(Why.SOON, why(blind.trash))

        // 沒有東西要等的（沒送過系統確認、或那個請求已經確定結束）：馬上會整理好
        val soon = entryOf(photo("soon.jpg"))
        assertTrue(AzuTrashJournal.put(soon))
        assertEquals(Why.SOON, why(soon.trash))
        // 同一個檔的不同寫法也查得到
        assertEquals(Why.SOON, why(File(File(soon.trash).parentFile, "./soon.jpg").path))

        // 流程結束之後（結果不明）：不再是「還在跑」，照它的請求講
        AzuTrashLock.markUnsure(flying.op)
        assertEquals(Why.WAIT_SCREEN, why(flying.trash))
    }

    /** 第六輪測試版留下的舊紀錄（沒有雜湊）：同一次開機不會結算，要講「重新開機之後才會整理好」；重新開機之後就照一般的講 */
    @Test
    fun legacyRecord_saysRebootUntilThePhoneHasRebooted() {
        val legacy = entryOf(photo("legacy.jpg"), State.WAITING, sha = false)
        assertTrue(AzuTrashJournal.put(legacy))
        assertEquals(Why.LEGACY, why(legacy.trash))
        assertEquals("用不到就不去看原檔在不在", 0, presenceAsked)
        // App 重開（同一次開機）還是一樣
        launch()
        assertEquals(Why.LEGACY, why(legacy.trash))
        // 重新開機之後：可以結算了
        boot = 6
        launch()
        assertEquals(Why.SOON, why(legacy.trash))
        // 開機次數讀不到的手機：證明不了重新開過機，一直是這個原因（結算那邊也一樣不會動它）
        boot = -1
        launch()
        assertEquals(Why.LEGACY, why(legacy.trash))
    }

    /** 整個回收桶暫停的時候，每一份都是同一個原因（有沒有紀錄的都一樣動不了），而且不用去查每一份 */
    @Test
    fun wholeBinPaused_everyCopyGetsThePauseReason() {
        val e = entryOf(photo("a.jpg"))
        assertTrue(AzuTrashJournal.put(e))
        val free = File(bin, "storage/emulated/0/DCIM/free.jpg").path
        // 有一筆讀不懂的紀錄（這次開機寫的）：重新開機後會恢復的那一種
        File(dir, "z~5.rec").writeText("壞掉")
        launch()
        assertEquals(Why.PAUSED_RECORD, why(e.trash))
        assertEquals("沒有紀錄的那些也一樣動不了", Why.PAUSED_RECORD, why(free))
        // azu27 第八輪補的（故意弄壞驗證時發現沒有測試看得到）：丟進回收桶、清空回收桶被擋下來的時候講的原因（pausedWhy）
        // 也要照現在實際是哪一種暫停——原本這一句不管哪一種都可能被寫死成「重新開機後會恢復」而沒有測試會失敗
        assertEquals(Why.PAUSED_RECORD, AzuTrashWhy.pausedWhy())
        // 開機次數讀不到：那一筆證明不了是舊的，重新開機也不一定會好
        boot = -1
        launch()
        assertEquals(Why.PAUSED_STUCK, why(e.trash))
        assertEquals(Why.PAUSED_STUCK, why(free))
        assertEquals("重新開機也不一定會好的，不能說成重新開機後會恢復", Why.PAUSED_STUCK, AzuTrashWhy.pausedWhy())
        // 紀錄資料夾讀不到
        AzuTrashJournal.resetForTest(null)
        AzuTrashJournal.start({ throw IllegalStateException("拿不到資料夾") }, { bin }, { 5 })
        assertEquals(Why.PAUSED_DIR, why(e.trash))
        assertEquals(Why.PAUSED_DIR, why(free))
        assertEquals("紀錄資料夾讀不到跟重新開機沒有關係", Why.PAUSED_DIR, AzuTrashWhy.pausedWhy())
        assertEquals("暫停的時候不用問開機次數、原檔在不在", 0, bootAsked + presenceAsked)
        // 三種講的是三句不一樣的話
        assertEquals(3, setOf(Why.PAUSED_DIR, Why.PAUSED_RECORD, Why.PAUSED_STUCK).map { AzuTrashWhy.textOf(it) }.toSet().size)
        assertEquals(R.string.azu_bin_paused_broken, AzuTrashWhy.textOf(Why.PAUSED_RECORD))
        assertEquals(R.string.azu_bin_why_paused_stuck, AzuTrashWhy.textOf(Why.PAUSED_STUCK))
        assertEquals(R.string.azu_bin_why_paused_dir, AzuTrashWhy.textOf(Why.PAUSED_DIR))
        // 給使用者看的那一句就是照這個原因換成文字（要 Context 才拿得到字串，單元測試跑不到，釘住接線）
        val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
        val code = File(root, "kotlin/org/fossify/gallery/azu/AzuTrashWhy.kt").readText().replace("\r\n", "\n")
        assertTrue(code.contains("fun pausedText(context: Context): String = context.getString(textOf(pausedWhy()))"))
    }

    @Test
    fun rules() {
        fun entry(state: State = State.UNKNOWN, sha: String = "a".repeat(64), gone: Boolean = false) =
            AzuTrashJournal.Entry("op", "/s.jpg", "/t.jpg", 10, 500, state, "上一個行程", 0L, sha, gone)

        fun request(task: Int) = AzuTrashJournal.Request(31, 5, task, listOf("op"), 0L, 0L)
        fun of(
            pause: Pause? = null,
            e: AzuTrashJournal.Entry? = entry(),
            flying: Boolean = false,
            request: AzuTrashJournal.Request? = null,
            earlierBoot: Boolean = false,
            source: Presence = Presence.PRESENT,
        ) = AzuTrashWhy.of(pause, e, flying, request, earlierBoot) { source }
        // 整個回收桶暫停蓋過一切
        assertEquals(Why.PAUSED_DIR, of(pause = Pause.DIR, e = null))
        assertEquals(Why.PAUSED_RECORD, of(pause = Pause.RECORD, flying = true))
        assertEquals(Why.PAUSED_STUCK, of(pause = Pause.STUCK, request = request(12)))
        assertNull("沒有紀錄指著它：沒有東西擋著", of(e = null))
        // 先後：流程還在跑 > 對不上 > 有請求掛著 > 舊紀錄 > 看不出原檔 > 馬上會好
        assertEquals(Why.IN_FLIGHT, of(e = entry(State.DAMAGED), flying = true, request = request(-1)))
        assertEquals(Why.DAMAGED, of(e = entry(State.DAMAGED), request = request(-1)))
        assertEquals(Why.WAIT_REBOOT, of(e = entry(sha = ""), request = request(-1)))
        assertEquals(Why.WAIT_SCREEN, of(request = request(0), source = Presence.UNKNOWN))
        assertEquals(Why.LEGACY, of(e = entry(sha = ""), source = Presence.UNKNOWN))
        assertEquals("舊紀錄的兩種狀態都一樣", Why.LEGACY, of(e = entry(State.WAITING, sha = "")))
        assertEquals(Why.UNSEEN, of(e = entry(sha = ""), earlierBoot = true, source = Presence.UNKNOWN))
        assertEquals(Why.UNSEEN, of(source = Presence.UNKNOWN))
        assertEquals("系統說過刪了", Why.SOON, of(e = entry(gone = true), source = Presence.UNKNOWN))
        assertEquals(Why.SOON, of(source = Presence.ABSENT))
        assertEquals(Why.SOON, of())
        assertEquals(Why.SOON, of(e = entry(sha = ""), earlierBoot = true))
    }

    @Test
    fun tally_countsEachReason_andAPauseReplacesEverything() {
        assertEquals(
            listOf(Why.IN_FLIGHT to 1, Why.WAIT_REBOOT to 2, Why.SOON to 1),
            AzuTrashWhy.tally(listOf(Why.SOON, Why.WAIT_REBOOT, Why.IN_FLIGHT, Why.WAIT_REBOOT)),
        )
        assertEquals("整個暫停：講一次就好", listOf(Why.PAUSED_STUCK to 3), AzuTrashWhy.tally(listOf(Why.PAUSED_STUCK, Why.PAUSED_STUCK, Why.PAUSED_STUCK)))
        assertTrue(AzuTrashWhy.tally(emptyList()).isEmpty())
        assertEquals(Why.PAUSED_DIR, AzuTrashWhy.ofPause(Pause.DIR))
        assertEquals(Why.PAUSED_RECORD, AzuTrashWhy.ofPause(Pause.RECORD))
        assertEquals(Why.PAUSED_STUCK, AzuTrashWhy.ofPause(Pause.STUCK))
    }

    /** 每個原因都有自己的一句，中英文都有、參數個數一樣；講的解法要對得上那個原因 */
    @Test
    fun everyReasonHasItsOwnSentence_inBothLanguages() {
        val res = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }
        val zh = File(res, "values-zh-rTW/azu_strings.xml").readText()
        val en = File(res, "values/azu_strings.xml").readText()
        val names = HashMap<Int, String>()
        R.string::class.java.fields.filter { it.name.startsWith("azu_bin_") }.forEach { names[it.getInt(null)] = it.name }
        fun body(xml: String, name: String) = Regex("<string name=\"$name\">(.*?)</string>").find(xml)?.groupValues?.get(1)
            ?: throw AssertionError("沒有字串 $name")

        fun args(text: String) = Regex("%\\d\\$[ds]").findAll(text).map { it.value }.toList().sorted()
        val pauses = setOf(Why.PAUSED_DIR, Why.PAUSED_RECORD, Why.PAUSED_STUCK)
        val used = HashSet<String>()
        for (why in Why.values()) {
            val name = names[AzuTrashWhy.textOf(why)] ?: throw AssertionError("$why 沒有對到字串")
            assertTrue("$why 要有自己的一句", used.add(name))
            assertEquals(name, args(body(zh, name)), args(body(en, name)))
            // 整個回收桶暫停的三句不帶張數；其他每一句都帶
            assertEquals(name, if (why in pauses) emptyList() else listOf("%1\$d"), args(body(zh, name)))
        }

        fun zhOf(why: Why) = body(zh, names[AzuTrashWhy.textOf(why)]!!)
        assertTrue(zhOf(Why.WAIT_REBOOT).contains("重新開機"))
        assertFalse("從別的 App 送的：等多久都不會好，不能叫人等", zhOf(Why.WAIT_REBOOT).contains("稍後") || zhOf(Why.WAIT_REBOOT).contains("分鐘"))
        assertTrue(zhOf(Why.WAIT_SCREEN).contains("10 分鐘") && zhOf(Why.WAIT_SCREEN).contains("重新開機"))
        assertTrue(zhOf(Why.LEGACY).contains("重新開機"))
        assertTrue(zhOf(Why.UNSEEN).contains("權限") && zhOf(Why.UNSEEN).contains("記憶卡"))
        assertTrue(zhOf(Why.DAMAGED).contains("還原"))
        assertTrue(zhOf(Why.PAUSED_RECORD).contains("重新開機後會恢復"))
        assertFalse("卡住的那種重新開機不一定會好，不能這樣講", zhOf(Why.PAUSED_STUCK).contains("重新開機後會恢復"))
        assertTrue(zhOf(Why.PAUSED_STUCK).contains("回報問題"))
        assertTrue(zhOf(Why.PAUSED_DIR).contains("自動再試"))
        // 每一句都沒有再叫人「稍後再試」了事
        for (why in Why.values()) assertFalse("$why", zhOf(why).contains("請稍後再試"))
    }
}
