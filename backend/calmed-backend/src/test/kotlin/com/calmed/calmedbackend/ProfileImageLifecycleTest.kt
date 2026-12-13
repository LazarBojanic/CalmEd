package com.calmed.calmedbackend

import com.calmed.calmedbackend.database.withTransaction
import com.calmed.calmedbackend.model.AppResult
import com.calmed.calmedbackend.model.raw.user.User
import com.calmed.calmedbackend.repository.implementation.UserRepository
import com.calmed.calmedbackend.repository.implementation.RefreshTokenRepository
import com.calmed.calmedbackend.repository.implementation.AuthCredentialRepository
import com.calmed.calmedbackend.service.implementation.AccountDeletionService
import com.calmed.calmedbackend.service.implementation.ProfileImageStorage
import com.calmed.calmedbackend.service.implementation.UserService
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

class ProfileImageLifecycleTest {
    @TempDir lateinit var dir: Path

    companion object {
        @JvmStatic @BeforeAll
        fun setupDatabase() { AppleAuthNonceServiceTest.setupDatabase() }
    }

    private fun fixtureUser(): User {
        val suffix = UUID.randomUUID().toString().take(12)
        return User.createNew(email = "photo-$suffix@example.com",
            username = "photo-$suffix", isEmailVerified = true, isOnboarded = false)
    }

    private fun count(root: Path): Long =
        if (!Files.exists(root)) 0L else Files.list(root).use { it.count() }

    @Test
    fun replacementAndConcurrentUploadsKeepOnlyCurrentImage() {
        runBlocking {
            val root = dir.resolve("profile")
            val staged = Files.write(dir.resolve("source"), byteArrayOf(1, 2, 3))
            val storage = ProfileImageStorage(root)
            val users = UserRepository()
            val user = fixtureUser()
            val service = UserService(users, storage)
            try {
                withTransaction { checkNotNull(users.create(user)) }
                assertTrue(service.updateProfileImage(user.id, staged, "jpg") is AppResult.Success)
                val old = withTransaction { checkNotNull(users.findById(user.id)).profileImageUrl!! }
                assertTrue(service.updateProfileImage(user.id, staged, "png") is AppResult.Success)
                assertFalse(Files.exists(root.resolve(old.substringAfterLast('/'))))
                coroutineScope {
                    val a = async(Dispatchers.IO) { service.updateProfileImage(user.id, staged, "jpg") }
                    val b = async(Dispatchers.IO) { service.updateProfileImage(user.id, staged, "webp") }
                    assertTrue(a.await() is AppResult.Success)
                    assertTrue(b.await() is AppResult.Success)
                }
                val current = withTransaction { checkNotNull(users.findById(user.id)).profileImageUrl!! }
                assertEquals(1L, count(root))
                assertTrue(Files.exists(root.resolve(current.substringAfterLast('/'))))
            } finally {
                withTransaction { users.delete(user.id) }
            }
        }
    }

    @Test
    fun unknownUserDoesNotPublishImage() {
        runBlocking {
            val root = dir.resolve("profile")
            val staged = Files.write(dir.resolve("source"), byteArrayOf(1))
            val service = UserService(UserRepository(), ProfileImageStorage(root))
            assertTrue(service.updateProfileImage(UUID.randomUUID(), staged, "jpg") is AppResult.Failure)
            assertEquals(0L, count(root))
        }
    }

    @Test
    fun deletingAccountRemovesAllOwnedImagesAndPreservesOtherFiles() {
        runBlocking {
            val root = Files.createDirectory(dir.resolve("profile"))
            val staged = Files.write(dir.resolve("source"), byteArrayOf(1))
            val storage = ProfileImageStorage(root)
            val users = UserRepository()
            val user = fixtureUser()
            val otherId = UUID.randomUUID()
            val legacy = Files.write(root.resolve("${user.id}_123456.jpg"), byteArrayOf(1))
            val unrelated = Files.write(root.resolve("${otherId}_123456.jpg"), byteArrayOf(1))
            val unknown = Files.write(root.resolve("keep.txt"), byteArrayOf(1))
            val service = UserService(users, storage)
            val deletion = AccountDeletionService(
                users, RefreshTokenRepository(), AuthCredentialRepository(),
                mockk(relaxed = true), mockk(relaxed = true),
                mockk(relaxed = true), mockk(relaxed = true), storage
            )
            try {
                withTransaction { checkNotNull(users.create(user)) }
                assertTrue(service.updateProfileImage(user.id, staged, "jpg") is AppResult.Success)
                storage.publish(user.id, staged, "png")
                storage.deleteOwnedUrl(user.id, "/uploads/profile/${unrelated.fileName}")
                storage.deleteOwnedUrl(user.id, "/uploads/profile/../source")
                assertTrue(Files.exists(unrelated))
                assertTrue(Files.exists(staged))
                assertTrue(deletion.deleteAccount(user.id) is AppResult.Success)
                assertFalse(Files.exists(legacy))
                assertEquals(2L, count(root))
                assertTrue(Files.exists(unrelated))
                assertTrue(Files.exists(unknown))
                assertNull(withTransaction { users.findById(user.id) })
            } finally {
                withTransaction { if (users.findById(user.id) != null) users.delete(user.id) }
            }
        }
    }
    @Test
    fun concurrentUploadAndDeletionLeaveNoOwnedFile() {
        runBlocking {
            val root = dir.resolve("profile")
            val source = Files.write(dir.resolve("source"), byteArrayOf(1))
            val storage = ProfileImageStorage(root)
            val users = UserRepository()
            val user = fixtureUser()
            val service = UserService(users, storage)
            val deletion = AccountDeletionService(
                users, RefreshTokenRepository(), AuthCredentialRepository(),
                mockk(relaxed = true), mockk(relaxed = true),
                mockk(relaxed = true), mockk(relaxed = true), storage
            )
            try {
                withTransaction { checkNotNull(users.create(user)) }
                assertTrue(service.updateProfileImage(user.id, source, "jpg") is AppResult.Success)
                coroutineScope {
                    val upload = async(Dispatchers.IO) { service.updateProfileImage(user.id, source, "png") }
                    val remove = async(Dispatchers.IO) { deletion.deleteAccount(user.id) }
                    upload.await()
                    assertTrue(remove.await() is AppResult.Success)
                }
                assertNull(withTransaction { users.findById(user.id) })
                assertEquals(0L, count(root))
            } finally {
                withTransaction { if (users.findById(user.id) != null) users.delete(user.id) }
            }
        }
    }

}
