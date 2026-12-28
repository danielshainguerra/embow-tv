package com.embow.tv.data.models

data class ClaimTokenRequest(
    val device_id: String,
    val pairing_code: String
)

// claim-device-token answers { status: "PENDING" } with HTTP 200 while
// the venue has not activated the device yet, and only includes a real
// device_token once the session is ACTIVATED. device_token is
// therefore nullable: a null token means "not yet", never success.
// F2d: the response also carries the screen's certification_status
// (activate-device already ran server certification by then).
data class ClaimTokenResponse(
    val status: String?,
    val device_token: String?,
    val certification_status: String? = null
)

// F2d · cancel-pairing: the pairing screen's «Cerrar» terminates the
// pending session server-side (status -> EXPIRED, raw token wiped),
// so the code shown can never be activated or claimed afterwards.
data class CancelPairingRequest(
    val device_id: String,
    val pairing_code: String
)

data class CancelPairingResponse(
    val ok: Boolean?,
    val status: String?
)

data class PairDeviceRequest(
    val device_id: String,
    val platform: String = "ANDROID_TV",
    val device_model: String?,
    val app_version: String?
)

// The pairing code is minted by the server (pair-device). The TV must
// never invent one locally: activate-device can only match a code the
// server issued.
data class PairDeviceResponse(
    val pairing_code: String,
    val expires_at: String?
)

data class DeviceAuthRequest(
    val device_token: String
)

// device-auth returns the device record on success (HTTP 200) and an
// error body otherwise. There is no "authenticated" field in the
// response — a successful call with a device_id IS the authentication.
data class DeviceAuthResponse(
    val device_id: String?,
    val venue_id: String?,
    val status: String?,
    // F2d · the screen's certification state, as of this auth
    val certification_status: String? = null
)

data class PlaylistResponse(
    val videos: List<Video>,
    // F2d · "PENDING" with an empty list means the certification
    // gate is closed (NOT an empty schedule): the player shows
    // «ESPERANDO CERTIFICACIÓN» and keeps polling.
    val certification_status: String? = null
)

data class Video(
    val id: String,
    val title: String,
    val url: String,
    val thumbnail: String?,
    val duration: Int?,
    val campaign_id: String?
)

data class HeartbeatTelemetry(
    val is_foreground: Boolean,
    val player_state: String,
    val volume_percent: Int?,
    val user_agent: String
)

// F2b attestation intake. The app is sideloaded, so Play Integrity
// licensing/recognition verdicts cannot pass for it; the server
// policy binds EMBOW's own signing certificate instead (see
// docs/f2-tv-circuit-integrity.md in the web repo). play_integrity_token
// is only sent when a token was actually obtained.
data class DeviceIntegrity(
    val signing_cert_sha256: String?,
    val play_integrity_token: String?
)

data class HeartbeatRequest(
    val device_id: String,
    val status: String,
    val now_playing: String?,
    val position_ms: Long?,
    val telemetry: HeartbeatTelemetry?,
    val integrity: DeviceIntegrity?
)

data class ClaimInfo(
    val token: String,
    val claim_url: String,
    val expires_at: String
)

data class DailyActivation(
    val status: String,
    val date: String?,
    val code: String?
)

data class HeartbeatResponse(
    val success: Boolean,
    val commands: List<Command>?,
    val play_id: String?,
    val claim: ClaimInfo?,
    val daily_activation: DailyActivation?,
    // F2d · echoed on every heartbeat by process_tv_heartbeat
    val certification_status: String? = null
)

data class Command(
    val type: String,
    val payload: Map<String, Any>?
)
