package com.example.write.localai

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Lightweight preflight only; accepting a package also requires opening it with LiteRT-LM. */
internal object ModelPackage {
    const val HEADER_SIZE = 32
    const val RESERVE = 96L * 1024 * 1024
    private const val MAX_BYTES = 12L * 1024 * 1024 * 1024

    fun name(raw: String): String {
        val label = raw.substringAfterLast('/').substringAfterLast('\\')
            .filterNot { it.isISOControl() || it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' }
            .trim()
        require(label.endsWith(".litertlm", ignoreCase = true)) {
            "请选择 .litertlm 指令模型，不能直接使用 GGUF、.task 或压缩包。"
        }
        return label.takeLast(128)
    }

    fun checkSize(bytes: Long, availableAtStart: Long) {
        require(bytes in 0..MAX_BYTES) { "模型过大，请换用 12 GiB 以内的量化模型。" }
        require(bytes <= availableAtStart - RESERVE) { "设备可用空间不足，请保留模型文件大小以外的 96 MiB。" }
    }

    fun validate(header: ByteArray, bytes: Long) {
        require(header.size == HEADER_SIZE && String(header, 0, 8, Charsets.US_ASCII) == "LITERTLM") {
            "模型文件头无效。请确认已下载完整的 .litertlm 文件，而不是网页或改名文件。"
        }
        val metadataEnd = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getLong(24)
        require(metadataEnd in (HEADER_SIZE + 1L) until bytes && bytes >= 4096L) {
            "模型文件不完整或版本不兼容，请重新选择。"
        }
    }
}
