package com.calmed.calmedbackend.service.implementation

import com.calmed.calmedbackend.database.withTransaction
import com.calmed.calmedbackend.error.exception.BusinessException
import com.calmed.calmedbackend.model.AppResult
import com.calmed.calmedbackend.model.ProgramConstants
import com.calmed.calmedbackend.model.dto.response.CalendarDayDto
import com.calmed.calmedbackend.model.dto.response.CalendarMonthDto
import com.calmed.calmedbackend.model.dto.response.HomeDto
import com.calmed.calmedbackend.model.dto.response.UserExerciseProgressCompactDto
import com.calmed.calmedbackend.repository.specification.IUserExerciseProgressRepository
import com.calmed.calmedbackend.service.specification.IHomeService
import com.calmed.calmedbackend.service.specification.IUserProgramService
import com.calmed.calmedbackend.service.specification.IUserService
import com.calmed.calmedbackend.util.ProgramTime
import io.ktor.http.HttpStatusCode
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

class HomeService(
    private val userService: IUserService,
    private val userProgramService: IUserProgramService,
    private val userExerciseProgressRepository: IUserExerciseProgressRepository
) : IHomeService {

    override suspend fun getHome(
        userId: String,
        year: Int?,
        month: Int?,
        requestedTimezone: ZoneId?
    ): HomeDto {

        return withTransaction {

            val uid = try {
                UUID.fromString(userId)
            } catch (_: IllegalArgumentException) {
                throw BusinessException(
                    HttpStatusCode.BadRequest,
                    "Invalid user id."
                )
            }

            val user = when (
                val result = userService.getById(uid)
            ) {
                is AppResult.Success -> result.data
                is AppResult.Failure ->
                    throw BusinessException(
                        HttpStatusCode.NotFound,
                        "User not found."
                    )
            }

            val userProgram = when (
                val result = userProgramService.getByUserId(uid)
            ) {
                is AppResult.Success -> result.data

                is AppResult.Failure -> {
                    if (result.httpStatusCode == HttpStatusCode.NotFound) {
                        null
                    } else {
                        throw BusinessException(
                            result.httpStatusCode,
                            result.message
                        )
                    }
                }
            }

            val timezone = ProgramTime.resolveTimezone(
                requestedTimezone = requestedTimezone,
                storedTimezone = userProgram?.timezone
            )

            val today = ProgramTime.localDate(timezone)

            val requestedYear = year ?: today.year
            val requestedMonth = month ?: today.monthValue

            if (
                requestedYear !in 1..9999 ||
                requestedMonth !in 1..12
            ) {
                throw BusinessException(
                    HttpStatusCode.BadRequest,
                    "Invalid calendar year or month."
                )
            }

            // Preserve the original program start date.
            val startDate = userProgram?.startDate
                ?: user.createdAt
                    .atZone(ZoneOffset.UTC)
                    .toLocalDate()

            if (
                requestedTimezone != null &&
                userProgram != null &&
                userProgram.timezone != requestedTimezone
            ) {
                when (
                    val result = userProgramService.updateTimezone(
                        userId = uid,
                        timezone = requestedTimezone
                    )
                ) {
                    is AppResult.Success -> Unit

                    is AppResult.Failure ->
                        throw BusinessException(
                            result.httpStatusCode,
                            result.message
                        )
                }
            }

            val currentWeek = ProgramTime.currentWeek(
                startDate = startDate,
                today = today
            )

            val currentProgramDay = ProgramTime.programDay(
                startDate = startDate,
                today = today
            )

            val completions =
                userExerciseProgressRepository
                    .findAllByUserId(uid)
                    .filter { it.completedAt != null }
                    .map {
                        UserExerciseProgressCompactDto(
                            week = it.week,
                            day = it.day,
                            session = it.exerciseSession,
                            completed = true
                        )
                    }

            val calendarMonth = YearMonth.of(
                requestedYear,
                requestedMonth
            )

            val calendarDays =
                (1..calendarMonth.lengthOfMonth()).map { day ->

                    val date = calendarMonth.atDay(day)

                    val status = if (date.isBefore(startDate)) {

                        "BEFORE_START"

                    } else {

                        val daysFromStart =
                            ChronoUnit.DAYS.between(
                                startDate,
                                date
                            )

                        val weekOfDate =
                            daysFromStart /
                                    ProgramConstants.DAYS_PER_WEEK + 1

                        when {
                            weekOfDate < currentWeek ->
                                "DONE"

                            weekOfDate == currentWeek.toLong() ->
                                "AVAILABLE"

                            else ->
                                "LOCKED"
                        }
                    }

                    CalendarDayDto(
                        day = day,
                        status = status
                    )
                }

            HomeDto(
                greetingName = null,
                avatarUrl = null,
                calendar = CalendarMonthDto(
                    year = calendarMonth.year,
                    month = calendarMonth.monthValue,
                    days = calendarDays
                ),
                currentWeek = currentWeek,
                programStartDate = startDate.toString(),
                completions = completions,
                timezone = timezone.id,
                localDate = today.toString(),
                currentProgramDay = currentProgramDay
            )
        }
    }

    fun calculateUnlockedWeeks(
        programStart: LocalDateTime,
        now: LocalDateTime
    ): Int =
        ProgramTime.currentWeek(
            startDate = programStart.toLocalDate(),
            today = now.toLocalDate()
        )
}