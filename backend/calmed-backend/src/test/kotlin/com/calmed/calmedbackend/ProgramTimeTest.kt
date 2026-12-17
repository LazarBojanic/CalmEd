package com.calmed.calmedbackend

import com.calmed.calmedbackend.error.exception.BusinessException
import com.calmed.calmedbackend.util.ProgramTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class ProgramTimeTest {

    private val belgrade = ZoneId.of("Europe/Belgrade")
    private val newYork = ZoneId.of("America/New_York")

    @Test
    fun `same instant can belong to different program weeks`() {

        val start = LocalDate.parse("2026-12-14")
        val now = Instant.parse("2026-12-21T00:30:00Z")

        val belgradeDate = ProgramTime.localDate(
            belgrade,
            now
        )

        val newYorkDate = ProgramTime.localDate(
            newYork,
            now
        )

        assertEquals(
            LocalDate.parse("2026-12-21"),
            belgradeDate
        )

        assertEquals(
            LocalDate.parse("2026-12-20"),
            newYorkDate
        )

        assertEquals(2, ProgramTime.currentWeek(start, belgradeDate))
        assertEquals(1, ProgramTime.currentWeek(start, newYorkDate))

        assertEquals(1, ProgramTime.dayInWeek(start, belgradeDate))
        assertEquals(7, ProgramTime.dayInWeek(start, newYorkDate))
    }

    @Test
    fun `requested timezone takes priority over stored timezone`() {

        assertEquals(
            newYork,
            ProgramTime.resolveTimezone(newYork, belgrade)
        )

        assertEquals(
            belgrade,
            ProgramTime.resolveTimezone(null, belgrade)
        )

        assertEquals(
            ZoneOffset.UTC,
            ProgramTime.resolveTimezone(null, null)
        )
    }

    @Test
    fun `valid and absent timezones are accepted`() {

        assertEquals(
            belgrade,
            ProgramTime.parseTimezone("Europe/Belgrade")
        )

        assertEquals(
            newYork,
            ProgramTime.parseTimezone("America/New_York")
        )

        assertNull(ProgramTime.parseTimezone(null))
    }

    @Test
    fun `invalid timezones are rejected`() {

        listOf(
            "",
            " ",
            "Invalid/Timezone",
            "Europe/Nonexistent",
            "x".repeat(129)
        ).forEach { value ->

            assertThrows(BusinessException::class.java) {
                ProgramTime.parseTimezone(value)
            }
        }
    }

    @Test
    fun `spring daylight saving does not advance program day twice`() {

        val start = LocalDate.parse("2026-03-23")

        val before = ProgramTime.localDate(
            belgrade,
            Instant.parse("2026-03-29T00:30:00Z")
        )

        val after = ProgramTime.localDate(
            belgrade,
            Instant.parse("2026-03-29T01:30:00Z")
        )

        val nextDay = ProgramTime.localDate(
            belgrade,
            Instant.parse("2026-03-29T22:00:00Z")
        )

        assertEquals(
            LocalDate.parse("2026-03-29"),
            before
        )

        assertEquals(before, after)

        assertEquals(7, ProgramTime.programDay(start, before))
        assertEquals(7, ProgramTime.programDay(start, after))

        assertEquals(
            LocalDate.parse("2026-03-30"),
            nextDay
        )

        assertEquals(8, ProgramTime.programDay(start, nextDay))
        assertEquals(2, ProgramTime.currentWeek(start, nextDay))
    }

    @Test
    fun `autumn daylight saving does not repeat a program day`() {

        val start = LocalDate.parse("2026-10-19")

        val before = ProgramTime.localDate(
            belgrade,
            Instant.parse("2026-10-25T00:30:00Z")
        )

        val after = ProgramTime.localDate(
            belgrade,
            Instant.parse("2026-10-25T01:30:00Z")
        )

        val nextDay = ProgramTime.localDate(
            belgrade,
            Instant.parse("2026-10-25T23:00:00Z")
        )

        assertEquals(
            LocalDate.parse("2026-10-25"),
            before
        )

        assertEquals(before, after)

        assertEquals(7, ProgramTime.programDay(start, before))
        assertEquals(7, ProgramTime.programDay(start, after))

        assertEquals(
            LocalDate.parse("2026-10-26"),
            nextDay
        )

        assertEquals(8, ProgramTime.programDay(start, nextDay))
        assertEquals(2, ProgramTime.currentWeek(start, nextDay))
    }

    @Test
    fun `new year begins at the user local midnight`() {

        val start = LocalDate.parse("2026-12-25")
        val instant = Instant.parse("2026-12-31T10:30:00Z")

        val localDate = ProgramTime.localDate(
            ZoneId.of("Pacific/Kiritimati"),
            instant
        )

        val utcDate = ProgramTime.localDate(
            ZoneOffset.UTC,
            instant
        )

        assertEquals(
            LocalDate.parse("2027-01-01"),
            localDate
        )

        assertEquals(
            LocalDate.parse("2026-12-31"),
            utcDate
        )

        assertEquals(2, ProgramTime.currentWeek(start, localDate))
        assertEquals(1, ProgramTime.currentWeek(start, utcDate))
    }

    @Test
    fun `program day remains within supported program boundaries`() {

        val start = LocalDate.parse("2026-01-01")

        assertEquals(
            1,
            ProgramTime.programDay(
                start,
                start.minusDays(1)
            )
        )

        assertEquals(
            175,
            ProgramTime.programDay(
                start,
                start.plusDays(500)
            )
        )

        assertEquals(
            25,
            ProgramTime.currentWeek(
                start,
                start.plusDays(500)
            )
        )

        assertEquals(
            7,
            ProgramTime.dayInWeek(
                start,
                start.plusDays(500)
            )
        )
    }
}