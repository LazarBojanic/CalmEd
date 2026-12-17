package com.calmed.calmedbackend.util

import com.calmed.calmedbackend.error.exception.BusinessException
import com.calmed.calmedbackend.model.ProgramConstants
import io.ktor.http.HttpStatusCode
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

object ProgramTime {

    const val TIMEZONE_HEADER = "X-User-Timezone"

    fun parseTimezone(value: String?): ZoneId? {

        if (value == null) {
            return null
        }

        if (value.isBlank() || value.length > 128) {
            throw BusinessException(
                HttpStatusCode.BadRequest,
                "Invalid timezone."
            )
        }

        return try {
            ZoneId.of(value)
        } catch (_: DateTimeException) {
            throw BusinessException(
                HttpStatusCode.BadRequest,
                "Invalid timezone."
            )
        }
    }

    fun resolveTimezone(
        requestedTimezone: ZoneId?,
        storedTimezone: ZoneId? = null
    ): ZoneId =
        requestedTimezone
            ?: storedTimezone
            ?: ZoneOffset.UTC

    fun localDate(
        timezone: ZoneId,
        now: Instant = Instant.now()
    ): LocalDate =
        now.atZone(timezone).toLocalDate()

    fun programDay(
        startDate: LocalDate,
        today: LocalDate
    ): Int {

        val totalDays =
            ProgramConstants.TOTAL_WEEKS *
                    ProgramConstants.DAYS_PER_WEEK

        val elapsedDays = ChronoUnit.DAYS.between(
            startDate,
            today
        )

        return elapsedDays
            .coerceIn(0L, totalDays.toLong() - 1L)
            .toInt() + 1
    }

    fun currentWeek(
        startDate: LocalDate,
        today: LocalDate
    ): Int =
        (programDay(startDate, today) - 1) /
                ProgramConstants.DAYS_PER_WEEK + 1

    fun dayInWeek(
        startDate: LocalDate,
        today: LocalDate
    ): Int =
        (programDay(startDate, today) - 1) %
                ProgramConstants.DAYS_PER_WEEK + 1
}