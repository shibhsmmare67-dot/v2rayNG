package com.livetranslator.app

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Turns saved captions into a shareable text file. */
object Exporter {
    fun toText(records: List<CaptionRecord>): String {
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
        return records.joinToString("\n\n", postfix = "\n") {
            "[${time.format(Date(it.timeMillis))}]\n${it.source}\n${it.translation}".trimEnd()
        }
    }
}
