package org.fossify.gallery.azu

import android.content.Context
import org.fossify.commons.helpers.AzuAskCode
import org.fossify.commons.helpers.AzuSystemAsk
import org.fossify.gallery.R

/**
 * azu27 第八輪（Codex 第 21 項）：系統畫面（寫入授權、資料夾授權）開著的時候，送出它的畫面被系統重建（轉螢幕、分割畫面），
 * 或整個 App 被系統收掉；使用者之後按了允許，結果回到新的畫面，可是原本要接著做的事（改名、存檔、縮小…）早就結束了，不會再做。
 * 原本什麼都不說：使用者按了允許，卻什麼事都沒發生。現在跟他說操作中斷了，請再做一次。
 *
 * 不自動接著做：畫面重建之後，原本那次操作的東西（要存的內容、選的那幾張）已經不在了，照舊資料硬做比不做危險。
 */
object AzuLateAsk {
    /** 這三種不說：刪除確認由回收桶的處理中紀錄結算（AzuTrashReconcile）；丟系統垃圾桶是系統自己做完的；媒體管理權限的設定頁沒有要接著做的事 */
    private val QUIET = setOf(AzuAskCode.Screen.DELETE, AzuAskCode.Screen.TRASH, AzuAskCode.Screen.MANAGE_MEDIA)

    /** 要不要說（純判斷）：使用者真的按了允許的才說（按取消本來就是不做） */
    fun shouldTell(screen: AzuAskCode.Screen, answer: AzuSystemAsk.Answer): Boolean =
        answer == AzuSystemAsk.Answer.YES && screen !in QUIET

    /** App.kt 接在 [AzuSystemAsk.onLateOther] 上的就是這個。哪個執行緒叫都可以 */
    fun tell(context: Context, screen: AzuAskCode.Screen, answer: AzuSystemAsk.Answer) =
        tellWith(screen, answer, { context.getString(R.string.azu_ask_interrupted) }) { AzuNotice.postDialog(it) }

    /** [tell] 的本體：要說的才去拿字串、才說（單元測試把字串和「說」換成假的，直接跑） */
    internal fun tellWith(screen: AzuAskCode.Screen, answer: AzuSystemAsk.Answer, text: () -> String, say: (String) -> Unit) {
        if (!shouldTell(screen, answer)) return
        say(text())
    }
}
