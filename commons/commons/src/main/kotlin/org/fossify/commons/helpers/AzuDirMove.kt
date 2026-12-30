package org.fossify.commons.helpers

/**
 * Azu 相簿 12/30 走查（平板 Android 9）：App 裡把資料夾改名，系統媒體庫只改了資料夾自己那一筆，
 * 裡面每張照片的紀錄還留在舊路徑（實測改名一次就多 9 筆舊路徑，改回來後舊名字那 9 筆一直留著）。
 * Android 11 以上系統改名時自己會更新，這裡只給 Android 8～10 用：裡面的紀錄搬到新路徑，搬不了的（新路徑已經有紀錄、檔案不在了）拿掉。
 * 舊路徑上又有檔案的（改名後馬上有人放了同名檔）不動，交給掃描。
 */
object AzuDirMove {
    sealed class Action {
        data class Move(val id: Long, val newPath: String) : Action()
        data class Drop(val id: Long) : Action()
    }

    /** 給 SQL 的 LIKE 用（搭配 ESCAPE '\'）：資料夾名稱裡的 % _ \ 不當萬用字元 */
    fun likeChildren(dir: String): String {
        val escaped = dir.trimEnd('/').replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        return "$escaped/%"
    }

    /** 舊資料夾裡的路徑換成新資料夾的；不在舊資料夾裡的回 null */
    fun movedPath(oldDir: String, newDir: String, path: String): String? {
        val from = oldDir.trimEnd('/') + "/"
        if (!path.startsWith(from)) return null
        return newDir.trimEnd('/') + "/" + path.substring(from.length)
    }

    /**
     * [rows]：媒體庫裡舊資料夾底下的紀錄（id、路徑）；[listed]：新資料夾底下已經有紀錄的路徑；[exists]：路徑上現在有沒有檔案或資料夾
     */
    fun plan(rows: List<Pair<Long, String>>, oldDir: String, newDir: String, listed: Set<String>, exists: (String) -> Boolean): List<Action> {
        val taken = HashSet(listed)
        val out = ArrayList<Action>()
        rows.forEach { (id, path) ->
            val target = movedPath(oldDir, newDir, path) ?: return@forEach
            if (exists(path)) return@forEach
            if (target !in taken && exists(target)) {
                taken.add(target)
                out.add(Action.Move(id, target))
            } else {
                out.add(Action.Drop(id))
            }
        }
        return out
    }
}
