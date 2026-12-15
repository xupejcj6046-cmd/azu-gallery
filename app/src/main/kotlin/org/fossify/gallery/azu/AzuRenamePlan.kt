package org.fossify.gallery.azu

/**
 * Azu 相簿：批次改名的規則（不碰檔案，只算出「舊名 → 新名」和每一列有沒有問題）。
 * 套用順序：尋找取代 → 前後加字 → 流水號（`#` 換成號碼、`*` 換成前兩步做完的名字）。
 * - 檔案的副檔名不動；資料夾整個名字都算名字（「Vol.1」的 .1 不是副檔名）。
 * - 有任何一列有問題就不能改（[canRun]）：撞到現有的檔案、這一批改成同一個名字、不合法的名字。
 * - 互換名字（a → b、b → a）或接龍（a → b、b → c）不算撞：執行時照 [steps] 的順序，必要時先搬到暫時的名字。
 * - 比對名字一律不分大小寫（手機的儲存空間和記憶卡都不分大小寫）。
 */
object AzuRenamePlan {
    class Item(val path: String, val isDir: Boolean, val modified: Long, val taken: Long) {
        val parent: String get() = path.substringBeforeLast('/', "")
        val name: String get() = path.substringAfterLast('/')
    }

    enum class Order { NAME, TAKEN, MODIFIED }

    enum class Problem { TAKEN, DUPLICATE, BAD_CHARS, EMPTY, TOO_LONG, HIDDEN }

    data class Options(
        val prefix: String = "",
        val suffix: String = "",
        val find: String = "",
        val replace: String = "",
        val ignoreCase: Boolean = false,
        val numbering: Boolean = false,
        val pattern: String = "*_###",
        val start: Int = 1,
        val order: Order = Order.NAME,
        val descending: Boolean = false,
    )

    class Row(val item: Item, val oldName: String, val newName: String, val problem: Problem?) {
        val changed: Boolean get() = newName != oldName
        val newPath: String get() = "${item.parent}/$newName"
    }

    private const val MAX_NAME_BYTES = 255
    private val BAD_CHARS = charArrayOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')

    /** 拆成「名字」和「副檔名」（不含點）；資料夾、點開頭的隱藏檔沒有副檔名 */
    fun split(name: String, isDir: Boolean): Pair<String, String> {
        val dot = name.lastIndexOf('.')
        return if (isDir || dot <= 0) name to "" else name.substring(0, dot) to name.substring(dot + 1)
    }

    private fun takenTime(item: Item) = if (item.taken > 0) item.taken else item.modified

    private val nameOrder = Comparator<Item> { a, b ->
        val c = NaturalOrder.compare(a.name, b.name)
        if (c != 0) c else a.path.compareTo(b.path)
    }

    /** 流水號的順序：每一個項目第幾號（從 start 開始） */
    private fun numbers(items: List<Item>, options: Options): Map<Item, Long> {
        val comparator = when (options.order) {
            Order.NAME -> nameOrder
            Order.TAKEN -> compareBy<Item> { takenTime(it) }.then(nameOrder)
            Order.MODIFIED -> compareBy<Item> { it.modified }.then(nameOrder)
        }
        val sorted = items.sortedWith(if (options.descending) comparator.reversed() else comparator)
        val result = HashMap<Item, Long>(sorted.size * 2)
        sorted.forEachIndexed { index, item -> result[item] = options.start.toLong() + index }
        return result
    }

    private fun applyPattern(pattern: String, base: String, number: Long): String {
        val first = pattern.indexOf('#')
        if (first < 0) return pattern.replace("*", base)
        var end = first
        while (end < pattern.length && pattern[end] == '#') end++
        val digits = end - first
        val text = number.toString().let { if (number >= 0) it.padStart(digits, '0') else it }
        return pattern.substring(0, first).replace("*", base) + text + pattern.substring(end).replace("*", base)
    }

    /** 新的名字（不含副檔名）和原本的副檔名 */
    private fun newBase(item: Item, options: Options, number: Long): Pair<String, String> {
        val (base, extension) = split(item.name, item.isDir)
        var name = base
        if (options.find.isNotEmpty()) name = name.replace(options.find, options.replace, ignoreCase = options.ignoreCase)
        name = options.prefix + name + options.suffix
        if (options.numbering) name = applyPattern(options.pattern, name, number)
        return name to extension
    }

    private fun join(base: String, extension: String) = if (extension.isEmpty()) base else "$base.$extension"

    fun newName(item: Item, options: Options, number: Long): String = newBase(item, options, number).let { join(it.first, it.second) }

    private fun check(oldName: String, base: String, newName: String): Problem? {
        return when {
            base.isBlank() || base.all { it == '.' } -> Problem.EMPTY
            newName.any { it in BAD_CHARS || it.code < 32 } -> Problem.BAD_CHARS
            newName.toByteArray(Charsets.UTF_8).size > MAX_NAME_BYTES -> Problem.TOO_LONG
            newName.startsWith('.') && !oldName.startsWith('.') -> Problem.HIDDEN
            else -> null
        }
    }

    private fun key(path: String) = path.lowercase()

    /**
     * 算出每一列。exists：這個路徑現在有沒有檔案或資料夾（呼叫的人自己決定怎麼查，例如先把資料夾列一次）。
     */
    fun plan(items: List<Item>, options: Options, exists: (String) -> Boolean): List<Row> {
        val numbers = if (options.numbering) numbers(items, options) else emptyMap()
        val bases = items.map { item -> newBase(item, options, numbers[item] ?: 0L) }
        val names = bases.map { join(it.first, it.second) }
        val problems = arrayOfNulls<Problem>(items.size)
        items.forEachIndexed { i, item ->
            if (names[i] != item.name) problems[i] = check(item.name, bases[i].first, names[i])
        }

        // 同一來源不能被兩個流水號各搬一次；預覽就標出所有重複列。
        val firstSource = HashMap<String, Int>()
        items.forEachIndexed { i, item ->
            val previous = firstSource.put(key(item.path), i)
            if (previous != null) {
                problems[previous] = Problem.DUPLICATE
                problems[i] = Problem.DUPLICATE
            }
        }

        // 同一批改成同一個名字（同一個資料夾裡、不分大小寫）
        val targets = HashMap<String, MutableList<Int>>()
        items.forEachIndexed { i, item ->
            if (names[i] != item.name && problems[i] == null) targets.getOrPut(key("${item.parent}/${names[i]}")) { ArrayList() }.add(i)
        }
        targets.values.filter { it.size > 1 }.forEach { list -> list.forEach { problems[it] = Problem.DUPLICATE } }

        // 名字被佔著：磁碟上有、或是這一批裡沒改名的項目；但會改名離開的那些不算（它們會先讓出來）。
        // 有問題的列不會改，原本的名字還佔著，所以要一直算到沒有新的問題為止。
        val oldKeys = items.mapTo(HashSet(items.size * 2)) { key(it.path) }
        while (true) {
            val vacated = HashSet<String>(items.size * 2)
            items.forEachIndexed { i, item -> if (names[i] != item.name && problems[i] == null) vacated.add(key(item.path)) }
            var changed = false
            items.forEachIndexed { i, item ->
                if (names[i] == item.name || problems[i] != null) return@forEachIndexed
                val target = "${item.parent}/${names[i]}"
                val k = key(target)
                if (k == key(item.path)) return@forEachIndexed // 只改大小寫
                val occupied = (k in oldKeys || exists(target)) && k !in vacated
                if (occupied) {
                    problems[i] = Problem.TAKEN
                    changed = true
                }
            }
            if (!changed) break
        }
        return items.mapIndexed { i, item -> Row(item, item.name, names[i], problems[i]) }
    }

    fun canRun(rows: List<Row>) = rows.any { it.changed } && rows.none { it.problem != null }

    /**
     * 縮圖快取的鍵是「路徑-修改時間-大小」。互換名字（新名字是同一批另一個檔原本的名字）的兩個檔，
     * 如果大小和修改時間剛好一樣，改名後鍵不變，格子會一直顯示舊的縮圖 → 回傳這些檔的新路徑（要換縮圖鍵，見 [AzuThumbKeys]）。
     * [stat] 給 (大小, 修改時間)，檔案不在回傳 null。只看真的撞到的那幾個，5000 個檔也不會全部去讀。
     */
    fun staleThumbs(rows: List<Row>, stat: (String) -> Pair<Long, Long>?): Set<String> {
        val moving = rows.filter { it.changed && it.problem == null && !it.item.isDir }
        val originals = moving.associate { key(it.item.path) to it.item.path }
        val newPathOf = moving.associate { it.item.path to it.newPath }
        val stale = HashSet<String>()
        moving.forEach { row ->
            val previous = originals[key(row.newPath)] ?: return@forEach
            if (previous == row.item.path) return@forEach
            val mine = stat(row.item.path) ?: return@forEach
            if (mine == stat(previous)) {
                stale.add(row.newPath)
                newPathOf[previous]?.let { stale.add(it) }
            }
        }
        return stale
    }

    /**
     * 實際要做的改名步驟（照順序做）。目標是同一批別人原本的名字的，先搬到暫時的名字（[tempName] 給編號，回傳檔名），
     * 等大家都離開原本的名字後再改成最後的名字。只改大小寫的直接改（底層會自己處理）。
     */
    fun steps(rows: List<Row>, tempName: (Int) -> String): List<Pair<String, String>> {
        val moving = rows.filter { it.changed && it.problem == null }
        val oldKeys = moving.mapTo(HashSet()) { key(it.item.path) }
        val direct = ArrayList<Pair<String, String>>()
        val viaTemp = ArrayList<Pair<String, String>>()
        val first = ArrayList<Pair<String, String>>()
        moving.forEachIndexed { index, row ->
            val target = row.newPath
            val k = key(target)
            if (k != key(row.item.path) && k in oldKeys) {
                val temp = "${row.item.parent}/${tempName(index)}"
                first.add(row.item.path to temp)
                viaTemp.add(temp to target)
            } else {
                direct.add(row.item.path to target)
            }
        }
        return first + direct + viaTemp
    }

    /**
     * 照 [steps] 一步一步改名時記帳：哪些已經改到最後的名字、哪些還停在暫時名字。
     * [stepDone] 回傳這一步實際搬的 (舊, 新)：最愛、標籤、資料庫路徑要照這個順序一步一步跟著搬，
     * 互換名字（1→暫時→3、3→1）時才不會先搬過去又被搬回來。
     */
    class Tracker(rows: List<Row>, private val steps: List<Pair<String, String>>) {
        private val originalOfFinal = rows.filter { it.changed && it.problem == null }.associate { key(it.newPath) to it.item.path }
        private val tempOrigin = LinkedHashMap<String, String>()
        val finished = ArrayList<Pair<String, String>>()

        fun stepDone(index: Int): Pair<String, String> {
            val (from, to) = steps[index]
            val original = tempOrigin.remove(from) ?: from
            if (originalOfFinal[key(to)] == original) finished.add(original to to) else tempOrigin[to] = original
            return from to to
        }

        /** 停在暫時名字的：暫時名字 → 原本的名字 */
        fun stuck(): Map<String, String> = tempOrigin

        fun originalOf(path: String) = tempOrigin[path] ?: path
    }
}
