package org.fossify.gallery.azu

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * azu24：金鑰的保存。手機上用 Android Keystore；這裡換成一般的 AES-GCM（一樣的加密方式），
 * 測「存→讀回一樣」「密文檔裡找不到明文」「解不開時回『沒有金鑰』，不是明文」。
 * 假金鑰在測試裡現場產生（azk_＋40 個隨機英數字），不寫進任何檔案。
 */
class AzuImgbedKeyTest {
    private lateinit var dir: File

    private class JvmSealer(var key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()) : AzuImgbedKey.Sealer {
        var destroyed = false
        override fun seal(plain: ByteArray): Pair<ByteArray, ByteArray> {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key)
            return c.iv to c.doFinal(plain)
        }

        override fun open(iv: ByteArray, cipherText: ByteArray): ByteArray {
            if (destroyed) throw IllegalStateException("no key")
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            return c.doFinal(cipherText)
        }

        override fun destroy() {
            destroyed = true
        }
    }

    private fun fakeKey(): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        val r = SecureRandom()
        return "azk_" + (1..40).map { chars[r.nextInt(chars.length)] }.joinToString("")
    }

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("azu_key_test").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun 格式檢查_azk加40個英數字() {
        assertTrue(AzuImgbedKey.isValidFormat(fakeKey()))
        assertFalse(AzuImgbedKey.isValidFormat("azk_" + "A".repeat(39)))
        assertFalse(AzuImgbedKey.isValidFormat("azk_" + "A".repeat(41)))
        assertFalse(AzuImgbedKey.isValidFormat("AZK_" + "A".repeat(40)))
        assertFalse(AzuImgbedKey.isValidFormat("azk_" + "A".repeat(39) + "-"))
        assertFalse(AzuImgbedKey.isValidFormat("Bearer azk_" + "A".repeat(40)))
        assertEquals("azk_" + "b".repeat(40), AzuImgbedKey.normalize("  azk_" + "b".repeat(40) + "\n"))
    }

    @Test
    fun 網站複製的Bearer整行貼進來_自動去掉() {
        val k = fakeKey()
        listOf(
            "Bearer $k",
            "bearer $k",
            "BEARER   $k",
            "Bearer\t$k",
            "Bearer\n$k\n",
            "  Bearer $k  ",
            "Bearer$k",
            "Authorization: Bearer $k",
            "authorization：Bearer $k",
        ).forEach { assertEquals(it, k, AzuImgbedKey.normalize(it)) }
    }

    @Test
    fun 引號_換行_零寬字元_折行空白都去掉() {
        val k = fakeKey()
        listOf(
            "\"$k\"",
            "'$k'",
            "“$k”",
            "「$k」",
            "`$k`",
            "\"Bearer $k\"",
            "Bearer \"$k\"",
            "﻿$k​",
            "\r\n$k\r\n",
            k.substring(0, 20) + "\n" + k.substring(20),
            k.substring(0, 10) + " " + k.substring(10),
        ).forEach {
            val n = AzuImgbedKey.normalize(it)
            assertEquals(it, k, n)
            assertTrue(it, AzuImgbedKey.isValidFormat(n))
        }
    }

    @Test
    fun 不是金鑰的字不會被硬湊成金鑰() {
        // 只去掉開頭的 Bearer：中間或後面的 Bearer、不是 azk_ 的東西都保留，讓格式檢查擋下
        assertFalse(AzuImgbedKey.isValidFormat(AzuImgbedKey.normalize("Bearerx azk_" + "A".repeat(40))))
        assertFalse(AzuImgbedKey.isValidFormat(AzuImgbedKey.normalize("https://azu-cat.com/me")))
        assertFalse(AzuImgbedKey.isValidFormat(AzuImgbedKey.normalize("azk_AbCd…")))
        assertEquals("", AzuImgbedKey.normalize("   \n "))
        assertEquals("", AzuImgbedKey.normalize("Bearer "))
    }

    @Test
    fun 格式錯在哪_給具體原因() {
        assertNull(AzuImgbedKey.problem(fakeKey()))
        assertEquals(AzuImgbedKey.Problem.EMPTY, AzuImgbedKey.problem(""))
        assertEquals(AzuImgbedKey.Problem.NO_PREFIX, AzuImgbedKey.problem("https://azu-cat.com/me"))
        assertEquals(AzuImgbedKey.Problem.NO_PREFIX, AzuImgbedKey.problem("AZK_" + "A".repeat(40)))
        assertEquals(AzuImgbedKey.Problem.WRONG_LENGTH, AzuImgbedKey.problem("azk_AbCd"))
        assertEquals(4, AzuImgbedKey.bodyLength("azk_AbCd"))
        assertEquals(AzuImgbedKey.Problem.WRONG_LENGTH, AzuImgbedKey.problem("azk_" + "A".repeat(41)))
        assertEquals(41, AzuImgbedKey.bodyLength("azk_" + "A".repeat(41)))
        assertEquals(AzuImgbedKey.Problem.BAD_CHAR, AzuImgbedKey.problem("azk_AbCd…"))
        assertEquals(AzuImgbedKey.Problem.BAD_CHAR, AzuImgbedKey.problem("azk_" + "A".repeat(39) + "-"))
    }

    @Test
    fun 存了讀回一樣_密文檔裡找不到明文() {
        val key = fakeKey()
        val store = AzuImgbedKey.Store(File(dir, "azu_imgbed"), JvmSealer())
        store.save(key)
        assertEquals(key, store.load())
        assertEquals(AzuImgbedKey.State.OK, store.state())
        assertEquals(key.take(8), store.shortName())
        // 整個資料夾的每個檔都找不到金鑰全文，也找不到 azk_ 開頭的字
        File(dir, "azu_imgbed").walkTopDown().filter { it.isFile }.forEach { f ->
            val text = String(f.readBytes(), Charsets.ISO_8859_1)
            assertFalse(f.name, text.contains(key))
            assertFalse(f.name, text.contains(key.substring(4, 20)))
            assertFalse(f.name, text.contains("azk_"))
        }
    }

    @Test
    fun 解不開_換機或Keystore壞掉_當作沒有金鑰不是明文() {
        val key = fakeKey()
        val store = AzuImgbedKey.Store(File(dir, "azu_imgbed"), JvmSealer())
        store.save(key)
        // 換一把鑰匙（像換手機、從備份還原）
        val otherPhone = AzuImgbedKey.Store(File(dir, "azu_imgbed"), JvmSealer())
        assertNull(otherPhone.load())
        assertEquals(AzuImgbedKey.State.BROKEN, otherPhone.state())
        // Keystore 的鑰匙被刪掉
        val gone = JvmSealer().also { it.destroyed = true }
        assertNull(AzuImgbedKey.Store(File(dir, "azu_imgbed"), gone).load())
    }

    @Test
    fun 檔案在但解不開_不能拿來解除沒有金鑰的暫停() {
        // 模擬器實測抓到：工作用「檔案在不在」判斷能不能繼續，解不開時會一直清暫停又設暫停、空轉
        val store = AzuImgbedKey.Store(File(dir, "azu_imgbed"), JvmSealer())
        store.save(fakeKey())
        assertTrue(store.canUse())
        val gone = AzuImgbedKey.Store(File(dir, "azu_imgbed"), JvmSealer().also { it.destroyed = true })
        assertTrue(gone.hasFile())
        assertFalse(gone.canUse())
        assertFalse(AzuImgbedKey.Store(File(dir, "empty"), JvmSealer()).canUse())
    }

    @Test
    fun 密文被改過或檔案壞掉_當作沒有金鑰() {
        val sealer = JvmSealer()
        val store = AzuImgbedKey.Store(File(dir, "azu_imgbed"), sealer)
        store.save(fakeKey())
        val file = File(dir, "azu_imgbed/key.bin")
        val bytes = file.readBytes()
        bytes[bytes.size - 3] = (bytes[bytes.size - 3].toInt() xor 0x40).toByte()
        file.writeBytes(bytes)
        assertNull(store.load())
        file.writeBytes(byteArrayOf(1, 2, 3))
        assertNull(store.load())
        file.writeBytes(ByteArray(0))
        assertNull(store.load())
    }

    @Test
    fun 沒存過就是沒有金鑰() {
        val store = AzuImgbedKey.Store(File(dir, "azu_imgbed"), JvmSealer())
        assertNull(store.load())
        assertEquals(AzuImgbedKey.State.NONE, store.state())
        assertNull(store.shortName())
    }

    @Test
    fun 清除金鑰_加密檔前幾碼和鑰匙都刪掉() {
        val sealer = JvmSealer()
        val store = AzuImgbedKey.Store(File(dir, "azu_imgbed"), sealer)
        store.save(fakeKey())
        store.clear()
        assertTrue(sealer.destroyed)
        assertNull(store.load())
        assertNull(store.shortName())
        assertTrue(File(dir, "azu_imgbed").listFiles().orEmpty().isEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun 格式不對的不能存() {
        AzuImgbedKey.Store(File(dir, "azu_imgbed"), JvmSealer()).save("azk_short")
    }

    @Test
    fun 換一把新的會蓋掉舊的() {
        val store = AzuImgbedKey.Store(File(dir, "azu_imgbed"), JvmSealer())
        val a = fakeKey()
        val b = fakeKey()
        store.save(a)
        store.save(b)
        assertEquals(b, store.load())
        assertEquals(b.take(8), store.shortName())
    }
}
