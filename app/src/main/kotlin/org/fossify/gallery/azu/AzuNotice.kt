package org.fossify.gallery.azu

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.lang.ref.WeakReference

/**
 * azu27 第六輪（原則 4）：開 App 時在背景救回照片的結果，要讓使用者看得到。
 *
 * 救回在行程一開始就在背景跑，那時候可能還停在啟動畫面（Android 9 平板冷啟動要十幾秒，提示跳完了主畫面還沒出來），
 * 也可能行程是被別的事叫起來、根本沒有畫面，直接用 App 的 context 跳提示，使用者不一定看得到，或跳在別的 App 上面。
 * 所以先記著，等這個 App 的畫面在前面（onResume）才用那個畫面顯示；已經有畫面在前面就馬上顯示。
 * 行程在顯示前就結束的話這則提示會漏掉（照片已經救回或匯出，不影響照片本身）。
 */
object AzuNotice {
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** 還沒顯示的提示（只在主執行緒碰） */
    private val pending = ArrayList<String>()
    private var resumed: WeakReference<Activity>? = null

    /** 任何執行緒都可以叫 */
    fun post(text: String) {
        main.post {
            pending.add(text)
            resumed?.get()?.let { showPending(it) }
        }
    }

    /** 畫面 onResume（主執行緒） */
    fun onResume(activity: Activity) {
        resumed = WeakReference(activity)
        showPending(activity)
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
}
