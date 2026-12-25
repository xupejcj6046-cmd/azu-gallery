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
 * Codex 審查 12/25 第 1 項：代號只放進「確定會由相簿自己接」的 Intent（指定自己的套件，見 commons 的
 * Intent.azuStampInternal），不放進選擇器或交給別的 App 的 Intent；收到的畫面用 [consume] 核對，核對一次就作廢，
 * 不能重複拿來用。畫面轉向、被系統收掉再回來時，改用畫面自己存的狀態（別的 App 改不到）。
 * App 被系統關掉後代號全部作廢（重開會再問一次密碼，安全那一邊）。
 *
 * 除了時鐘（開機後經過的時間，測試會換掉）都是純邏輯，才能用一般單元測試驗（見 AzuInternalPassTest）。
 */
object AzuInternalPass {
    const val EXTRA = "azu_internal_pass"
    private const val MAX_TOKENS = 256
    /** 代號發出去之後多久內要用掉（開畫面、等權限都夠；過了就當外面來的，再問一次密碼） */
    const val LIFETIME_MS = 60_000L

    private val random = SecureRandom()
    private class Issued(val pathKey: String, val at: Long)
    private val issued = LinkedHashMap<String, Issued>() // 代號 → 綁定的路徑（正規化後）、發出的時間

    /**
     * 開機後經過的時間（Codex 複審 12/25 第 5 項：不用系統時間，使用者或別的 App 把時間往回調也不會讓舊代號復活）。
     * 只給測試換時鐘（一般單元測試沒有 Android 的 SystemClock）。
     */
    internal var clock: () -> Long = { android.os.SystemClock.elapsedRealtime() }

    @Synchronized
    fun issue(path: String): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        val token = bytes.joinToString("") { "%02x".format(it) }
        issued[token] = Issued(AzuPathKey.of(path), clock())
        while (issued.size > MAX_TOKENS) issued.remove(issued.keys.first())
        return token
    }

    /**
     * 代號是這個 App 發的，而且綁的就是這個路徑（寫法不同但指同一個檔也算）：回傳 true，代號同時作廢（只能用一次）。
     * 路徑對不上也作廢（拿別的檔來試的，這個代號就不能再用）。
     */
    @Synchronized
    fun consume(token: String?, path: String?): Boolean {
        if (token.isNullOrEmpty()) return false
        val bound = issued.remove(token) ?: return false
        if (path.isNullOrEmpty()) return false
        val age = clock() - bound.at
        if (age < 0 || age > LIFETIME_MS) return false
        return bound.pathKey.isNotEmpty() && bound.pathKey == AzuPathKey.of(path)
    }

    /** 兩個路徑指的是同一個檔（寫法不同也算） */
    fun samePath(a: String?, b: String?): Boolean {
        if (a.isNullOrEmpty() || b.isNullOrEmpty()) return false
        val key = AzuPathKey.of(a)
        return key.isNotEmpty() && key == AzuPathKey.of(b)
    }

    /**
     * azu27 審查（Claude 第 3 項）：[paths] 裡有沒有跟 [target] 同一個檔的（結果跟一張一張 [samePath] 一樣）。
     * 先用字串直接比（清單和要看的這張通常來自同一個地方，幾乎都是這種）；比不到才算正規化的鍵，要看的這張只算一次。
     * 原本每一張都算兩次 [AzuPathKey.of]（十幾個正規式），上萬張在主執行緒會卡
     */
    fun containsSamePath(paths: Iterable<String?>, target: String?): Boolean {
        if (target.isNullOrEmpty()) return false
        val key = AzuPathKey.of(target)
        if (key.isEmpty()) return false
        if (paths.any { it == target }) return true
        return paths.any { !it.isNullOrEmpty() && AzuPathKey.of(it) == key }
    }

    /** 只給測試用 */
    @Synchronized
    internal fun clearForTest() {
        issued.clear()
        clock = { System.nanoTime() / 1_000_000 }
    }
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
        // 審查 12/25 G2：/proc/self/root/…、/proc/<pid>/root/…、/proc/self/cwd/…（App 的工作目錄是根目錄）都是同一個檔
        Regex("^/proc/(self|thread-self|\\d+)/(root|cwd)(?=/|$)") to "",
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
        // 換完可能又是另一種寫法（/proc/self/root/sdcard/…），多換幾輪直到不變
        var current = path
        repeat(5) {
            val before = current
            for ((regex, replacement) in aliases) {
                if (regex.containsMatchIn(current)) {
                    current = regex.replaceFirst(current, replacement).ifEmpty { "/" }
                    break
                }
            }
            if (current == before) return current
        }
        return current
    }
}

/**
 * 阿梓相簿：照片在不在上鎖的資料夾裡——路徑先正規化，再一路往上查，任何一層上鎖都算（紅隊 12/25 第 4 項）。
 * 回傳設定檔裡記的那個上鎖資料夾（原本的寫法，拿去查密碼用）；沒上鎖回傳 null。
 * 只用在別的 App 帶進來的路徑；相簿自己的資料夾畫面照原本只看那一層。
 */
object AzuLockedPath {
    /** 換完寫法還是 /proc 底下的路徑（例如 /proc/self/fd/3）：看不出真正指到哪，外來的一律不收（審查 12/25 G2） */
    fun refused(filePath: String): Boolean {
        val key = AzuPathKey.of(filePath)
        return key == "/proc" || key.startsWith("/proc/")
    }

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
