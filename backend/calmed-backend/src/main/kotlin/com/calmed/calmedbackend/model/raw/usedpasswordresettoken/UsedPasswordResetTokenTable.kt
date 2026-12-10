package com.calmed.calmedbackend.model.raw.usedpasswordresettoken

import org.jetbrains.exposed.v1.core.dao.id.java.UUIDTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

object UsedPasswordResetTokenTable : UUIDTable("used_password_reset_token", "jti") {
    val expiresAt = timestampWithTimeZone("expires_at")
}