package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuAskCode
import org.fossify.commons.helpers.AzuAskCode.Screen
import org.fossify.commons.helpers.AzuSystemAsk
import org.fossify.commons.helpers.AzuSystemAsk.Answer
import org.fossify.commons.helpers.AzuSystemAsk.Kind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * azu27 第八輪（Codex 第 21 項）：系統的授權畫面開著的時候畫面被重建（轉螢幕、分割畫面），使用者之後按了允許——
 * 原本什麼都不說、也什麼都不做。現在要跟他說操作中斷了。
 *
 * 用真的系統確認佇列（AzuSystemAsk）跑「送出 → 舊畫面被收掉 → 新畫面收到結果」，接上 App 接的那個函式（AzuLateAsk），
 * 只把「拿字串」和「顯示對話框」換成假的；App.kt 的接線另外釘住。
 */
class AzuLateAskTest {
    private val said = ArrayList<String>()

    @Before
    fun setUp() {
        AzuSystemAsk.resetForTest()
        AzuTrashReconcile.resetForTest()
        said.clear()
        // 同 App.kt：晚到的非刪除結果交給 AzuLateAsk
        AzuSystemAsk.onLateOther = { screen, answer -> AzuLateAsk.tellWith(screen, answer, { "操作中斷" }) { said.add(it) } }
    }

    @After
    fun tearDown() {
        AzuSystemAsk.resetForTest()
        AzuTrashReconcile.resetForTest()
    }

    /** 送出一個系統畫面、畫面被系統重建（舊的收掉），回傳新畫面收結果要用的請求碼 */
    private fun sentThenRecreated(kind: Kind, screen: Screen, answers: MutableList<Answer>): Int {
        val before = Any()
        val ask = AzuSystemAsk.submit(before, kind, { AzuSystemAsk.markSent(it) }) { answers.add(it) }
        AzuSystemAsk.ownerPaused(before)
        AzuSystemAsk.ownerGone(before)
        return AzuAskCode.make(ask.id, screen)
    }

    /** 新畫面的 onActivityResult（同 BaseSimpleActivity.azuOnSystemResult） */
    private fun arrives(code: Int, ok: Boolean, picked: Boolean = false): Boolean {
        var applied = false
        val handled = AzuSystemAsk.onSystemResult(Any(), code, ok, picked) { _, _ -> applied = true }
        assertFalse("晚到的結果什麼都不能動", applied)
        return handled
    }

    @Test
    fun writeAllowedAfterTheScreenWasRecreated_theUserIsToldOnce() {
        val answers = ArrayList<Answer>()
        val code = sentThenRecreated(Kind.WRITE, Screen.WRITE, answers)
        assertEquals("原本的操作已經當成結果不明結束了", listOf(Answer.UNKNOWN), answers)
        assertTrue(said.isEmpty())

        assertFalse(arrives(code, ok = true))
        assertEquals("使用者按了允許、卻不會接著做：要說", listOf("操作中斷"), said)
        assertEquals("原本的回呼不會再叫", 1, answers.size)
    }

    @Test
    fun cancelledAfterTheScreenWasRecreated_nothingIsSaid() {
        val code = sentThenRecreated(Kind.WRITE, Screen.WRITE, ArrayList())
        assertFalse(arrives(code, ok = false))
        assertTrue("按取消本來就是不做，不用說", said.isEmpty())
    }

    @Test
    fun folderPickedAfterTheScreenWasRecreated_isToldOnlyWhenAFolderWasReallyPicked() {
        val tree = sentThenRecreated(Kind.SAF_SDK30, Screen.TREE_SDK30, ArrayList())
        assertFalse(arrives(tree, ok = true, picked = false))
        assertTrue("沒選到資料夾就回來：等於取消", said.isEmpty())
        assertFalse(arrives(tree, ok = true, picked = true))
        assertEquals(listOf("操作中斷"), said)
    }

    @Test
    fun lateDeleteAnswer_goesToTheTrashRecords_notToThisNotice() {
        val trash = ArrayList<Pair<Int, Answer>>()
        AzuSystemAsk.onLate = { id, answer -> trash.add(id to answer) }
        val code = sentThenRecreated(Kind.DELETE, Screen.DELETE, ArrayList())
        assertFalse(arrives(code, ok = true))
        assertEquals("刪除確認照編號交給回收桶的處理中紀錄", listOf(AzuAskCode.idOf(code) to Answer.YES), trash)
        assertTrue("不另外跳「操作中斷」（照片已經照他按的刪了，回收桶那份由結算處理）", said.isEmpty())
    }

    @Test
    fun shouldTell_onlyForAnAllowThatWillNotBeActedOn() {
        val tells = Screen.values().filter { AzuLateAsk.shouldTell(it, Answer.YES) }.toSet()
        assertEquals(
            setOf(Screen.SD, Screen.OTG, Screen.ANDROID_DIR, Screen.TREE_SDK30, Screen.CREATE_SDK30, Screen.WRITE, Screen.RECOVERABLE),
            tells
        )
        for (screen in Screen.values()) {
            assertFalse(AzuLateAsk.shouldTell(screen, Answer.NO))
            assertFalse(AzuLateAsk.shouldTell(screen, Answer.UNKNOWN))
        }
        // 不用說的：連字串都不去拿
        AzuLateAsk.tellWith(Screen.WRITE, Answer.NO, { throw AssertionError("不該拿字串") }) { throw AssertionError("不該說") }
        AzuLateAsk.tellWith(Screen.DELETE, Answer.YES, { throw AssertionError("不該拿字串") }) { throw AssertionError("不該說") }
    }

    @Test
    fun app_isWiredToTheQueue_andTheTextExistsInBothLanguages() {
        val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
        val app = File(main, "kotlin/org/fossify/gallery/App.kt").readText().replace("\r\n", "\n")
        val late = app.indexOf("org.fossify.commons.helpers.AzuSystemAsk.onLate = { id, answer -> org.fossify.gallery.azu.AzuTrashReconcile.lateResult(this, id, answer) }")
        val other = app.indexOf("org.fossify.commons.helpers.AzuSystemAsk.onLateOther = { screen, answer -> org.fossify.gallery.azu.AzuLateAsk.tell(this, screen, answer) }")
        assertTrue(late >= 0)
        assertTrue(other > late)
        val code = File(main, "kotlin/org/fossify/gallery/azu/AzuLateAsk.kt").readText().replace("\r\n", "\n")
        // tell 就是 tellWith 接上真的字串和對話框（對話框：字多、要讓使用者看清楚，不是一閃而過的提示）
        assertTrue(code.contains("tellWith(screen, answer, { context.getString(R.string.azu_ask_interrupted) }) { AzuNotice.postDialog(it) }"))
        for (values in listOf("values", "values-zh-rTW")) {
            val xml = File(main, "res/$values/azu_strings.xml").readText()
            assertTrue(values, Regex("""<string name="azu_ask_interrupted">[^<]{10,}</string>""").containsMatchIn(xml))
        }
        val zh = File(main, "res/values-zh-rTW/azu_strings.xml").readText()
        val text = Regex("""<string name="azu_ask_interrupted">([^<]*)</string>""").find(zh)!!.groupValues[1]
        assertTrue("要說得出發生什麼事、該怎麼辦", text.contains("沒有做完") && text.contains("再做一次"))
    }
}
