package kz.jarvis.app

/**
 * Минимальный, но настоящий генератор QR-кодов (байтовый режим, версии 1–15,
 * уровни коррекции L и M). Нужен для подключения телефона к сети Джарвисов:
 * второй телефон получает адрес, порт, одноразовый код и публичный ключ
 * прямо из картинки.
 *
 * Реализация по стандарту ISO/IEC 18004: кодирование данных, свёрточный код
 * Рида–Соломона над GF(256), перемежение блоков, служебные узоры, форматная
 * и версионная информация, выбор маски по штрафным баллам.
 *
 * Файл не зависит от Android — матрица проверяется scripts/test-logic.sh.
 */
object QrCode {

    enum class Ecc(val formatBits: Int) { L(1), M(0), Q(3), H(2) }

    /** Готовая матрица: true — тёмный модуль. */
    class Matrix(val size: Int, private val cells: Array<BooleanArray>) {
        fun dark(row: Int, col: Int): Boolean = cells[row][col]
        fun text(): String = cells.joinToString("\n") { row ->
            row.joinToString("") { if (it) "1" else "0" }
        }
    }

    /** Данные о блоках коррекции: сколько блоков и сколько данных в каждом. */
    private class Blocks(val ecPerBlock: Int, val groups: List<Pair<Int, Int>>)

    // (версия, уровень) → структура блоков; данные взяты из таблицы стандарта
    private val BLOCKS: Map<Pair<Int, Ecc>, Blocks> = mapOf(
        (1 to Ecc.L) to Blocks(7, listOf(1 to 19)),
        (1 to Ecc.M) to Blocks(10, listOf(1 to 16)),
        (2 to Ecc.L) to Blocks(10, listOf(1 to 34)),
        (2 to Ecc.M) to Blocks(16, listOf(1 to 28)),
        (3 to Ecc.L) to Blocks(15, listOf(1 to 55)),
        (3 to Ecc.M) to Blocks(26, listOf(1 to 44)),
        (4 to Ecc.L) to Blocks(20, listOf(1 to 80)),
        (4 to Ecc.M) to Blocks(18, listOf(2 to 32)),
        (5 to Ecc.L) to Blocks(26, listOf(1 to 108)),
        (5 to Ecc.M) to Blocks(24, listOf(2 to 43)),
        (6 to Ecc.L) to Blocks(18, listOf(2 to 68)),
        (6 to Ecc.M) to Blocks(16, listOf(4 to 27)),
        (7 to Ecc.L) to Blocks(20, listOf(2 to 78)),
        (7 to Ecc.M) to Blocks(18, listOf(4 to 31)),
        (8 to Ecc.L) to Blocks(24, listOf(2 to 97)),
        (8 to Ecc.M) to Blocks(22, listOf(2 to 38, 2 to 39)),
        (9 to Ecc.L) to Blocks(30, listOf(2 to 116)),
        (9 to Ecc.M) to Blocks(22, listOf(3 to 36, 2 to 37)),
        (10 to Ecc.L) to Blocks(18, listOf(2 to 68, 2 to 69)),
        (10 to Ecc.M) to Blocks(26, listOf(4 to 43, 1 to 44)),
        (11 to Ecc.L) to Blocks(20, listOf(4 to 81)),
        (11 to Ecc.M) to Blocks(30, listOf(1 to 50, 4 to 51)),
        (12 to Ecc.L) to Blocks(24, listOf(2 to 92, 2 to 93)),
        (12 to Ecc.M) to Blocks(22, listOf(6 to 36, 2 to 37)),
        (13 to Ecc.L) to Blocks(26, listOf(4 to 107)),
        (13 to Ecc.M) to Blocks(22, listOf(8 to 37, 1 to 38)),
        (14 to Ecc.L) to Blocks(30, listOf(3 to 115, 1 to 116)),
        (14 to Ecc.M) to Blocks(24, listOf(4 to 40, 5 to 41)),
        (15 to Ecc.L) to Blocks(22, listOf(5 to 87, 1 to 88)),
        (15 to Ecc.M) to Blocks(24, listOf(5 to 41, 5 to 42))
    )

    private val ALIGN: Map<Int, IntArray> = mapOf(
        1 to intArrayOf(),
        2 to intArrayOf(6, 18),
        3 to intArrayOf(6, 22),
        4 to intArrayOf(6, 26),
        5 to intArrayOf(6, 30),
        6 to intArrayOf(6, 34),
        7 to intArrayOf(6, 22, 38),
        8 to intArrayOf(6, 24, 42),
        9 to intArrayOf(6, 26, 46),
        10 to intArrayOf(6, 28, 50),
        11 to intArrayOf(6, 30, 54),
        12 to intArrayOf(6, 32, 58),
        13 to intArrayOf(6, 34, 62),
        14 to intArrayOf(6, 26, 46, 66),
        15 to intArrayOf(6, 26, 48, 70)
    )

    /** Сколько байтов данных влезает в версию. */
    fun dataCapacity(version: Int, ecc: Ecc): Int? =
        BLOCKS[version to ecc]?.groups?.sumOf { it.first * it.second }

    fun versionFor(length: Int, ecc: Ecc = Ecc.L): Int? {
        for (v in 1..15) {
            val cap = dataCapacity(v, ecc) ?: continue
            val countBits = if (v <= 9) 8 else 16
            val need = 4 + countBits + 8 * length
            if (need <= cap * 8) return v
        }
        return null
    }

    /** Матрица QR-кода для [text]. null — текст слишком длинный. */
    fun encode(text: String, ecc: Ecc = Ecc.L, mask: Int? = null): Matrix? {
        val data = text.toByteArray(Charsets.UTF_8)
        val version = versionFor(data.size, ecc) ?: return null
        val blocks = BLOCKS[version to ecc] ?: return null
        val size = version * 4 + 17
        val codewords = buildCodewords(data, version, ecc, blocks)
        val matrix = MatrixBuilder(size, version, ecc)
        matrix.drawFunctionPatterns(ecc)
        matrix.placeData(codewords, mask)
        return matrix.build()
    }

    // ------------------------------------------------------------- данные

    private fun buildCodewords(data: ByteArray, version: Int, ecc: Ecc, blocks: Blocks): ByteArray {
        val countBits = if (version <= 9) 8 else 16
        val capacityBytes = blocks.groups.sumOf { it.first * it.second }
        val bits = ArrayList<Boolean>(capacityBytes * 8)
        fun put(value: Int, count: Int) {
            for (i in count - 1 downTo 0) bits.add((value shr i) and 1 == 1)
        }
        put(0b0100, 4)                 // байтовый режим
        put(data.size, countBits)
        for (b in data) put(b.toInt() and 0xFF, 8)
        val capacityBits = capacityBytes * 8
        val terminator = minOf(4, capacityBits - bits.size)
        put(0, terminator)
        while (bits.size % 8 != 0) bits.add(false)
        val pad = intArrayOf(0xEC, 0x11)
        var i = 0
        while (bits.size < capacityBits) {
            put(pad[i % 2], 8)
            i++
        }
        val all = ByteArray(capacityBytes)
        for (k in all.indices) {
            var v = 0
            for (b in 0 until 8) if (bits[k * 8 + b]) v = v or (1 shl (7 - b))
            all[k] = v.toByte()
        }

        // разбиваем на блоки и считаем коррекцию
        val dataBlocks = ArrayList<ByteArray>()
        val ecBlocks = ArrayList<ByteArray>()
        var offset = 0
        for ((count, len) in blocks.groups) {
            repeat(count) {
                val block = all.copyOfRange(offset, offset + len)
                offset += len
                dataBlocks.add(block)
                ecBlocks.add(reedSolomon(block, blocks.ecPerBlock))
            }
        }

        // перемежение
        val out = ArrayList<Byte>(capacityBytes + ecBlocks.size * blocks.ecPerBlock)
        val maxLen = dataBlocks.maxOfOrNull { it.size } ?: 0
        for (i in 0 until maxLen) {
            for (b in dataBlocks) if (i < b.size) out.add(b[i])
        }
        for (i in 0 until blocks.ecPerBlock) {
            for (b in ecBlocks) out.add(b[i])
        }
        return out.toByteArray()
    }

    // ------------------------------------------------------ Reed–Solomon

    private val EXP = IntArray(512)
    private val LOG = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            EXP[i] = x
            LOG[x] = i
            x = x shl 1
            if (x and 0x100 != 0) x = x xor 0x11D
        }
        for (i in 255 until 512) EXP[i] = EXP[i - 255]
    }

    private fun gfMul(a: Int, b: Int): Int =
        if (a == 0 || b == 0) 0 else EXP[LOG[a] + LOG[b]]

    private fun generator(degree: Int): IntArray {
        var g = intArrayOf(1)
        for (i in 0 until degree) {
            val next = IntArray(g.size + 1)
            for (j in g.indices) {
                next[j] = next[j] xor g[j]
                next[j + 1] = next[j + 1] xor gfMul(g[j], EXP[i])
            }
            g = next
        }
        return g
    }

    private fun reedSolomon(data: ByteArray, ecLen: Int): ByteArray {
        val gen = generator(ecLen)
        val rem = IntArray(ecLen)
        for (b in data) {
            val factor = (b.toInt() and 0xFF) xor rem[0]
            System.arraycopy(rem, 1, rem, 0, rem.size - 1)
            rem[rem.size - 1] = 0
            for (i in rem.indices) rem[i] = rem[i] xor gfMul(gen[i + 1], factor)
        }
        return ByteArray(ecLen) { rem[it].toByte() }
    }

    // ------------------------------------------------------------- матрица

    private class MatrixBuilder(val size: Int, val version: Int, val ecc: Ecc) {
        private val cells = Array(size) { BooleanArray(size) }
        /** false — модуль свободен для данных. */
        private val reserved = Array(size) { BooleanArray(size) }

        fun build(): Matrix = Matrix(size, cells)

        fun drawFunctionPatterns(ecc: Ecc) {
            for (i in 0 until size) {
                setFunction(6, i, i % 2 == 0)
                setFunction(i, 6, i % 2 == 0)
            }
            drawFinder(0, 0)
            drawFinder(0, size - 7)
            drawFinder(size - 7, 0)
            val centers = ALIGN[version] ?: intArrayOf()
            for (r in centers) for (c in centers) {
                if ((r == 6 && c == 6) || (r == 6 && c == size - 7) || (r == size - 7 && c == 6)) continue
                drawAlign(r, c)
            }
            drawFormat(0, ecc)
            if (version >= 7) drawVersion()
        }

        private fun setFunction(row: Int, col: Int, dark: Boolean) {
            if (row !in 0 until size || col !in 0 until size) return
            cells[row][col] = dark
            reserved[row][col] = true
        }

        private fun drawFinder(row: Int, col: Int) {
            for (r in -1..7) for (c in -1..7) {
                val rr = row + r
                val cc = col + c
                if (rr !in 0 until size || cc !in 0 until size) continue
                val dark = (r in 0..6 && (c == 0 || c == 6)) ||
                    (c in 0..6 && (r == 0 || r == 6)) ||
                    (r in 2..4 && c in 2..4)
                setFunction(rr, cc, dark)
            }
        }

        private fun drawAlign(row: Int, col: Int) {
            for (r in -2..2) for (c in -2..2) {
                val dark = maxOf(Math.abs(r), Math.abs(c)) != 1
                setFunction(row + r, col + c, dark)
            }
        }

        private fun drawFormat(mask: Int, ecc: Ecc) {
            val data = (ecc.formatBits shl 3) or mask
            var rem = data
            for (i in 0 until 10) rem = (rem shl 1) xor ((rem shr 9) * 0x537)
            val bits = ((data shl 10) or rem) xor 0x5412

            fun bit(i: Int) = (bits shr i) and 1 == 1
            for (i in 0..5) setFunction(i, 8, bit(i))
            setFunction(7, 8, bit(6))
            setFunction(8, 8, bit(7))
            setFunction(8, 7, bit(8))
            for (i in 9..14) setFunction(8, 14 - i, bit(i))

            for (i in 0..7) setFunction(8, size - 1 - i, bit(i))
            for (i in 8..14) setFunction(size - 15 + i, 8, bit(i))
            setFunction(size - 8, 8, true)
        }

        private fun drawVersion() {
            var rem = version
            for (i in 0 until 12) rem = (rem shl 1) xor ((rem shr 11) * 0x1F25)
            val bits = (version shl 12) or rem
            for (i in 0 until 18) {
                val dark = (bits shr i) and 1 == 1
                val a = size - 11 + i % 3
                val b = i / 3
                setFunction(b, a, dark)
                setFunction(a, b, dark)
            }
        }

        /** Кладём данные по «змейке» и выбираем лучшую маску. */
        fun placeData(codewords: ByteArray, forcedMask: Int?) {
            val bits = ArrayList<Boolean>(codewords.size * 8)
            for (b in codewords) for (i in 7 downTo 0) bits.add((b.toInt() shr i) and 1 == 1)

            fun layout(mask: Int) {
                var idx = 0
                var upward = true
                var col = size - 1
                while (col > 0) {
                    if (col == 6) col--
                    for (step in 0 until size) {
                        val row = if (upward) size - 1 - step else step
                        for (k in 0..1) {
                            val c = col - k
                            if (reserved[row][c]) continue
                            val bit = idx < bits.size && bits[idx]
                            cells[row][c] = bit xor maskBit(mask, row, c)
                            idx++
                        }
                    }
                    upward = !upward
                    col -= 2
                }
            }

            val original = Array(size) { r -> cells[r].copyOf() }
            var best: Array<BooleanArray>? = null
            var bestScore = Int.MAX_VALUE
            val masks = if (forcedMask != null) intArrayOf(forcedMask) else intArrayOf(0, 1, 2, 3, 4, 5, 6, 7)
            for (m in masks) {
                for (r in 0 until size) cells[r] = original[r].copyOf()
                layout(m)
                drawFormatAll(m)
                val score = penalty()
                if (score < bestScore) {
                    bestScore = score
                    best = Array(size) { r -> cells[r].copyOf() }
                }
            }
            if (best != null) for (r in 0 until size) cells[r] = best[r].copyOf()
        }

        private fun drawFormatAll(mask: Int) {
            // форматная информация зависит от маски: перерисовываем поверх данных
            val data = (ecc.formatBits shl 3) or mask
            var rem = data
            for (i in 0 until 10) rem = (rem shl 1) xor ((rem shr 9) * 0x537)
            val bits = ((data shl 10) or rem) xor 0x5412
            fun bit(i: Int) = (bits shr i) and 1 == 1
            for (i in 0..5) cells[i][8] = bit(i)
            cells[7][8] = bit(6)
            cells[8][8] = bit(7)
            cells[8][7] = bit(8)
            for (i in 9..14) cells[8][14 - i] = bit(i)
            for (i in 0..7) cells[8][size - 1 - i] = bit(i)
            for (i in 8..14) cells[size - 15 + i][8] = bit(i)
            cells[size - 8][8] = true
        }

        private fun maskBit(mask: Int, row: Int, col: Int): Boolean = when (mask) {
            0 -> (row + col) % 2 == 0
            1 -> row % 2 == 0
            2 -> col % 3 == 0
            3 -> (row + col) % 3 == 0
            4 -> (row / 2 + col / 3) % 2 == 0
            5 -> (row * col) % 2 + (row * col) % 3 == 0
            6 -> ((row * col) % 2 + (row * col) % 3) % 2 == 0
            else -> ((row + col) % 2 + (row * col) % 3) % 2 == 0
        }

        /** Штрафные баллы по правилам стандарта — выбираем самую «читаемую» маску. */
        fun penalty(): Int {
            var score = 0
            // 1. подряд идущие модули одного цвета
            for (i in 0 until size) {
                var runRow = 1
                var runCol = 1
                for (j in 1 until size) {
                    if (cells[i][j] == cells[i][j - 1]) {
                        runRow++
                    } else {
                        if (runRow >= 5) score += 3 + (runRow - 5)
                        runRow = 1
                    }
                    if (cells[j][i] == cells[j - 1][i]) {
                        runCol++
                    } else {
                        if (runCol >= 5) score += 3 + (runCol - 5)
                        runCol = 1
                    }
                }
                if (runRow >= 5) score += 3 + (runRow - 5)
                if (runCol >= 5) score += 3 + (runCol - 5)
            }
            // 2. блоки 2×2
            for (r in 0 until size - 1) for (c in 0 until size - 1) {
                val v = cells[r][c]
                if (v == cells[r][c + 1] && v == cells[r + 1][c] && v == cells[r + 1][c + 1]) score += 3
            }
            // 3. похоже на уголки искателя
            val p1 = booleanArrayOf(true, false, true, true, true, false, true, false, false, false, false)
            val p2 = booleanArrayOf(false, false, false, false, true, false, true, true, true, false, true)
            for (r in 0 until size) for (c in 0 until size - 10) {
                var m1 = true
                var m2 = true
                for (k in 0..10) {
                    if (cells[r][c + k] != p1[k]) m1 = false
                    if (cells[r][c + k] != p2[k]) m2 = false
                }
                if (m1) score += 40
                if (m2) score += 40
            }
            for (c in 0 until size) for (r in 0 until size - 10) {
                var m1 = true
                var m2 = true
                for (k in 0..10) {
                    if (cells[r + k][c] != p1[k]) m1 = false
                    if (cells[r + k][c] != p2[k]) m2 = false
                }
                if (m1) score += 40
                if (m2) score += 40
            }
            // 4. доля тёмных модулей
            var dark = 0
            for (r in 0 until size) for (c in 0 until size) if (cells[r][c]) dark++
            val percent = dark * 100 / (size * size)
            score += 10 * (Math.abs(percent - 50) / 5)
            return score
        }
    }
}
