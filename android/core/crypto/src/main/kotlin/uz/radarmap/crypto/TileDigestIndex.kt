package uz.radarmap.crypto

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Компактный бинарный индекс SHA-256 тайлов (`RMTI` v1, зеркало `TileDigestIndex.swift`).
 *
 * Формат (Little-Endian):
 * - `[0..4]`   ASCII `"RMTI"` (`0x52 0x4D 0x54 0x49`)
 * - `[4]`      `uint8` format = `1`
 * - `[5..13]`  `int64 LE` release `version`
 * - `[13..17]` `uint32 LE` `count` (`N`)
 * - `N * 8`    `uint64 LE` упакованные ключи `(z << 48) | (x << 24) | y`, строго по возрастанию
 * - `N * 32`   сырые 32-байтные SHA-256 дайджесты в том же порядке
 */
class TileDigestIndex private constructor(
    val version: Long,
    private val keys: LongArray,
    private val digests: ByteArray,
) {
    val count: Int get() = keys.size
    val isEmpty: Boolean get() = keys.isEmpty()

    /** Совпадает ли сырой 32-байтный SHA-256 дайджест тайла [tileKey] (`"z/x/y"`). */
    fun matches(tileKey: String, digest: ByteArray): Boolean {
        if (digest.size != DIGEST_LENGTH) return false
        val packed = packed(tileKey) ?: return false
        return matchesPacked(packed, digest)
    }

    fun matches(z: Int, x: Int, y: Int, digest: ByteArray): Boolean {
        if (digest.size != DIGEST_LENGTH) return false
        val packed = packed(z, x, y) ?: return false
        return matchesPacked(packed, digest)
    }

    private fun matchesPacked(packedKey: Long, digest: ByteArray): Boolean {
        val idx = slotOf(packedKey)
        if (idx < 0) return false
        val start = idx * DIGEST_LENGTH
        for (i in 0 until DIGEST_LENGTH) {
            if (digests[start + i] != digest[i]) return false
        }
        return true
    }

    fun contains(tileKey: String): Boolean {
        val packed = packed(tileKey) ?: return false
        return slotOf(packed) >= 0
    }

    fun contains(z: Int, x: Int, y: Int): Boolean {
        val packed = packed(z, x, y) ?: return false
        return slotOf(packed) >= 0
    }

    private fun slotOf(key: Long): Int {
        var low = 0
        var high = keys.size - 1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val v = keys[mid]
            val cmp = java.lang.Long.compareUnsigned(v, key)
            when {
                cmp == 0 -> return mid
                cmp < 0 -> low = mid + 1
                else -> high = mid - 1
            }
        }
        return -1
    }

    fun serialize(): ByteArray {
        val buf = ByteBuffer.allocate(HEADER_LENGTH + keys.size * (8 + DIGEST_LENGTH))
            .order(ByteOrder.LITTLE_ENDIAN)
        buf.put(MAGIC)
        buf.put(FORMAT_V1)
        buf.putLong(version)
        buf.putInt(keys.size)
        for (k in keys) buf.putLong(k)
        buf.put(digests)
        return buf.array()
    }

    companion object {
        const val DIGEST_LENGTH: Int = 32
        private const val HEADER_LENGTH: Int = 17
        private const val FORMAT_V1: Byte = 1
        private val MAGIC = byteArrayOf(0x52, 0x4D, 0x54, 0x49) // "RMTI"

        /** `"15/22686/12247"` -> упакованный 64-битный беззнаковый ключ. */
        fun packed(tileKey: String): Long? {
            var z = 0
            var x = 0
            var y = 0
            var field = 0
            var digits = 0
            for (ch in tileKey) {
                if (ch == '/') {
                    if (digits == 0) return null
                    field++
                    digits = 0
                    if (field > 2) return null
                    continue
                }
                if (ch !in '0'..'9') return null
                digits++
                if (digits > 8) return null
                val d = ch - '0'
                when (field) {
                    0 -> z = z * 10 + d
                    1 -> x = x * 10 + d
                    else -> y = y * 10 + d
                }
            }
            if (field != 2 || digits == 0) return null
            return packed(z, x, y)
        }

        fun packed(z: Int, x: Int, y: Int): Long? {
            if (z !in 0..24) return null
            if (x < 0 || x >= (1 shl 24)) return null
            if (y < 0 || y >= (1 shl 24)) return null
            return (z.toLong() shl 48) or (x.toLong() shl 24) or y.toLong()
        }

        /** 64 hex-символа -> 32 байта; null при любом нарушении. */
        fun hexToBytes(hex: String): ByteArray? {
            if (hex.length != DIGEST_LENGTH * 2) return null
            val out = ByteArray(DIGEST_LENGTH)
            for (i in 0 until DIGEST_LENGTH) {
                val hi = nibble(hex[i * 2])
                val lo = nibble(hex[i * 2 + 1])
                if (hi < 0 || lo < 0) return null
                out[i] = ((hi shl 4) or lo).toByte()
            }
            return out
        }

        private fun nibble(ch: Char): Int = when (ch) {
            in '0'..'9' -> ch - '0'
            in 'a'..'f' -> ch - 'a' + 10
            in 'A'..'F' -> ch - 'A' + 10
            else -> -1
        }

        /** Сборка из словаря `tileKey -> sha256Hex` (legacy `mvt_index.json` / тесты). */
        fun fromMap(version: Long, tiles: Map<String, String>): TileDigestIndex {
            val pairs = ArrayList<Pair<Long, ByteArray>>(tiles.size)
            for ((k, hex) in tiles) {
                val p = packed(k) ?: continue
                val b = hexToBytes(hex) ?: continue
                pairs.add(p to b)
            }
            pairs.sortWith { a, b -> java.lang.Long.compareUnsigned(a.first, b.first) }
            val keys = LongArray(pairs.size)
            val digests = ByteArray(pairs.size * DIGEST_LENGTH)
            for (i in pairs.indices) {
                keys[i] = pairs[i].first
                System.arraycopy(pairs[i].second, 0, digests, i * DIGEST_LENGTH, DIGEST_LENGTH)
            }
            return TileDigestIndex(version, keys, digests)
        }

        /** Разбор бинарного файла `RMTI` v1. `null` на любой ошибке (fail-closed). */
        fun parse(data: ByteArray): TileDigestIndex? {
            if (data.size < HEADER_LENGTH) return null
            for (i in 0 until 4) if (data[i] != MAGIC[i]) return null
            if (data[4] != FORMAT_V1) return null
            val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            val version = buf.getLong(5)
            val countLong = buf.getInt(13).toLong() and 0xFFFF_FFFFL
            if (countLong > Int.MAX_VALUE / 40L) return null
            val count = countLong.toInt()
            val expected = HEADER_LENGTH.toLong() + countLong * (8L + DIGEST_LENGTH.toLong())
            if (data.size.toLong() != expected) return null

            val keys = LongArray(count)
            var offset = HEADER_LENGTH
            for (i in 0 until count) {
                val k = buf.getLong(offset)
                if (i > 0 && java.lang.Long.compareUnsigned(keys[i - 1], k) >= 0) {
                    return null // строго возрастающий порядок — часть контракта бинарного поиска
                }
                keys[i] = k
                offset += 8
            }
            val digests = data.copyOfRange(offset, data.size)
            return TileDigestIndex(version, keys, digests)
        }
    }
}
