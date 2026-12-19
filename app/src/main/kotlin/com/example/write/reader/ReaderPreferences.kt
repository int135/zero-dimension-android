package com.example.write.reader

import android.content.Context

/** Only preferences and numeric anchors; neither chapter text nor file URIs are cached here. */
internal class ReaderPreferences(context: Context) {
    private val data = context.applicationContext.getSharedPreferences("local_reader_v1", Context.MODE_PRIVATE)

    fun hasPaperOverride() = data.contains("paper")
    fun hasFontSizeOverride() = data.contains("size")

    fun style(dark: Boolean) = ReaderStyle(
        size = data.getInt("size", 19),
        leading = data.getInt("leading", 18),
        paper = data.getInt("paper", if (dark) 2 else 0),
        serif = data.getBoolean("serif", true),
    ).checked()

    fun style(value: ReaderStyle, sizeChanged: Boolean) {
        data.edit().apply {
            // Changing paper/family alone should not pin the default font size.
            if (sizeChanged || hasFontSizeOverride()) putInt("size", value.size)
            putInt("leading", value.leading)
            putInt("paper", value.paper)
            putBoolean("serif", value.serif)
        }.apply()
    }

    fun spot(id: Long): ReadingSpot? {
        if (!data.contains("$id.chapter")) return null
        return ReadingSpot(
            chapter = data.getLong("$id.chapter", -1),
            ordinal = data.getInt("$id.ordinal", 0),
            start = data.getInt("$id.start", -1),
            pixels = data.getInt("$id.pixels", 0),
            percent = data.getInt("$id.percent", 0).coerceIn(0, 100),
            viewed = data.getLong("$id.viewed", 0),
        )
    }

    fun save(id: Long, point: ReadingSpot) {
        data.edit().putLong("$id.chapter", point.chapter).putInt("$id.ordinal", point.ordinal)
            .putInt("$id.start", point.start).putInt("$id.pixels", point.pixels)
            .putInt("$id.percent", point.percent).putLong("$id.viewed", System.currentTimeMillis()).apply()
    }

    fun pins(id: Long) = data.getStringSet("$id.pins", null).orEmpty().mapNotNull(Pin::decode).toSet()

    fun savePins(id: Long, pins: Set<Pin>) {
        data.edit().putStringSet("$id.pins", pins.map(Pin::encode).toSet()).apply()
    }

    fun forget(id: Long) {
        data.edit().remove("$id.pins").remove("$id.chapter").remove("$id.ordinal").remove("$id.start")
            .remove("$id.pixels").remove("$id.percent").remove("$id.viewed").apply()
    }
}
