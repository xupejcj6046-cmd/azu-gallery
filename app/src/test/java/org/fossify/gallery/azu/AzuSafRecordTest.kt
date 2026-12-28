package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * azu27 第八輪（Codex 第 17 項）：記憶卡（系統文件介面）上「先寫好再換上」的紀錄。
 * 原本寫紀錄不看結果（寫不進去照樣交換）：換到一半被砍掉，原檔就停在看不到的暫存檔名上，沒有紀錄可以救。
 * 現在紀錄確定寫到儲存裝置上才開始（[AzuSafeWrite.writeSafRecord] ＋ [AzuDocSwap.replace] 的 record，後者在 AzuDocSwapTest 跑）。
 */
class AzuSafRecordTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val text = "/storage/1234-5678/DCIM/Camera\na.jpg\n.a.jpg.1.azusave.tmp\n.a.jpg.1.azuold.tmp"

    @Test
    fun written_readsBackExactly_andLeavesNoHalfWrittenFile() {
        // 放紀錄的資料夾還不存在：自己建
        val f = File(tmp.root, "azu_safe_write_saf/1a.txt")
        assertTrue(AzuSafeWrite.writeSafRecord(f, text))
        assertEquals(text, f.readText())
        // 開 App 修復的時候就是這樣讀回來的（第一行是資料夾，後面三行是檔名）
        assertEquals("/storage/1234-5678/DCIM/Camera", f.readText().substringBefore('\n'))
        assertEquals(AzuDocSwap.Names("a.jpg", ".a.jpg.1.azusave.tmp", ".a.jpg.1.azuold.tmp"), AzuDocSwap.Names.decode(f.readText().substringAfter('\n')))
        assertEquals(listOf("1a.txt"), f.parentFile!!.list()!!.toList())
        // 同名的舊紀錄：一步換成新的
        assertTrue(AzuSafeWrite.writeSafRecord(f, "second"))
        assertEquals("second", f.readText())
        assertEquals(listOf("1a.txt"), f.parentFile!!.list()!!.toList())
    }

    @Test
    fun cannotBeWritten_isFalse_andLeavesNothingBehind() {
        // 放紀錄的位置建不出資料夾（那個名字是一個檔）
        val blocker = tmp.newFile("blocked")
        val f = File(blocker, "1a.txt")
        assertFalse(AzuSafeWrite.writeSafRecord(f, text))
        assertFalse(f.exists())
        assertTrue(blocker.isFile)
        // 紀錄的檔名被佔著、換不上去：寫到一半的那份要收掉
        val dir = tmp.newFolder("saf")
        val taken = File(dir, "2b.txt").apply {
            mkdirs()
            File(this, "inner").writeText("x")
        }
        assertFalse(AzuSafeWrite.writeSafRecord(taken, text))
        assertTrue(taken.isDirectory)
        assertEquals(listOf("2b.txt"), dir.list()!!.toList())
    }

    @Test
    fun app_startsTheSwapOnlyAfterTheRecordIsWritten_andKeepsHalfWrittenRecordsOutOfRecovery() {
        val root = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
        fun code(rel: String) = File(root, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n")
        val safe = code("azu/AzuSafeWrite.kt")
        val replace = safe.substringAfter("fun replaceViaSaf(").substringBefore("internal fun writeSafRecord(")
        // azu27 第十輪（Codex 抽查 A4、(b)）：紀錄多記一行（修改時間、拍攝時間、新內容的雜湊），下面三個斷言跟著換成更嚴的——
        // 1. 開始前寫的那一筆：原本釘「資料夾＋三個檔名」的字串，現在釘它寫的是 Record，
        //    而且直接跑 Record.encode() 確認前四行跟原本的寫法一個字都不差（舊版讀得懂、沒多記那一行時整份一模一樣）。
        // 2. 原本「紀錄只在這一處寫」（1 處）：現在是剛好兩處——開始前一次、新內容確認好要換上之前補記雜湊一次，
        //    兩處都要看寫入的結果（寫不進去就不往下做），而且沒有第三種寫法。
        assertTrue(replace.contains("record = { journal != null && writeSafRecord(journal, AzuDocSwap.Record(parentPath, names, meta).encode()) },"))
        val sample = AzuDocSwap.Names("a.jpg", ".a.1.azusave.tmp", ".a.1.azuold.tmp")
        val oldFormat = "/storage/1234-5678/DCIM" + "\n" + sample.encode()
        assertEquals("沒多記那一行：跟原本的寫法一模一樣", oldFormat, AzuDocSwap.Record("/storage/1234-5678/DCIM", sample).encode())
        val withMeta = AzuDocSwap.Record("/storage/1234-5678/DCIM", sample, AzuDocSwap.Meta(1L, 2L, "null", "v:3")).encode()
        assertEquals("多記的那一行加在最後面，前四行不變", oldFormat, withMeta.split('\n').take(4).joinToString("\n"))
        // azu27 第十四輪（Codex 抽查第十三輪 B）：有 Meta 的多寫第六行（前五行的 SHA-256），前四行照樣一個字都不差
        assertEquals(6, withMeta.split('\n').size)
        assertTrue(withMeta.split('\n')[5].startsWith("k|"))
        assertFalse("不能再有不看結果的寫法", replace.contains("journal?.writeText("))
        assertEquals("紀錄只在這兩處寫：開始前一次、換上前補記一次", 2, Regex("""writeSafRecord\(""").findAll(replace).count())
        assertEquals("兩處寫的都是 Record，沒有別的寫法", 2, Regex("""writeSafRecord\(journal, AzuDocSwap\.Record\(parentPath, names, meta""").findAll(replace).count())
        assertTrue(
            "換上前補記的那一次也要看結果",
            replace.contains(
                // azu27 第十四輪（Codex 抽查第十三輪 A1）跟著換成更嚴的：同一次補記也要記原檔的大小和雜湊（寫入前核對過的就用那個、
                // 沒有才讀一次；原本沒有檔的不記）。
                // azu27 第十五輪（Codex 抽查第十四輪 A1）再換成更嚴的：原本有檔、量不到原檔就不換（原本記 -1 和空字串、照樣換）；
                // 量到的新內容留給換上之後讀回核對（行為見 AzuSafRound15Test 的「原檔讀不到」各組）
                "                ready = {\n" +
                    "                    val now = hashOfDoc(docs, names.tmp)\n" +
                    "                    val before = if (existed) beforeHash ?: hashOfDoc(docs, target.name) else null\n" +
                    "                    fresh = now\n" +
                    // azu27 第十六輪（Codex 抽查第十五輪 A2）再換成更嚴的：量不到原檔時也先把新內容的雜湊記進紀錄再回 false——
                    // 暫存檔現在留著（不在失敗分支刪），之後留給救回的話才證明得了它是確認過的那一份。
                    // 「量不到原檔就不換」照舊（最後一行），紀錄寫不進去也照舊不換
                    "                    val saved = now != null && journal != null &&\n" +
                    "                        writeSafRecord(journal, AzuDocSwap.Record(parentPath, names, meta.copy(newSize = now.size, newSha = now.sha, beforeSize = before?.size ?: -1L, beforeSha = before?.sha ?: \"\")).encode())\n" +
                    "                    saved && (!existed || before != null)\n" +
                    "                },\n",
            ),
        )
        // azu27 第十五輪（規則 (b)）：換上之後讀回目標，核對得上新內容才刪換下來的原檔
        assertTrue(replace.contains("                confirm = {\n                    val f = fresh\n                    f != null && hashOfDoc(docs, target.name)?.let { it.size == f.size && it.sha == f.sha } == true\n                },\n"))
        val recover = safe.substringAfter("fun recoverSaf(").substringBefore("/** 解得出寬高（從串流讀） */")
        // 寫到一半的紀錄（.part）不是紀錄：不照它動檔案
        val part = recover.indexOf("if (entry.name.endsWith(PART_SUFFIX)) {")
        // azu27 第十五輪：讀紀錄那一行換了寫法（直接交給 Record.decode）
        val read = recover.indexOf("val record = AzuDocSwap.Record.decode(entry.readText())")
        assertTrue(part in 0 until read)
        // 原本的位置有了別的檔：改了名字的那兩份要重新掃描、要告訴使用者
        // azu27 第十一輪（Codex 抽查 A-1）：recover 多了「認內容」的參數，這一行跟著換成更嚴的——除了原本的回呼，還要真的把認內容的交進去
        // azu27 第十四輪（Codex 抽查第十三輪 B）：認內容的多帶「紀錄完不完整」（不完整的當成原本可能有檔）
        // azu27 第十五輪：紀錄讀不懂、檔名對不上的整筆不動（走不到這裡），這幾行跟著換寫法、縮排（一筆紀錄整段在 locked 裡）
        assertTrue(recover.contains("val proof = AzuDocSwap.Proof(meta, unsure = !record.intact) { name -> hashOfDoc(docs, name) }"))
        assertTrue(recover.contains("val did = AzuDocSwap.recover(\n                        docs, names, proof,"))
        assertTrue(recover.contains("                    ) { original, edited ->\n                        try {\n                            setAside(parentPath, names.target, original, edited)"))
        // azu27 第十輪：救回回傳的不再只是路徑，每個路徑連「媒體庫怎麼收尾」一起回傳，這一行跟著換成更嚴的——
        // 原檔、那次編輯的結果兩個改了名字的都要在清單裡（原本只釘原檔那一個），而且只重新掃描、不帶任何時間和拍攝時間
        // （AzuSafRound10Test 的 placeTakenByAnotherFile… 拿真的資料夾整段跑過：三個路徑都在、都沒有強制寫任何值）
        // azu27 第十四輪（Codex 抽查第十三輪 A1）換成更嚴的：改名留著的原檔交給 keptOriginal——內容對得上紀錄記的原檔才照原檔的值收尾，
        // 其他照舊只重新掃描（行為見 AzuSafRound14Test 的 a1_*）
        // azu27 第十五輪（Codex 抽查第十四輪 A1，規則 (c)）換成更嚴的：改名留著的原檔、編輯結果記在救回計畫裡（跨次開 App 也找得到），
        // 收尾時在它們現在的名字上讀回核對：原檔對得上才照原檔的值、編輯結果對得上才照新內容的值；證明不了的不再普通重掃
        // （item 一定要帶拍攝時間的值，沒有不帶值的寫法了；行為見 AzuSafRound15Test）
        // azu27 第十九輪（Codex 抽查第十八輪 A1）換成更嚴的：核對內容要包在 provenAt 裡（核對前後檔案身分一樣才算），
        // 收尾項目帶核對前看到的身分（seenIds），不是建項目時才去看的——下面三行跟著換
        assertTrue(recover.contains("provenAt(\"\$parentPath/\$original\") { sure(proof.ofOriginal(original)) }\n                        ) {\n                            out.add(item(\"\$parentPath/\$original\", meta.beforeTime, meta.taken, seenIds[\"\$parentPath/\$original\"]))"))
        assertTrue(recover.contains("provenAt(\"\$parentPath/\$edited\") { sure(proof.of(edited)) }\n                        ) {\n                            val at = \"\$parentPath/\$edited\"\n                            stampWritten(fileOf(at), meta.newTime, null, meta.beforeTime)\n                            out.add(item(at, meta.newTime, meta.editedTaken, seenIds[at], fresh = true))"))
        assertTrue(recover.contains("fun item(path: String, time: Long, code: String, id: org.fossify.commons.helpers.AzuTakenKeep.FileId?, fresh: Boolean = false) = AzuDirectRecover.Item("))
        assertFalse("建收尾項目時不可以再自己去看檔案身分", recover.substringAfter("fun item(path: String").substringBefore("\n        )\n").contains("idOf("))
        assertFalse("不能再有不帶值的普通重掃", recover.contains("out.add(item(at))") || recover.contains("out.add(item(path))"))
        assertTrue(recover.contains("setAside(parentPath, names.target, original, edited)"))
        val temp = code("azu/AzuTempFiles.kt")
        // azu27 第十一輪（Codex 抽查 A-1）：呼叫多了一個回呼（那次編輯的結果改名留著時叫的），原本拿整行開頭去切的那一段切不到了。
        // 換成：從這個呼叫切到它的 catch；原檔改名留著的回呼還是最後那一個（下面三句話都在它裡面），多釘它的開頭
        val told = temp.substringAfter("AzuSafeWrite.recoverSaf(").substringBefore("} catch (ignored: Exception) {")
        assertTrue(told.contains(") { dir, target, original, edited ->\n"))
        assertTrue(told.contains("app.getString(R.string.azu_direct_saf_set_aside, target, original, dir)"))
        assertTrue(told.contains("app.getString(R.string.azu_direct_saf_set_aside_edited, edited)"))
        assertTrue(told.contains("AzuNotice.postImportant(text)"))
    }
}
