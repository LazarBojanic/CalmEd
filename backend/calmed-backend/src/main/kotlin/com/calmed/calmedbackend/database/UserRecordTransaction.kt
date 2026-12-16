package com.calmed.calmedbackend.database

import com.calmed.calmedbackend.model.AppResult
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

private fun lockUserRecords(userId: UUID) {
    val lockKey = "calmed:user-records:$userId"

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

suspend fun <T> withUserRecordTransaction(
    userId: UUID,
    block: suspend () -> AppResult<T>
): AppResult<T> {
    val lockedBlock: suspend () -> AppResult<T> = {
        lockUserRecords(userId)
        block()
    }

    return if (TransactionManager.currentOrNull() == null) {
        withSessionTransaction(lockedBlock)
    } else {
        withResultTransaction(lockedBlock)
    }
}