package dev.jairoserrano.solardream.ui

import android.graphics.Bitmap
import android.graphics.Color

/**
 * Pure-Kotlin ISO/IEC 18004 QR Code encoder (Byte mode, ECC Level M, Versions 1–4).
 * Zero external dependencies — supports up to 62 UTF-8 bytes, enough for `sue-tv://pair?code=XXXX-XXXX`.
 */
object QrCode {
    class Matrix(val size: Int, val modules: BooleanArray) {
        fun get(x: Int, y: Int): Boolean = modules[y * size + x]

        fun toBitmap(scale: Int = 10, quietZone: Int = 4): Bitmap {
            require(scale > 0 && quietZone >= 0)
            val total = (size + quietZone * 2) * scale
            val pixels = IntArray(total * total) { Color.WHITE }
            for (y in 0 until size) {
                for (x in 0 until size) {
                    if (!get(x, y)) continue
                    val px = (x + quietZone) * scale
                    val py = (y + quietZone) * scale
                    for (dy in 0 until scale) {
                        val row = (py + dy) * total + px
                        for (dx in 0 until scale) {
                            pixels[row + dx] = Color.BLACK
                        }
                    }
                }
            }
            return Bitmap.createBitmap(pixels, total, total, Bitmap.Config.ARGB_8888)
        }
    }

    // Version specs for ECC Level M: (version, dataCodewords, ecCodewordsPerBlock, alignmentCenters)
    private data class Spec(
        val version: Int,
        val dataBytes: Int,
        val ecBytes: Int,
        val blocks: Int,
        val alignment: IntArray,
    )

    private val SPECS = arrayOf(
        Spec(1, 16, 10, 1, intArrayOf()),
        Spec(2, 28, 16, 1, intArrayOf(6, 18)),
        Spec(3, 44, 26, 1, intArrayOf(6, 22)),
        Spec(4, 64, 18, 2, intArrayOf(6, 26)),
    )

    private val GF_EXP = IntArray(512)
    private val GF_LOG = IntArray(256)

    init {
        var v = 1
        for (i in 0 until 255) {
            GF_EXP[i] = v
            GF_LOG[v] = i
            v = v shl 1
            if (v and 0x100 != 0) v = v xor 0x11d
        }
        for (i in 255 until 512) GF_EXP[i] = GF_EXP[i - 255]
    }

    private fun gfMul(a: Int, b: Int): Int =
        if (a == 0 || b == 0) 0 else GF_EXP[GF_LOG[a] + GF_LOG[b]]

    private fun rsGenerator(degree: Int): IntArray {
        var poly = intArrayOf(1)
        for (i in 0 until degree) {
            val next = IntArray(poly.size + 1)
            val root = GF_EXP[i]
            for (j in poly.indices) {
                next[j] = next[j] xor poly[j]
                next[j + 1] = next[j + 1] xor gfMul(poly[j], root)
            }
            poly = next
        }
        return poly
    }

    private fun rsCompute(data: IntArray, ecLen: Int): IntArray {
        val gen = rsGenerator(ecLen)
        val rem = IntArray(ecLen)
        for (b in data) {
            val factor = b xor rem[0]
            System.arraycopy(rem, 1, rem, 0, ecLen - 1)
            rem[ecLen - 1] = 0
            if (factor != 0) {
                for (i in 0 until ecLen) {
                    rem[i] = rem[i] xor gfMul(gen[i + 1], factor)
                }
            }
        }
        return rem
    }

    fun encode(text: String): Matrix {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val spec = SPECS.firstOrNull { bytes.size + 2 <= it.dataBytes }
            ?: throw IllegalArgumentException("QR payload exceeds max supported size (${bytes.size} bytes)")
        val codewords = buildCodewords(bytes, spec)
        val size = spec.version * 4 + 17
        val base = BooleanArray(size * size)
        val reserved = BooleanArray(size * size)

        drawFinder(base, reserved, size, 0, 0)
        drawFinder(base, reserved, size, size - 7, 0)
        drawFinder(base, reserved, size, 0, size - 7)
        drawTiming(base, reserved, size)
        if (spec.alignment.size >= 2) {
            for (ay in spec.alignment) {
                for (ax in spec.alignment) {
                    if (reserved[ay * size + ax]) continue
                    drawAlignment(base, reserved, size, ax, ay)
                }
            }
        }
        reserveFormat(reserved, size)
        // Dark module
        val darkX = 8
        val darkY = 4 * spec.version + 9
        base[darkY * size + darkX] = true
        reserved[darkY * size + darkX] = true

        placeData(base, reserved, size, codewords)

        var bestMask = 0
        var bestPenalty = Int.MAX_VALUE
        var bestModules = base
        for (mask in 0..7) {
            val candidate = applyMask(base, reserved, size, mask)
            drawFormat(candidate, size, mask)
            val p = penalty(candidate, size)
            if (p < bestPenalty) {
                bestPenalty = p
                bestMask = mask
                bestModules = candidate
            }
        }
        check(bestMask in 0..7)
        return Matrix(size, bestModules)
    }

    private fun buildCodewords(payload: ByteArray, spec: Spec): IntArray {
        val bits = ArrayList<Int>(spec.dataBytes * 8)
        fun push(value: Int, len: Int) {
            for (i in len - 1 downTo 0) bits.add((value ushr i) and 1)
        }
        push(0b0100, 4) // Byte mode
        push(payload.size, 8) // Char count (8 bits for versions 1-9)
        for (b in payload) push(b.toInt() and 0xFF, 8)
        val maxBits = spec.dataBytes * 8
        val terminator = minOf(4, maxBits - bits.size)
        push(0, terminator)
        while (bits.size % 8 != 0) bits.add(0)

        val data = IntArray(spec.dataBytes)
        val fullBytes = bits.size / 8
        for (i in 0 until fullBytes) {
            var v = 0
            for (j in 0 until 8) v = (v shl 1) or bits[i * 8 + j]
            data[i] = v
        }
        var pad = 0xEC
        for (i in fullBytes until spec.dataBytes) {
            data[i] = pad
            pad = if (pad == 0xEC) 0x11 else 0xEC
        }

        val blockDataLen = spec.dataBytes / spec.blocks
        val dataBlocks = Array(spec.blocks) { idx ->
            data.copyOfRange(idx * blockDataLen, (idx + 1) * blockDataLen)
        }
        val ecBlocks = Array(spec.blocks) { idx ->
            rsCompute(dataBlocks[idx], spec.ecBytes)
        }
        val out = IntArray(spec.dataBytes + spec.ecBytes * spec.blocks)
        var pos = 0
        for (i in 0 until blockDataLen) {
            for (b in 0 until spec.blocks) out[pos++] = dataBlocks[b][i]
        }
        for (i in 0 until spec.ecBytes) {
            for (b in 0 until spec.blocks) out[pos++] = ecBlocks[b][i]
        }
        return out
    }

    private fun drawFinder(m: BooleanArray, r: BooleanArray, size: Int, x0: Int, y0: Int) {
        for (dy in -1..7) {
            for (dx in -1..7) {
                val x = x0 + dx
                val y = y0 + dy
                if (x !in 0 until size || y !in 0 until size) continue
                val dark = dx in 0..6 && dy in 0..6 && (
                    dx == 0 || dx == 6 || dy == 0 || dy == 6 || (dx in 2..4 && dy in 2..4)
                )
                m[y * size + x] = dark
                r[y * size + x] = true
            }
        }
    }

    private fun drawAlignment(m: BooleanArray, r: BooleanArray, size: Int, cx: Int, cy: Int) {
        for (dy in -2..2) {
            for (dx in -2..2) {
                val idx = (cy + dy) * size + (cx + dx)
                val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                m[idx] = dist != 1
                r[idx] = true
            }
        }
    }

    private fun drawTiming(m: BooleanArray, r: BooleanArray, size: Int) {
        for (i in 8 until size - 8) {
            val dark = i % 2 == 0
            if (!r[6 * size + i]) { m[6 * size + i] = dark; r[6 * size + i] = true }
            if (!r[i * size + 6]) { m[i * size + 6] = dark; r[i * size + 6] = true }
        }
    }

    private fun reserveFormat(r: BooleanArray, size: Int) {
        for (i in 0..8) {
            r[8 * size + i] = true
            r[i * size + 8] = true
        }
        for (i in 0..7) {
            r[8 * size + (size - 1 - i)] = true
            r[(size - 1 - i) * size + 8] = true
        }
    }

    private fun placeData(m: BooleanArray, r: BooleanArray, size: Int, codewords: IntArray) {
        var bitIdx = 0
        val totalBits = codewords.size * 8
        var up = true
        var col = size - 1
        while (col > 0) {
            if (col == 6) col--
            for (step in 0 until size) {
                val y = if (up) size - 1 - step else step
                for (dx in 0..1) {
                    val x = col - dx
                    val idx = y * size + x
                    if (r[idx]) continue
                    val dark = if (bitIdx < totalBits) {
                        ((codewords[bitIdx ushr 3] ushr (7 - (bitIdx and 7))) and 1) == 1
                    } else false
                    m[idx] = dark
                    bitIdx++
                }
            }
            up = !up
            col -= 2
        }
    }

    private fun applyMask(src: BooleanArray, r: BooleanArray, size: Int, mask: Int): BooleanArray {
        val out = src.copyOf()
        for (y in 0 until size) {
            for (x in 0 until size) {
                val idx = y * size + x
                if (r[idx]) continue
                val flip = when (mask) {
                    0 -> (y + x) % 2 == 0
                    1 -> y % 2 == 0
                    2 -> x % 3 == 0
                    3 -> (y + x) % 3 == 0
                    4 -> ((y / 2) + (x / 3)) % 2 == 0
                    5 -> (y * x) % 2 + (y * x) % 3 == 0
                    6 -> ((y * x) % 2 + (y * x) % 3) % 2 == 0
                    else -> ((y + x) % 2 + (y * x) % 3) % 2 == 0
                }
                if (flip) out[idx] = !out[idx]
            }
        }
        return out
    }

    private fun formatBits(mask: Int): Int {
        // ECC Level M = 00
        val data = (0b00 shl 3) or mask
        var rem = data shl 10
        val poly = 0b10100110111
        for (i in 14 downTo 10) {
            if ((rem and (1 shl i)) != 0) rem = rem xor (poly shl (i - 10))
        }
        return ((data shl 10) or rem) xor 0b101010000010010
    }

    private fun drawFormat(m: BooleanArray, size: Int, mask: Int) {
        val bits = formatBits(mask)
        val topCoords = arrayOf(
            8 to 0, 8 to 1, 8 to 2, 8 to 3, 8 to 4, 8 to 5, 8 to 7, 8 to 8,
            7 to 8, 5 to 8, 4 to 8, 3 to 8, 2 to 8, 1 to 8, 0 to 8,
        )
        for (i in 0 until 15) {
            val dark = ((bits ushr i) and 1) == 1
            val (tx, ty) = topCoords[i]
            m[ty * size + tx] = dark
            if (i < 8) {
                m[8 * size + (size - 1 - i)] = dark
            } else {
                m[(size - 15 + i) * size + 8] = dark
            }
        }
    }

    private fun penalty(m: BooleanArray, size: Int): Int {
        var score = 0
        // Rule 1: runs of 5+ same color
        for (y in 0 until size) {
            var run = 1
            for (x in 1 until size) {
                if (m[y * size + x] == m[y * size + x - 1]) run++ else {
                    if (run >= 5) score += 3 + (run - 5)
                    run = 1
                }
            }
            if (run >= 5) score += 3 + (run - 5)
        }
        for (x in 0 until size) {
            var run = 1
            for (y in 1 until size) {
                if (m[y * size + x] == m[(y - 1) * size + x]) run++ else {
                    if (run >= 5) score += 3 + (run - 5)
                    run = 1
                }
            }
            if (run >= 5) score += 3 + (run - 5)
        }
        // Rule 2: 2x2 blocks
        for (y in 0 until size - 1) {
            for (x in 0 until size - 1) {
                val c = m[y * size + x]
                if (c == m[y * size + x + 1] && c == m[(y + 1) * size + x] && c == m[(y + 1) * size + x + 1]) {
                    score += 3
                }
            }
        }
        // Rule 4: dark ratio balance
        var darkCount = 0
        for (b in m) if (b) darkCount++
        val pct = darkCount * 100 / m.size
        score += (kotlin.math.abs(pct - 50) / 5) * 10
        return score
    }
}
