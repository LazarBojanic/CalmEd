package com.calmed.calmedbackend.service.specification

import com.calmed.calmedbackend.model.dto.response.HomeDto
import java.time.ZoneId

interface IHomeService {

    suspend fun getHome(
        userId: String,
        year: Int? = null,
        month: Int? = null,
        requestedTimezone: ZoneId? = null
    ): HomeDto
}