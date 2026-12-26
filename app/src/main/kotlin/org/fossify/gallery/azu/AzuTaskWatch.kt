package org.fossify.gallery.azu

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Bundle
import java.util.Collections
import java.util.WeakHashMap

/**
 * azu27 第七輪（原則 1）：系統刪除確認框是開在送出的那個畫面所在的「工作」（最近使用清單裡的一格）裡的。
 * 結果收不到的時候，這裡幫忙看「那個工作裡現在還有沒有系統畫面」：
 * - 工作整個不在了（被滑掉、結束了）→ 裡面的系統畫面也一起沒了；
 * - 工作還在，但裡面的畫面數等於這個 App 自己還活著的畫面數、最上面那個也是這個 App 的 → 沒有系統畫面；
 * - 其他（數不出來、多出別人的畫面、查的時候出錯）→ 當成可能還有。
 *
 * 只是「現在沒有系統畫面」還不夠：使用者可能剛按了允許、系統還在背景刪檔。所以 [AzuTrashReconcile] 要隔 10 分鐘
 * 連續兩次都確認沒有才算那個請求結束了。
 */
object AzuTaskWatch : Application.ActivityLifecycleCallbacks {
    /** 這個行程裡還活著（建立了、還沒 onDestroy）的畫面 */
    private val alive: MutableSet<Activity> = Collections.newSetFromMap(WeakHashMap())

    @Volatile
    private var registered = false

    fun register(app: Application) {
        if (registered) return
        registered = true
        app.registerActivityLifecycleCallbacks(this)
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        synchronized(alive) { alive.add(activity) }
    }

    override fun onActivityDestroyed(activity: Activity) {
        synchronized(alive) { alive.remove(activity) }
    }

    override fun onActivityStarted(activity: Activity) {}
    override fun onActivityResumed(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivityStopped(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}

    @Suppress("DEPRECATION")
    private fun idOf(info: ActivityManager.RecentTaskInfo): Int =
        if (Build.VERSION.SDK_INT >= 29) info.taskId else info.persistentId

    private fun manager(context: Context): ActivityManager? =
        context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager

    /**
     * 送出系統確認的 [activity] 所在的工作編號——是這個 App 自己的工作才回傳；從別的 App 開進來（畫面在別人的工作裡）、
     * 查不到，回傳 −1（那種工作之後看不到裡面，只能等結果回來或重新開機）。
     */
    fun ownTaskOf(activity: Activity): Int = try {
        val id = activity.taskId
        val mine = id >= 0 && manager(activity)?.appTasks?.any { idOf(it.taskInfo) == id } == true
        if (mine) id else -1
    } catch (e: Exception) {
        -1
    }

    /** 這個 App 在 [taskId] 那個工作裡還活著、沒在結束的畫面有幾個 */
    private fun oursIn(taskId: Int): Int = synchronized(alive) {
        alive.count {
            try {
                !it.isFinishing && !it.isDestroyed && it.taskId == taskId
            } catch (e: Exception) {
                false
            }
        }
    }

    fun probe(context: Context, taskId: Int): AzuTrashReconcile.TaskProbe {
        if (taskId < 0) return AzuTrashReconcile.TaskProbe.UNKNOWN
        return try {
            val tasks = manager(context)?.appTasks ?: return AzuTrashReconcile.TaskProbe.UNKNOWN
            val info = tasks.map { it.taskInfo }.firstOrNull { idOf(it) == taskId } ?: return AzuTrashReconcile.TaskProbe.GONE
            val ours = oursIn(taskId)
            val result = decide(info.numActivities, info.topActivity?.packageName, context.packageName, ours)
            android.util.Log.i("AzuTrash", "工作 $taskId：畫面 ${info.numActivities} 個、自己的 $ours 個、最上面 ${info.topActivity?.shortClassName} → $result")
            result
        } catch (e: Exception) {
            AzuTrashReconcile.TaskProbe.UNKNOWN
        }
    }

    /**
     * 工作還在的時候怎麼判斷（[numActivities] 工作裡的畫面數、[topPackage] 最上面那個畫面是哪個 App 的、
     * [ours] 這個 App 自己在裡面還活著的畫面數）。單元測試直接測這個。
     *
     * azu27 第八輪（Codex 第 7 項）：兩個數字要**剛好一樣**才算「只剩自己的畫面」。原本是「系統說的畫面數 ≤ 自己數到的」就算——
     * 兩個數字不是同一瞬間拿的，畫面重建到一半自己會多數到一個（舊的還沒結束、新的已經建了），這時系統確認框
     * 明明還在（系統說 2 個：自己 1 個＋確認框），自己數到 2 個，就被當成沒有系統畫面了。對不上就是看不出來。
     */
    fun decide(numActivities: Int, topPackage: String?, ownPackage: String, ours: Int): AzuTrashReconcile.TaskProbe = when {
        numActivities < 0 || ours < 0 -> AzuTrashReconcile.TaskProbe.UNKNOWN
        // 兩邊數到的不一樣：多出來的可能是系統確認框，少的是數的時候畫面正在變
        numActivities != ours -> AzuTrashReconcile.TaskProbe.UNKNOWN
        // 工作只是留在最近使用清單裡、裡面沒有任何畫面在跑（自己也沒有畫面活著）
        numActivities == 0 -> AzuTrashReconcile.TaskProbe.ONLY_OURS
        topPackage == null || topPackage != ownPackage -> AzuTrashReconcile.TaskProbe.UNKNOWN
        else -> AzuTrashReconcile.TaskProbe.ONLY_OURS
    }
}
