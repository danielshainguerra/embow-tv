package com.embow.tv.data.repository

import android.os.Build
import com.embow.tv.BuildConfig
import com.embow.tv.data.models.DeviceIntegrity
import com.embow.tv.data.models.HeartbeatResponse
import com.embow.tv.data.models.HeartbeatTelemetry
import com.embow.tv.data.models.PlaylistResponse
import com.embow.tv.data.network.ApiClient
import com.embow.tv.data.storage.SecureStorage

class EmbowRepository(
    private val apiClient: ApiClient,
    private val secureStorage: SecureStorage
) {

    fun getDeviceId(): String = secureStorage.getDeviceId()

    fun isDeviceActivated(): Boolean = secureStorage.isDeviceActivated()

    fun getDeviceToken(): String? = secureStorage.getDeviceToken()

    /**
     * F2 · The pairing code is minted by the server (pair-device).
     * Returns the code to display; polling then happens through
     * claimDeviceToken with this exact code.
     */
    suspend fun pairDevice(): Result<String> {
        return try {
            val result = apiClient.pairDevice(
                deviceId = getDeviceId(),
                deviceModel = Build.MODEL,
                appVersion = BuildConfig.VERSION_NAME
            )
            result.fold(
                onSuccess = { response -> Result.success(response.pairing_code) },
                onFailure = { exception -> Result.failure(exception) }
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun claimDeviceToken(pairingCode: String): Result<String> {
        val deviceId = getDeviceId()
        return try {
            val result = apiClient.claimDeviceToken(deviceId, pairingCode)
            result.fold(
                onSuccess = { response ->
                    // The token is stored ONLY when the server actually
                    // issued one. A PENDING answer carries no token and
                    // never reaches this branch (ApiClient fails it).
                    val token = response.device_token
                    if (token != null) {
                        secureStorage.setDeviceToken(token)
                        Result.success(token)
                    } else {
                        Result.failure(IllegalStateException("Pairing not yet activated (PENDING)"))
                    }
                },
                onFailure = { exception ->
                    Result.failure(exception)
                }
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * F2d · Cancel the current pairing attempt server-side. The
     * pairing screen closes immediately regardless of the outcome
     * (a screen without connection cannot wait on the server);
     * when the call lands, the session is EXPIRED in the act and
     * the code can never be reused. If it cannot land, the
     * session still dies on its own 10-minute TTL.
     */
    suspend fun cancelPairing(pairingCode: String): Result<Unit> {
        return try {
            val result = apiClient.cancelPairing(getDeviceId(), pairingCode)
            result.fold(
                onSuccess = { Result.success(Unit) },
                onFailure = { exception -> Result.failure(exception) }
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun validateDeviceToken(): Result<Boolean> {
        val token = getDeviceToken() ?: return Result.failure(Exception("No device token"))
        return try {
            val result = apiClient.deviceAuth(token)
            result.fold(
                onSuccess = { response ->
                    // device-auth has no "authenticated" field: HTTP 200
                    // with a device_id for OUR device is the proof.
                    if (response.device_id != null) {
                        Result.success(true)
                    } else {
                        clearActivation()
                        Result.success(false)
                    }
                },
                onFailure = { exception ->
                    clearActivation()
                    Result.failure(exception)
                }
            )
        } catch (e: Exception) {
            clearActivation()
            Result.failure(e)
        }
    }

    suspend fun getPlaylist(): Result<PlaylistResponse> {
        val token = getDeviceToken() ?: return Result.failure(Exception("No device token"))
        return try {
            apiClient.getDevicePlaylist(token)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun sendHeartbeat(
        status: String,
        nowPlaying: String?,
        positionMs: Long?,
        telemetry: HeartbeatTelemetry?,
        integrity: DeviceIntegrity?
    ): Result<HeartbeatResponse> {
        val token = getDeviceToken() ?: return Result.failure(Exception("No device token"))
        val deviceId = getDeviceId()
        return try {
            apiClient.sendHeartbeat(token, deviceId, status, nowPlaying, positionMs, telemetry, integrity)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun clearActivation() {
        secureStorage.clearDeviceToken()
    }
}
