package com.calmed.calmedbackend.service.implementation

import com.calmed.calmedbackend.model.AppResult
import com.calmed.calmedbackend.repository.specification.IAuthCredentialRepository
import com.calmed.calmedbackend.repository.specification.IRefreshTokenRepository
import com.calmed.calmedbackend.repository.specification.IUserExerciseProgressRepository
import com.calmed.calmedbackend.repository.specification.IUserInfoTicsRepository
import com.calmed.calmedbackend.repository.specification.IUserProgramRepository
import com.calmed.calmedbackend.repository.specification.IUserRepository
import com.calmed.calmedbackend.repository.specification.IStoreEntitlementRepository
import com.calmed.calmedbackend.service.specification.IAccountDeletionService
import io.ktor.http.HttpStatusCode
import org.slf4j.LoggerFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.UUID
import com.calmed.calmedbackend.database.lockUserSession
import com.calmed.calmedbackend.database.withSessionTransaction


class AccountDeletionService(
    private val userRepository: IUserRepository,
    private val refreshTokenRepository: IRefreshTokenRepository,
    private val authCredentialRepository: IAuthCredentialRepository,
    private val userInfoTicsRepository: IUserInfoTicsRepository,
    private val userProgramRepository: IUserProgramRepository,
    private val userExerciseProgressRepository: IUserExerciseProgressRepository,
    private val storeEntitlementRepository: IStoreEntitlementRepository, private val profileImages: ProfileImageStorage = ProfileImageStorage()) : IAccountDeletionService {

    private val logger = LoggerFactory.getLogger(AccountDeletionService::class.java)

    override suspend fun deleteAccount(userId: UUID): AppResult<Unit> = withContext(Dispatchers.IO + NonCancellable) {
        try {
            val deleted = withSessionTransaction {

                lockUserSession(userId)

                val user = userRepository.findById(userId)
                    ?: return@withSessionTransaction AppResult.Failure(
                        HttpStatusCode.NotFound,
                        "User not found."
                    )

                refreshTokenRepository.deleteByUserId(userId)

                authCredentialRepository.deleteByUserId(userId)
                userInfoTicsRepository.deleteByUserId(userId)
                userProgramRepository.deleteByUserId(userId)
                userExerciseProgressRepository.deleteByUserId(userId)

                storeEntitlementRepository.detachByUserId(userId)

                if (!userRepository.delete(userId)) {
                    return@withSessionTransaction AppResult.Failure(
                        HttpStatusCode.InternalServerError,
                        "Failed to delete user account."
                    )
                }

                AppResult.Success(Unit)
            }

            if (deleted is AppResult.Failure) return@withContext deleted

            withContext(Dispatchers.IO + NonCancellable) {
                profileImages.deleteAll(userId)
            }

            AppResult.Success(Unit)

        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error("Failed to delete account for user {}", userId, e)

            AppResult.Failure(
                HttpStatusCode.InternalServerError,
                "Failed to delete account."
            )
        }
    }
}
