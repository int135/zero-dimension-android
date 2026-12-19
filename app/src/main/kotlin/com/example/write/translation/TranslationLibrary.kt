package com.example.write.translation

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.write.localai.LocalModels
import com.example.write.localai.ModelPackage
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal class TranslationIssue(message: String) : Exception(message)
internal data class TranslationModel(val id: String, val name: String, val bytes: Long, val sharedWithWriting: Boolean)
internal data class TranslationModels(
    val choices: List<TranslationModel>,
    val selectedId: String?,
    val supported: Boolean,
) {
    val selected: TranslationModel? get() = choices.firstOrNull { it.id == selectedId }
}

private const val WRITING_PREFIX = "writing:"
private const val TRANSLATION_PREFIX = "translation:"
private const val LIBRARY_LIMIT = 8
private fun idOrNull(id: String): String? = runCatching { UUID.fromString(id).toString() }
    .getOrNull()?.takeIf { it == id }
private data class AvailableModel(val info: TranslationModel, val file: File)

/** Only exact identities count. A replaced writing model is not silently substituted. */
internal fun translationSelection(options: List<TranslationModel>, chosen: String?): String? =
    chosen?.takeIf { id -> options.any { it.id == id } }

internal class TranslationLibrary(context: Context) {
    private val app = context.applicationContext
    private val directory = File(app.noBackupFilesDir, "translation-models")
    private val pointer = File(directory, "selected.json")

    suspend fun options(): TranslationModels = withContext(Dispatchers.IO) {
        val choices = choices().map { it.info }
        TranslationModels(choices, translationSelection(choices, selected()), LocalModels.supported)
    }

    suspend fun select(id: String) = withContext(Dispatchers.IO) {
        mutation.withLock {
            if (!LocalModels.supported) throw TranslationIssue("这台设备不支持 LiteRT-LM 本机推理。")
            if (available(id) == null) throw TranslationIssue("所选模型已不可用，请重新选择。")
            ensureDirectory()
            writeMarker(pointer, JSONObject().put("id", id))
        }
    }

    suspend fun importModel(uri: Uri, onProgress: (String) -> Unit = {}): TranslationModel = withContext(Dispatchers.IO) {
        if (uri.scheme != "content") throw TranslationIssue("请从系统文件选择器选择本机模型文件。")
        if (!LocalModels.supported) throw TranslationIssue("这台设备不支持 LiteRT-LM 本机推理。")
        mutation.withLock {
            ensureDirectory()
            if (privateChoices().size >= LIBRARY_LIMIT) throw TranslationIssue("最多保留 $LIBRARY_LIMIT 个翻译模型，请先移除不用的模型。")
            removeOrphanCopies()
            val resolver = app.contentResolver
            val fields = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
            val (raw, bytes) = resolver.query(uri, fields, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) null else {
                    val name = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val size = cursor.getColumnIndex(OpenableColumns.SIZE)
                    (if (name < 0) null else cursor.getString(name)) to
                        (if (size < 0 || cursor.isNull(size)) null else cursor.getLong(size))
                }
            } ?: (null to null)
            val label = ModelPackage.name(raw ?: "未命名.litertlm")
            val freeAtStart = directory.usableSpace
            bytes?.takeIf { it > 0 }?.let { ModelPackage.checkSize(it, freeAtStart) }
            val id = UUID.randomUUID().toString()
            val model = File(directory, "$id.litertlm")
            val marker = meta(id)
            var committed = false
            try {
                onProgress("正在复制模型…")
                (resolver.openInputStream(uri) ?: throw IOException()).use { input ->
                    FileOutputStream(model).use { output ->
                        val buffer = ByteArray(256 * 1024)
                        var copied = 0L
                        var next = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (count == 0) throw IOException("未读取到模型数据")
                            copied += count
                            ModelPackage.checkSize(copied, freeAtStart)
                            output.write(buffer, 0, count)
                            if (copied >= next) {
                                onProgress("正在复制 · ${copied / 1048576} MiB")
                                next = copied + 8L * 1048576
                            }
                        }
                        output.fd.sync()
                        if (bytes != null && bytes > 0 && bytes != copied) throw TranslationIssue("模型未完整复制。")
                    }
                }
                if (model.length() < 4096) throw TranslationIssue("文件太短，不是完整模型。")
                val header = ByteArray(ModelPackage.HEADER_SIZE)
                DataInputStream(model.inputStream()).use { it.readFully(header) }
                ModelPackage.validate(header, model.length())
                currentCoroutineContext().ensureActive()
                onProgress("等待其他本机任务结束并验证模型…")
                LocalModels.checkAuxiliaryModel(model)
                currentCoroutineContext().ensureActive()
                writeMarker(marker, JSONObject().put("name", label).put("size", model.length()))
                committed = true
                TranslationModel(TRANSLATION_PREFIX + id, label, model.length(), false)
            } finally {
                if (!committed) model.delete()
            }
        }
    }

    suspend fun remove(id: String) = withContext(Dispatchers.IO) {
        mutation.withLock {
            val uid = id.removePrefix(TRANSLATION_PREFIX).takeIf { id.startsWith(TRANSLATION_PREFIX) }?.let(::idOrNull)
                ?: throw TranslationIssue("不能在翻译设置移除写作模型。")
            val row = privateModel(uid) ?: return@withLock
            LocalModels.deleteAuxiliaryModel(row.file)
            meta(uid).delete()
            if (selected() == id) pointer.delete()
            Unit
        }
    }

    /** Called under LocalModels' common lock, pinning the only local model for the entire translation. */
    internal fun selectedFile(): File {
        val id = selected() ?: throw TranslationIssue("请先选择一个离线翻译模型。")
        return available(id)?.file ?: throw TranslationIssue("之前选的模型已不可用，请重新选择。")
    }

    private fun ensureDirectory() {
        if (!directory.mkdirs() && !directory.isDirectory) throw IOException()
    }

    private fun meta(id: String) = File(directory, "$id.json")

    private fun selected(): String? = marker(pointer)?.optString("id")?.takeIf { it.isNotBlank() }

    private fun choices(): List<AvailableModel> = sharedModels() + privateChoices()

    private fun available(id: String): AvailableModel? = when {
        id.startsWith(WRITING_PREFIX) -> sharedModels().find { it.info.id == id }
        id.startsWith(TRANSLATION_PREFIX) -> idOrNull(id.removePrefix(TRANSLATION_PREFIX))?.let(::privateModel)
        else -> null
    }

    // 翻译固定使用用户选过的文件，切换写作模型不影响它。
    private fun sharedModels(): List<AvailableModel> = LocalModels.writingModels(app).models.map {
        AvailableModel(TranslationModel(WRITING_PREFIX + it.id, it.info.name, it.info.bytes, true), it.file)
    }

    private fun privateChoices(): List<AvailableModel> = directory.listFiles()?.asSequence().orEmpty()
        .filter { it.extension == "json" }
        .mapNotNull { idOrNull(it.nameWithoutExtension)?.let(::privateModel) }
        .sortedBy { it.info.name.lowercase() }.toList()

    private fun privateModel(id: String): AvailableModel? {
        val info = marker(meta(id)) ?: return null
        val file = File(directory, "$id.litertlm")
        val bytes = info.optLong("size", -1)
        val label = info.optString("name")
        if (!file.isFile || bytes < 4096 || bytes != file.length() || label.isBlank()) return null
        return AvailableModel(TranslationModel(TRANSLATION_PREFIX + id, label, bytes, false), file)
    }

    private fun marker(file: File): JSONObject? {
        if (!file.isFile || file.length() !in 1..4096) return null
        return runCatching { JSONObject(file.readText()) }.getOrNull()
    }

    private fun writeMarker(file: File, json: JSONObject) {
        val staging = File(directory, "${file.name}.pending")
        try {
            FileOutputStream(staging).use { out ->
                out.write(json.toString().toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            if (!staging.renameTo(file)) throw IOException()
        } finally {
            staging.delete()
        }
    }

    private fun removeOrphanCopies() {
        directory.listFiles()?.forEach { file ->
            val id = idOrNull(file.nameWithoutExtension)
            if (file.extension == "litertlm" && id != null && !meta(id).exists()) file.delete()
        }
    }

    private companion object {
        val mutation = Mutex()
    }
}
