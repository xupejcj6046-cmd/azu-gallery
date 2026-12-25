package org.fossify.commons.helpers

import java.security.SecureRandom
import java.util.Locale

/**
 * 阿梓相簿：分辨「相簿自己開的畫面」跟「別的 App 送進來的 Intent」（紅隊 12/25 第 1、3 項）。
 *
 * 看圖頁、編輯頁、單張看圖頁對外開放，`skip_authentication`、`real_file_path_2`、`is_from_gallery`
 * 這些旗標外面都帶得進來，所以不能拿旗標判斷。改成相簿自己開畫面時，把一次性的隨機代號
 * 放進 Intent（[EXTRA]），代號只存在這個 App 的記憶體裡、而且綁定那一個檔案路徑；
 * 收到的畫面核對「代號是這個 App 發的、路徑對得上」才算自己人。
 * 別的 App 猜不到代號；就算相簿把代號一起交給外部的播放器（「用預設 App 開影片」），
 * 也只對那一個已經交給它的檔案有效。App 被系統關掉後代號全部作廢（重開會再問一次密碼，安全那一邊）。
 *
 * 純邏輯、不碰 Android，才能用一般單元測試驗（見 AzuInternalPassTest）。
 */
object AzuInternalPass {
    const val EXTRA = "azu_internal_pass"
    private const val MAX_TOKENS = 256

    private val random = SecureRandom()
    private val issued = LinkedHashMap<String, String>() // 代號 → 綁定的路徑（正規化後）

    @Synchronized
    fun issue(path: String): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        val token = bytes.joinToString("") { "%02x".format(it) }
        issued[token] = AzuPathKey.of(path)
        while (issued.size > MAX_TOKENS) issued.remove(issued.keys.first())
        return token
    }

    /** 代號是這個 App 發的，而且綁的就是這個路徑（寫法不同但指同一個檔也算） */
    @Synchronized
    fun allows(token: String?, path: String?): Boolean {
        if (token.isNullOrEmpty() || path.isNullOrEmpty()) return false
        val bound = issued[token] ?: return false
        return bound.isNotEmpty() && bound == AzuPathKey.of(path)
    }

    /** 只給測試用 */
    @Synchronized
    internal fun clearForTest() = issued.clear()
}

/**
 * 阿梓相簿：把同一個位置的不同寫法變成同一個比對用的鍵（紅隊 12/25 第 4 項）。
 * `/sdcard/…`、`/storage/self/primary/…`、`/mnt/user/0/primary/…`、`/data/media/0/…` 都是 `/storage/emulated/0/…`；
 * `./`、`../`、連續斜線、結尾斜線、`file://` 都拿掉；大小寫不分（手機的共用儲存空間本來就不分大小寫）。
 */
object AzuPathKey {
    fun of(path: String): String {
        var p = path.trim()
        if (p.startsWith("file://")) p = p.removePrefix("file://")
        if (!p.startsWith("/")) return ""
        val parts = ArrayList<String>()
        for (segment in p.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> parts.add(segment)
            }
        }
        var joined = "/" + parts.joinToString("/")
        joined = mapAlias(joined)
        return joined.lowercase(Locale.ROOT)
    }

    /** path 在 folder 裡面（含更深的子資料夾），兩邊都先正規化 */
    fun isInside(path: String, folder: String): Boolean {
        val p = of(path)
        val f = of(folder)
        return p.isNotEmpty() && f.isNotEmpty() && f != "/" && p.startsWith("$f/")
    }

    /** 從這個路徑一路往上的每一層資料夾（不含自己）：「/a/b/c.jpg」→「/a/b」「/a」 */
    fun parents(path: String): List<String> {
        val result = ArrayList<String>()
        var current = path.trimEnd('/')
        while (true) {
            val cut = current.lastIndexOf('/')
            if (cut <= 0) break
            current = current.substring(0, cut)
            result.add(current)
        }
        return result
    }

    private val aliases = listOf(
        Regex("^/sdcard(?=/|$)") to "/storage/emulated/0",
        Regex("^/mnt/sdcard(?=/|$)") to "/storage/emulated/0",
        Regex("^/storage/self/primary(?=/|$)") to "/storage/emulated/0",
        Regex("^/storage/emulated/legacy(?=/|$)") to "/storage/emulated/0",
        Regex("^/mnt/user/(\\d+)/primary(?=/|$)") to "/storage/emulated/$1",
        Regex("^/mnt/user/(\\d+)/emulated/(\\d+)(?=/|$)") to "/storage/emulated/$2",
        Regex("^/mnt/runtime/[a-z]+/emulated/(\\d+)(?=/|$)") to "/storage/emulated/$1",
        Regex("^/data/media/(\\d+)(?=/|$)") to "/storage/emulated/$1",
        Regex("^/mnt/media_rw/([^/]+)(?=/|$)") to "/storage/$1",
        Regex("^/data/data(?=/|$)") to "/data/user/0",
    )

    private fun mapAlias(path: String): String {
        for ((regex, replacement) in aliases) {
            if (regex.containsMatchIn(path)) return regex.replaceFirst(path, replacement)
        }
        return path
    }
}

/**
 * 阿梓相簿：照片在不在上鎖的資料夾裡——路徑先正規化，再一路往上查，任何一層上鎖都算（紅隊 12/25 第 4 項）。
 * 回傳設定檔裡記的那個上鎖資料夾（原本的寫法，拿去查密碼用）；沒上鎖回傳 null。
 * 只用在別的 App 帶進來的路徑；相簿自己的資料夾畫面照原本只看那一層。
 */
object AzuLockedPath {
    fun lockedFolderFor(filePath: String, protectedFolders: Collection<String>): String? {
        if (protectedFolders.isEmpty() || filePath.isBlank()) return null
        val byKey = HashMap<String, String>()
        for (folder in protectedFolders) {
            val key = AzuPathKey.of(folder)
            if (key.isNotEmpty() && key != "/") byKey.putIfAbsent(key, folder)
        }
        val fileKey = AzuPathKey.of(filePath)
        if (fileKey.isEmpty()) return null
        for (parent in AzuPathKey.parents(fileKey)) {
            byKey[parent]?.let { return it }
        }
        return null
    }
}
