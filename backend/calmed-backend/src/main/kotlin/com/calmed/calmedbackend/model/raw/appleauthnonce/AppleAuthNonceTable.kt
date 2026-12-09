package com.calmed.calmedbackend.model.raw.appleauthnonce

import org.jetbrains.exposed.v1.core.dao.id.java.UUIDTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

object AppleAuthNonceTable : UUIDTable("apple_auth_nonce") {

    val nonceHash = varchar("nonce_hash", 64).uniqueIndex()

    val createdAt = timestampWithTimeZone("created_at")

    val expiresAt = timestampWithTimeZone("expires_at")

    val consumedAt = timestampWithTimeZone("consumed_at").nullable()
}