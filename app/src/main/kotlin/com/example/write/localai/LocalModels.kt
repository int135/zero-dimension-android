package com.example.write.localai

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.ConversationConfig
import com.example.ourworld.core.data.ApiError
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class ModelInfo(val name: String, val bytes: Long)

object LocalModels {
    private val revision = MutableStateFlow(0L)
    val changes: StateFlow<Long> = revision.asStateFlow()
    val supported: Boolean
        get() = Build.SUPPORTED_ABIS.any { it == "arm64-v8a" || it == "x86_64" }

    private val access = Mutex()
    private val idleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var expiry: Job? = null
    private var engine: Engine? = null
    private var engineFile: File? = null
    private val pendingStops = AtomicInteger()
    internal data class Installed(val info: ModelInfo, val file: File) {
        val id get() = file.nameWithoutExtension
    }
    internal data class Library(val models: List<Installed>, val selectedId: String?) {
        val selected get() = models.firstOrNull { it.id == selectedId }
    }
    private fun root(context: Context) = File(context.noBackupFilesDir, "writing-model")

    // 兼容旧版单文件标记。只接受清单中已验证的模型，绝不扫描并启用未完成的导入。
    private fun library(dir: File): Library {
        val marker = File(dir, "current.json")
        if (!marker.isFile) return Library(emptyList(), null)
        val config = runCatching { JSONObject(marker.readText()) }.getOrElse {
            throw ApiError(500, "本机模型清单读取失败，原文件已保留。")
        }
        val rows = if (!config.has("models")) JSONArray().put(config) else config.optJSONArray("models")
            ?: throw ApiError(500, "本机模型清单格式无效，原文件已保留。")
        val models = (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val id = runCatching { UUID.fromString(row.getString("id")) }.getOrNull() ?: return@mapNotNull null
            val file = File(dir, "$id.litertlm")
            if (!file.isFile || file.length() != row.optLong("size", -1)) return@mapNotNull null
            Installed(ModelInfo(row.optString("name",file.name), file.length()), file)
        }.distinctBy { it.id }
        return Library(models, models.find { it.id == config.optString("id") }?.id)
    }

    // 一次原子替换同时提交模型列表与选择，避免切换中断后两者不一致。
    private fun saveLibrary(dir: File, value: Library) {
        val rows = JSONArray()
        for (model in value.models) rows.put(JSONObject().put("id",model.id)
            .put("name",model.info.name).put("size",model.info.bytes))
        val config = JSONObject().put("models",rows).put("id",value.selectedId)
        val pending = File(dir,"pending.json")
        try {
            FileOutputStream(pending).use {
                it.write(config.toString().toByteArray())
                it.fd.sync()
            }
            if (!pending.renameTo(File(dir,"current.json"))) throw IOException()
            revision.value += 1
        } finally {
            pending.delete()
        }
    }

    // 读取失败时仍可打开设置和使用 API。写入路径单独严格读取，避免覆盖损坏的清单。
    internal fun writingModels(context: Context): Library = try {
        library(root(context))
    } catch (_: ApiError) {
        Library(emptyList(), null)
    }
    internal suspend fun options(context: Context) = withContext(Dispatchers.IO) { writingModels(context) }

    internal suspend fun select(context: Context, id: String) = withContext(Dispatchers.IO) {
        requirePlatform()
        access.withLock {
            val dir = root(context)
            val current = library(dir)
            if (current.models.none { it.id == id }) throw ApiError(404,"所选模型已不可用，请重新选择。")
            if (id != current.selectedId) {
                ensureNoDrainingEngine()
                dropEngine()
                saveLibrary(dir,current.copy(selectedId = id))
            }
        }
    }

    suspend fun info(context: Context): ModelInfo? = withContext(Dispatchers.IO) {
        writingModels(context).selected?.info
    }

    private fun requirePlatform() {
        if (!supported) throw ApiError(400, "此设备不支持本地推理，请使用 arm64-v8a 或 x86_64 设备。")
    }

    private fun dropEngine() {
        expiry?.cancel()
        expiry = null
        val previous = engine
        engine = null
        engineFile = null
        previous?.close()
    }

    /** Retain only weights, not a conversation. Never replace/delete an in-use model file. */
    internal suspend fun <T> using(context: Context, block: suspend (LiteGenerator.Lease) -> T): T =
        usingLocalFile(resolve = {
            writingModels(context).selected?.file
                ?: throw ApiError(503, "请在「本机模型」中导入 .litertlm 模型。未导入时仍可手动写作、阅读。")
        }, block = block)

    private fun ensureNoDrainingEngine() {
        if (pendingStops.get() > 0) throw ApiError(503, "本机模型仍在停止，请稍后再试或重启应用。")
    }

    /** Resolve the chosen file under the same lock as replacement/removal; no implicit default. */
    internal suspend fun <T> usingLocalFile(resolve: () -> File, block: suspend (LiteGenerator.Lease) -> T): T =
        access.withLock {
        requirePlatform()
        ensureNoDrainingEngine()
        expiry?.cancel()
        try {
            withContext(Dispatchers.IO) {
                val file = resolve()
                if (engine == null || engineFile != file) {
                    dropEngine()
                    engine = LiteGenerator.open(file)
                    engineFile = file
                }
            }
            val lease = LiteGenerator.Lease(checkNotNull(engine))
            try {
                block(lease)
            } finally {
                lease.draining?.let { old ->
                    // A late callback may touch only this retired engine; release safely off
                    // the caller's path. Android retains an open mmap even on file unlink.
                    engine = null
                    engineFile = null
                    pendingStops.incrementAndGet()
                    idleScope.launch {
                        old.finished.await()
                        try {
                            runCatching { old.session.close() }
                            runCatching { lease.engine.close() }
                        } finally {
                            pendingStops.decrementAndGet()
                        }
                    }
                }
            }
        } finally {
            expiry = idleScope.launch {
                delay(45_000)
                access.withLock { dropEngine() }
            }
        }
    }

    internal suspend fun checkAuxiliaryModel(file: File) = withContext(Dispatchers.IO) {
        access.withLock {
            requirePlatform()
            ensureNoDrainingEngine()
            validateLoad(file)
        }
    }

    internal suspend fun deleteAuxiliaryModel(file: File) = withContext(Dispatchers.IO) {
        access.withLock {
            if (engineFile == file) dropEngine()
            if (file.isFile && !file.delete()) throw IOException()
        }
    }

    private fun validateLoad(file: File) {
        dropEngine()
        LiteGenerator.open(file).use { test ->
            test.createConversation(ConversationConfig(automaticToolCalling = false)).close()
        }
    }

    suspend fun importDocument(context: Context, uri: Uri, report: (String) -> Unit) {
        require(uri.scheme == "content") { "请选择本机文件。" }
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
            val (label, size) = resolver.query(uri, columns, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val label = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val size = cursor.getColumnIndex(OpenableColumns.SIZE)
                val name = if (label >= 0) cursor.getString(label) else null
                name to if (size >= 0 && !cursor.isNull(size)) cursor.getLong(size) else null
            } ?: (null to null)
            install(context, label ?: "未命名.litertlm", size, report) {
                resolver.openInputStream(uri) ?: throw IOException()
            }
        }
    }

    internal suspend fun install(
        context: Context,
        displayName: String,
        size: Long?,
        report: (String) -> Unit,
        source: () -> InputStream,
    ) = withContext(Dispatchers.IO) {
        requirePlatform()
        val name = ModelPackage.name(displayName)
        report("等待正在进行的创作结束…")
        access.withLock {
            val dir = root(context)
            if (!dir.mkdirs() && !dir.isDirectory) throw IOException()
            val previous = library(dir)
            // 只清理未提交的临时副本。其他已导入的模型可能仍被翻译功能选用。
            val staged = File(dir, "importing.litertlm")
            if (staged.exists() && !staged.delete()) throw IOException()
            val space = dir.usableSpace
            size?.takeIf { it > 0 }?.let { ModelPackage.checkSize(it, space) }
            val id = UUID.randomUUID()
            val finished = File(dir, "$id.litertlm")
            var committed = false
            try {
                report("正在复制模型…")
                source().use { input ->
                    FileOutputStream(staged).use { output ->
                        val buffer = ByteArray(256 * 1024)
                        var copied = 0L
                        var nextReport = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            copied += count
                            ModelPackage.checkSize(copied, space)
                            output.write(buffer, 0, count)
                            if (copied >= nextReport) {
                                report("正在复制 · ${copied / 1048576} MiB")
                                nextReport = copied + 4L * 1048576
                            }
                        }
                        output.fd.sync()
                        require(size == null || size <= 0 || copied == size) { "模型未完整复制，请重新选择。" }
                    }
                }
                val bytes = staged.length()
                val header = ByteArray(ModelPackage.HEADER_SIZE)
                staged.inputStream().use { require(it.read(header) == header.size) { "文件太短，不是完整的模型。" } }
                ModelPackage.validate(header, bytes)
                currentCoroutineContext().ensureActive()
                report("正在本机验证模型，首次加载可能较慢…")
                ensureNoDrainingEngine()
                validateLoad(staged)
                currentCoroutineContext().ensureActive()
                if (!staged.renameTo(finished)) throw IOException()
                val added = Installed(ModelInfo(name,bytes),finished)
                saveLibrary(dir, Library(previous.models + added, previous.selectedId ?: added.id))
                committed = true
            } finally {
                if (!committed) {
                    staged.delete()
                    finished.delete()
                }
            }
        }
    }

    suspend fun remove(context: Context, id: String? = null) = withContext(Dispatchers.IO) {
        access.withLock {
            val dir = root(context)
            val before = library(dir)
            val model = before.models.find { it.id == (id ?: before.selectedId) } ?: return@withLock
            if (engineFile == model.file) dropEngine()
            saveLibrary(dir, Library(before.models - model,before.selectedId?.takeUnless { it == model.id }))
            if (!model.file.delete()) {
                saveLibrary(dir,before)
                throw IOException()
            }
        }
    }

    internal fun errorText(error: Throwable): String = when (error) {
        is CancellationException -> throw error
        is ApiError -> error.message ?: "请检查模型设置。"
        is OutOfMemoryError -> "设备内存不足，请关闭其他应用或换用较小的量化模型。"
        is LinkageError -> "当前设备无法加载推理运行库，请核对 Android 版本与 CPU 架构。"
        is SecurityException -> "无法读取所选文档，请通过系统文件选择器重新授权。"
        is IOException -> "本机读写失败，请检查模型文件和可用存储空间。"
        is VirtualMachineError, is ThreadDeath -> throw error
        else -> {
            val message = error.message.orEmpty().lowercase()
            if ("token" in message || "context length" in message || "kv cache" in message) {
                "模型上下文不足，请缩短选文、前情或角色设定，或换用长上下文模型。"
            } else "模型无法完成本次操作，请检查 .litertlm 文件是否完整并支持 CPU 文本推理。"
        }
    }
}
