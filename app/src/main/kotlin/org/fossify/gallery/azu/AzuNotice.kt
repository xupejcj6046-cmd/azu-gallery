package org.fossify.gallery.azu

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import org.fossify.commons.databinding.DialogMessageBinding
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.setupDialogStuff
import java.io.File
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * azu27 第六輪（原則 4）：開 App 時在背景救回照片的結果，要讓使用者看得到。
 *
 * 救回在行程一開始就在背景跑，那時候可能還停在啟動畫面（Android 9 平板冷啟動要十幾秒，提示跳完了主畫面還沒出來），
 * 也可能行程是被別的事叫起來、根本沒有畫面，直接用 App 的 context 跳提示，使用者不一定看得到，或跳在別的 App 上面。
 * 所以先記著，等這個 App 的畫面在前面（onResume）才用那個畫面顯示；已經有畫面在前面就馬上顯示。
 *
 * azu27 第七輪（Codex 第 30 項）：分兩種。
 * - [post]：一般提示（回收桶整理的結果這類），照舊跳一下；行程在顯示前就結束的話會漏掉。
 * - [postImportant]：一定要讓使用者看到的（照片救回、匯出到哪裡、還有幾張沒救回）。存到檔案、用對話框顯示，
 *   按「確定」才算看過；行程在顯示前就結束、對話框沒按確定就被關掉，下次開 App、下一個畫面再顯示。
 *   原本這些也只記在記憶體、跳一下就沒了，而且「還有沒救回的」根本沒說。
 *
 * azu27 第八輪（Codex 第 28 項、Claude 小 9）：
 * - 多一種 [postDialog]：要讓使用者看清楚、但不用留到下次開 App 的話（回收桶為什麼動不了、為什麼暫停）。
 *   用對話框，不存檔。這些原本是一閃而過的提示，字多，Android 12 以上還會被截短。
 * - 對話框不能用返回鍵關掉（只有「確定」）。原本按返回鍵會關掉、又不算看過，之後每回到一個畫面就再跳一次。
 * - 對話框開著的時候畫面被系統重建（轉螢幕、分割畫面）或被關掉：對話框跟著沒了，要能在下一個畫面再顯示。
 *   原本只靠「對話框關掉時」的通知把旗標放下來，這種情況收不到通知，旗標一直立著，之後整個行程都不再顯示。
 */
object AzuNotice {
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** 還沒顯示的提示（只在主執行緒碰） */
    private val pending = ArrayList<String>()
    private var resumed: WeakReference<Activity>? = null

    /** 重要通知存檔的地方（[init] 設定）；還沒設定的只記在記憶體 */
    @Volatile
    private var store = Store(null)

    /** 這次開著的期間要用對話框講的話（不存檔；只在主執行緒碰）。見 [postDialog] */
    private val spoken = ArrayList<String>()

    /** 對話框現在開在哪個畫面上（只在主執行緒碰） */
    private var dialog: WeakReference<android.app.Dialog>? = null
    private var dialogHost: WeakReference<Activity>? = null

    /** App 啟動時設定一次：讀進上次還沒按確定的通知 */
    fun init(file: File) {
        val old = store
        val fresh = Store(file)
        // 設定之前就有人發的（照理沒有）不能漏掉
        old.all().forEach { fresh.add(it) }
        store = fresh
    }

    /** 任何執行緒都可以叫 */
    fun post(text: String) {
        main.post {
            pending.add(text)
            resumed?.get()?.let { showPending(it) }
        }
    }

    /**
     * 一定要讓使用者看到的通知（任何執行緒都可以叫；會寫檔，不要在主執行緒叫）。
     * 回傳有沒有確實存進檔案（azu27 第十三輪：存下來了，之後行程被砍掉也會在下次開 App 顯示；沒存下來的只在這次開著的期間顯示得出來）
     */
    fun postImportant(text: String): Boolean {
        if (text.isBlank()) return false
        val saved = store.add(text)
        main.post { resumed?.get()?.let { showImportant(it) } }
        return saved
    }

    /**
     * 要讓使用者看清楚、但不用留到下次開 App 的話：用對話框顯示，按「確定」才關（任何執行緒都可以叫）。
     * 行程在顯示前就結束的話會漏掉（要留到下次的用 [postImportant]）。
     */
    fun postDialog(text: String) {
        if (text.isBlank()) return
        main.post {
            if (text !in spoken) spoken.add(text)
            // 一直沒有畫面可以顯示（行程在背景）也不會無限長：只留最新的幾則
            while (spoken.size > Store.KEEP) spoken.removeAt(0)
            resumed?.get()?.let { showImportant(it) }
        }
    }

    /** 畫面 onResume（主執行緒） */
    fun onResume(activity: Activity) {
        resumed = WeakReference(activity)
        showPending(activity)
        showImportant(activity)
    }

    /** 畫面 onPause（主執行緒） */
    fun onPause(activity: Activity) {
        if (resumed?.get() === activity) resumed = null
    }

    private fun showPending(activity: Activity) {
        if (pending.isEmpty() || activity.isFinishing || activity.isDestroyed) return
        val text = pending.joinToString("\n")
        pending.clear()
        Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
    }

    /**
     * 現在可以開新的對話框嗎（純判斷）：沒有開著的；或開著的那個畫面已經結束了（轉螢幕重建、被關掉——對話框跟著沒了，
     * 而且這種情況不會收到「對話框關掉了」的通知）
     */
    fun mayOpen(open: Boolean, hostAlive: Boolean): Boolean = !open || !hostAlive

    /** 對話框要顯示的內容：存檔的重要通知在前、這次要講的在後；一模一樣的只留一則（純函式） */
    fun merged(important: List<String>, said: List<String>): List<String> = (important + said).distinct()

    private fun showImportant(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        val host = dialogHost?.get()
        if (!mayOpen(dialog?.get()?.isShowing == true, host != null && !host.isFinishing && !host.isDestroyed)) return
        val shown = store.all()
        val said = ArrayList(spoken)
        val texts = merged(shown, said)
        if (texts.isEmpty()) return
        try {
            val view = DialogMessageBinding.inflate(activity.layoutInflater, null, false)
            view.message.text = texts.joinToString("\n\n")
            val builder = activity.getAlertDialogBuilder()
                // 按了確定才算看過：只拿掉這次顯示的那幾則（顯示期間新來的留著，下次再顯示）
                .setPositiveButton(org.fossify.commons.R.string.ok) { _, _ ->
                    spoken.removeAll(said.toSet())
                    Thread { store.confirm(shown) }.start()
                }
                .setOnDismissListener { closed ->
                    // 只認現在記著的那一個：舊畫面上那個晚到的通知，不能把新開的這個的紀錄清掉（不然會再疊一個上去）
                    if (dialog?.get() === closed) {
                        dialog = null
                        dialogHost = null
                    }
                }
            activity.setupDialogStuff(view.root, builder, cancelOnTouchOutside = false) { opened ->
                // 不能用返回鍵關掉（只有「確定」）：原本按返回鍵會關掉、又不算看過，之後每回到一個畫面就再跳一次
                opened.setCancelable(false)
                dialog = WeakReference(opened)
                dialogHost = WeakReference(activity)
            }
        } catch (ignored: Exception) {
            dialog = null
            dialogHost = null
        }
    }

    /**
     * 還沒按確定的重要通知（一行一則，寫進檔案才算數；檔案不在 = 沒有）。不碰 Android，單元測試直接跑。
     * [file] 是 null 的只記在記憶體。
     */
    class Store(private val file: File?) {
        private val items = ArrayList<String>()

        init {
            try {
                if (file != null && file.isFile) {
                    file.readText(Charsets.UTF_8).split("\n").filter { it.isNotEmpty() }
                        .forEach { items.add(AzuTrashJournal.Entry.unescape(it)) }
                }
            } catch (ignored: Exception) {
            }
        }

        fun all(): List<String> = synchronized(items) { ArrayList(items) }

        /**
         * 加一則（一模一樣的已經在等就不重複加）；最多留 [KEEP] 則，超過丟掉最舊的。
         * 回傳這一則有沒有確實存進檔案（azu27 第十三輪）：一模一樣的已經在等的也再存一次（上次可能沒存成）；只記在記憶體的是 false
         */
        fun add(text: String): Boolean {
            synchronized(items) {
                if (text.isBlank()) return false
                if (text !in items) {
                    items.add(text)
                    while (items.size > KEEP) items.removeAt(0)
                }
                return save()
            }
        }

        /** 使用者按了確定：拿掉顯示過的 [shown]（期間新加的留著） */
        fun confirm(shown: List<String>) {
            synchronized(items) {
                shown.forEach { items.remove(it) }
                save()
            }
        }

        /** 寫進檔案；回傳寫成了沒有（沒有檔案、寫不進去是 false） */
        private fun save(): Boolean {
            val f = file ?: return false
            val part = File(f.parentFile, f.name + ".part")
            try {
                if (items.isEmpty()) {
                    f.delete()
                    return true
                }
                f.parentFile?.mkdirs()
                FileOutputStream(part).use {
                    it.write(items.joinToString("\n") { line -> AzuTrashJournal.Entry.escape(line) }.toByteArray(Charsets.UTF_8))
                    it.flush()
                    it.fd.sync()
                }
                Files.move(part.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                return true
            } catch (ignored: Exception) {
                // 寫不進去：這次開著的期間還是顯示得出來（在記憶體裡）；寫到一半的那份不留
                part.delete()
                return false
            }
        }

        companion object {
            const val KEEP = 20
        }
    }
}
