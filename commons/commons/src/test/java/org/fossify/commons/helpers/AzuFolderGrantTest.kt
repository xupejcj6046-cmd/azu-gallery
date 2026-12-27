package org.fossify.commons.helpers

import org.fossify.commons.helpers.AzuFolderGrant.Kept
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * azu27 第十一輪（Codex 抽查 B A3）：系統保留的資料夾授權只有讀取權限時，不能當成可以寫。
 * 原本只比網址：多選旋轉、留原圖備份那條流程以為這個資料夾已經可以寫，跳過要授權的那一步就動手。
 */
class AzuFolderGrantTest {
    private val pictures = "content://com.android.externalstorage.documents/tree/primary%3APictures"
    private val dcim = "content://com.android.externalstorage.documents/tree/primary%3ADCIM"

    @Test
    fun grantWithWriteAccess_counts() {
        assertTrue(AzuFolderGrant.writable(pictures, listOf(Kept(pictures, write = true))))
    }

    @Test
    fun readOnlyGrant_doesNotCount() {
        // Codex 說的情況：網址對得上，但只有讀取權限
        assertFalse(AzuFolderGrant.writable(pictures, listOf(Kept(pictures, write = false))))
    }

    @Test
    fun grantForAnotherFolder_doesNotCount_evenWithWriteAccess() {
        assertFalse(AzuFolderGrant.writable(pictures, listOf(Kept(dcim, write = true))))
    }

    @Test
    fun noGrantsAtAll_doesNotCount() {
        assertFalse(AzuFolderGrant.writable(pictures, emptyList()))
    }

    @Test
    fun readOnlyGrantForThisFolder_andWritableGrantForAnother_doesNotCount() {
        // 兩個條件要落在同一筆上：不能「網址對得上的那筆只能讀」加「別的資料夾那筆能寫」湊成可以寫
        assertFalse(AzuFolderGrant.writable(pictures, listOf(Kept(pictures, write = false), Kept(dcim, write = true))))
    }

    @Test
    fun severalGrantsForTheSameFolder_oneWritableIsEnough() {
        assertTrue(AzuFolderGrant.writable(pictures, listOf(Kept(pictures, write = false), Kept(pictures, write = true))))
    }

    @Test
    fun app_asksTheSystemForTheWritePermissionOfEachGrant() {
        // 接上系統的那一行（要 Context 才跑得到）：每一筆保留的授權連「有沒有寫入權限」一起交進去
        val root = listOf(File("src/main/kotlin"), File("commons/src/main/kotlin"), File("commons/commons/src/main/kotlin")).first { it.isDirectory }
        val src = File(root, "org/fossify/commons/extensions/Context-storage-sdk30.kt").readText().replace("\r\n", "\n")
        val body = src.substringAfter("fun Context.hasProperStoredFirstParentUri(path: String): Boolean {").substringBefore("\n}\n")
        assertTrue(
            body.contains(
                "    return AzuFolderGrant.writable(\n" +
                    "        firstParentUri.toString(),\n" +
                    "        contentResolver.persistedUriPermissions.map { AzuFolderGrant.Kept(it.uri.toString(), it.isWritePermission) },\n" +
                    "    )",
            ),
        )
        assertFalse("不能再只比網址", body.contains("persistedUriPermissions.any {"))
    }
}
