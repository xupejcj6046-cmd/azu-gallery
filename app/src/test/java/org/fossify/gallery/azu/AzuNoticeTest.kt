package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * azu27 第七輪（Codex 第 30 項）：一定要讓使用者看到的通知（照片救回了幾張、匯出到哪裡、還有幾張沒救回）。
 * 原本只記在記憶體、跳一下提示就沒了：行程在畫面出來之前就結束、提示跳在啟動畫面上，使用者就不知道。
 * 現在存檔、用對話框顯示、按了確定才算看過。這裡測存檔那一層（AzuNotice.Store，不碰 Android）；
 * 對話框實際顯示在實機上看。
 */
class AzuNoticeTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun file() = File(tmp.root, "no_backup/azu_notice.txt")

    @Test
    fun importantNotice_survivesAppRestart_untilTheUserConfirms() {
        val first = AzuNotice.Store(file())
        first.add("上次存到一半被中斷的 1 張照片，已經放回原本的樣子")
        first.add("IMG_1.jpg\n這次沒寫成功\\照片可能不完整")
        // 行程在顯示之前就結束了：重開（從檔案重新讀）還在，換行、反斜線原樣讀回來
        val second = AzuNotice.Store(file())
        assertEquals(
            listOf("上次存到一半被中斷的 1 張照片，已經放回原本的樣子", "IMG_1.jpg\n這次沒寫成功\\照片可能不完整"),
            second.all(),
        )
        // 對話框顯示了這兩則，按確定之前又來了一則：只拿掉顯示過的
        val shown = second.all()
        second.add("還有 2 張照片寫入前的版本留在 App 裡")
        second.confirm(shown)
        assertEquals(listOf("還有 2 張照片寫入前的版本留在 App 裡"), AzuNotice.Store(file()).all())
        // 沒按確定（對話框被關掉、行程結束）：下次還在
        assertEquals(1, AzuNotice.Store(file()).all().size)
        // 全部確認完：檔案刪掉
        AzuNotice.Store(file()).let { it.confirm(it.all()) }
        assertFalse(file().exists())
        assertTrue(AzuNotice.Store(file()).all().isEmpty())
    }

    @Test
    fun sameNoticeIsNotRepeated_blankIsIgnored_onlyTheNewestAreKept() {
        val store = AzuNotice.Store(file())
        store.add("同一則")
        store.add("同一則")
        store.add("")
        store.add("   ")
        assertEquals(listOf("同一則"), store.all())
        // 一直沒按確定也不會無限長：只留最新的幾則
        for (i in 1..30) store.add("第 $i 則")
        val kept = AzuNotice.Store(file()).all()
        assertEquals(AzuNotice.Store.KEEP, kept.size)
        assertEquals("第 30 則", kept.last())
        assertEquals("第 11 則", kept.first())
    }

    @Test
    fun noFileOrABrokenFile_neverThrows() {
        // 還沒設定存檔位置：只記在記憶體
        val memory = AzuNotice.Store(null)
        assertFalse("沒有存進檔案：回答 false（azu27 第十三輪）", memory.add("只在記憶體"))
        assertEquals(listOf("只在記憶體"), memory.all())
        memory.confirm(memory.all())
        assertTrue(memory.all().isEmpty())
        // 存檔位置是個資料夾（寫不進去）：不丟例外，這次開著的期間還是顯示得出來
        val dir = File(tmp.root, "is_a_folder").apply { mkdirs() }
        File(dir, "裡面有東西.txt").writeText("x")
        val broken = AzuNotice.Store(dir)
        assertTrue(broken.all().isEmpty())
        assertFalse("寫不進檔案：回答 false", broken.add("寫不進檔案"))
        assertFalse("一樣的再加一次也還是沒存成", broken.add("寫不進檔案"))
        assertEquals(listOf("寫不進檔案"), broken.all())
        assertTrue("資料夾沒被換掉，寫到一半的那份也沒留下", dir.isDirectory && !File(tmp.root, "is_a_folder.part").exists())
        // 寫到一半留下的 .part 不會被當成通知讀進來
        File(tmp.root, "no_backup").mkdirs()
        File(tmp.root, "no_backup/azu_notice.txt.part").writeText("寫到一半")
        assertTrue(AzuNotice.Store(file()).all().isEmpty())
    }

    @Test
    fun add_saysWhetherTheNoticeIsReallySaved() {
        // azu27 第十三輪（Codex 抽查第十二輪 B (i)）：救回要等通知確實存進檔案，才把那幾筆記成說過了
        val store = AzuNotice.Store(file())
        assertTrue(store.add("第一則"))
        assertEquals(listOf("第一則"), AzuNotice.Store(file()).all())
        assertTrue("一模一樣的已經在等：也算存下來了", store.add("第一則"))
        assertFalse("空白的不算", store.add(" "))
        // 上次沒存成（檔案位置被佔住）、這次存得進去：同一則再加一次，要真的寫進去才回答 true
        val path = file()
        assertTrue(path.delete())
        assertTrue(path.mkdirs())
        File(path, "x").writeText("x")
        val blocked = AzuNotice.Store(path)
        assertFalse(blocked.add("第二則"))
        assertTrue(File(path, "x").delete() && path.delete())
        assertTrue(blocked.add("第二則"))
        assertEquals(listOf("第二則"), AzuNotice.Store(file()).all())
    }

    private val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private fun code(rel: String) = File(root, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n").replace(Regex("""//.*"""), "")

    @Test
    fun postImportant_answersWhatTheStoreAnswered() {
        // azu27 第十三輪（Codex 抽查第十二輪 B (i)）：postImportant 會碰 Android 的主執行緒（單元測試叫不到），
        // 釘住整段：空白的不算、存檔那一步回答什麼就回答什麼（存檔的行為見 add_saysWhetherTheNoticeIsReallySaved）
        val body = code("azu/AzuNotice.kt").substringAfter("    fun postImportant(text: String): Boolean {\n").substringBefore("\n    }\n")
        assertEquals(
            "        if (text.isBlank()) return false\n" +
                "        val saved = store.add(text)\n" +
                "        main.post { resumed?.get()?.let { showImportant(it) } }\n" +
                "        return saved",
            body,
        )
    }

    @Test
    fun recoveryResults_goThroughTheSavedNotice_andEveryMessageExistsInBothLanguages() {
        val temp = code("azu/AzuTempFiles.kt")
        // 救回的結果、寫壞了放不回去的當下：都走存檔的通知（原本是一閃就過的提示）
        assertTrue(temp.contains("AzuNotice.init(File(app.noBackupFilesDir, \"azu_notice.txt\"))"))
        // azu27 第十三輪（Codex 抽查第十二輪 B (i)）換成更嚴的：照舊走存檔的通知，而且確實存下來之後才把「媒體庫的日期不一樣了」記成說過了
        assertTrue(temp.contains("if (text.isNotEmpty() && AzuNotice.postImportant(text)) AzuDirectRecover.told(done)"))
        assertTrue(temp.contains("AzuSafeWrite.onRescued = { name, r -> AzuNotice.postImportant("))
        assertEquals("救回結果不再用一閃就過的提示", 0, Regex("""AzuNotice\.post\(""").findAll(temp).count())
        // 畫面一出來（onResume）就顯示還沒按確定的
        val notice = code("azu/AzuNotice.kt")
        assertTrue(notice.substringAfter("fun onResume(activity: Activity)").substringBefore("fun onPause").contains("showImportant(activity)"))
        // azu27 第八輪（Codex 第 28 項、Claude 小 9）換成更嚴的：原本只釘「確定鈕那一行就是 store.confirm」。
        // 現在確定鈕還要把這次用對話框講的話一起拿掉；「算看過」只有確定鈕這一條路（對話框被關掉不算）；
        // 而且對話框不能用返回鍵、點外面關掉（原本按返回鍵會關掉、又不算看過，之後每回到一個畫面就再跳一次）
        val show = notice.substringAfter("private fun showImportant(activity: Activity) {").substringBefore("\n    /**")
        val ok = show.substringAfter(".setPositiveButton(org.fossify.commons.R.string.ok) { _, _ ->").substringBefore("\n                }")
        assertTrue("按了確定才算看過", ok.contains("Thread { store.confirm(shown) }.start()"))
        assertTrue(ok.contains("spoken.removeAll(said.toSet())"))
        assertEquals("只有確定鈕會把通知算成看過", 1, Regex("""store\.confirm\(""").findAll(notice.substringBefore("class Store(")).count())
        assertEquals(1, Regex("""spoken\.removeAll\(""").findAll(notice).count())
        val dismiss = show.substringAfter(".setOnDismissListener { closed ->").substringBefore("\n                }")
        assertTrue("關掉的是現在記著的那一個才放下旗標", dismiss.contains("if (dialog?.get() === closed) {"))
        assertFalse("對話框被關掉不算看過", dismiss.contains("confirm") || dismiss.contains("removeAll"))
        assertTrue("不能用返回鍵關", show.contains("opened.setCancelable(false)"))
        assertTrue("點外面也不關", show.contains("activity.setupDialogStuff(view.root, builder, cancelOnTouchOutside = false) { opened ->"))
        assertTrue("開在哪個畫面上要記著（那個畫面結束了才知道可以再開）", show.contains("dialogHost = WeakReference(activity)"))
        assertTrue(show.contains("if (!mayOpen(dialog?.get()?.isShowing == true, host != null && !host.isFinishing && !host.isDestroyed)) return"))
        // 每一種要說的事都有字串，中英文的參數個數一樣（少一個 %，顯示時會當掉）
        val zh = File(root, "res/values-zh-rTW/azu_strings.xml").readText()
        val en = File(root, "res/values/azu_strings.xml").readText()
        fun args(xml: String, name: String): List<String> {
            val body = Regex("<string name=\"$name\">(.*?)</string>").find(xml)?.groupValues?.get(1)
                ?: throw AssertionError("沒有字串 $name")
            return Regex("%\\d\\$[ds]").findAll(body).map { it.value }.toList().sorted()
        }
        val used = Regex("""R\.string\.(azu_direct_\w+)""").findAll(temp).map { it.groupValues[1] }.toSet() +
            Regex("""R\.string\.(azu_direct_\w+)""").findAll(code("azu/AzuDirectRecover.kt")).map { it.groupValues[1] }.toSet() +
            Regex("""R\.string\.(azu_direct_\w+|azu_saved_time_not_kept)""").findAll(code("extensions/Activity.kt")).map { it.groupValues[1] }.toSet()
        assertTrue("救回要說的每一項都有對應的字串：$used", used.containsAll(listOf(
            "azu_direct_recovered_restored", "azu_direct_recovered_restored_no_time", "azu_direct_recovered_exported",
            "azu_direct_recovered_edited", "azu_direct_recovered_damaged", "azu_direct_recovered_lost", "azu_direct_recovered_waiting",
            "azu_direct_recovered_time", "azu_direct_export_time_lost", "azu_direct_export_taken_differs", "azu_direct_recovered_taken",
            "azu_direct_put_back_time_not_kept", "azu_direct_rescued_edited_too", "azu_direct_rescue_full",
            // azu27 第十二輪（Codex 抽查 A2、A3）：媒體庫那一筆的日期跟 App 存檔時設的不一樣了（只說、不改回去）。
            // 第十一輪這裡釘的是「補回去了但拍攝時間保證不了」「補不回去」兩句；自動補回整段拿掉了，換成釘新的一句，
            // 並且多釘一條：舊的兩句不准再用、也不准留在字串檔裡（比原本嚴）
            "azu_direct_media_changed",
        )))
        for (name in used) assertEquals(name, args(zh, name), args(en, name))
        for (gone in listOf("azu_direct_media_unsure", "azu_direct_media_failed")) {
            assertFalse(gone, used.contains(gone) || zh.contains(gone) || en.contains(gone))
        }
        // 上限是 1 GB、照片沒被動到，要講清楚（Codex 第 25 項）
        assertTrue(Regex("<string name=\"azu_direct_rescue_full\">(.*?)</string>").find(zh)!!.groupValues[1].let { it.contains("1 GB") && it.contains("照片沒有動") })
    }

    /**
     * azu27 第八輪（Claude 小 9）：對話框開著的時候畫面被系統重建（轉螢幕、分割畫面）或被關掉——對話框跟著沒了，
     * 而且收不到「對話框關掉了」的通知。原本只靠那個通知把旗標放下來：這種情況旗標一直立著，之後整個行程都不再顯示。
     */
    @Test
    fun dialogCanOpenAgain_whenTheScreenThatHadItIsGone() {
        assertTrue("沒有開著的", AzuNotice.mayOpen(open = false, hostAlive = false))
        assertTrue(AzuNotice.mayOpen(open = false, hostAlive = true))
        assertFalse("開著、那個畫面也還在：不重複開", AzuNotice.mayOpen(open = true, hostAlive = true))
        assertTrue("開著的那個畫面已經結束了（轉螢幕重建）：可以在新畫面再開", AzuNotice.mayOpen(open = true, hostAlive = false))
    }

    /** 對話框的內容：存檔的重要通知在前、這次要講的（回收桶為什麼動不了）在後；一模一樣的只留一則 */
    @Test
    fun dialogText_savedNoticesFirst_thenWhatWasSaidThisRun_withoutRepeats() {
        assertEquals(listOf("救回 1 張", "回收桶暫停"), AzuNotice.merged(listOf("救回 1 張"), listOf("回收桶暫停")))
        assertEquals(listOf("甲", "乙"), AzuNotice.merged(listOf("甲", "乙"), listOf("乙", "甲")))
        assertTrue(AzuNotice.merged(emptyList(), emptyList()).isEmpty())
    }
}
