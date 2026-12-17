package com.calmed.calmedtics.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import calmedtics.shared.generated.resources.Res
import calmedtics.shared.generated.resources.its_not_yet_time_week
import com.calmed.calmedtics.model.dto.response.ProgramExerciseDto
import com.calmed.calmedtics.theme.appBackgroundGradient
import com.calmed.calmedtics.ui.component.home.CurrentExerciseCard
import com.calmed.calmedtics.ui.component.home.HomeHeader
import com.calmed.calmedtics.ui.component.home.MorningEveningCheckCards
import com.calmed.calmedtics.ui.component.home.WeekCalendarCard
import com.calmed.calmedtics.util.currentYmd
import com.calmed.calmedtics.util.dateToEpochDay
import com.calmed.calmedtics.viewmodel.ExercisesViewModel
import com.calmed.calmedtics.viewmodel.HomeViewModel
import com.calmed.calmedtics.viewmodel.SessionViewModel
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import androidx.compose.runtime.LaunchedEffect
import com.calmed.calmedtics.util.Ymd

@Composable
fun HomeScreen(
    sessionViewModel: SessionViewModel,
    homeViewModel: HomeViewModel,
    exercisesViewModel: ExercisesViewModel,
    onExerciseClick: (ProgramExerciseDto) -> Unit,
) {
    val home by homeViewModel.home.collectAsStateWithLifecycle(LocalLifecycleOwner.current)
    val user by sessionViewModel.user.collectAsStateWithLifecycle(LocalLifecycleOwner.current)
    val userInfo by sessionViewModel.userInfo.collectAsStateWithLifecycle(LocalLifecycleOwner.current)
    val allExercises by exercisesViewModel.exercises.collectAsStateWithLifecycle(LocalLifecycleOwner.current)
    val allCompletions by homeViewModel.allCompletions.collectAsStateWithLifecycle(LocalLifecycleOwner.current)

    val ymd = home?.localDate?.let { date ->
        runCatching {
            val parts = date.split("-")

            Ymd(
                year = parts[0].toInt(),
                month = parts[1].toInt(),
                day = parts[2].toInt()
            )
        }.getOrNull()
    } ?: currentYmd()
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val userId = user?.id ?: ""

    val todayEpoch = remember(ymd) {
        dateToEpochDay(ymd.year, ymd.month, ymd.day)
    }

    val startWeekMondayEpoch = remember(
        home?.programStartDate,
        user?.createdAt,
        todayEpoch
    ) {
        val startDate = home?.programStartDate ?: user?.createdAt

        runCatching {
            val parts = checkNotNull(startDate)
                .substring(0, 10)
                .split("-")

            dateToEpochDay(
                parts[0].toInt(),
                parts[1].toInt(),
                parts[2].toInt()
            )
        }.getOrDefault(todayEpoch)
    }

    val startWeekday =
        (((startWeekMondayEpoch + 3) % 7 + 7) % 7).toInt()

    val activeWeek = (home?.currentWeek ?: 1)
        .coerceIn(1, 25)

    val lastUnlockedEpoch =
        startWeekMondayEpoch + activeWeek * 7L - 1L

    val todayInProgram = todayEpoch.coerceIn(
        startWeekMondayEpoch,
        lastUnlockedEpoch
    )

    var manuallySelectedDateEpoch by remember(
        userId,
        startWeekMondayEpoch
    ) {
        mutableStateOf<Long?>(null)
    }

    LaunchedEffect(
        userId,
        startWeekMondayEpoch,
        lastUnlockedEpoch
    ) {
        val selected = manuallySelectedDateEpoch

        if (selected != null &&
            selected !in startWeekMondayEpoch..lastUnlockedEpoch
        ) {
            manuallySelectedDateEpoch = null
        }
    }

    val selectedTrackerDateEpoch =
        manuallySelectedDateEpoch?.takeIf {
            it in startWeekMondayEpoch..lastUnlockedEpoch
        } ?: todayInProgram

    val displayWeek =
        ((selectedTrackerDateEpoch - startWeekMondayEpoch) / 7L)
            .toInt() + 1

    val trackerStartEpoch =
        startWeekMondayEpoch + (displayWeek - 1) * 7L

    val selectedDayInWeek =
        (selectedTrackerDateEpoch - trackerStartEpoch)
            .toInt() + 1
    val completions = remember(allCompletions, selectedDayInWeek, userId, displayWeek) {
        allCompletions.filter { it.userId == userId && it.day == selectedDayInWeek && it.week == displayWeek }
    }

    val morningCompleted = completions.any {
        it.session.equals("MORNING", ignoreCase = true) && it.completed
    }

    val eveningCompleted = completions.any {
        it.session.equals("EVENING", ignoreCase = true) && it.completed
    }

    val weekExercises = remember(allExercises, displayWeek) {
        allExercises.filter { it.weekNumber == displayWeek }
    }
    val selectedExercise = remember(weekExercises) { weekExercises.firstOrNull() }

    val itsNotYetTimeMessage = stringResource(Res.string.its_not_yet_time_week)

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(appBackgroundGradient())
                .padding(padding),
            contentPadding = PaddingValues(
                start = 16.dp,
                top = 18.dp,
                end = 16.dp,
                bottom = 96.dp
            ),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            item {
                HomeHeader(
                    preferredName = userInfo?.preferredName,
                    username = user?.username
                )
            }

            item {
                WeekCalendarCard(
                    displayWeek = displayWeek,
                    trackerStartEpoch = trackerStartEpoch,
                    startWeekMondayEpoch = startWeekMondayEpoch,
                    currentProgramWeek = activeWeek,
                    selectedTrackerDateEpoch = selectedTrackerDateEpoch,
                    todayEpoch = todayEpoch,
                    startWeekday = startWeekday,
                    allCompletions = allCompletions,
                    userId = userId,
                    onPreviousWeek = {
                        if (displayWeek > 1) {
                            manuallySelectedDateEpoch =
                                selectedTrackerDateEpoch - 7L
                        }
                    },
                    onNextWeek = {
                        if (displayWeek < activeWeek) {

                            if (displayWeek + 1 == activeWeek) {
                                manuallySelectedDateEpoch = null
                            } else {
                                manuallySelectedDateEpoch =
                                    selectedTrackerDateEpoch + 7L
                            }

                        } else {
                            scope.launch {
                                snackbarHostState.showSnackbar(
                                    itsNotYetTimeMessage
                                )
                            }
                        }
                    },
                    onSelectDate = { epoch ->
                        manuallySelectedDateEpoch =
                            if (epoch == todayInProgram) {
                                null
                            } else {
                                epoch
                            }
                    }
                )
            }

            item {
                MorningEveningCheckCards(
                    morningCompleted = morningCompleted,
                    eveningCompleted = eveningCompleted,
                    onToggleMorning = {
                        scope.launch {
                            homeViewModel.markSessionCompleted(
                                displayWeek,
                                selectedDayInWeek,
                                userId,
                                "MORNING",
                                !morningCompleted
                            )
                        }
                    },
                    onToggleEvening = {
                        scope.launch {
                            homeViewModel.markSessionCompleted(
                                displayWeek,
                                selectedDayInWeek,
                                userId,
                                "EVENING",
                                !eveningCompleted
                            )
                        }
                    }
                )
            }

            item {
                CurrentExerciseCard(
                    exercise = selectedExercise,
                    displayWeek = displayWeek,
                    onClick = {
                        selectedExercise?.let { exercise ->
                            onExerciseClick(exercise)
                        }
                    }
                )
            }
        }
    }
}
