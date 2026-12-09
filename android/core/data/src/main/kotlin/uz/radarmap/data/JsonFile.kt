package uz.radarmap.data

import uz.radarmap.crypto.OtaSignature
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID

/**
 * Атомарная файловая запись и потоковая проверка SHA-256 (`RadarMap/Support/JSONFile.swift`).
 * Запись всегда идёт во временный файл в той же директории + rename, чтобы сбой питания
 * или убийство процесса не оставляли битый JSON на диске.
 */
object JsonFile {
    fun writeAtomic(target: File, bytes: ByteArray) {
        val parent = target.parentFile ?: throw IllegalArgumentException("No parent dir for $target")
        if (!parent.exists()) parent.mkdirs()
        val tmp = File(parent, "${target.name}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(bytes)
                fos.fd.sync()
            }
            if (!tmp.renameTo(target)) {
                // Фолбэк для редких ФС, где rename поверх существующего файла требует delete
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    throw java.io.IOException("Atomic rename failed: $tmp -> $target")
                }
            }
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    fun readBytesOrNull(file: File): ByteArray? {
        if (!file.isFile) return null
        return try {
            file.readBytes()
        } catch (_: Exception) {
            null
        }
    }

    /** Потоковый SHA-256 (1 МБ буфер) — для многомегабайтных `.pmtiles` регионов без пика RAM. */
    fun sha256HexStream(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1024 * 1024)
        FileInputStream(file).use { fis ->
            while (true) {
                val n = fis.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        val bytes = digest.digest()
        val out = CharArray(bytes.size * 2)
        val hex = "0123456789abcdef"
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = hex[v ushr 4]
            out[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(out)
    }

    fun sha256Hex(bytes: ByteArray): String = OtaSignature.sha256Hex(bytes)
}
