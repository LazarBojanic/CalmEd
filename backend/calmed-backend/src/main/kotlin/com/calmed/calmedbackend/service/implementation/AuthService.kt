package com.calmed.calmedbackend.service.implementation

import at.favre.lib.crypto.bcrypt.BCrypt
import com.auth0.jwt.JWT
import com.auth0.jwt.exceptions.JWTVerificationException
import com.auth0.jwt.interfaces.JWTVerifier
import com.calmed.calmedbackend.auth.TokenType
import com.calmed.calmedbackend.auth.apple.AppleClaims
import com.calmed.calmedbackend.auth.apple.AppleIdTokenVerifier
import com.calmed.calmedbackend.config.AppleConfig
import com.calmed.calmedbackend.config.EmailConfig
import com.calmed.calmedbackend.config.GoogleOAuthConfig
import com.calmed.calmedbackend.config.JwtConfig
import com.calmed.calmedbackend.database.withResultTransaction
import com.calmed.calmedbackend.model.AppResult
import com.calmed.calmedbackend.model.dto.request.LoginDto
import com.calmed.calmedbackend.model.dto.request.RefreshDto
import com.calmed.calmedbackend.model.dto.request.RegisterDto
import com.calmed.calmedbackend.model.dto.response.TokenPairDto
import com.calmed.calmedbackend.model.raw.authcredential.AuthCredential
import com.calmed.calmedbackend.model.raw.authcredential.AuthCredentialType
import com.calmed.calmedbackend.model.raw.refreshtoken.RefreshToken
import com.calmed.calmedbackend.model.raw.user.User
import com.calmed.calmedbackend.model.raw.userinfo.tics.UserInfoTics
import com.calmed.calmedbackend.model.raw.userprogram.UserProgram
import java.time.LocalDate
import com.calmed.calmedbackend.service.specification.IUserProgramService
import java.time.ZoneOffset
import com.calmed.calmedbackend.model.toRaw
import com.calmed.calmedbackend.service.specification.IAuthCredentialService
import com.calmed.calmedbackend.service.specification.IAuthService
import com.calmed.calmedbackend.service.specification.IRefreshTokenService
import com.calmed.calmedbackend.service.specification.IUserInfoTicsService
import com.calmed.calmedbackend.service.specification.IUserService
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.http.HttpStatusCode
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.serialization.kotlinx.json.json
import io.mailtrap.client.MailtrapClient
import io.mailtrap.config.MailtrapConfig
import io.mailtrap.factory.MailtrapClientFactory
import io.mailtrap.model.request.emails.Address
import io.mailtrap.model.request.emails.MailtrapMail
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.apache.commons.validator.routines.EmailValidator
import org.slf4j.LoggerFactory
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.util.UUID
import com.calmed.calmedbackend.auth.apple.AppleAuthNonceService
import com.calmed.calmedbackend.model.raw.usedpasswordresettoken.UsedPasswordResetTokenTable
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import com.calmed.calmedbackend.database.lockUserSession
import com.calmed.calmedbackend.database.withSessionTransaction
import java.time.ZoneId
import com.calmed.calmedbackend.util.ProgramTime

private val REFRESH_ROTATION_GRACE: Duration = Duration.ofSeconds(60)

private fun RefreshToken.isWithinRotationGrace(now: Instant = Instant.now()): Boolean {
    val revoked = revokedAt ?: return false
    if (replacedBy == null) return false
    if (expiresAt.isBefore(now)) return false
    return !revoked.plus(REFRESH_ROTATION_GRACE).isBefore(now)
}

class AuthService(
    private val userService: IUserService,
    private val authCredentialService: IAuthCredentialService,
    private val refreshTokenService: IRefreshTokenService,
    private val userInfoTicsService: IUserInfoTicsService,
    private val userProgramService: IUserProgramService,
    private val userExerciseProgressService: com.calmed.calmedbackend.service.specification.IUserExerciseProgressService,
    private val jwtConfig: JwtConfig,
    private val emailConfig: EmailConfig,
    private val appleConfig: AppleConfig,
    private val googleOAuthConfig: GoogleOAuthConfig,
    private val appleAuthNonceService: AppleAuthNonceService,
    private val appleIdTokenVerifier: AppleIdTokenVerifier
) : IAuthService {
    private val logger = LoggerFactory.getLogger(AuthService::class.java)
    private val googleHttp = HttpClient {
        install(ContentNegotiation) {
            json(Json { ignoreUnknownKeys = true })
        }
    }

    @Serializable
    data class GoogleTokenInfo(
        val sub: String? = null,
        val email: String? = null,
        val email_verified: String? = null,
        val aud: String? = null
    )

    override fun accessVerifier(): JWTVerifier {
        return JWT.require(jwtConfig.accessAlg).withIssuer(jwtConfig.iss)
            .withAudience(jwtConfig.aud).build()
    }

    override fun refreshVerifier(): JWTVerifier {
        return JWT.require(jwtConfig.refreshAlg).withIssuer(jwtConfig.iss)
            .withAudience(jwtConfig.aud).build()
    }

    override fun emailVerificationVerifier(): JWTVerifier {
        return JWT.require(jwtConfig.emailVerificationAlg).withIssuer(jwtConfig.iss)
            .withAudience(jwtConfig.aud).build()
    }

    override fun passwordResetVerifier(): JWTVerifier {
        return JWT.require(jwtConfig.passwordResetAlg).withIssuer(jwtConfig.iss)
            .withAudience(jwtConfig.aud).build()
    }

    override suspend fun generatePasswordResetToken(
        userId: UUID, email: String
    ): AppResult<String> {
        return try {
            val now = Instant.now()
            val token =
                JWT.create().withIssuer(jwtConfig.iss).withAudience(jwtConfig.aud)
                    .withSubject(userId.toString())
                    .withIssuedAt(now).withExpiresAt(now.plus(jwtConfig.passwordResetTtl))
                    .withJWTId(UUID.randomUUID().toString())
                    .withClaim("typ", TokenType.PASSWORD_RESET.name)
                    .withClaim("email", email).sign(jwtConfig.passwordResetAlg)

            AppResult.Success(token)
        } catch (e: Exception) {
            logger.warn("Failed to generate password reset token", e)
            AppResult.Failure(
                HttpStatusCode.InternalServerError,
                "Failed to generate password reset token."
            )
        }
    }

    override suspend fun register(
        dto: RegisterDto,
        timezone: ZoneId?
    ): AppResult<Unit> {
        var registeredUserId: UUID? = null
        var registeredEmail: String? = null
        val result = withResultTransaction {
            val emailValidationResult = validateEmail(dto.email)
            when (emailValidationResult) {
                is AppResult.Success -> {
                    val passwordValidationResult =
                        validatePassword(dto.password, dto.confirmPassword)
                    when (passwordValidationResult) {
                        is AppResult.Success -> {
                            val existingUserResult = userService.getByEmail(dto.email)
                            when (existingUserResult) {
                                is AppResult.Failure -> {
                                    val newUser = User.createNew(
                                        email = dto.email,
                                        username = dto.username,
                                        isEmailVerified = false,
                                        isOnboarded = false
                                    )
                                    val createdUserResult = userService.create(newUser)
                                    when (createdUserResult) {
                                        is AppResult.Success -> {
                                            val passwordHashResult = hashTextBCrypt(dto.password)
                                            when (passwordHashResult) {
                                                is AppResult.Success -> {
                                                    val authCredential = AuthCredential.createNew(
                                                        userId = createdUserResult.data.id,
                                                        type = AuthCredentialType.BASIC,
                                                        passwordHash = passwordHashResult.data
                                                    )
                                                    val createdAuthCredentialResult =
                                                        authCredentialService.create(authCredential)
                                                    when (createdAuthCredentialResult) {
                                                        is AppResult.Success -> {
                                                            registeredUserId =
                                                                createdUserResult.data.id
                                                            registeredEmail =
                                                                createdUserResult.data.email
                                                            val newUserInfoTics =
                                                                UserInfoTics.createNew(
                                                                    userId = newUser.id,
                                                                    preferredName = null,
                                                                    age = null,
                                                                    stressLevel = null,
                                                                    ticType = null,
                                                                    ticFrequency = null,
                                                                    ticDuration = null,
                                                                    goal = null
                                                                )
                                                            val userInfoTicsResult =
                                                                userInfoTicsService.create(
                                                                    newUserInfoTics
                                                                )
                                                            when (userInfoTicsResult) {
                                                                is AppResult.Success -> {
                                                                    val newUserProgram =
                                                                        UserProgram.createNew(
                                                                            userId = newUser.id,
                                                                            startDate = ProgramTime.localDate(
                                                                                ProgramTime.resolveTimezone(
                                                                                    timezone
                                                                                )
                                                                            ),
                                                                            timezone = timezone
                                                                        )
                                                                    val userProgramResult =
                                                                        userProgramService.create(
                                                                            newUserProgram
                                                                        )
                                                                    when (userProgramResult) {
                                                                        is AppResult.Success -> {
                                                                            val initProgressResult =
                                                                                userExerciseProgressService.initializeUserProgress(
                                                                                    newUser.id,
                                                                                    newUserProgram.startDate
                                                                                )
                                                                            when (initProgressResult) {
                                                                                is AppResult.Success -> {
                                                                                    return@withResultTransaction AppResult.Success(
                                                                                        Unit
                                                                                    )
                                                                                }

                                                                                is AppResult.Failure -> {
                                                                                    return@withResultTransaction AppResult.Failure(
                                                                                        initProgressResult.httpStatusCode,
                                                                                        "Failed to initialize user progress. ${initProgressResult.message}"
                                                                                    )
                                                                                }
                                                                            }
                                                                        }

                                                                        is AppResult.Failure -> {
                                                                            return@withResultTransaction AppResult.Failure(
                                                                                userProgramResult.httpStatusCode,
                                                                                "Failed to create user program. ${userProgramResult.message}"
                                                                            )
                                                                        }
                                                                    }
                                                                }

                                                                is AppResult.Failure -> {
                                                                    return@withResultTransaction AppResult.Failure(
                                                                        userInfoTicsResult.httpStatusCode,
                                                                        "Failed to create user info tics. ${userInfoTicsResult.message}"
                                                                    )
                                                                }
                                                            }
                                                        }

                                                        is AppResult.Failure -> {
                                                            return@withResultTransaction AppResult.Failure(
                                                                createdAuthCredentialResult.httpStatusCode,
                                                                "Failed to create authentication credentials. ${createdAuthCredentialResult.message}"
                                                            )
                                                        }
                                                    }

                                                }

                                                is AppResult.Failure -> {
                                                    return@withResultTransaction AppResult.Failure(
                                                        passwordHashResult.httpStatusCode,
                                                        "Failed to hash password. ${passwordHashResult.message}"
                                                    )
                                                }
                                            }
                                        }

                                        is AppResult.Failure -> {
                                            return@withResultTransaction AppResult.Failure(
                                                createdUserResult.httpStatusCode,
                                                "Failed to create user. ${createdUserResult.message}"
                                            )
                                        }
                                    }
                                }

                                is AppResult.Success -> {
                                    return@withResultTransaction AppResult.Failure(
                                        HttpStatusCode.Unauthorized, "Email already exists. "
                                    )
                                }
                            }
                        }

                        is AppResult.Failure -> {
                            return@withResultTransaction AppResult.Failure(
                                passwordValidationResult.httpStatusCode,
                                "Invalid password. ${passwordValidationResult.message}"
                            )
                        }
                    }
                }

                is AppResult.Failure -> {
                    return@withResultTransaction AppResult.Failure(
                        emailValidationResult.httpStatusCode,
                        "Invalid email. ${emailValidationResult.message}"
                    )
                }
            }
        }
        if (result is AppResult.Success) {
            val userId = registeredUserId
            val email = registeredEmail
            if (userId != null && email != null) {
                CoroutineScope(Dispatchers.IO).launch {
                    val emailSentResult = sendVerificationEmail(userId, email)
                    when (emailSentResult) {
                        is AppResult.Success -> logger.info(
                            "Verification email sent for user {}",
                            userId
                        )

                        is AppResult.Failure -> logger.warn(
                            "Failed to send verification email for user {}: {}",
                            userId,
                            emailSentResult.message
                        )
                    }
                }
            }
        }
        return result
    }

    override suspend fun login(dto: LoginDto): AppResult<TokenPairDto> {
        return withSessionTransaction {

            val user = when (
                val result = userService.getByEmail(dto.email)
            ) {
                is AppResult.Success -> result.data

                is AppResult.Failure ->
                    return@withSessionTransaction AppResult.Failure(
                        result.httpStatusCode,
                        "Invalid email. ${result.message}"
                    )
            }

            lockUserSession(user.id)

            val currentUser = when (
                val result = userService.getById(user.id)
            ) {
                is AppResult.Success -> result.data

                is AppResult.Failure ->
                    return@withSessionTransaction AppResult.Failure(
                        result.httpStatusCode,
                        result.message
                    )
            }

            if (currentUser.email != user.email) {
                return@withSessionTransaction AppResult.Failure(
                    HttpStatusCode.Unauthorized,
                    "Invalid email."
                )
            }

            if (!currentUser.isEmailVerified) {
                return@withSessionTransaction AppResult.Failure(
                    HttpStatusCode.Unauthorized,
                    "Email not verified."
                )
            }

            val credential = when (
                val result = authCredentialService.getByUserIdAndType(
                    currentUser.id,
                    AuthCredentialType.BASIC
                )
            ) {
                is AppResult.Success -> result.data

                is AppResult.Failure ->
                    return@withSessionTransaction AppResult.Failure(
                        result.httpStatusCode,
                        "No authentication credentials found. ${result.message}"
                    )
            }

            when (
                val verifyResult = verifyTextBCrypt(
                    dto.password,
                    credential.passwordHash
                )
            ) {
                is AppResult.Success ->
                    createTokenPair(
                        currentUser.id,
                        currentUser.email
                    )

                is AppResult.Failure ->
                    AppResult.Failure(
                        verifyResult.httpStatusCode,
                        "Invalid password. ${verifyResult.message}"
                    )
            }
        }
    }

    override suspend fun loginWithGoogle(
        idToken: String,
        timezone: ZoneId?
    ): AppResult<TokenPairDto> {
        val tokenInfoResult = verifyGoogleIdToken(idToken)
        return withSessionTransaction {
            val result: AppResult<TokenPairDto> = when (tokenInfoResult) {
                is AppResult.Success -> {
                    val tokenInfo = tokenInfoResult.data
                    val email = tokenInfo.email
                    val googleSub = tokenInfo.sub

                    if (email.isNullOrBlank()) {
                        AppResult.Failure(HttpStatusCode.Unauthorized, "Google token missing email")
                    } else if (googleSub.isNullOrBlank()) {
                        AppResult.Failure(HttpStatusCode.Unauthorized, "Google token missing sub")
                    } else {
                        val existingGoogle = authCredentialService.findRawByProviderUserIdAndType(
                            providerUserId = googleSub, type = AuthCredentialType.GOOGLE
                        )

                        if (existingGoogle != null) {
                            lockUserSession(existingGoogle.userId)
                            val currentCredential =
                                authCredentialService.findRawByProviderUserIdAndType(
                                    providerUserId = googleSub, type = AuthCredentialType.GOOGLE
                                )
                            if (currentCredential?.userId != existingGoogle.userId) {
                                return@withSessionTransaction AppResult.Failure(
                                    HttpStatusCode.Unauthorized,
                                    "Google credential no longer valid."
                                )
                            }
                            when (val currentUser = userService.getById(existingGoogle.userId)) {
                                is AppResult.Success -> createTokenPair(
                                    existingGoogle.userId,
                                    currentUser.data.email
                                )

                                is AppResult.Failure -> AppResult.Failure(
                                    currentUser.httpStatusCode,
                                    currentUser.message
                                )
                            }
                        } else {
                            val username = email.substringBefore("@")
                            val userResult = userService.getByEmail(email)
                            var createdNewUser = false
                            val resolvedUserResult = when (userResult) {
                                is AppResult.Success -> userResult
                                is AppResult.Failure -> {
                                    val newUser = User.createNew(
                                        email = email,
                                        username = username,
                                        isEmailVerified = true,
                                        isOnboarded = false
                                    )
                                    val createdUserResult = userService.create(newUser)
                                    when (createdUserResult) {
                                        is AppResult.Success -> {
                                            createdNewUser = true
                                            createdUserResult
                                        }

                                        is AppResult.Failure -> AppResult.Failure(
                                            createdUserResult.httpStatusCode,
                                            "Failed to create google user. ${createdUserResult.message}"
                                        )
                                    }
                                }
                            }

                            when (resolvedUserResult) {
                                is AppResult.Success -> {
                                    val user = resolvedUserResult.data
                                    lockUserSession(user.id)
                                    if (!createdNewUser) {
                                        val currentUser = userService.getById(user.id)
                                        if (currentUser !is AppResult.Success || currentUser.data.email != email || !currentUser.data.isEmailVerified) {
                                            return@withSessionTransaction AppResult.Failure(
                                                HttpStatusCode.Unauthorized,
                                                "Google account no longer valid."
                                            )
                                        }
                                    }

                                    if (!user.isEmailVerified) {
                                        AppResult.Failure(
                                            HttpStatusCode.Unauthorized,
                                            "Email not verified."
                                        )
                                    } else {
                                        val googleCred = AuthCredential.createNew(
                                            userId = user.id,
                                            type = AuthCredentialType.GOOGLE,
                                            passwordHash = null,
                                            providerUserId = googleSub
                                        )
                                        val createdGoogleCredResult =
                                            authCredentialService.create(googleCred)

                                        when (createdGoogleCredResult) {
                                            is AppResult.Success -> {
                                                if (createdNewUser) {
                                                    val newUserInfoTics = UserInfoTics.createNew(
                                                        userId = user.id,
                                                        preferredName = null,
                                                        age = null,
                                                        stressLevel = null,
                                                        ticType = null,
                                                        ticFrequency = null,
                                                        ticDuration = null,
                                                        goal = null
                                                    )
                                                    val userInfoTicsResult =
                                                        userInfoTicsService.create(newUserInfoTics)

                                                    when (userInfoTicsResult) {
                                                        is AppResult.Success -> {
                                                            val newUserProgram =
                                                                UserProgram.createNew(
                                                                    userId = user.id,
                                                                    startDate = ProgramTime.localDate(
                                                                        ProgramTime.resolveTimezone(
                                                                            timezone
                                                                        )
                                                                    ),
                                                                    timezone = timezone
                                                                )
                                                            val userProgramResult =
                                                                userProgramService.create(
                                                                    newUserProgram
                                                                )
                                                            when (userProgramResult) {
                                                                is AppResult.Success -> {
                                                                    val initProgressResult =
                                                                        userExerciseProgressService.initializeUserProgress(
                                                                            user.id,
                                                                            newUserProgram.startDate
                                                                        )
                                                                    when (initProgressResult) {
                                                                        is AppResult.Success -> createTokenPair(
                                                                            user.id,
                                                                            email
                                                                        )

                                                                        is AppResult.Failure -> AppResult.Failure(
                                                                            initProgressResult.httpStatusCode,
                                                                            "Failed to initialize user progress. ${initProgressResult.message}"
                                                                        )
                                                                    }
                                                                }

                                                                is AppResult.Failure -> AppResult.Failure(
                                                                    userProgramResult.httpStatusCode,
                                                                    "Failed to create user program. ${userProgramResult.message}"
                                                                )
                                                            }
                                                        }

                                                        is AppResult.Failure -> AppResult.Failure(
                                                            userInfoTicsResult.httpStatusCode,
                                                            "Failed to create user info tics. ${userInfoTicsResult.message}"
                                                        )
                                                    }
                                                } else {
                                                    createTokenPair(user.id, email)
                                                }
                                            }

                                            is AppResult.Failure -> AppResult.Failure(
                                                createdGoogleCredResult.httpStatusCode,
                                                "Failed to create authentication credentials. ${createdGoogleCredResult.message}"
                                            )
                                        }
                                    }
                                }

                                is AppResult.Failure -> AppResult.Failure(
                                    resolvedUserResult.httpStatusCode, resolvedUserResult.message
                                )
                            }
                        }
                    }
                }

                is AppResult.Failure -> AppResult.Failure(
                    tokenInfoResult.httpStatusCode, tokenInfoResult.message
                )
            }

            result
        }
    }

    override suspend fun loginWithApple(
        identityToken: String,
        nonce: String,
        attemptId: String,
        timezone: ZoneId?
    ): AppResult<TokenPairDto> {

        val tokenInfoResult = verifyAppleIdentityToken(identityToken)

        if (tokenInfoResult is AppResult.Success) {
            val tokenNonce = tokenInfoResult.data.nonce

            if (nonce.isBlank() || tokenNonce != nonce) {
                return AppResult.Failure(
                    HttpStatusCode.Unauthorized,
                    "Invalid Apple nonce."
                )
            }

            if (!appleAuthNonceService.validateAndConsume(
                    attemptId = attemptId,
                    nonce = tokenNonce
                )
            ) {
                return AppResult.Failure(
                    HttpStatusCode.Unauthorized,
                    "Invalid, expired or already used Apple nonce."
                )
            }
        }

        return withSessionTransaction {
            when (tokenInfoResult) {
                is AppResult.Success -> {
                    val tokenInfo = tokenInfoResult.data
                    val appleSub = tokenInfo.sub
                    val email = tokenInfo.email
                        ?.trim()
                        ?.takeIf { it.isNotBlank() }

                    val emailVerified = tokenInfo.emailVerified == true

                    val existingApple = authCredentialService.findRawByProviderUserIdAndType(
                        providerUserId = appleSub,
                        type = AuthCredentialType.APPLE
                    )

                    if (existingApple != null) {
                        lockUserSession(existingApple.userId)
                        val currentCredential =
                            authCredentialService.findRawByProviderUserIdAndType(
                                providerUserId = appleSub, type = AuthCredentialType.APPLE
                            )
                        if (currentCredential?.userId != existingApple.userId) {
                            return@withSessionTransaction AppResult.Failure(
                                HttpStatusCode.Unauthorized,
                                "Apple credential no longer valid."
                            )
                        }
                        val userRes = userService.getById(existingApple.userId)
                        return@withSessionTransaction when (userRes) {
                            is AppResult.Success -> {
                                createTokenPair(existingApple.userId, userRes.data.email)
                            }

                            is AppResult.Failure -> AppResult.Failure(
                                userRes.httpStatusCode,
                                userRes.message
                            )
                        }
                    }



                    if (email.isNullOrBlank()) {
                        return@withSessionTransaction AppResult.Failure(
                            HttpStatusCode.Unauthorized,
                            "Apple account did not provide an email address."
                        )
                    }

                    if (!emailVerified) {
                        return@withSessionTransaction AppResult.Failure(
                            HttpStatusCode.Unauthorized,
                            "Apple email address is not verified."
                        )
                    }

                    val safeEmail = email
                    val username = safeEmail.substringBefore("@")
                    val userResult = userService.getByEmail(safeEmail)
                    var createdNewUser = false

                    val resolvedUserResult = when (userResult) {
                        is AppResult.Success -> {
                            return@withSessionTransaction AppResult.Failure(
                                HttpStatusCode.Conflict,
                                "An account already exists with this email address. Please sign in using your original sign-in method."
                            )
                        }

                        is AppResult.Failure -> {
                            if (userResult.httpStatusCode != HttpStatusCode.NotFound) {
                                return@withSessionTransaction AppResult.Failure(
                                    userResult.httpStatusCode,
                                    userResult.message
                                )
                            }
                            val newUser = User.createNew(
                                email = safeEmail,
                                username = username,
                                isEmailVerified = true,
                                isOnboarded = false
                            )
                            val createdUserResult = userService.create(newUser)
                            when (createdUserResult) {
                                is AppResult.Success -> {
                                    createdNewUser = true
                                    createdUserResult
                                }

                                is AppResult.Failure -> AppResult.Failure(
                                    createdUserResult.httpStatusCode,
                                    "Failed to create apple user. ${createdUserResult.message}"
                                )
                            }
                        }
                    }

                    when (resolvedUserResult) {
                        is AppResult.Success -> {
                            val user = resolvedUserResult.data
                            lockUserSession(user.id)

                            if (!user.isEmailVerified) {
                                AppResult.Failure(
                                    HttpStatusCode.Unauthorized,
                                    "Email not verified."
                                )
                            } else {
                                val appleCred = AuthCredential.createNew(
                                    userId = user.id,
                                    type = AuthCredentialType.APPLE,
                                    passwordHash = null,
                                    providerUserId = appleSub
                                )

                                val createdAppleCredResult = authCredentialService.create(appleCred)

                                when (createdAppleCredResult) {
                                    is AppResult.Success -> {
                                        if (createdNewUser) {
                                            val newUserInfoTics = UserInfoTics.createNew(
                                                userId = user.id,
                                                preferredName = null,
                                                age = null,
                                                stressLevel = null,
                                                ticType = null,
                                                ticFrequency = null,
                                                ticDuration = null,
                                                goal = null
                                            )
                                            val userInfoTicsResult =
                                                userInfoTicsService.create(newUserInfoTics)

                                            when (userInfoTicsResult) {
                                                is AppResult.Success -> {
                                                    val newUserProgram = UserProgram.createNew(
                                                        userId = user.id,
                                                        startDate = ProgramTime.localDate(
                                                            ProgramTime.resolveTimezone(timezone)
                                                        ),
                                                        timezone = timezone
                                                    )
                                                    val userProgramResult =
                                                        userProgramService.create(newUserProgram)
                                                    when (userProgramResult) {
                                                        is AppResult.Success -> {
                                                            val initProgressResult =
                                                                userExerciseProgressService.initializeUserProgress(
                                                                    user.id,
                                                                    newUserProgram.startDate
                                                                )
                                                            when (initProgressResult) {
                                                                is AppResult.Success -> createTokenPair(
                                                                    user.id,
                                                                    safeEmail
                                                                )

                                                                is AppResult.Failure -> AppResult.Failure(
                                                                    initProgressResult.httpStatusCode,
                                                                    "Failed to initialize user progress. ${initProgressResult.message}"
                                                                )
                                                            }
                                                        }

                                                        is AppResult.Failure -> AppResult.Failure(
                                                            userProgramResult.httpStatusCode,
                                                            "Failed to create user program. ${userProgramResult.message}"
                                                        )
                                                    }
                                                }

                                                is AppResult.Failure -> AppResult.Failure(
                                                    userInfoTicsResult.httpStatusCode,
                                                    "Failed to create user info tics. ${userInfoTicsResult.message}"
                                                )
                                            }
                                        } else {
                                            createTokenPair(user.id, safeEmail)
                                        }
                                    }

                                    is AppResult.Failure -> AppResult.Failure(
                                        createdAppleCredResult.httpStatusCode,
                                        "Failed to create authentication credentials. ${createdAppleCredResult.message}"
                                    )
                                }
                            }
                        }

                        is AppResult.Failure -> AppResult.Failure(
                            resolvedUserResult.httpStatusCode,
                            resolvedUserResult.message
                        )
                    }
                }

                is AppResult.Failure -> AppResult.Failure(
                    tokenInfoResult.httpStatusCode,
                    tokenInfoResult.message
                )
            }
        }
    }


    override suspend fun logout(userId: UUID): AppResult<Unit> {
        return withSessionTransaction {
            lockUserSession(userId)
            refreshTokenService.revokeAllByUserId(userId, null)
        }
    }

    override suspend fun createTokenPair(userId: UUID, email: String): AppResult<TokenPairDto> {
        return withResultTransaction {
            val now = Instant.now()
            val accessTokenResult = generateAccessToken(userId, email, now)
            when (accessTokenResult) {
                is AppResult.Success -> {
                    val refreshTokenResult = generateRefreshToken(userId, email, now)
                    when (refreshTokenResult) {
                        is AppResult.Success -> {
                            val refreshTokenJwt = refreshTokenResult.data
                            val tokenHashResult = hashTextSHA512(refreshTokenJwt)
                            when (tokenHashResult) {
                                is AppResult.Success -> {
                                    val decodedRefreshToken = try {
                                        refreshVerifier().verify(refreshTokenJwt)
                                    } catch (e: JWTVerificationException) {
                                        return@withResultTransaction AppResult.Failure(
                                            HttpStatusCode.Unauthorized,
                                            "Failed to verify refresh token."
                                        )
                                    }
                                    val refreshTokenId = UUID.fromString(decodedRefreshToken.id)
                                    val refreshToken = RefreshToken.createNew(
                                        id = refreshTokenId,
                                        replacedBy = null,
                                        userId = userId,
                                        tokenHash = tokenHashResult.data,
                                        issuedAt = now,
                                        expiresAt = now.plus(jwtConfig.refreshTtl),
                                        revokedAt = null
                                    )
                                    val storedRefreshTokenResult =
                                        refreshTokenService.create(refreshToken)
                                    when (storedRefreshTokenResult) {
                                        is AppResult.Success -> {
                                            return@withResultTransaction AppResult.Success(
                                                TokenPairDto(
                                                    access = accessTokenResult.data,
                                                    refresh = refreshTokenJwt
                                                )
                                            )
                                        }

                                        is AppResult.Failure -> {
                                            return@withResultTransaction AppResult.Failure(
                                                storedRefreshTokenResult.httpStatusCode,
                                                "Failed to store refresh token. ${storedRefreshTokenResult.message}"
                                            )
                                        }
                                    }

                                }

                                is AppResult.Failure -> {
                                    return@withResultTransaction AppResult.Failure(
                                        tokenHashResult.httpStatusCode,
                                        "Failed to hash refresh token. ${tokenHashResult.message}"
                                    )
                                }
                            }

                        }

                        is AppResult.Failure -> {
                            return@withResultTransaction AppResult.Failure(
                                refreshTokenResult.httpStatusCode,
                                "Failed to generate refresh token. ${refreshTokenResult.message}"
                            )
                        }
                    }

                }

                is AppResult.Failure -> {
                    return@withResultTransaction AppResult.Failure(
                        accessTokenResult.httpStatusCode,
                        "Failed to generate access token. ${accessTokenResult.message}"
                    )

                }
            }
        }
    }

    override suspend fun generateAccessToken(
        id: UUID, email: String, now: Instant
    ): AppResult<String> {
        return try {
            val token = JWT.create().withIssuer(jwtConfig.iss).withAudience(jwtConfig.aud)
                .withSubject(id.toString())
                .withIssuedAt(now).withExpiresAt(now.plus(jwtConfig.accessTtl))
                .withJWTId(UUID.randomUUID().toString())
                .withClaim("typ", TokenType.ACCESS.name).withClaim("email", email)
                .withClaim("ev", true).sign(jwtConfig.accessAlg)

            AppResult.Success(token)
        } catch (e: Exception) {
            logger.error("Failed to generate access token", e)
            AppResult.Failure(
                HttpStatusCode.InternalServerError,
                "Failed to generate access token."
            )
        }
    }

    override suspend fun generateRefreshToken(
        userId: UUID, email: String, now: Instant
    ): AppResult<String> {
        return try {
            val refreshTokenId = UUID.randomUUID()
            val expiresAt = now.plus(jwtConfig.refreshTtl)
            val token =
                JWT.create().withIssuer(jwtConfig.iss).withAudience(jwtConfig.aud)
                    .withSubject(userId.toString())
                    .withIssuedAt(now).withExpiresAt(expiresAt).withJWTId(refreshTokenId.toString())
                    .withClaim("typ", TokenType.REFRESH.name).withClaim("email", email)
                    .sign(jwtConfig.refreshAlg)

            AppResult.Success(token)
        } catch (e: Exception) {
            logger.error("Failed to generate refresh token", e)
            AppResult.Failure(
                HttpStatusCode.InternalServerError,
                "Failed to generate refresh token."
            )
        }
    }

    override suspend fun refresh(dto: RefreshDto): AppResult<TokenPairDto> {
        val result = withSessionTransaction<TokenPairDto?> {

            val decodedRefreshToken = try {
                refreshVerifier().verify(dto.refresh)
            } catch (e: JWTVerificationException) {
                return@withSessionTransaction AppResult.Failure(
                    HttpStatusCode.Unauthorized,
                    "Invalid refresh token."
                )
            }

            val tokenType = decodedRefreshToken.getClaim("typ").asString()

            if (tokenType != TokenType.REFRESH.name) {
                return@withSessionTransaction AppResult.Failure(
                    HttpStatusCode.Unauthorized,
                    "Invalid token type."
                )
            }

            val tokenId = decodedRefreshToken.id
            val userId = decodedRefreshToken.subject
            val email = decodedRefreshToken.getClaim("email").asString()

            if (tokenId == null || userId == null || email == null) {
                return@withSessionTransaction AppResult.Failure(
                    HttpStatusCode.Unauthorized,
                    "Invalid token claims."
                )
            }

            val refreshTokenUuid: UUID
            val userUuid: UUID
            try {
                refreshTokenUuid = UUID.fromString(tokenId)
                userUuid = UUID.fromString(userId)
            } catch (_: IllegalArgumentException) {
                return@withSessionTransaction AppResult.Failure(
                    HttpStatusCode.Unauthorized,
                    "Invalid token claims."
                )
            }

            lockUserSession(userUuid)
            if (decodedRefreshToken.expiresAt?.toInstant()?.isAfter(Instant.now()) != true) {
                return@withSessionTransaction AppResult.Failure(
                    HttpStatusCode.Unauthorized,
                    "Refresh token expired."
                )
            }

            val storedTokenResult =
                refreshTokenService.getById(refreshTokenUuid)

            val storedToken = when (storedTokenResult) {
                is AppResult.Success -> storedTokenResult.data.toRaw()

                is AppResult.Failure ->
                    return@withSessionTransaction AppResult.Failure(
                        storedTokenResult.httpStatusCode,
                        "Refresh token not found. ${storedTokenResult.message}"
                    )
            }

            if (storedToken.userId != userUuid) {
                return@withSessionTransaction AppResult.Failure(
                    HttpStatusCode.Unauthorized,
                    "Invalid refresh token owner."
                )
            }

            val incomingHashResult = hashTextSHA512(dto.refresh)

            val incomingHash = when (incomingHashResult) {
                is AppResult.Success -> incomingHashResult.data

                is AppResult.Failure ->
                    return@withSessionTransaction AppResult.Failure(
                        incomingHashResult.httpStatusCode,
                        "Failed to hash incoming token."
                    )
            }

            if (incomingHash != storedToken.tokenHash) {
                return@withSessionTransaction AppResult.Failure(
                    HttpStatusCode.Unauthorized,
                    "Token hash mismatch."
                )
            }

            val isActive = storedToken.isActive()
            val isGraceReuse =
                !isActive && storedToken.isWithinRotationGrace()

            if (!isActive && !isGraceReuse) {
                if (storedToken.replacedBy != null) {
                    val revokeResult = refreshTokenService.revokeAllByUserId(userUuid, null)
                    if (revokeResult is AppResult.Failure) {
                        return@withSessionTransaction revokeResult
                    }
                }
                return@withSessionTransaction AppResult.Success(null)
            }

            val previousChildId = storedToken.replacedBy

            if (isGraceReuse && previousChildId != null) {

                val childResult =
                    refreshTokenService.getById(previousChildId)

                val childToken = when (childResult) {
                    is AppResult.Success -> childResult.data.toRaw()

                    is AppResult.Failure ->
                        return@withSessionTransaction AppResult.Failure(
                            childResult.httpStatusCode,
                            "Failed to retrieve replacement token."
                        )
                }

                if (childToken.userId != userUuid ||
                    !childToken.isActive()
                ) {
                    return@withSessionTransaction AppResult.Failure(
                        HttpStatusCode.Unauthorized,
                        "Replacement token is no longer active."
                    )
                }
            }

            val newTokenPairResult = createTokenPair(userUuid, email)

            val newTokenPair = when (newTokenPairResult) {
                is AppResult.Success -> newTokenPairResult.data

                is AppResult.Failure ->
                    return@withSessionTransaction AppResult.Failure(
                        newTokenPairResult.httpStatusCode,
                        "Failed to create new tokens. ${newTokenPairResult.message}"
                    )
            }

            val newDecodedToken = try {
                refreshVerifier().verify(newTokenPair.refresh)
            } catch (e: JWTVerificationException) {
                return@withSessionTransaction AppResult.Failure(
                    HttpStatusCode.Unauthorized,
                    "Failed to decode new refresh token."
                )
            }

            val newTokenId = UUID.fromString(newDecodedToken.id)

            if (isGraceReuse &&
                previousChildId != null &&
                previousChildId != newTokenId
            ) {
                val revokeResult = refreshTokenService.revokeById(
                    previousChildId,
                    newTokenId
                )

                if (revokeResult is AppResult.Failure) {
                    return@withSessionTransaction AppResult.Failure(
                        revokeResult.httpStatusCode,
                        "Failed to revoke previous replacement token."
                    )
                }
            }

            val now = Instant.now()

            val revokedToken = storedToken.copy(
                replacedBy = newTokenId,
                revokedAt = storedToken.revokedAt ?: now,
                updatedAt = now
            )

            when (val updateResult =
                refreshTokenService.update(revokedToken)
            ) {
                is AppResult.Success ->
                    AppResult.Success(newTokenPair)

                is AppResult.Failure ->
                    AppResult.Failure(
                        updateResult.httpStatusCode,
                        "Failed to revoke old refresh token."
                    )
            }
        }

        return when (result) {
            is AppResult.Failure -> result
            is AppResult.Success -> {
                val pair = result.data
                if (pair == null) {
                    AppResult.Failure(
                        HttpStatusCode.Unauthorized,
                        "Refresh token is no longer active."
                    )
                } else {
                    AppResult.Success(pair)
                }
            }
        }
    }

    override suspend fun validateEmail(email: String?): AppResult<Unit> {
        if (EmailValidator.getInstance().isValid(email)) {
            return AppResult.Success(Unit)
        } else {
            return AppResult.Failure(HttpStatusCode.BadRequest, "Invalid email address")
        }
    }

    override suspend fun validatePassword(
        p: String?, c: String?
    ): AppResult<Unit> {
        if (p != null && c != null) {
            if (p.length >= 8) {
                if (p.any(Char::isUpperCase)) {
                    if (p.any(Char::isLowerCase)) {
                        if (p.any(Char::isDigit)) {
                            if (p == c) {
                                return AppResult.Success(Unit)
                            } else {
                                return AppResult.Failure(
                                    HttpStatusCode.Unauthorized,
                                    "Passwords do not match."
                                )
                            }
                        } else {
                            return AppResult.Failure(
                                HttpStatusCode.Unauthorized,
                                "Password must contain at least one digit."
                            )
                        }
                    } else {
                        return AppResult.Failure(
                            HttpStatusCode.Unauthorized,
                            "Password must contain at least one lowercase letter."
                        )
                    }
                } else {
                    return AppResult.Failure(
                        HttpStatusCode.Unauthorized,
                        "Password must contain at least one uppercase letter."
                    )
                }
            } else {
                return AppResult.Failure(
                    HttpStatusCode.Unauthorized,
                    "Password must be at least 8 characters long."
                )
            }
        } else {
            return AppResult.Failure(HttpStatusCode.Unauthorized, "Password must not be null.")
        }
    }

    override suspend fun hashTextBCrypt(text: String?): AppResult<String> {
        if (text != null) {
            return try {
                val hash = BCrypt.withDefaults().hashToString(12, text.toCharArray())
                AppResult.Success(hash)
            } catch (e: Exception) {
                logger.error("Failed to hash text with BCrypt", e)
                AppResult.Failure(HttpStatusCode.InternalServerError, "Failed to hash text.")
            }
        } else {
            return AppResult.Failure(HttpStatusCode.InternalServerError, "Text must not be null.")
        }
    }

    override suspend fun verifyTextBCrypt(
        text: String?, hash: String?
    ): AppResult<Unit> {
        if (text != null && hash != null) {
            return try {
                val result = BCrypt.verifyer().verify(text.toCharArray(), hash)
                if (result.verified) {
                    AppResult.Success(Unit)
                } else {
                    AppResult.Failure(HttpStatusCode.Unauthorized, "Password verification failed.")
                }
            } catch (e: Exception) {
                logger.error("Failed to verify text with BCrypt", e)
                AppResult.Failure(HttpStatusCode.InternalServerError, "Failed to verify text.")
            }
        } else {
            return AppResult.Failure(
                HttpStatusCode.InternalServerError,
                "Text and hash must not be null."
            )
        }
    }

    override suspend fun hashTextSHA512(text: String?): AppResult<String> {
        if (text != null) {
            return try {
                val digest = MessageDigest.getInstance("SHA-512")
                val hashBytes = digest.digest(text.toByteArray())
                val hashString = hashBytes.joinToString("") { "%02x".format(it) }
                AppResult.Success(hashString)
            } catch (e: Exception) {
                logger.error("Failed to hash text with SHA-512", e)
                AppResult.Failure(HttpStatusCode.InternalServerError, "Failed to hash text.")
            }
        } else {
            return AppResult.Failure(HttpStatusCode.InternalServerError, "Text must not be null.")
        }
    }

    override suspend fun sendVerificationEmail(
        userId: UUID,
        email: String
    ): AppResult<Unit> {
        return try {
            when (
                val tokenResult =
                    generateEmailVerificationToken(userId, email)
            ) {
                is AppResult.Success -> {
                    val token = tokenResult.data
                    val verificationLink = buildVerificationLink(token)

                    sendEmail(
                        from = emailConfig.appEmail,
                        to = email,
                        subject = "Verify your email address",
                        body = buildVerificationEmailBody(verificationLink)
                    )
                }

                is AppResult.Failure -> {
                    AppResult.Failure(
                        tokenResult.httpStatusCode,
                        "Email verification failed."
                    )
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error(
                "Failed to send verification email. Exception type: {}",
                e.javaClass.simpleName
            )

            AppResult.Failure(
                HttpStatusCode.InternalServerError,
                "Failed to send verification email."
            )
        }
    }

    override suspend fun verifyEmail(token: String): AppResult<Unit> {
        return withResultTransaction {
            try {
                val now = Instant.now()
                val decodedToken = try {
                    emailVerificationVerifier().verify(token)
                } catch (e: JWTVerificationException) {
                    return@withResultTransaction AppResult.Failure(
                        HttpStatusCode.Unauthorized,
                        "Token verification failed."
                    )
                }
                if (decodedToken != null) {
                    if (decodedToken.getClaim("typ")
                            .asString() != TokenType.EMAIL_VERIFICATION.name
                    ) {
                        return@withResultTransaction AppResult.Failure(
                            HttpStatusCode.Unauthorized, "Invalid verification token."
                        )
                    }
                    val userId = UUID.fromString(decodedToken.subject)
                    val email = decodedToken.getClaim("email").asString()
                    val expiresAt = decodedToken.getClaim("exp").asInstant()
                    if (expiresAt != null && expiresAt >= now) {
                        if (userId != null && email != null) {
                            val userResult = userService.getById(userId)
                            when (userResult) {
                                is AppResult.Success -> {
                                    val user = userResult.data

                                    if (user.email == email) {
                                        if (!user.isEmailVerified) {
                                            val updatedUser = User(
                                                id = user.id,
                                                email = user.email,
                                                username = user.username,
                                                profileImageUrl = user.profileImageUrl,
                                                isEmailVerified = true,
                                                isOnboarded = user.isOnboarded,
                                                confirmOverEighteen = user.confirmOverEighteen,
                                                createdAt = user.createdAt,
                                                updatedAt = Instant.now()
                                            )
                                            val updateResult = userService.update(updatedUser)
                                            when (updateResult) {
                                                is AppResult.Success -> {
                                                    return@withResultTransaction AppResult.Success(
                                                        Unit
                                                    )
                                                }

                                                is AppResult.Failure -> {
                                                    return@withResultTransaction AppResult.Failure(
                                                        updateResult.httpStatusCode,
                                                        "Failed to update user verification status. ${updateResult.message}"
                                                    )
                                                }
                                            }

                                        } else {
                                            return@withResultTransaction AppResult.Failure(
                                                HttpStatusCode.Unauthorized,
                                                "Email already verified."
                                            )
                                        }

                                    } else {
                                        return@withResultTransaction AppResult.Failure(
                                            HttpStatusCode.Unauthorized, "Email does not match."
                                        )
                                    }
                                }

                                is AppResult.Failure -> {
                                    return@withResultTransaction AppResult.Failure(
                                        HttpStatusCode.NotFound,
                                        "User not found."
                                    )

                                }
                            }

                        } else {
                            return@withResultTransaction AppResult.Failure(
                                HttpStatusCode.Unauthorized, "Invalid verification token."
                            )
                        }
                    } else {
                        return@withResultTransaction AppResult.Failure(
                            HttpStatusCode.Unauthorized, "Email verification expired."
                        )
                    }

                } else {
                    return@withResultTransaction AppResult.Failure(
                        HttpStatusCode.NotFound, "Invalid or expired verification token."
                    )
                }

            } catch (e: Exception) {
                logger.error("Email verification failed", e)
                AppResult.Failure(HttpStatusCode.InternalServerError, "Email verification failed.")
            }
        }
    }

    override suspend fun resendVerificationEmail(email: String): AppResult<Unit> {
        var targetUserId: UUID? = null
        var targetEmail: String? = null
        val result = withResultTransaction {
            val userResult = userService.getByEmail(email)
            when (userResult) {
                is AppResult.Success -> {
                    val user = userResult.data

                    if (!user.isEmailVerified) {
                        targetUserId = user.id
                        targetEmail = user.email
                        AppResult.Success(Unit)
                    } else {
                        AppResult.Failure(
                            HttpStatusCode.BadRequest, "Email is already verified."
                        )
                    }
                }

                is AppResult.Failure -> {
                    AppResult.Failure(
                        userResult.httpStatusCode, "User not found. ${userResult.message}"
                    )
                }
            }
        }
        if (result is AppResult.Failure) return result
        val userId = targetUserId ?: return AppResult.Success(Unit)
        val address = targetEmail ?: return AppResult.Success(Unit)
        return sendVerificationEmail(userId, address)
    }

    override suspend fun generateEmailVerificationToken(
        userId: UUID,
        email: String
    ): AppResult<String> {
        return try {
            val now = Instant.now()
            val token =
                JWT.create().withIssuer(jwtConfig.iss).withAudience(jwtConfig.aud)
                    .withSubject(userId.toString())
                    .withIssuedAt(now).withExpiresAt(now.plus(jwtConfig.emailVerificationTtl))
                    .withJWTId(UUID.randomUUID().toString())
                    .withClaim("typ", TokenType.EMAIL_VERIFICATION.name)
                    .withClaim("email", email).sign(jwtConfig.emailVerificationAlg)

            AppResult.Success(token)
        } catch (e: Exception) {
            logger.error("Failed to generate email verification token", e)
            AppResult.Failure(
                HttpStatusCode.InternalServerError, "Failed to generate email verification token."
            )
        }
    }

    override suspend fun sendEmail(
        from: String,
        to: String,
        subject: String,
        body: String
    ): AppResult<Unit> {
        return try {
            val config = MailtrapConfig.Builder()
                .token(emailConfig.mailtrapApiToken)
                .sandbox(true)
                .inboxId(emailConfig.mailtrapInboxId)
                .build()

            val client: MailtrapClient =
                MailtrapClientFactory.createMailtrapClient(config)

            val mail = MailtrapMail.builder()
                .from(Address(from))
                .to(listOf(Address(to)))
                .subject(subject)
                .text(body)
                .build()

            val response = kotlinx.coroutines.withContext(Dispatchers.IO) {
                client.send(mail)
            }

            if (response?.isSuccess() == true) {
                logger.debug("Email accepted by Mailtrap")
                AppResult.Success(Unit)
            } else {
                logger.warn("Mailtrap did not accept the email")

                AppResult.Failure(
                    HttpStatusCode.BadGateway,
                    "Failed to send email."
                )
            }

        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error(
                "Email sending failed. Exception type: {}",
                e.javaClass.simpleName
            )

            AppResult.Failure(
                HttpStatusCode.BadGateway,
                "Failed to send email."
            )
        }
    }
    override suspend fun sendPasswordResetEmail(
        email: String
    ): AppResult<Unit> {
        val userResult = userService.getByEmail(email)

        return when (userResult) {
            is AppResult.Success -> {
                val user = userResult.data

                when (
                    val tokenResult =
                        generatePasswordResetToken(user.id, user.email)
                ) {
                    is AppResult.Success -> {
                        val resetLink =
                            "${emailConfig.verificationBaseUrl}/auth/reset-password?token=${tokenResult.data}"

                        sendEmail(
                            from = emailConfig.appEmail,
                            to = user.email,
                            subject = "Reset your password",
                            body = "Click here to reset your password: $resetLink"
                        )
                    }

                    is AppResult.Failure -> {
                        logger.warn("Password reset token generation failed")

                        AppResult.Failure(
                            tokenResult.httpStatusCode,
                            "Failed to prepare password reset email."
                        )
                    }
                }
            }

            is AppResult.Failure -> {
                AppResult.Success(Unit)
            }
        }
    }

    override suspend fun resetPassword(
        token: String,
        newPassword: String
    ): AppResult<Unit> {

        class ResetFailed(
            val failure: AppResult.Failure
        ) : RuntimeException()

        val invalidResetToken = AppResult.Failure(
            HttpStatusCode.Unauthorized,
            "Invalid or already used password reset token."
        )

        return try {
            withSessionTransaction {

                val decodedToken = try {
                    passwordResetVerifier().verify(token)
                } catch (e: JWTVerificationException) {
                    logger.debug(
                        "Password reset token verification failed", e
                    )

                    return@withSessionTransaction AppResult.Failure(
                        HttpStatusCode.Unauthorized,
                        "Failed to verify token."
                    )
                }

                if (decodedToken.getClaim("typ").asString() !=
                    TokenType.PASSWORD_RESET.name
                ) {
                    return@withSessionTransaction invalidResetToken
                }

                val subject = decodedToken.subject
                    ?: return@withSessionTransaction invalidResetToken

                val rawTokenId = decodedToken.id
                    ?: return@withSessionTransaction invalidResetToken

                val userId: UUID
                val tokenId: UUID

                try {
                    userId = UUID.fromString(subject)
                    tokenId = UUID.fromString(rawTokenId)
                } catch (_: IllegalArgumentException) {
                    return@withSessionTransaction invalidResetToken
                }

                val expiresAtUtc = decodedToken.expiresAt
                    ?.toInstant()
                    ?.atOffset(ZoneOffset.UTC)
                    ?: return@withSessionTransaction invalidResetToken

                val validation = validatePassword(
                    newPassword,
                    newPassword
                )

                if (validation is AppResult.Failure) {
                    return@withSessionTransaction validation
                }

                lockUserSession(userId)

                if (!expiresAtUtc.toInstant().isAfter(Instant.now())) {
                    return@withSessionTransaction invalidResetToken
                }

                val credential = when (
                    val result = authCredentialService.getByUserIdAndType(
                        userId,
                        AuthCredentialType.BASIC
                    )
                ) {
                    is AppResult.Success -> result.data

                    is AppResult.Failure ->
                        return@withSessionTransaction AppResult.Failure(
                            result.httpStatusCode,
                            "Credentials not found. ${result.message}"
                        )
                }

                val passwordHash = when (
                    val result = hashTextBCrypt(newPassword)
                ) {
                    is AppResult.Success -> result.data

                    is AppResult.Failure ->
                        return@withSessionTransaction AppResult.Failure(
                            result.httpStatusCode,
                            "Failed to hash password. ${result.message}"
                        )
                }

                val insertedRows = UsedPasswordResetTokenTable.insertIgnore {
                    it[UsedPasswordResetTokenTable.id] = tokenId
                    it[UsedPasswordResetTokenTable.expiresAt] = expiresAtUtc
                }.insertedCount

                if (insertedRows != 1) {
                    return@withSessionTransaction invalidResetToken
                }

                val updateResult = authCredentialService.update(
                    AuthCredential(
                        id = credential.id,
                        userId = userId,
                        type = credential.type,
                        passwordHash = passwordHash,
                        createdAt = credential.createdAt,
                        updatedAt = Instant.now()
                    )
                )

                if (updateResult is AppResult.Failure) {
                    throw ResetFailed(updateResult)
                }

                val revokeResult =
                    refreshTokenService.revokeAllByUserId(userId, null)

                if (revokeResult is AppResult.Failure) {
                    throw ResetFailed(revokeResult)
                }

                AppResult.Success(Unit)
            }

        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e

        } catch (e: ResetFailed) {
            e.failure

        } catch (e: Exception) {
            logger.error("Password reset failed", e)

            AppResult.Failure(
                HttpStatusCode.InternalServerError,
                "Reset failed."
            )
        }
    }

    private fun buildVerificationLink(token: String): String {
        return "${emailConfig.verificationBaseUrl}/auth/verify-email?token=$token"
    }

    private fun buildVerificationEmailBody(verificationLink: String): String {
        return """
            <!DOCTYPE html>
            <html>
            <head>
                <meta charset="UTF-8">
                <title>Verify Your Email - Calmed</title>
                <style>
                    body { font-family: Arial, sans-serif; line-height: 1.6; color: #333; max-width: 600px; margin: 0 auto; padding: 20px; }
                    .header { background-color: #4CAF50; color: white; padding: 20px; text-align: center; border-radius: 5px 5px 0 0; }
                    .content { padding: 30px; background-color: #f9f9f9; border-radius: 0 0 5px 5px; }
                    .button { display: inline-block; padding: 12px 24px; background-color: #4CAF50; color: white; text-decoration: none; border-radius: 5px; margin: 20px 0; }
                    .footer { margin-top: 30px; font-size: 12px; color: #666; text-align: center; }
                </style>
            </head>
            <body>
                <div class="header">
                    <h1>Welcome to Calmed!</h1>
                </div>
                <div class="content">
                    <h2>Verify Your Email Address</h2>
                    <p>Thank you for registering with Calmed. To complete your registration and start using our platform, please verify your email address by clicking the button below:</p>
                    
                    <div style="text-align: center;">
                        <a href="$verificationLink" class="button">Verify Email Address</a>
                    </div>
                    
                    <p>If the button doesn't work, you can also copy and paste this link into your browser:</p>
                    <p style="word-break: break-all; background-color: #eee; padding: 10px; border-radius: 3px;">
                        $verificationLink
                    </p>
                    
                    <p>This verification link will expire in <strong>24 hours</strong>.</p>
                    
                    <p>If you didn't create an account with Calmed, you can safely ignore this email.</p>
                    
                    <div class="footer">
                        <p>Best regards,<br>The Calmed Team</p>
                        <p>© ${
            Instant.now().atZone(java.time.ZoneId.systemDefault()).year
        } Calmed. All rights reserved.</p>
                    </div>
                </div>
            </body>
            </html>
        """.trimIndent()
    }

    private suspend fun verifyAppleIdentityToken(identityToken: String): AppResult<AppleClaims> {
        return try {
            val claims = appleIdTokenVerifier.verify(identityToken)

            if (claims.sub.isEmpty()) {
                AppResult.Failure(HttpStatusCode.Unauthorized, "Apple token missing sub")
            } else {
                AppResult.Success(claims)
            }
        } catch (e: Exception) {
            logger.warn("Apple identity token verification failed", e)
            AppResult.Failure(HttpStatusCode.Unauthorized, "Invalid Apple token.")
        }
    }

    private suspend fun verifyGoogleIdToken(idToken: String): AppResult<GoogleTokenInfo> {
        return try {
            val info: GoogleTokenInfo = googleHttp.get("https://oauth2.googleapis.com/tokeninfo") {
                url { parameters.append("id_token", idToken) }
            }.body()

            if (info.email.isNullOrBlank()) {
                return AppResult.Failure(HttpStatusCode.Unauthorized, "Google token missing email")
            }

            if (info.email_verified != "true") {
                return AppResult.Failure(HttpStatusCode.Unauthorized, "Google email not verified")
            }

            if (info.aud.isNullOrBlank()) {
                return AppResult.Failure(
                    HttpStatusCode.Unauthorized,
                    "Google token missing audience"
                )
            }

            val allowedAudiences = listOfNotNull(
                googleOAuthConfig.webClientId,
                googleOAuthConfig.iosClientId,
                googleOAuthConfig.androidClientId
            )

            if (!allowedAudiences.contains(info.aud)) {
                return AppResult.Failure(
                    HttpStatusCode.Unauthorized,
                    "Invalid Google token audience"
                )
            }

            AppResult.Success(info)
        } catch (e: Exception) {
            logger.warn("Google ID token verification failed", e)
            AppResult.Failure(HttpStatusCode.Unauthorized, "Invalid Google token.")
        }
    }

    private fun base64UrlDecode(s: String): ByteArray {
        val padded = when (s.length % 4) {
            2 -> "$s=="
            3 -> "$s="
            else -> s
        }
        return java.util.Base64.getUrlDecoder().decode(padded)
    }

}
