package com.calmed.calmedbackend.database

import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

fun lockUserSession(userId: UUID) {
    val lockKey = "calmed:auth:session:$userId"

    val hash = MessageDigest
        .getInstance("SHA-256")
        .digest(lockKey.toByteArray(Charsets.UTF_8))

    val lockId = ByteBuffer.wrap(hash).getLong()

    TransactionManager.current().exec(
        "SELECT pg_advisory_xact_lock($lockId)"
    ) { resultSet ->
        resultSet.next()
    }
}