package com.calmed.calmedbackend.routing

import com.calmed.calmedbackend.error.exception.BusinessException
import com.calmed.calmedbackend.model.AppResult
import com.calmed.calmedbackend.model.dto.request.SetConfirmOverEighteenDto
import com.calmed.calmedbackend.model.dto.request.SetIsOnboardedDto
import com.calmed.calmedbackend.model.joined.UserJoined
import com.calmed.calmedbackend.model.toDto
import com.calmed.calmedbackend.service.specification.IAccountDeletionService
import com.calmed.calmedbackend.service.specification.IUserService
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import io.ktor.server.request.receive
import io.ktor.server.request.receiveMultipart
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.utils.io.readAvailable
import org.koin.ktor.ext.inject
import com.calmed.calmedbackend.service.implementation.ProfileImageStorage
import com.calmed.calmedbackend.service.implementation.ProfileImageProcessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

private val profileImageProcessingDispatcher = Dispatchers.IO.limitedParallelism(2)

fun Route.userRoutes() {
	val userService by inject<IUserService>()
	val accountDeletionService by inject<IAccountDeletionService>()

	authenticate("auth-jwt") {

		route("/user") {

			get("/me") {
				val jwt = call.principal<JWTPrincipal>()
					?: throw BusinessException(
						HttpStatusCode.Unauthorized,
						"Invalid authentication"
					)

				val id = UUID.fromString(jwt.subject)

				val res = userService.getById(id)

				when (res) {
					is AppResult.Success -> {
						call.respond(
							HttpStatusCode.OK,
							res.data.toDto()
						)
					}

					is AppResult.Failure -> {
						throw BusinessException(res.httpStatusCode, res.message)
					}
				}
			}

         post("/profile-image") {
            val jwt = call.principal<JWTPrincipal>()
                ?: throw BusinessException(HttpStatusCode.Unauthorized, "Invalid authentication")
            val userId = UUID.fromString(jwt.subject)
            var stagedFile: Path? = null
              var normalizedFile: Path? = null

            try {
                val multipart = call.receiveMultipart()
                multipart.forEachPart { part ->
                    try {
                        if (part is PartData.FileItem) {
                            if (stagedFile != null) {
                                throw BusinessException(HttpStatusCode.BadRequest, "Only one image is allowed")
                            }
                            val temp = Files.createTempFile("calmed-profile-", ".tmp")
                            stagedFile = temp
                            val channel = part.provider()
                            withContext(Dispatchers.IO) {
                                Files.newOutputStream(temp).buffered().use { output ->
                                    val buffer = ByteArray(8192)
                                    var total = 0L
                                    while (!channel.isClosedForRead) {
                                        val read = channel.readAvailable(buffer)
                                        if (read < 0) break
                                        if (read > 0) {
                                            total += read
                                            if (total > ProfileImageProcessor.MAX_UPLOAD_BYTES) {
                                                throw BusinessException(HttpStatusCode.PayloadTooLarge, "Image exceeds 10 MB")
                                            }
                                            output.write(buffer, 0, read)
                                        }
                                    }
                                    if (total == 0L) {
                                        throw BusinessException(HttpStatusCode.BadRequest, "Image file is empty")
                                    }
                                }
                            }
                        }
                    } finally {
                        part.release()
                    }
                }

                val temp = stagedFile
                    ?: throw BusinessException(HttpStatusCode.BadRequest, "Image file is missing")
                  val normalized = try {
                      withContext(profileImageProcessingDispatcher) {
                          ProfileImageProcessor.normalize(temp).also { normalizedFile = it }
                      }
                  } catch (e: ProfileImageProcessor.InvalidImageException) {
                      throw BusinessException(
                          if (e.isTooLarge()) HttpStatusCode.PayloadTooLarge else HttpStatusCode.BadRequest,
                          e.message ?: "Invalid image"
                      )
                  }
                  when (val result = userService.updateProfileImage(userId, normalized, "jpg")) {
                    is AppResult.Success -> call.respond(HttpStatusCode.OK, result.data.toDto())
                    is AppResult.Failure -> throw BusinessException(result.httpStatusCode, result.message)
                }
            } finally {
                  normalizedFile?.let { ProfileImageStorage.discardStaged(it) }
                  stagedFile?.let { ProfileImageStorage.discardStaged(it) }
            }
         }
			get("/{id}") {
				val idParam = call.parameters["id"]

				if (idParam != null) {
					val id = UUID.fromString(idParam)
					call.requireSelf(id)

					val res = userService.getById(id)

					when (res) {
						is AppResult.Success -> {
							call.respond(
								HttpStatusCode.OK,
								res.data.toDto()
							)
						}

						is AppResult.Failure -> {
							throw BusinessException(res.httpStatusCode, res.message)
						}
					}
			} else {
				throw BusinessException(
					HttpStatusCode.BadRequest,
					"Missing id parameter"
				)
			}
		}

		post("/{id}/onboarded") {
			val idParam = call.parameters["id"]

			if (idParam == null) {
				throw BusinessException(
					HttpStatusCode.BadRequest,
					"Missing id parameter"
				)
			}

			val id = UUID.fromString(idParam)

			call.requireSelf(id)

			val dto = call.receive<SetIsOnboardedDto>()

			val res = userService.setIsOnboarded(
				id,
				dto.isOnboarded
			)

			when (res) {
				is AppResult.Success -> {
					call.respond(
						HttpStatusCode.OK,
						res.data.toDto()
					)
				}

				is AppResult.Failure -> {
					throw BusinessException(res.httpStatusCode, res.message)
				}
			}
		}

		post("/{id}/confirm-age") {
			val idParam = call.parameters["id"]

			if (idParam == null) {
				throw BusinessException(
					HttpStatusCode.BadRequest,
					"Missing id parameter"
				)
			}

			val id = UUID.fromString(idParam)

			call.requireSelf(id)

			val dto = call.receive<SetConfirmOverEighteenDto>()

			val res = userService.setConfirmOverEighteen(
				id,
				dto.confirmOverEighteen
			)

			when (res) {
				is AppResult.Success -> {
					call.respond(
						HttpStatusCode.OK,
						res.data.toDto()
					)
				}

				is AppResult.Failure -> {
					throw BusinessException(res.httpStatusCode, res.message)
				}
			}
		}

		delete("/{id}") {
				val idParam = call.parameters["id"]

				if (idParam == null) {
					throw BusinessException(
						HttpStatusCode.BadRequest,
						"Missing id parameter"
					)
				}

				val id = UUID.fromString(idParam)

				call.requireSelf(id)

				when (val res = accountDeletionService.deleteAccount(id)) {
					is AppResult.Success -> {
						call.respond(
							HttpStatusCode.OK,
							mapOf(
								"message" to "Account deleted."
							)
						)
					}

					is AppResult.Failure -> {
						throw BusinessException(res.httpStatusCode, res.message)
					}
				}
			}
		}
	}
}
