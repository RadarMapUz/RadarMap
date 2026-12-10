package uz.radarmap.data

import android.app.backup.BackupManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Автоматическая защита истории поездок от удаления приложения:
 * 1) Сигнализирует системному `BackupManager` (E2EE Android Auto Backup, без ключей семьи),
 * 2) На Android 10–16 (API 29+) без лишних разрешений обновляет единый файл
 *    `Downloads/RadarMap/RadarMap-auto-backup.json` через `MediaStore.Downloads`,
 *    который переживает полное удаление APK и работает даже на устройствах без Google-сервисов.
 *
 * Гарантия безопасности: НИКОГДА не перезаписывает автокопию пустой базой (0 поездок),
 * чтобы переустановленное приложение не затёрло сохранённую историю пользователя.
 */
object LocalAutoBackup {
    const val SUBFOLDER: String = "RadarMap"
    const val FILE_NAME: String = "RadarMap-auto-backup.json"
    const val MIME_TYPE: String = "application/json"

    fun shouldWriteAutoBackup(
        enabled: Boolean,
        tripCount: Int,
        dayCount: Int,
        customCameraCount: Int,
    ): Boolean = enabled && (tripCount > 0 || dayCount > 0 || customCameraCount > 0)

    /** Уведомляет системный Android Auto Backup об изменении пользовательских данных. */
    fun notifySystemBackup(context: Context?) {
        val appCtx = context?.applicationContext ?: return
        runCatching { BackupManager.dataChanged(appCtx.packageName) }
    }

    /**
     * Атомарно обновляет локальную автокопию `Downloads/RadarMap/RadarMap-auto-backup.json`
     * (API 29+, без storage-разрешений). Возвращает `true`, если копия успешно записана.
     */
    suspend fun saveSnapshot(
        context: Context,
        jsonContent: String,
        storage: Storage,
        tripCount: Int,
        dayCount: Int,
        customCameraCount: Int,
        enabled: Boolean,
    ): Boolean = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        notifySystemBackup(appCtx)

        if (!shouldWriteAutoBackup(enabled, tripCount, dayCount, customCameraCount)) {
            return@withContext false
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return@withContext false
        }

        val bytes = jsonContent.toByteArray(Charsets.UTF_8)
        val resolver = appCtx.contentResolver

        // 1. Сначала пытаемся обновить уже созданный ЭТОЙ установкой файл на месте (без дубликатов).
        val savedUriStr = runCatching { storage.get(Storage.Keys.AUTO_BACKUP_MEDIA_URI) }.getOrNull()
        if (!savedUriStr.isNullOrBlank()) {
            val savedUri = runCatching { Uri.parse(savedUriStr) }.getOrNull()
            if (savedUri != null && writeToExistingUri(resolver, savedUri, bytes)) {
                return@withContext true
            }
        }

        // 2. Первая запись после установки (или старый файл был удалён пользователем) — создаём запись в Downloads/RadarMap.
        val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/$SUBFOLDER/"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, FILE_NAME)
            put(MediaStore.Downloads.MIME_TYPE, MIME_TYPE)
            put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val insertedUri = runCatching {
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        }.getOrNull() ?: return@withContext false

        val wrote = runCatching {
            resolver.openOutputStream(insertedUri, "wt")?.use { out ->
                out.write(bytes)
                out.flush()
            } ?: error("Null output stream for $insertedUri")
            val doneValues = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            resolver.update(insertedUri, doneValues, null, null)
            true
        }.getOrElse {
            runCatching { resolver.delete(insertedUri, null, null) }
            false
        }

        if (wrote) {
            runCatching { storage.set(Storage.Keys.AUTO_BACKUP_MEDIA_URI, insertedUri.toString()) }
        }
        wrote
    }

    private fun writeToExistingUri(
        resolver: android.content.ContentResolver,
        uri: Uri,
        bytes: ByteArray,
    ): Boolean = runCatching {
        resolver.openOutputStream(uri, "wt")?.use { out ->
            out.write(bytes)
            out.flush()
        } ?: return@runCatching false
        true
    }.getOrDefault(false)
}
