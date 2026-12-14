package com.c2cwl.mycstore

import java.net.HttpURLConnection
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

internal fun parseRetryAfter(header: String?, nowMillis: Long): Long? {
    val value = header?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (value.all { it in '0'..'9' }) {
        val seconds = value.trimStart('0').ifEmpty { "0" }.toLongOrNull() ?: Long.MAX_VALUE
        return seconds.coerceAtMost(86400L) * 1000
    }
    val deadline = runCatching {
        ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
    }.getOrNull() ?: return null
    return (deadline - nowMillis).coerceIn(0L, 86_400_000L)
}

internal fun HttpURLConnection.retryDelay() = parseRetryAfter(getHeaderField("Retry-After"), now())

internal fun serverFailure(status: Int, delay: Long?): Temporary =
    if (status == 429 || delay != null) Temporary("limit", (delay ?: 60_000L).coerceAtLeast(1L))
    else Temporary("network")
