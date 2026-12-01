package io.github.justoplane.dailyjournal.drive

import android.accounts.Account
import android.content.Context
import android.util.Log
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import io.github.justoplane.dailyjournal.data.BlockedReason
import io.github.justoplane.dailyjournal.data.Settings
import io.github.justoplane.dailyjournal.pipeline.BlockedException
import io.github.justoplane.dailyjournal.pipeline.TransientException
import kotlinx.coroutines.tasks.await

/**
 * Drive access tokens via Google Identity Services' AuthorizationClient. Once the owner has
 * consented, [accessToken] returns a fresh token silently; if Google needs the owner again,
 * the pipeline pauses with an owner-fixable error.
 */
class GoogleAuth(private val context: Context, private val settings: Settings) {
    private val client get() = Identity.getAuthorizationClient(context)

    fun request(email: String?): AuthorizationRequest =
        AuthorizationRequest.builder()
            .setRequestedScopes(SCOPES)
            .apply { if (email != null) setAccount(Account(email, "com.google")) }
            .build()

    /** Interactive start (settings screen). The caller launches the resolution if any. */
    suspend fun authorize(email: String? = null): AuthorizationResult = client.authorize(request(email)).await()

    fun resultFromIntent(data: android.content.Intent?): AuthorizationResult =
        client.getAuthorizationResultFromIntent(data)

    suspend fun accessToken(): String {
        val email = settings.current().accountEmail
            ?: throw BlockedException(BlockedReason.GOOGLE_NOT_CONNECTED)
        val result = try {
            client.authorize(request(email)).await()
        } catch (e: ApiException) {
            Log.w(TAG, "authorize failed: ${e.statusCode}", e)
            if (e.statusCode == CommonStatusCodes.NETWORK_ERROR || e.statusCode == CommonStatusCodes.TIMEOUT) {
                throw TransientException("Google authorization: network error", e)
            }
            throw BlockedException(
                BlockedReason.GOOGLE_NEEDS_CONSENT,
                "Google authorization failed (${CommonStatusCodes.getStatusCodeString(e.statusCode)}). Open settings and tap Connect.",
            )
        }
        if (result.hasResolution()) throw BlockedException(BlockedReason.GOOGLE_NEEDS_CONSENT)
        return result.accessToken ?: throw TransientException("Google returned no access token")
    }

    /** Drops a token Drive rejected so the next [accessToken] fetches a new one. */
    suspend fun clearToken(token: String) {
        runCatching { client.clearToken(ClearTokenRequest.builder().setToken(token).build()).await() }
    }

    suspend fun revoke(email: String) {
        runCatching {
            client.revokeAccess(
                RevokeAccessRequest.builder().setAccount(Account(email, "com.google")).setScopes(SCOPES).build()
            ).await()
        }.onFailure { Log.w(TAG, "revoke failed", it) }
    }

    companion object {
        private const val TAG = "GoogleAuth"

        /**
         * Full Drive scope, needed to browse and pick an existing folder. If Google ever
         * refuses it, switch to DriveScopes.DRIVE_FILE and have the picker create a folder.
         */
        const val DRIVE_SCOPE = "https://www.googleapis.com/auth/drive"
        val SCOPES = listOf(Scope(DRIVE_SCOPE))
    }
}
