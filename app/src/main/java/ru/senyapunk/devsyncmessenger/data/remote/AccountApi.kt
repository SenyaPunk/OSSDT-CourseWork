// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.data.remote

import java.io.IOException
import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.http.*
import ru.senyapunk.devsyncmessenger.domain.*

data class UserDto(
    val id: String?,
    val name: String?,
    val email: String?,
    val handle: String?,
    val status: String?,
    val verified: Boolean?,
    val avatar: AvatarDto? = null,
) {
    fun domain(): AccountUser {
        if (listOf(id, name, email, handle, status).any { it.isNullOrBlank() } || verified == null)
            throw IOException("Invalid account")
        return AccountUser(id!!, name!!, email!!, handle!!, status!!, verified, avatar?.domain())
    }
}

data class TeamDto(
    val id: String?,
    val name: String?,
    val role: String?,
    val members: Int?,
    val githubRepository: GitHubRepositoryDto? = null,
) {
    fun domain(): TeamWorkspace {
        if (
            id.isNullOrBlank() ||
                name.isNullOrBlank() ||
                role !in listOf("admin", "lead", "developer") ||
                members == null ||
                members < 1
        )
            throw IOException("Invalid workspace")
        return TeamWorkspace(id, name, role!!, members, githubRepository?.domain())
    }
}

data class IdentityDto(
    val token: String?,
    val user: UserDto?,
    val workspaces: List<TeamDto>?,
    val workspaceId: String? = null,
)

data class WorkspaceChangeDto(val workspaces: List<TeamDto>?, val workspaceId: String?)

data class RegisterBody(val name: String, val email: String, val password: String)

data class LoginBody(val email: String, val password: String)

data class ProfileBody(val name: String, val handle: String, val status: String)

data class CodeBody(val code: String)

data class ResetBody(val code: String, val password: String)

data class EmailBody(val email: String)

data class NameBody(val name: String)

data class RoleBody(val role: String)

data class MemberDto(
    val id: String?,
    val name: String?,
    val handle: String?,
    val role: String?,
    val avatar: AvatarDto? = null,
) {
    fun domain(): WorkspaceMember {
        if (
            id.isNullOrBlank() ||
                name.isNullOrBlank() ||
                handle.isNullOrBlank() ||
                role !in listOf("admin", "lead", "developer")
        )
            throw IOException("Invalid member")
        return WorkspaceMember(id, name, handle, role!!, avatar?.domain())
    }
}

interface AccountApi {
    @POST("auth/register") suspend fun register(@Body body: RegisterBody): IdentityDto

    @POST("auth/login") suspend fun login(@Body body: LoginBody): IdentityDto

    @POST("auth/github/start") suspend fun startGitHub(): GitHubChallengeDto

    @POST("auth/github/poll")
    suspend fun pollGitHub(@Body body: GitHubFlowBody): GitHubAuthorizationDto

    @POST("auth/github/repositories")
    suspend fun gitHubRepositories(@Body body: GitHubFlowBody): List<GitHubRepositoryDto>

    @POST("auth/github/complete")
    suspend fun completeGitHub(@Body body: GitHubCompleteBody): IdentityDto

    @GET("auth/me") suspend fun me(): IdentityDto

    @POST("auth/logout") suspend fun logout(): StatusResponse

    @POST("auth/logout-all") suspend fun logoutAll(): StatusResponse

    @PATCH("auth/profile") suspend fun profile(@Body body: ProfileBody): UserDto

    @PUT("auth/profile/avatar") suspend fun putAvatar(@Body jpeg: RequestBody): UserDto

    @DELETE("auth/profile/avatar") suspend fun removeAvatar(): UserDto

    @Streaming
    @GET("members/{id}/avatar")
    suspend fun avatar(@Path("id") id: String, @Query("v") revision: String): ResponseBody

    @GET("auth/sessions") suspend fun sessions(): List<DeviceSession>

    @DELETE("auth/sessions/{id}") suspend fun revoke(@Path("id") id: String): StatusResponse

    @POST("auth/verify") suspend fun requestVerification(): StatusResponse

    @POST("auth/verify/confirm") suspend fun verify(@Body body: CodeBody): StatusResponse

    @POST("auth/reset") suspend fun requestReset(@Body body: EmailBody): StatusResponse

    @POST("auth/reset/confirm") suspend fun reset(@Body body: ResetBody): StatusResponse

    @GET("members") suspend fun members(): List<MemberDto>

    @PATCH("members/{id}/role")
    suspend fun role(@Path("id") id: String, @Body body: RoleBody): List<MemberDto>

    @POST("workspaces/invites") suspend fun invite(): InviteCode

    @POST("workspaces/join") suspend fun join(@Body body: CodeBody): WorkspaceChangeDto

    @POST("workspaces") suspend fun createWorkspace(@Body body: NameBody): WorkspaceChangeDto
}
