package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuTakenKeep.Taken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * azu27 實機測試發現：回收桶單張永久刪除後，記的拍攝時間還留著；之後同名的舊檔改名到那個名字時，
 * 舊檔自己沒記錄就會拿到別張照片的拍攝時間。
 */
class AzuTrashTakenTest {
    private fun source(rel: String): String {
        val roots = listOf(File("src/main/kotlin/org/fossify/gallery"), File("app/src/main/kotlin/org/fossify/gallery"))
        val root = roots.first { it.isDirectory }
        return File(root, rel).readText().replace("\r\n", "\n")
    }

    @Test
    fun movedValue_keepsTheRecordOrClearsTheNewName() {
        val raw = AzuTrashTaken.encode(AzuTrashTaken.Saved(Taken.Value(1684059630000L), null))
        // azu27 第十輪（Codex 抽查 (c)）：現在記的紀錄多一段版本記號（這裡原本釘的是沒有記號的 "v:1684059630000"）
        assertEquals("v:1684059630000|r:2", raw)
        assertEquals(raw, AzuTrashTaken.movedValue(raw))
        assertEquals("null|a:1700000000000", AzuTrashTaken.movedValue("null|a:1700000000000"))
        // 舊紀錄改名搬家還是舊紀錄：不會因此多出版本記號（見 AzuTrashRound10Test）
        assertEquals("v:1684059630000", AzuTrashTaken.movedValue("v:1684059630000"))
        assertNull(AzuTrashTaken.movedValue(null))
        assertNull(AzuTrashTaken.movedValue("壞掉的記錄"))
    }

    /**
     * azu27 第七輪（Codex 第 13 項）：丟進回收桶時媒體庫的拍攝時間要記成什麼、還原時要放回什麼。
     * 原本只記「有值」「NULL」兩種：0（1970 年的壞資料）和「媒體庫沒有這一筆」都不記，跟「沒記到」分不出來。
     */
    @Test
    fun whatGetsRecorded_andWhatIsPutBack() {
        val utc = 1684059630000L
        // 查到什麼就記什麼；只有查詢失敗（不知道原本是什麼）不記
        listOf(Taken.Value(utc), Taken.Null, Taken.Zero, Taken.Absent).forEach { assertEquals("$it", it, AzuTrashTaken.storeToSave(it)) }
        assertNull(AzuTrashTaken.storeToSave(Taken.Failed))
        assertNull(AzuTrashTaken.storeToSave(null))
        // 四種都存得回來，而且彼此分得開
        // azu27 第十輪（Codex 抽查 (c)）：現在記的多一段版本記號 |r:2（原本釘的是沒有記號的字串）
        assertEquals("zero|o:op-1|r:2", AzuTrashTaken.encode(AzuTrashTaken.Saved(Taken.Zero, null, "op-1")))
        assertEquals("absent|a:1684030830000|o:op-9|r:2", AzuTrashTaken.encode(AzuTrashTaken.Saved(Taken.Absent, 1684030830000L, "op-9")))
        for (store in listOf(Taken.Value(utc), Taken.Null, Taken.Zero, Taken.Absent)) {
            val saved = AzuTrashTaken.Saved(store, 1684030830000L, "op-9")
            assertEquals("$store", saved, AzuTrashTaken.decode(AzuTrashTaken.encode(saved)))
            assertEquals("$store", AzuTrashTaken.Saved(store, null), AzuTrashTaken.decode(AzuTrashTaken.encode(AzuTrashTaken.Saved(store, null))))
        }
        // 查詢失敗、也沒有 App 表的值：不記（這個路徑上以前別張留下的舊紀錄會被清掉，見 put）
        assertNull(AzuTrashTaken.encode(AzuTrashTaken.Saved(Taken.Failed, null, "op-1")))
        assertNull(AzuTrashTaken.encode(AzuTrashTaken.Saved(AzuTrashTaken.storeToSave(Taken.Failed), null, "op-1")))
        // 還原時放回什麼：有值、NULL 放回同一個；0 放回 NULL（一樣是「沒有日期」，不寫成 1970）；
        // 沒有這一筆、沒記到：不放回任何值（照系統掃描）
        // azu27 第十輪（Codex 抽查 (c)）：toPutBack 改收整筆紀錄（原本只收記的值，新舊紀錄分不出來）。原本這六條照樣成立
        // （這裡的紀錄都是現在記的）；多出來的「舊紀錄的 NULL 不放回」在 AzuTrashRound10Test
        fun put(store: Taken?) = AzuTrashTaken.toPutBack(AzuTrashTaken.Saved(store, null))
        assertEquals(Taken.Value(utc), put(Taken.Value(utc)))
        assertEquals(Taken.Null, put(Taken.Null))
        assertEquals(Taken.Null, put(Taken.Zero))
        assertNull(put(Taken.Absent))
        assertNull(put(Taken.Failed))
        assertNull(put(null))
        // 存起來再讀回來也一樣（還原時拿到的是讀回來的那一筆）
        for (store in listOf(Taken.Value(utc), Taken.Null, Taken.Zero, Taken.Absent)) {
            assertEquals("$store", put(store), AzuTrashTaken.toPutBack(AzuTrashTaken.decode(AzuTrashTaken.encode(AzuTrashTaken.Saved(store, null, "op-1")))!!))
        }
        // 還原的兩個地方（登記要放回的值、掃描完讀回確認）都走 toPutBack，不能直接拿記的值去寫。
        // 第十輪起給的是整筆紀錄（原本釘的是 toPutBack(azuSaved.store)、toPutBack(saved.store)，那兩種寫法不能再有）
        val restore = source("extensions/Activity.kt").substringAfter("fun BaseSimpleActivity.azuRestoreRecycleBinPaths(").substringBefore("\n}\n")
        assertTrue(restore.contains("org.fossify.gallery.azu.AzuTrashTaken.toPutBack(azuSaved)?.let { org.fossify.commons.helpers.AzuTakenKeep.keepCommitted(destination, it) }"))
        assertTrue(restore.contains("val store = org.fossify.gallery.azu.AzuTrashTaken.toPutBack(saved)"))
        assertTrue(restore.contains("if (store == null || org.fossify.commons.helpers.AzuTakenKeep.settled(this, destination, store)) {"))
        assertEquals(1, Regex("""keepCommitted\(""").findAll(restore).count())
        assertFalse(restore.contains(".toPutBack(azuSaved.store)") || restore.contains(".toPutBack(saved.store)"))
    }

    /** 記的紀錄要等真的寫到儲存裝置上才算數（commit，不是排到背景的 apply）；寫不進去回傳 false */
    @Test
    fun putWaitsForTheWriteAndReportsFailure() {
        val body = source("azu/AzuTrashTaken.kt").substringAfter("fun put(context: Context, trashPath: String, saved: Saved): Boolean = try {").substringBefore("\n    /**")
        assertTrue(body.contains("val written = editor.commit()"))
        assertTrue(!body.contains(".apply()"))
        assertTrue(body.trimEnd().endsWith("} catch (e: Exception) {\n        false\n    }"))
    }

    @Test
    fun moveAlwaysReplacesWhatTheNewNameHad() {
        val body = source("azu/AzuTrashTaken.kt").substringAfter("fun move(").substringBefore("fun movedValue(")
        assertTrue(body.contains("val v = movedValue(p.all[key(oldTrashPath)])"))
        assertTrue(body.contains("if (v != null) editor.putString(key(newTrashPath), v) else editor.remove(key(newTrashPath))"))
        assertTrue("舊的那份沒記錄時不能提早 return", !body.contains("?: return"))
        // azu27 第八輪（Codex 第 30 項）加嚴：每一步都等真的寫完（commit），不能排到背景（apply）；
        // 新名字的值寫進去了才改名（行為測試見下面 move_ 開頭的那幾個）
        assertFalse(body.contains(".apply()"))
        assertTrue(body.indexOf("if (!editor.commit()) {") in 0 until body.indexOf("rename()"))
    }

    @Test
    fun deletingFromTheBinClearsTheRecord() {
        val body = source("extensions/Context.kt").substringAfter("fun Context.deleteDBPath(").substringBefore("\nfun ")
        // azu27 第五輪（Codex 第 4 項）：在回收桶的鎖裡看、在鎖裡清（同一路徑剛好又丟進一張新的也不會清到它的）
        val inBin = body.indexOf("if (path.startsWith(recycleBinPath)) {")
        val lock = body.indexOf("org.fossify.gallery.azu.AzuTrashLock.withLock {")
        val remove = body.indexOf("if (!java.io.File(path).exists()) org.fossify.gallery.azu.AzuTrashTaken.remove(this, path)")
        assertTrue(inBin in 0 until lock)
        assertTrue(lock in 0 until remove)
    }

    // ---------------- azu27 第八輪（Codex 第 30 項）：改名時記的拍攝時間跟著搬——每一步都等寫完 ----------------

    /** 假的設定檔：跟系統的一樣「先改記憶體、再寫檔」。[failAt] 第幾次 commit 寫不進檔案（從 1 算）；[disk] 是真的寫到儲存裝置上的 */
    private class FakePrefs : android.content.SharedPreferences {
        val memory = HashMap<String, Any?>()
        val disk = HashMap<String, Any?>()
        var commits = 0
        val failAt = HashSet<Int>()

        override fun getAll(): MutableMap<String, *> = HashMap(memory)
        override fun getString(key: String?, defValue: String?): String? = memory[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = defValue
        override fun getLong(key: String?, defValue: Long): Long = memory[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = defValue
        override fun contains(key: String?): Boolean = memory.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) {}

        override fun edit(): android.content.SharedPreferences.Editor = object : android.content.SharedPreferences.Editor {
            private val ops = ArrayList<Pair<String, Any?>>()

            override fun putString(key: String?, value: String?): android.content.SharedPreferences.Editor {
                ops.add(key!! to value)
                return this
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?): android.content.SharedPreferences.Editor = this
            override fun putInt(key: String?, value: Int): android.content.SharedPreferences.Editor = this
            override fun putLong(key: String?, value: Long): android.content.SharedPreferences.Editor = this
            override fun putFloat(key: String?, value: Float): android.content.SharedPreferences.Editor = this
            override fun putBoolean(key: String?, value: Boolean): android.content.SharedPreferences.Editor = this
            override fun remove(key: String?): android.content.SharedPreferences.Editor {
                ops.add(key!! to null)
                return this
            }

            override fun clear(): android.content.SharedPreferences.Editor = this
            override fun commit(): Boolean {
                commits++
                ops.forEach { (k, v) -> if (v == null) memory.remove(k) else memory[k] = v }
                if (commits in failAt) return false
                disk.clear()
                disk.putAll(memory)
                return true
            }

            override fun apply() = throw AssertionError("要等寫完（commit），不能排到背景（apply）")
        }
    }

    private val oldName = "/bin/storage/emulated/0/DCIM/a.jpg"
    private val newName = "/bin/storage/emulated/0/DCIM/a(1).jpg"
    private val oldKey = AzuTrashTaken.key(oldName)
    private val newKey = AzuTrashTaken.key(newName)

    /**
     * 原本是先改名、再排到背景慢慢寫：這中間 App 被砍掉，舊的那份就沒有記到拍攝時間了（Android 8～10 還原之後日期會被系統重算）。
     * 現在改名的那一刻，新名字的值已經在儲存裝置上、舊名字那筆也還在。舊版存的 Long 值一樣搬得過去。
     */
    @Test
    fun move_writesTheNewNameBeforeRenaming_andDropsTheOldNameOnlyAfter() {
        for (raw in listOf<Any>("v:1684059630000|a:1684030830000|o:op-1", 1684059630000L)) {
            val p = FakePrefs()
            p.memory[oldKey] = raw
            // 新名字上留著一張早就永久刪掉的照片的紀錄
            p.memory[newKey] = "v:1500000000000|o:別張"
            p.disk.putAll(p.memory)
            val expected = AzuTrashTaken.movedValue(raw)!!
            var atRename: Map<String, Any?>? = null
            assertTrue(AzuTrashTaken.move(p, oldName, newName) {
                atRename = HashMap(p.disk)
                true
            })
            assertEquals("改名的那一刻，新名字的值已經寫進去了", expected, atRename!![newKey])
            assertEquals("……舊名字那筆也還在（這時 App 被砍掉也不會少）", raw, atRename!![oldKey])
            assertEquals("成功之後只剩新名字那筆", mapOf<String, Any?>(newKey to expected), p.disk)
            assertEquals(p.disk, p.memory)
        }
    }

    /** 新名字的值寫不進去：不改名（呼叫的地方就不放新的那一張進來），舊的那份和它的紀錄原封不動 */
    @Test
    fun move_cannotWriteTheNewName_doesNotRename() {
        val p = FakePrefs()
        p.memory[oldKey] = "v:1684059630000|o:op-1"
        p.disk.putAll(p.memory)
        p.failAt.add(1)
        var renamed = false
        assertFalse(AzuTrashTaken.move(p, oldName, newName) {
            renamed = true
            true
        })
        assertFalse(renamed)
        assertEquals("儲存裝置上的沒動", mapOf<String, Any?>(oldKey to "v:1684059630000|o:op-1"), p.disk)
        assertEquals("記憶體裡也不留沒寫進檔案的值", mapOf<String, Any?>(oldKey to "v:1684059630000|o:op-1"), p.memory)
    }

    /** 改名沒成功（回傳 false、丟例外）：舊的那份的紀錄還在，新名字上不留東西 */
    @Test
    fun move_renameFailsOrThrows_keepsTheOldRecordAndClearsTheNewName() {
        for (rename in listOf<() -> Boolean>({ false }, { throw SecurityException("改不了名") })) {
            val p = FakePrefs()
            p.memory[oldKey] = "null|a:1684030830000|o:op-2"
            p.memory[newKey] = "v:1500000000000|o:別張"
            p.disk.putAll(p.memory)
            assertFalse(AzuTrashTaken.move(p, oldName, newName, rename))
            assertEquals(mapOf<String, Any?>(oldKey to "null|a:1684030830000|o:op-2"), p.disk)
        }
    }

    /** 舊的那份自己沒記錄：新名字上別張留下的舊紀錄要清掉（不然還原時會套上別張的拍攝日期），而且是改名之前就清 */
    @Test
    fun move_oldCopyHasNoRecord_clearsWhatTheNewNameHad() {
        val p = FakePrefs()
        p.memory[newKey] = "v:1500000000000|o:別張"
        p.disk.putAll(p.memory)
        var atRename: Map<String, Any?>? = null
        assertTrue(AzuTrashTaken.move(p, oldName, newName) {
            atRename = HashMap(p.disk)
            true
        })
        assertTrue(atRename!!.isEmpty())
        assertTrue(p.disk.isEmpty())
    }

    /** 最後一步（拿掉舊名字那筆）寫不進去：改名已經成功，照樣算成功；兩個名字都有紀錄（多不少） */
    @Test
    fun move_cannotDropTheOldName_stillSucceeds_withOneExtraRecord() {
        val p = FakePrefs()
        p.memory[oldKey] = "v:1684059630000|o:op-1"
        p.disk.putAll(p.memory)
        p.failAt.add(2)
        assertTrue(AzuTrashTaken.move(p, oldName, newName) { true })
        assertEquals(mapOf<String, Any?>(oldKey to "v:1684059630000|o:op-1", newKey to "v:1684059630000|o:op-1"), p.disk)
    }

    /** 整批查好的拍攝時間，輪到某一張時它已經不是查的時候那個檔（大小或修改時間變了）：只重查那一張 */
    @Test
    fun batch_requeriesOnlyThePhotoThatChangedSinceTheBulkQuery() {
        val utc = 1684059630000L
        fun row(taken: Taken) = org.fossify.commons.helpers.AzuTakenKeep.Row(1L, taken, 10L, 1)
        val rows = org.fossify.commons.helpers.AzuTakenKeep.Rows(
            mapOf("/a.jpg" to row(Taken.Value(utc)), "/b.jpg" to row(Taken.Null), "/gone.jpg" to row(Taken.Value(utc))),
            setOf("/f.jpg"),
        )
        val v1 = AzuTrashBatch.Stat(10, 500)
        val batch = AzuTrashTaken.Batch(rows, mapOf("/a.jpg" to v1, "/b.jpg" to v1, "/f.jpg" to v1, "/gone.jpg" to null))
        val asked = ArrayList<String>()
        fun requery(answer: Taken): (String) -> Taken = { path ->
            asked.add(path)
            answer
        }
        // 沒變：不重查，用整批查到的
        assertFalse(batch.refresh("/a.jpg", v1, requery(Taken.Zero)))
        assertEquals(Taken.Value(utc), batch.taken("/a.jpg"))
        assertTrue(batch.about("/a.jpg", v1))
        // b 被換過（修改時間變了）：只重查 b，之後用重查的值，「查的時候的版本」也改成重查時的那個
        val v2 = AzuTrashBatch.Stat(10, 900)
        assertFalse(batch.about("/b.jpg", v2))
        assertTrue(batch.refresh("/b.jpg", v2, requery(Taken.Value(utc + 1))))
        assertEquals(Taken.Value(utc + 1), batch.taken("/b.jpg"))
        assertTrue(batch.about("/b.jpg", v2))
        assertFalse("舊版本不再算數", batch.about("/b.jpg", v1))
        assertFalse("重查過、沒再變：不用再查", batch.refresh("/b.jpg", v2, requery(Taken.Zero)))
        // 大小變了也算
        assertTrue(batch.refresh("/b.jpg", AzuTrashBatch.Stat(11, 900), requery(Taken.Null)))
        assertEquals(Taken.Null, batch.taken("/b.jpg"))
        // 開始時就讀不到大小、修改時間的：輪到時重查
        assertTrue(batch.refresh("/gone.jpg", v1, requery(Taken.Absent)))
        assertEquals(Taken.Absent, batch.taken("/gone.jpg"))
        // 現在讀不到的：每次都重查，而且不算「查的時候的版本」（那一張就不丟）
        assertTrue(batch.refresh("/a.jpg", null, requery(Taken.Failed)))
        assertFalse(batch.about("/a.jpg", null))
        assertTrue(batch.refresh("/a.jpg", null, requery(Taken.Failed)))
        assertEquals(Taken.Failed, batch.taken("/a.jpg"))
        // 整批查詢失敗的那一張：沒變就照舊是查詢失敗（呼叫的地方照舊擋下）
        assertFalse(batch.refresh("/f.jpg", v1, requery(Taken.Zero)))
        assertEquals(Taken.Failed, batch.taken("/f.jpg"))
        assertEquals(listOf("/b.jpg", "/b.jpg", "/gone.jpg", "/a.jpg", "/a.jpg"), asked)
        assertEquals("沒查過的路徑", Taken.Absent, batch.taken("/nobody.jpg"))
    }

    /** 真的程式：整批查之前先記版本；輪到每一張（鎖裡、抄之前）先核對；抄好要記拍攝時間時再核對一次；改名走 move */
    @Test
    fun app_checksThePhotoIsStillTheOneThatWasQueried() {
        val act = source("extensions/Activity.kt")
        val copy = act.substringAfter("private fun BaseSimpleActivity.movePathsInRecycleBin(").substringBefore("\n}\n")
        val seen = copy.indexOf("val seenBefore = paths.associateWith { org.fossify.gallery.azu.AzuTrashWorld.statOf(applicationContext, it, OTGPath) }")
        val query = copy.indexOf("org.fossify.commons.helpers.AzuTakenKeep.queryRows(applicationContext, paths), seenBefore)")
        assertTrue("先記版本、再整批查", seen in 0 until query)
        val lock = copy.indexOf("org.fossify.gallery.azu.AzuTrashLock.withLock {")
        val refresh = copy.indexOf("val requeried = takenBefore.refresh(source, org.fossify.gallery.azu.AzuTrashWorld.statOf(applicationContext, source, OTGPath)) { p ->")
        val room = copy.indexOf("if (!room(trashFile)) return@withLock null")
        assertTrue("鎖裡、動回收桶之前先核對", lock in 0 until refresh && refresh < room)
        // azu27 第九輪補修三：重查的也是「原本的值」（original：隱藏資料夾裡非媒體那一筆的空值不算數，見 AzuTakenOriginalFlowsTest）；
        // 原本釘 .taken(p) 的那一行換成這兩行（多釘：不准再用 .taken(p) 重查）
        assertTrue(copy.contains("org.fossify.commons.helpers.AzuTakenKeep.queryRows(applicationContext, listOf(p)).original(p)"))
        assertFalse(copy.contains("listOf(p)).taken(p)"))
        assertTrue(copy.contains("if (requeried && org.fossify.commons.helpers.AzuTakenKeep.mustStop(takenBefore.taken(source))) {"))
        val put = copy.substringAfter("putTaken = { source, trash, op ->").substringBefore("removeTaken = ")
        assertTrue(
            "抄好的還是查的時候那個版本才記（不是就不丟這一張）",
            put.contains(
                "takenBefore.about(source, org.fossify.gallery.azu.AzuTrashWorld.statOf(applicationContext, source, OTGPath)) &&\n" +
                    "                org.fossify.gallery.azu.AzuTrashTaken.put(this, trash.path, s)"
            )
        )
        assertTrue(put.contains("org.fossify.gallery.azu.AzuTrashTaken.storeToSave(takenBefore.taken(source))"))
        val keep = act.substringAfter("private fun BaseSimpleActivity.azuKeepOlderRecycleBinCopy(").substringBefore("\n}\n")
        assertTrue(keep.contains("rename = { from, to -> org.fossify.gallery.azu.AzuTrashTaken.move(this, from.path, to.path) { from.renameTo(to) } },"))
        assertEquals("改名只有這一條路", 1, Regex("""renameTo\(""").findAll(keep).count())
    }
}
