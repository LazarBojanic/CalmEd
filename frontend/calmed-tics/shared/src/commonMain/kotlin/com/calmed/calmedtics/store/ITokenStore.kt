package com.calmed.calmedtics.store

import com.calmed.calmedtics.model.dto.TokenDto
import kotlinx.coroutines.flow.StateFlow

interface ITokenStore {

	val token: StateFlow<TokenDto?>

	suspend fun getToken(): TokenDto?

	suspend fun setToken(tokenDto: TokenDto)

	suspend fun clear()

	suspend fun updateIfUnchanged(
		expected: TokenDto,
		replacement: TokenDto?
	): Boolean
}