package com.calmed.calmedtics.service.implementation

import com.calmed.calmedtics.repository.ProgressRepository
import com.calmed.calmedtics.store.ITokenStore
import com.calmed.calmedtics.util.ConnectivityMonitor
import com.calmed.calmedtics.util.NetworkType
import com.calmed.calmedtics.util.accessTokenSubject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class ProgressSyncService(
    private val progressRepository: ProgressRepository,
    private val tokenStore: ITokenStore,
    private val connectivityMonitor: ConnectivityMonitor
) {

    private val runMutex = Mutex()

    suspend fun run() {

        runMutex.withLock {

            tokenStore.getToken()

            combine(
                tokenStore.token,
                connectivityMonitor.network
            ) { token, network ->

                val userId =
                    accessTokenSubject(token?.access)

                val online =
                    network != NetworkType.None

                userId to online

            }.distinctUntilChanged()
                .collectLatest { (userId, online) ->

                    if (userId == null) {

                        return@collectLatest
                    }

                    var retryDelay =
                        INITIAL_RETRY_DELAY_MS

                    var restored = false

                    while (
                        currentCoroutineContext().isActive
                    ) {

                        try {

                            if (!restored) {

                                progressRepository
                                    .restorePendingForUser(
                                        userId
                                    )

                                restored = true
                            }

                            if (!online) {

                                return@collectLatest
                            }

                            progressRepository
                                .observePendingCount(userId)
                                .first { count ->
                                    count > 0
                                }

                            val synchronized =
                                progressRepository.flushPending(
                                    userId
                                )

                            if (synchronized) {

                                retryDelay =
                                    INITIAL_RETRY_DELAY_MS

                                continue
                            }

                        } catch (e: CancellationException) {

                            throw e

                        } catch (_: Exception) {

                            // Pending records remain in Room.
                        }

                        delay(retryDelay)

                        retryDelay = (retryDelay * 2)
                            .coerceAtMost(
                                MAX_RETRY_DELAY_MS
                            )
                    }
                }
        }
    }

    private companion object {

        const val INITIAL_RETRY_DELAY_MS = 2_000L

        const val MAX_RETRY_DELAY_MS = 60_000L
    }
}