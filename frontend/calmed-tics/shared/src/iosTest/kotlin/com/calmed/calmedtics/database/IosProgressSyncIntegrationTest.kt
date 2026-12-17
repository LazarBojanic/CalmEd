@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.calmed.calmedtics.database

import com.calmed.calmedtics.http.ProgressSyncApi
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
import kotlin.test.*
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID


class IosProgressSyncIntegrationTest {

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

    private val fileManager = NSFileManager.defaultManager

    private fun testKey(): ByteArray =
        ByteArray(32) { (it + 1).toByte() }

    private fun openDatabase(
        context: IosDatabasePaths
    ): AppDatabase =
        getAppDatabase(
            encryptedDatabaseBuilder(
                context,
                IosSqlCipherDriver(testKey())
            )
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
        action: suspend (IosDatabasePaths) -> Unit
    ) {
        IosSqlCipherDriver.requireSqlCipherAvailable()

        val directory =
            "${NSTemporaryDirectory()}/calmed-room-test-${NSUUID().UUIDString}"

        assertTrue(
            fileManager.createDirectoryAtPath(
                directory,
                withIntermediateDirectories = true,
                attributes = null,
                error = null
            )
        )

        val paths = IosDatabasePaths(
            directory = directory,
            legacy = "$directory/calmed.db",
            encrypted = "$directory/calmed-encrypted.db",
            temporary = "$directory/calmed-encrypted.db.migrating"
        )

        try {
            action(paths)
        } finally {
            assertTrue(
                fileManager.removeItemAtPath(
                    directory,
                    error = null
                )
            )
        }
    }
}