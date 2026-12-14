package com.c2cwl.mycstore

import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import java.time.Instant
import java.util.UUID

internal fun formatCheckLine(
    time: Long, trigger: String, key: String, result: String, report: IndexReport? = null,
    waitMillis: Long = 0, retry: Int = 0
): String {
    val kind = key.substringBefore('|').takeIf { it in providers || it in listOf(FDROID_REPO_KIND, "repo") } ?: "system"
    val id = UUID.nameUUIDFromBytes(key.toByteArray()).toString().take(8)
    return "${Instant.ofEpochMilli(time)} $trigger $kind/$id cache=${report?.cached ?: false} " +
        "sameEntry=${report?.sameEntry ?: false} timestamp=${report?.snapshot?.timestamp ?: "-"} " +
        "$result waitMs=$waitMillis retry=$retry"
}

internal object CheckLog {
    fun write(context: Context, trigger: String, key: String, result: String, report: IndexReport? = null,
              waitMillis: Long = 0, retry: Int = 0) {
        runCatching {
            append(File(context.noBackupFilesDir, "check.log"),
                formatCheckLine(now(), trigger, key, result, report, waitMillis, retry))
        }
    }

    @Synchronized
    fun append(file: File, line: String) {
        runCatching {
            val entry = line.take(1024) + "\n"
            if (file.length() + entry.toByteArray().size > 65536) {
                val tail = RandomAccessFile(file, "r").use {
                    it.seek(it.length() - 32768)
                    ByteArray(32768).also { bytes -> it.readFully(bytes) }
                }
                file.writeText(tail.decodeToString().substringAfter('\n', ""))
            }
            file.appendText(entry)
        }
    }
}
