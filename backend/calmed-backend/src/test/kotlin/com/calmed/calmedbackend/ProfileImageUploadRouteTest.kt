package com.calmed.calmedbackend

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.calmed.calmedbackend.error.configureStatusPages
import com.calmed.calmedbackend.model.AppResult
import com.calmed.calmedbackend.routing.userRoutes
import com.calmed.calmedbackend.service.implementation.ProfileImageProcessor
import com.calmed.calmedbackend.service.specification.IAccountDeletionService
import com.calmed.calmedbackend.service.specification.IUserService
import com.calmed.calmedbackend.util.configureSerialization
import io.ktor.client.request.*
import io.ktor.client.request.forms.*
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.auth.*
import io.ktor.server.auth.jwt.*
import io.ktor.server.routing.*
import io.ktor.server.testing.*
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.koin.dsl.module
import org.koin.ktor.plugin.Koin
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import javax.imageio.ImageIO

class ProfileImageUploadRouteTest {
    private val algorithm = Algorithm.HMAC256("profile-upload-route-test-only-secret")
    private val userId = UUID.randomUUID()
    private val token = JWT.create().withSubject(userId.toString()).sign(algorithm)

    private fun Application.fixture(service: IUserService) {
        install(Koin) {
            modules(module {
                single<IUserService> { service }
                single<IAccountDeletionService> { mockk() }
            })
        }
        install(Authentication) {
            jwt("auth-jwt") {
                verifier(JWT.require(algorithm).build())
                validate { JWTPrincipal(it.payload) }
            }
        }
        configureSerialization()
        configureStatusPages()
        routing { userRoutes() }
    }

    private fun multipart(bytes: ByteArray) = MultiPartFormDataContent(formData {
        append("file", bytes, Headers.build {
            append(HttpHeaders.ContentType, "image/jpeg")
            append(HttpHeaders.ContentDisposition, "filename=\"profile.jpg\"")
        })
    })

    @Test
    fun rejectsFakeAndOversizedUploadsBeforeUpdatingUser() = testApplication {
        val service = mockk<IUserService>()
        application { fixture(service) }
        assertEquals(HttpStatusCode.BadRequest, client.post("/user/profile-image") {
            bearerAuth(token)
            setBody(multipart("not an image".encodeToByteArray()))
        }.status)
        assertEquals(HttpStatusCode.PayloadTooLarge, client.post("/user/profile-image") {
            bearerAuth(token)
            setBody(multipart(ByteArray(ProfileImageProcessor.MAX_UPLOAD_BYTES.toInt() + 1)))
        }.status)
        coVerify(exactly = 0) { service.updateProfileImage(any(), any(), any()) }
    }

    @Test
    fun passesOnlyNormalizedJpegToUserService() = testApplication {
        val service = mockk<IUserService>()
        var stagedPath: Path? = null
        coEvery { service.updateProfileImage(eq(userId), any(), eq("jpg")) } coAnswers {
            val path = secondArg<Path>()
            stagedPath = path
            val image = ImageIO.read(path.toFile())
            assertEquals(1024, image.width)
            assertEquals(512, image.height)
            val bytes = Files.readAllBytes(path)
            assertEquals(0xff, bytes[0].toInt() and 0xff)
            assertEquals(0xd8, bytes[1].toInt() and 0xff)
            assertTrue(bytes.size.toLong() <= ProfileImageProcessor.MAX_STORED_BYTES)
            // Avoid needing unrelated user DTO data; verify the handler reaches the service.
            AppResult.Failure(HttpStatusCode.Conflict, "Test service result")
        }
        application { fixture(service) }
        val png = ByteArrayOutputStream().use {
            assertTrue(ImageIO.write(BufferedImage(1600, 800, BufferedImage.TYPE_INT_RGB), "PNG", it))
            it.toByteArray()
        }
        val response = client.post("/user/profile-image") {
            bearerAuth(token)
            setBody(multipart(png))
        }
        assertEquals(HttpStatusCode.Conflict, response.status)
        coVerify(exactly = 1) { service.updateProfileImage(eq(userId), any(), eq("jpg")) }
        assertNotNull(stagedPath)
        assertFalse(Files.exists(checkNotNull(stagedPath)))
    }
}
