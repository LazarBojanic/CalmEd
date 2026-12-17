package com.calmed.calmedtics.util

import java.util.Calendar
import java.util.TimeZone

actual fun currentYmd(): Ymd {
    val cal = Calendar.getInstance()
    return Ymd(
        year = cal.get(Calendar.YEAR),
        month = cal.get(Calendar.MONTH) + 1,
        day = cal.get(Calendar.DAY_OF_MONTH)
    )
}

actual fun currentTimeMillis(): Long = System.currentTimeMillis()
actual fun currentTimezoneId(): String =
    TimeZone.getDefault().id