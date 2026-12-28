package com.embow.tv.data.network

import com.embow.tv.data.models.*
import com.google.gson.Gson
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

class ApiClient(private val supabaseUrl: String, private val supabaseAnonKey: String) {

    private val functionsBaseUrl = "$supabaseUrl/functions/v1"

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val gson = Gson()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private fun buildUrl(functionName: String): String {
        return "$functionsBaseUrl/$functionName"
    }

    /**
     * Ask the server to mint a pairing code for this device
     * (pair-device). The code comes from the server — a locally
     * invented code can never match activate-device.
     */
    fun pairDevice(deviceId: String, deviceModel: String?, appVersion: String?): Result<PairDeviceResponse> {
        return try {
            val requestBody = PairDeviceRequest(
                device_id = deviceId,
                device_model = deviceModel,
                app_version = appVersion
            )
            val json = gson.toJson(requestBody)

            val request = Request.Builder()
                .url(buildUrl("pair-device"))
                .addHeader("apikey", supabaseAnonKey)
                .addHeader("Content-Type", "application/json")
                .post(json.toRequestBody(jsonMediaType))
                .build()

            val response = client.newCall(request).execute()
            val responseBody = response.body?.string()

            if (response.isSuccessful && responseBody != null) {
                val pairResponse = gson.fromJson(responseBody, PairDeviceResponse::class.java)
                if (pairResponse?.pairing_code != null) {
                    Result.success(pairResponse)
                } else {
                    Result.failure(Exception("pair-device returned no pairing_code"))
                }
            } else {
                Result.failure(Exception("Failed to pair device: ${response.code} - $responseBody"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun claimDeviceToken(deviceId: String, pairingCode: String): Result<ClaimTokenResponse> {
        return try {
            val requestBody = ClaimTokenRequest(deviceId, pairingCode)
            val json = gson.toJson(requestBody)

            val request = Request.Builder()
                .url(buildUrl("claim-device-token"))
                .addHeader("apikey", supabaseAnonKey)
                .addHeader("Content-Type", "application/json")
                .post(json.toRequestBody(jsonMediaType))
                .build()

            val response = client.newCall(request).execute()
            val responseBody = response.body?.string()

            if (response.isSuccessful && responseBody != null) {
                val claimResponse = gson.fromJson(responseBody, ClaimTokenResponse::class.java)
                if (claimResponse?.device_token != null) {
                    Result.success(claimResponse)
                } else {
                    // HTTP 200 with { status: "PENDING" } and no token:
                    // the venue has not confirmed yet. That is not a
                    // successful claim and no token may be stored.
                    Result.failure(IllegalStateException("Pairing not yet activated (PENDING)"))
                }
            } else {
                Result.failure(Exception("Failed to claim token: ${response.code} - $responseBody"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * F2d · Terminate this device's pending pairing session
     * (cancel-pairing). Possession of device_id + the code shown
     * on this screen is the credential, exactly like
     * claim-device-token. After this call the code is dead:
     * the session is EXPIRED and any raw token is wiped.
     */
    fun cancelPairing(deviceId: String, pairingCode: String): Result<CancelPairingResponse> {
        return try {
            val requestBody = CancelPairingRequest(deviceId, pairingCode)
            val json = gson.toJson(requestBody)

            val request = Request.Builder()
                .url(buildUrl("cancel-pairing"))
                .addHeader("apikey", supabaseAnonKey)
                .addHeader("Content-Type", "application/json")
                .post(json.toRequestBody(jsonMediaType))
                .build()

            val response = client.newCall(request).execute()
            val responseBody = response.body?.string()

            if (response.isSuccessful && responseBody != null) {
                val cancelResponse = gson.fromJson(responseBody, CancelPairingResponse::class.java)
                Result.success(cancelResponse)
            } else {
                Result.failure(Exception("Failed to cancel pairing: ${response.code} - $responseBody"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun deviceAuth(deviceToken: String): Result<DeviceAuthResponse> {
        return try {
            val request = Request.Builder()
                .url(buildUrl("device-auth"))
                .addHeader("apikey", supabaseAnonKey)
                .addHeader("Authorization", "Bearer $deviceToken")
                .addHeader("Content-Type", "application/json")
                .get()
                .build()

            val response = client.newCall(request).execute()
            val responseBody = response.body?.string()

            if (response.isSuccessful && responseBody != null) {
                val authResponse = gson.fromJson(responseBody, DeviceAuthResponse::class.java)
                Result.success(authResponse)
            } else {
                Result.failure(Exception("Device auth failed: ${response.code} - $responseBody"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun getDevicePlaylist(deviceToken: String): Result<PlaylistResponse> {
        return try {
            val request = Request.Builder()
                .url(buildUrl("get-device-playlist"))
                .addHeader("apikey", supabaseAnonKey)
                .addHeader("Authorization", "Bearer $deviceToken")
                .addHeader("Content-Type", "application/json")
                .get()
                .build()

            val response = client.newCall(request).execute()
            val responseBody = response.body?.string()

            if (response.isSuccessful && responseBody != null) {
                val playlist = gson.fromJson(responseBody, PlaylistResponse::class.java)
                Result.success(playlist)
            } else {
                Result.failure(Exception("Failed to get playlist: ${response.code} - $responseBody"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun sendHeartbeat(
        deviceToken: String,
        deviceId: String,
        status: String,
        nowPlaying: String?,
        positionMs: Long?,
        telemetry: HeartbeatTelemetry?,
        integrity: DeviceIntegrity?
    ): Result<HeartbeatResponse> {
        return try {
            val requestBody = HeartbeatRequest(deviceId, status, nowPlaying, positionMs, telemetry, integrity)
            val json = gson.toJson(requestBody)

            val request = Request.Builder()
                .url(buildUrl("tv-heartbeat"))
                .addHeader("apikey", supabaseAnonKey)
                .addHeader("Authorization", "Bearer $deviceToken")
                .addHeader("Content-Type", "application/json")
                .post(json.toRequestBody(jsonMediaType))
                .build()

            val response = client.newCall(request).execute()
            val responseBody = response.body?.string()

            if (response.isSuccessful && responseBody != null) {
                val heartbeatResponse = gson.fromJson(responseBody, HeartbeatResponse::class.java)
                Result.success(heartbeatResponse)
            } else {
                Result.failure(Exception("Heartbeat failed: ${response.code} - $responseBody"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
