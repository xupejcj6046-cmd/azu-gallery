package org.fossify.gallery.azu

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Azu 相簿 azu24：圖床個人上傳金鑰（azk_ 開頭＋40 個英數字）的保存。
 * - 用 Android Keystore 產生一把 AES-256-GCM 鑰匙（別名 azu_imgbed_v1，不能匯出；不設「要解鎖螢幕才能用」，背景排隊才傳得了），
 *   拿它加密金鑰，密文放在 noBackupFilesDir/azu_imgbed/key.bin：不放 SharedPreferences（會被雲端備份），也不放外部儲存空間。
 *   noBackupFilesDir 不會被 Google 雲端備份、Android 12 以上換機也不會搬；Keystore 的鑰匙本來就不會被備份。
 * - 解不開（換手機、從備份還原、Keystore 壞掉、清了螢幕鎖）＝當作沒有金鑰，請使用者重新貼；絕對不退回成明文存。
 * - 金鑰只在要送出請求的那一刻解密（[Store.load]），放在區域變數，不存進物件欄位、不放進 Intent 或 WorkManager 的工作參數。
 * - 畫面上只顯示前 8 碼（azk_ 加 4 個字，跟圖床「我的檔案」顯示的一樣）。那 4 個字另外存一份 hint（不含 azk_），
 *   顯示時不用解密，App 資料夾裡也搜不到 azk_ 開頭的字串。
 */
object AzuImgbedKey {
    private val FORMAT = Regex("^azk_[A-Za-z0-9]{40}$")
    const val PREFIX = "azk_"
    private const val DIR = "azu_imgbed"
    private const val KEY_FILE = "key.bin"
    private const val HINT_FILE = "hint"
    private const val ALIAS = "azu_imgbed_v1"
    private val MAGIC = byteArrayOf('A'.code.toByte(), 'Z'.code.toByte(), 'K'.code.toByte(), '1'.code.toByte())

    private val INVISIBLE = Regex("[\\u200B-\\u200D\\u2060\\uFEFF]")
    private val QUOTES = "\"'`“”‘’「」『』"
    private val AUTH_HEADER = Regex("(?i)^authorization\\s*[:：]\\s*")
    private val BEARER = Regex("(?i)^bearer(\\s+|(?=azk_)|$)")
    private val SPACES = Regex("\\s+")

    /**
     * 整理貼上的字（2026-12-13 使用者實測：網站唯一的複製按鈕給的是「Bearer azk_…」，貼進來一定格式錯）：
     * 去掉前後空白、換行、看不見的零寬字元、包住的引號，開頭的「Authorization:」「Bearer 」（不分大小寫），
     * 最後去掉中間所有空白（金鑰本身沒有空白，複製時被折行才會混進來）。格式要是 azk_ 加 40 個英數字。
     */
    fun normalize(input: String): String {
        var s = INVISIBLE.replace(input, "").trim().trim { it in QUOTES }.trim()
        s = AUTH_HEADER.replace(s, "")
        s = BEARER.replace(s, "")
        s = s.trim().trim { it in QUOTES }
        return SPACES.replace(s, "")
    }

    fun isValidFormat(key: String) = FORMAT.matches(key)

    /** 格式哪裡不對，好給具體的錯誤訊息；null＝格式對 */
    enum class Problem { EMPTY, NO_PREFIX, WRONG_LENGTH, BAD_CHAR }

    fun problem(key: String): Problem? = when {
        FORMAT.matches(key) -> null
        key.isEmpty() -> Problem.EMPTY
        !key.startsWith(PREFIX) -> Problem.NO_PREFIX
        !key.substring(PREFIX.length).all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' } -> Problem.BAD_CHAR
        else -> Problem.WRONG_LENGTH
    }

    /** azk_ 後面有幾個字（錯誤訊息用） */
    fun bodyLength(key: String) = if (key.startsWith(PREFIX)) key.length - PREFIX.length else key.length

    /** 加密、解密的方法（手機上用 Keystore；電腦上的測試換成一般的 AES） */
    interface Sealer {
        /** 回傳 iv 和密文 */
        fun seal(plain: ByteArray): Pair<ByteArray, ByteArray>

        /** 解不開就丟例外 */
        fun open(iv: ByteArray, cipherText: ByteArray): ByteArray

        /** 清除金鑰時把鑰匙也刪掉 */
        fun destroy()
    }

    enum class State { NONE, OK, BROKEN }

    class Store(private val dir: File, private val sealer: Sealer) {
        private val keyFile get() = File(dir, KEY_FILE)
        private val hintFile get() = File(dir, HINT_FILE)

        /** 存一把新的（呼叫前先檢查格式）；先寫暫存檔再換上，寫到一半被砍不會留下半個檔 */
        fun save(key: String) {
            require(isValidFormat(key))
            dir.mkdirs()
            val plain = key.toByteArray(Charsets.US_ASCII)
            try {
                val (iv, cipherText) = sealer.seal(plain)
                require(iv.size in 1..255)
                val tmp = File(dir, "$KEY_FILE.tmp")
                tmp.outputStream().use { out ->
                    out.write(MAGIC)
                    out.write(iv.size)
                    out.write(iv)
                    out.write(cipherText)
                }
                if (!tmp.renameTo(keyFile)) {
                    keyFile.delete()
                    if (!tmp.renameTo(keyFile)) throw java.io.IOException("rename")
                }
                hintFile.writeText(key.substring(PREFIX.length, PREFIX.length + 4))
            } finally {
                plain.fill(0)
            }
        }

        /** 解密讀回來；沒有存、或解不開（換機、Keystore 壞掉）回傳 null。只在要送出請求時呼叫 */
        fun load(): String? {
            val bytes = try {
                keyFile.takeIf { it.isFile }?.readBytes() ?: return null
            } catch (e: Exception) {
                return null
            }
            if (bytes.size < 6 || !bytes.copyOfRange(0, 4).contentEquals(MAGIC)) return null
            val ivLen = bytes[4].toInt() and 0xFF
            if (ivLen == 0 || 5 + ivLen >= bytes.size) return null
            val plain = try {
                sealer.open(bytes.copyOfRange(5, 5 + ivLen), bytes.copyOfRange(5 + ivLen, bytes.size))
            } catch (e: Throwable) {
                return null // 解不開就當作沒有金鑰，不退回明文
            }
            return try {
                String(plain, Charsets.US_ASCII).takeIf { isValidFormat(it) }
            } finally {
                plain.fill(0)
            }
        }

        /** 有沒有存、解不解得開（設定頁顯示用，會解密一次但不留下結果） */
        fun state(): State = when {
            !keyFile.isFile -> State.NONE
            load() != null -> State.OK
            else -> State.BROKEN
        }

        fun hasFile() = keyFile.isFile

        /** 真的解得開才算有金鑰（解密一次但不留下結果）；工作用它決定能不能解除「沒有金鑰」的暫停 */
        fun canUse(): Boolean = state() == State.OK

        /** 畫面上顯示的前 8 碼，例如 azk_AbCd */
        fun shortName(): String? = try {
            hintFile.takeIf { it.isFile }?.readText()?.take(4)?.let { PREFIX + it }
        } catch (e: Exception) {
            null
        }

        /** 刪掉加密檔、顯示用的前幾碼和 Keystore 裡的鑰匙 */
        fun clear() {
            keyFile.delete()
            File(dir, "$KEY_FILE.tmp").delete()
            hintFile.delete()
            try {
                sealer.destroy()
            } catch (ignored: Exception) {
            }
        }
    }

    fun store(context: Context) = Store(File(context.applicationContext.noBackupFilesDir, DIR), KeystoreSealer)

    /** 手機上的加密：Android Keystore 裡的 AES-256-GCM，鑰匙拿不出來 */
    object KeystoreSealer : Sealer {
        private const val TRANSFORM = "AES/GCM/NoPadding"

        private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

        private fun existingKey(): SecretKey? = keyStore().getKey(ALIAS, null) as? SecretKey

        private fun newKey(): SecretKey {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(true)
                    .setUserAuthenticationRequired(false) // 背景排隊要能用，不能要求解鎖螢幕
                    .build()
            )
            return generator.generateKey()
        }

        override fun seal(plain: ByteArray): Pair<ByteArray, ByteArray> {
            val cipher = Cipher.getInstance(TRANSFORM)
            try {
                cipher.init(Cipher.ENCRYPT_MODE, existingKey() ?: newKey())
            } catch (e: Exception) {
                // 舊的鑰匙壞了（例如 KeyPermanentlyInvalidatedException）：刪掉重產一把，反正要存新的金鑰
                destroy()
                cipher.init(Cipher.ENCRYPT_MODE, newKey())
            }
            return cipher.iv to cipher.doFinal(plain)
        }

        override fun open(iv: ByteArray, cipherText: ByteArray): ByteArray {
            val key = existingKey() ?: throw IllegalStateException("no key")
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            return cipher.doFinal(cipherText)
        }

        override fun destroy() {
            val ks = keyStore()
            if (ks.containsAlias(ALIAS)) ks.deleteEntry(ALIAS)
        }
    }
}
