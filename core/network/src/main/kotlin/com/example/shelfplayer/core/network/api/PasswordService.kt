package com.example.shelfplayer.core.network.api

import kotlinx.serialization.Serializable
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.PATCH
import retrofit2.http.Path

internal interface PasswordService {
    @PATCH("api/users/{userId}")
    suspend fun setUserPassword(
        @Header(AUTHORIZATION) bearer: String,
        @Path("userId") userId: String,
        @Body request: SetUserPasswordDto,
    ): Response<SetPasswordResponseDto>

    @PATCH("api/me/password")
    suspend fun changeOwnPassword(
        @Header(AUTHORIZATION) bearer: String,
        @Header("x-refresh-token") refreshToken: String?,
        @Body request: ChangeOwnPasswordDto,
    ): Response<ResponseBody>
}

@Serializable
internal class SetUserPasswordDto(val password: String)

@Serializable
internal class SetPasswordResponseDto(val success: Boolean = false)

@Serializable
internal class ChangeOwnPasswordDto(val password: String, val newPassword: String)

@Serializable
internal class ChangePasswordResponseDto(val success: Boolean = false, val user: PasswordSessionDto? = null)

@Serializable
internal class PasswordSessionDto(val accessToken: String? = null, val refreshToken: String? = null)
