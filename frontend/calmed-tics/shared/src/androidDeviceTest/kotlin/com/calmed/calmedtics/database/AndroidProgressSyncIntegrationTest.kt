package com.calmed.calmedtics.database

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.calmed.calmedtics.http.ProgressSyncApi
import com.calmed.calmedtics.repository.IExerciseCompletionDao
import com.calmed.calmedtics.model.raw.ExerciseCompletionEntity
import com.calmed.calmedtics.model.raw.ExerciseSession
import com.calmed.calmedtics.model.dto.response.UserExerciseProgressCompactDto
import com.calmed.calmedtics.model.dto.TokenDto
import com.calmed.calmedtics.repository.ProgressRepository
import com.calmed.calmedtics.service.implementation.ProgressSyncService
import com.calmed.calmedtics.store.ITokenStore
import com.calmed.calmedtics.util.ConnectivityMonitor
import com.calmed.calmedtics.util.NetworkType
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class AndroidProgressSyncIntegrationTest {

    private val owner = "test-user-a"

    private val otherUser = "test-user-b"

    @Test
    fun pendingProgressSurvivesRestartAndLogout() =
        runBlocking {

            isolatedTest { context ->

                val tokens = TestTokenStore()

                tokens.signIn(owner)

                val api = ProgressSyncApi { _, _ ->
                    true
                }

                val firstDatabase = openDatabase(context)

                try {

                    val repository = ProgressRepository(
                        api,
                        firstDatabase.getExerciseCompletionDao(),
                        tokens
                    )

                    repository.setCompleted(
                        week = 8,
                        day = 2,
                        userId = owner,
                        session = "MORNING",
                        completed = true
                    )

                    assertEquals(
                        1,
                        repository.getPendingCount(owner)
                    )

                    tokens.clear()

                    repository.clearLocalProgressPreservingPending()

                    assertTrue(
                        firstDatabase.getExerciseCompletionDao()
                            .getAllForUser(owner)
                            .isEmpty()
                    )

                    assertEquals(
                        1,
                        repository.getPendingCount(owner)
                    )

                } finally {

                    firstDatabase.close()
                }

                val reopened = openDatabase(context)

                try {

                    val repository = ProgressRepository(
                        api,
                        reopened.getExerciseCompletionDao(),
                        tokens
                    )

                    tokens.signIn(otherUser)

                    assertEquals(
                        0,
                        repository.getPendingCount(otherUser)
                    )

                    assertFalse(
                        repository.flushPending(owner)
                    )

                    tokens.signIn(owner)

                    repository.restorePendingForUser(owner)

                    val restored =
                        reopened.getExerciseCompletionDao()
                            .getAllForUser(owner)

                    assertEquals(1, restored.size)

                    assertTrue(restored.first().completed)

                    assertTrue(
                        repository.flushPending(owner)
                    )

                    assertEquals(
                        0,
                        repository.getPendingCount(owner)
                    )

                } finally {

                    reopened.close()
                }
            }
        }

    @Test
    fun newerChangeSurvivesAcknowledgementOfPreviousRequest() =
        runBlocking {

            isolatedTest { context ->

                val tokens = TestTokenStore()

                tokens.signIn(owner)

                val requestStarted =
                    CompletableDeferred<Unit>()

                val finishFirstRequest =
                    CompletableDeferred<Boolean>()

                val sentStates = mutableListOf<Boolean>()

                val api = ProgressSyncApi { dto, userId ->

                    assertEquals(owner, userId)

                    sentStates.add(dto.completed)

                    if (sentStates.size == 1) {

                        requestStarted.complete(Unit)

                        finishFirstRequest.await()

                    } else {

                        true
                    }
                }

                val database = openDatabase(context)

                try {

                    val repository = ProgressRepository(
                        api,
                        database.getExerciseCompletionDao(),
                        tokens
                    )

                    repository.setCompleted(
                        8,
                        2,
                        owner,
                        "MORNING",
                        true
                    )

                    coroutineScope {

                        val inFlight = async {

                            repository.flushPending(owner)
                        }

                        try {

                            withTimeout(10_000) {

                                requestStarted.await()
                            }

                            repository.setCompleted(
                                8,
                                2,
                                owner,
                                "MORNING",
                                false
                            )

                            finishFirstRequest.complete(true)

                            assertFalse(
                                inFlight.await()
                            )

                        } finally {

                            inFlight.cancelAndJoin()
                        }
                    }

                    val pending =
                        database.getExerciseCompletionDao()
                            .getPendingForUser(owner)

                    assertEquals(1, pending.size)

                    assertFalse(
                        pending.single().completed
                    )

                    assertTrue(
                        repository.flushPending(owner)
                    )

                    assertEquals(
                        listOf(true, false),
                        sentStates
                    )

                    assertEquals(
                        0,
                        repository.getPendingCount(owner)
                    )

                    assertTrue(
                        database.getExerciseCompletionDao()
                            .getAllForUser(owner)
                            .isEmpty()
                    )

                } finally {

                    database.close()
                }
            }
        }

    @Test
    fun automaticSyncRetriesAfterReconnectAndRestart() =
        runBlocking {

            isolatedTest { context ->

                val tokens = TestTokenStore()

                tokens.signIn(owner)

                val connectivity =
                    TestConnectivityMonitor()

                val sentStates =
                    mutableListOf<Boolean>()

                val firstAttempt =
                    CompletableDeferred<Unit>()

                val api = ProgressSyncApi { dto, userId ->

                    assertEquals(owner, userId)

                    sentStates.add(dto.completed)

                    if (sentStates.size == 1) {

                        firstAttempt.complete(Unit)

                        false

                    } else {

                        true
                    }
                }

                val firstDatabase = openDatabase(context)

                try {

                    val repository = ProgressRepository(
                        api,
                        firstDatabase.getExerciseCompletionDao(),
                        tokens
                    )

                    val service = ProgressSyncService(
                        repository,
                        tokens,
                        connectivity
                    )

                    coroutineScope {

                        val job = launch {
                            service.run()
                        }

                        try {

                            repository.setCompleted(
                                8,
                                2,
                                owner,
                                "EVENING",
                                true
                            )

                            delay(300)

                            assertTrue(sentStates.isEmpty())

                            assertEquals(
                                1,
                                repository.getPendingCount(owner)
                            )

                        } finally {

                            job.cancelAndJoin()
                        }
                    }

                } finally {

                    firstDatabase.close()
                }

                val reopened = openDatabase(context)

                try {

                    val repository = ProgressRepository(
                        api,
                        reopened.getExerciseCompletionDao(),
                        tokens
                    )

                    val service = ProgressSyncService(
                        repository,
                        tokens,
                        connectivity
                    )

                    assertEquals(
                        1,
                        repository.getPendingCount(owner)
                    )

                    coroutineScope {

                        val job = launch {
                            service.run()
                        }

                        try {

                            connectivity.setOnline(true)

                            withTimeout(10_000) {

                                firstAttempt.await()
                            }

                            assertEquals(
                                1,
                                repository.getPendingCount(owner)
                            )

                            withTimeout(15_000) {

                                repository.observePendingCount(owner)
                                    .first { it == 0 }
                            }

                            assertEquals(
                                listOf(true, true),
                                sentStates
                            )

                        } finally {

                            job.cancelAndJoin()
                        }
                    }

                } finally {

                    reopened.close()
                }
            }
        }

    @Test
    fun synchronizationIsIsolatedBetweenAccounts() =
        runBlocking {

            isolatedTest { context ->

                val tokens = TestTokenStore()

                val sentUsers =
                    mutableListOf<String>()

                val api = ProgressSyncApi { _, userId ->

                    sentUsers.add(userId)

                    true
                }

                val database = openDatabase(context)

                try {

                    val repository = ProgressRepository(
                        api,
                        database.getExerciseCompletionDao(),
                        tokens
                    )

                    tokens.signIn(owner)

                    repository.setCompleted(
                        8,
                        2,
                        owner,
                        "MORNING",
                        true
                    )

                    tokens.signIn(otherUser)

                    repository.setCompleted(
                        8,
                        2,
                        otherUser,
                        "EVENING",
                        true
                    )

                    val connectivity =
                        TestConnectivityMonitor()

                    connectivity.setOnline(true)

                    val service = ProgressSyncService(
                        repository,
                        tokens,
                        connectivity
                    )

                    coroutineScope {

                        val job = launch {
                            service.run()
                        }

                        try {

                            withTimeout(10_000) {

                                repository.observePendingCount(
                                    otherUser
                                ).first { it == 0 }
                            }

                            assertEquals(
                                listOf(otherUser),
                                sentUsers
                            )

                            assertEquals(
                                1,
                                repository.getPendingCount(owner)
                            )

                            tokens.signIn(owner)

                            withTimeout(10_000) {

                                repository.observePendingCount(
                                    owner
                                ).first { it == 0 }
                            }

                            assertEquals(
                                listOf(otherUser, owner),
                                sentUsers
                            )

                        } finally {

                            job.cancelAndJoin()
                        }
                    }

                } finally {

                    database.close()
                }
            }
        }

    @Test
    fun deletingAccountRemovesOnlyItsPendingProgress() =
        runBlocking {

            isolatedTest { context ->

                val tokens = TestTokenStore()

                val api = ProgressSyncApi { _, _ ->
                    false
                }

                val database = openDatabase(context)

                try {

                    val repository = ProgressRepository(
                        api,
                        database.getExerciseCompletionDao(),
                        tokens
                    )

                    tokens.signIn(owner)

                    repository.setCompleted(
                        8,
                        2,
                        owner,
                        "MORNING",
                        true
                    )

                    tokens.signIn(otherUser)

                    repository.setCompleted(
                        8,
                        2,
                        otherUser,
                        "EVENING",
                        true
                    )

                    repository.clearDeletedAccountProgress(
                        owner
                    )

                    assertEquals(
                        0,
                        repository.getPendingCount(owner)
                    )

                    assertEquals(
                        1,
                        repository.getPendingCount(otherUser)
                    )

                    assertTrue(
                        database.getExerciseCompletionDao()
                            .getAllForUser(owner)
                            .isEmpty()
                    )

                } finally {

                    database.close()
                }
            }
        }


    @Test
    fun remoteSnapshotAddsAndRemovesCompletions() = runBlocking {

        withReconciliationTest { repository, dao, _ ->

            val morning = remoteCompletion(8, 2, ExerciseSession.MORNING)
            val evening = remoteCompletion(3, 4, ExerciseSession.EVENING)

            applyRemote(repository, listOf(morning, evening))

            assertEquals(2, dao.getAllForUser(owner).size)

            applyRemote(
                repository,
                listOf(morning.copy(completed = false), evening)
            )

            val remaining = dao.getAllForUser(owner)

            assertEquals(1, remaining.size)
            assertEquals(3, remaining.single().week)
            assertEquals("EVENING", remaining.single().session)

            applyRemote(repository, emptyList())

            assertTrue(dao.getAllForUser(owner).isEmpty())
            assertEquals(0, dao.getPendingCount(owner))
        }
    }

    @Test
    fun pendingLocalChangesOverrideRemoteSnapshot() = runBlocking {

        withReconciliationTest { repository, dao, _ ->

            repository.setCompleted(
                8, 1, owner, "MORNING", true
            )

            repository.setCompleted(
                8, 2, owner, "EVENING", false
            )

            val remote = listOf(
                remoteCompletion(8, 2, ExerciseSession.EVENING),
                remoteCompletion(7, 3, ExerciseSession.MORNING)
            )

            applyRemote(repository, remote)

            val keys = dao.getAllForUser(owner).map {
                Triple(it.week, it.day, it.session)
            }.toSet()

            assertEquals(
                setOf(
                    Triple(8, 1, "MORNING"),
                    Triple(7, 3, "MORNING")
                ),
                keys
            )

            assertEquals(2, dao.getPendingCount(owner))
            assertTrue(repository.flushPending(owner))
            assertEquals(0, dao.getPendingCount(owner))

            // Once acknowledged, a newer server snapshot wins.
            applyRemote(repository, remote)

            val syncedKeys = dao.getAllForUser(owner).map {
                Triple(it.week, it.day, it.session)
            }.toSet()

            assertEquals(
                setOf(
                    Triple(8, 2, "EVENING"),
                    Triple(7, 3, "MORNING")
                ),
                syncedKeys
            )
        }
    }

    @Test
    fun snapshotCapturedBeforeLocalChangeIsIgnored() = runBlocking {

        withReconciliationTest { repository, dao, _ ->

            val stale = checkNotNull(
                repository.captureHomeSnapshot()
            )

            repository.setCompleted(
                8, 1, owner, "MORNING", true
            )

            repository.syncFromHome(
                stale,
                listOf(
                    remoteCompletion(8, 2, ExerciseSession.EVENING)
                )
            )

            val rows = dao.getAllForUser(owner)

            assertEquals(1, rows.size)
            assertEquals(1, rows.single().day)
            assertEquals("MORNING", rows.single().session)
            assertEquals(1, dao.getPendingCount(owner))
        }
    }

    @Test
    fun olderRemoteResponseCannotReplaceNewerSnapshot() = runBlocking {

        withReconciliationTest { repository, dao, _ ->

            val older = checkNotNull(
                repository.captureHomeSnapshot()
            )

            val newer = checkNotNull(
                repository.captureHomeSnapshot()
            )

            repository.syncFromHome(
                newer,
                listOf(
                    remoteCompletion(8, 2, ExerciseSession.EVENING)
                )
            )

            repository.syncFromHome(
                older,
                listOf(
                    remoteCompletion(8, 1, ExerciseSession.MORNING)
                )
            )

            val rows = dao.getAllForUser(owner)

            assertEquals(1, rows.size)
            assertEquals(2, rows.single().day)
            assertEquals("EVENING", rows.single().session)
        }
    }

    @Test
    fun remoteSnapshotsAreIsolatedBetweenUsers() = runBlocking {

        withReconciliationTest { repository, dao, tokens ->

            tokens.signIn(otherUser)

            applyRemote(
                repository,
                listOf(
                    remoteCompletion(6, 1, ExerciseSession.MORNING)
                )
            )

            val oldUserSnapshot = checkNotNull(
                repository.captureHomeSnapshot()
            )

            tokens.signIn(owner)

            repository.syncFromHome(
                oldUserSnapshot,
                emptyList()
            )

            assertEquals(1, dao.getAllForUser(otherUser).size)
            assertTrue(dao.getAllForUser(owner).isEmpty())

            applyRemote(
                repository,
                listOf(
                    remoteCompletion(8, 2, ExerciseSession.EVENING)
                )
            )

            applyRemote(repository, emptyList())

            assertTrue(dao.getAllForUser(owner).isEmpty())
            assertEquals(1, dao.getAllForUser(otherUser).size)
        }
    }

    @Test
    fun remoteSnapshotRemovesDuplicateLocalCompletions() = runBlocking {

        withReconciliationTest { repository, dao, _ ->

            repeat(2) {
                dao.upsert(
                    ExerciseCompletionEntity(
                        userId = owner,
                        week = 8,
                        day = 2,
                        session = "MORNING",
                        completed = true,
                        timestamp = 1L
                    )
                )
            }

            assertEquals(2, dao.getAllForUser(owner).size)

            applyRemote(
                repository,
                listOf(
                    remoteCompletion(8, 2, ExerciseSession.MORNING)
                )
            )

            assertEquals(1, dao.getAllForUser(owner).size)
            assertEquals(0, dao.getPendingCount(owner))
        }
    }

    private fun remoteCompletion(
        week: Int,
        day: Int,
        session: ExerciseSession
    ): UserExerciseProgressCompactDto =
        UserExerciseProgressCompactDto(
            week = week,
            day = day,
            session = session,
            completed = true
        )

    private suspend fun applyRemote(
        repository: ProgressRepository,
        completions: List<UserExerciseProgressCompactDto>
    ) {
        repository.syncFromHome(
            checkNotNull(repository.captureHomeSnapshot()),
            completions
        )
    }

    private suspend fun withReconciliationTest(
        action: suspend (
            ProgressRepository,
            IExerciseCompletionDao,
            TestTokenStore
        ) -> Unit
    ) {
        isolatedTest { context ->

            val tokens = TestTokenStore()
            tokens.signIn(owner)

            val database = openDatabase(context)

            try {
                val dao = database.getExerciseCompletionDao()

                val repository = ProgressRepository(
                    ProgressSyncApi { _, _ -> true },
                    dao,
                    tokens
                )

                action(repository, dao, tokens)

            } finally {
                database.close()
            }
        }
    }

    private fun openDatabase(
        context: Context
    ): AppDatabase =
        getAppDatabase(
            getDatabaseBuilder(context)
        )

    private class TestTokenStore : ITokenStore {

        private val state =
            MutableStateFlow<TokenDto?>(null)

        override val token: StateFlow<TokenDto?> =
            state

        override suspend fun getToken(): TokenDto? =
            state.value

        override suspend fun setToken(
            tokenDto: TokenDto
        ) {

            state.value = tokenDto
        }

        override suspend fun clear() {

            state.value = null
        }

        override suspend fun updateIfUnchanged(
            expected: TokenDto,
            replacement: TokenDto?
        ): Boolean =
            state.compareAndSet(
                expected,
                replacement
            )

        suspend fun signIn(userId: String) {

            val payload =
                """{"sub":"$userId"}"""
                    .encodeUtf8()
                    .base64Url()
                    .trimEnd('=')

            setToken(
                TokenDto(
                    access = "e30.$payload.test-signature",
                    refresh = "test-refresh-$userId"
                )
            )
        }
    }

    private class TestConnectivityMonitor :
        ConnectivityMonitor {

        private val state =
            MutableStateFlow(NetworkType.None)

        override val network: StateFlow<NetworkType> =
            state

        override suspend fun awaitCurrent(): NetworkType =
            state.value

        fun setOnline(online: Boolean) {

            state.value = if (online) {

                NetworkType.Wifi

            } else {

                NetworkType.None
            }
        }
    }

    private suspend fun isolatedTest(
        action: suspend (Context) -> Unit
    ) {

        val base = InstrumentationRegistry
            .getInstrumentation()
            .targetContext

        check(
            base.packageName.startsWith(
                "com.calmed.calmedtics.shared"
            )
        ) {
            "Only the isolated test application is allowed."
        }

        val directory = File.createTempFile(
            "calmed-progress-sync-",
            ".tmp",
            base.cacheDir
        )

        check(directory.delete())

        check(directory.mkdirs())

        val context = object : ContextWrapper(base) {

            override fun getApplicationContext(): Context =
                this

            override fun getNoBackupFilesDir(): File =
                File(directory, "no_backup").apply {
                    mkdirs()
                }

            override fun getDatabasePath(
                name: String
            ): File {

                val requested = File(name)

                val file = if (requested.isAbsolute) {

                    requested

                } else {

                    File(
                        File(directory, "databases"),
                        name
                    )
                }

                val resolved = file.canonicalFile

                check(
                    resolved.path.startsWith(
                        directory.canonicalPath +
                                File.separator
                    )
                ) {
                    "Database is outside isolated directory."
                }

                resolved.parentFile?.mkdirs()

                return resolved
            }
        }

        try {

            action(context)

        } finally {

            check(directory.deleteRecursively())
        }
    }
}