package com.embow.tv.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.embow.tv.BuildConfig
import com.embow.tv.R
import com.embow.tv.data.models.Command
import com.embow.tv.data.models.DeviceIntegrity
import com.embow.tv.data.models.HeartbeatTelemetry
import com.embow.tv.data.network.ApiClient
import com.embow.tv.data.repository.EmbowRepository
import com.embow.tv.data.storage.SecureStorage
import com.embow.tv.player.PlayerState
import com.embow.tv.util.DeviceIntegrity as DeviceIntegrityUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * F2/F2b · Heartbeat loop.
 *
 * Every 20 s the service reports REAL player state (via PlayerState,
 * written by MainActivity) plus integrity evidence:
 *  - telemetry: foreground/focus, player state, volume — the server
 *    rejects plays whose app left the foreground mid-play
 *  - integrity: the SHA-256 of EMBOW's signing certificate, pinned
 *    server-side (the app is sideloaded, so Play Integrity licensing
 *    verdicts cannot pass; see util/DeviceIntegrity.kt)
 *
 * The response carries server commands (executed through the
 * handler MainActivity registered in PlayerState), the rotating
 * witness claim for the QR overlay, and today's activation code —
 * the last two are published into PlayerState for the UI.
 *
 * Previously this service tried to reach MainActivity through
 * ActivityManager.appTasks, always got null, and therefore reported
 * idle forever and never executed a single command.
 */
class HeartbeatService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var repository: EmbowRepository
    private val handler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null

    private val heartbeatRunnable = object : Runnable {
        override fun run() {
            sendHeartbeat()
            handler.postDelayed(this, HEARTBEAT_INTERVAL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()

        val secureStorage = SecureStorage(this)
        val apiClient = ApiClient(
            supabaseUrl = BuildConfig.SUPABASE_URL,
            supabaseAnonKey = BuildConfig.SUPABASE_ANON_KEY
        )
        repository = EmbowRepository(apiClient, secureStorage)

        createNotificationChannel()
        startForeground(NOTIFICATION_ID, createNotification())

        acquireWakeLock()
        handler.post(heartbeatRunnable)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun sendHeartbeat() {
        serviceScope.launch {
            try {
                val playing = PlayerState.isPlaying
                val videoId = PlayerState.currentVideoId
                val status = if (playing) "playing" else "idle"

                val telemetry = HeartbeatTelemetry(
                    is_foreground = PlayerState.isForeground,
                    player_state = when {
                        playing -> "playing"
                        videoId != null -> "paused"
                        else -> "idle"
                    },
                    volume_percent = PlayerState.volumePercent,
                    user_agent = "EMBOW-TV/${BuildConfig.VERSION_NAME} Android ${Build.VERSION.RELEASE} (${Build.MODEL ?: "TV"})"
                )

                val integrity = DeviceIntegrity(
                    signing_cert_sha256 = DeviceIntegrityUtil.signingCertSha256(this@HeartbeatService),
                    play_integrity_token = null
                )

                val result = repository.sendHeartbeat(
                    status = status,
                    nowPlaying = videoId,
                    positionMs = PlayerState.positionMs,
                    telemetry = telemetry,
                    integrity = integrity
                )
                result.fold(
                    onSuccess = { response ->
                        var displayChanged = false
                        if (PlayerState.claim != response.claim) {
                            PlayerState.claim = response.claim
                            displayChanged = true
                        }
                        if (PlayerState.dailyActivation != response.daily_activation) {
                            PlayerState.dailyActivation = response.daily_activation
                            displayChanged = true
                        }
                        if (displayChanged) {
                            handler.post { PlayerState.onDisplayUpdate?.invoke() }
                        }
                        handleCommands(response.commands ?: emptyList())
                    },
                    onFailure = {
                    }
                )
            } catch (e: Exception) {
            }
        }
    }

    private fun handleCommands(commands: List<Command>) {
        for (command in commands) {
            if (command.type == "REBOOT") {
                handler.post { restartApp() }
                continue
            }
            val handlerFn = PlayerState.commandHandler ?: continue
            handler.post { handlerFn(command) }
        }
    }

    private fun restartApp() {
        val intent = packageManager.getLaunchIntentForPackage(packageName)
        intent?.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    private fun acquireWakeLock() {
        val powerManager = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "EmbowTV::HeartbeatWakeLock"
        ).apply {
            acquire(10 * 60 * 1000L)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Embow TV Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps Embow TV connected"
            }
            val notificationManager = getSystemService(NotificationManager::class.java)
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun createNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Embow TV")
            .setContentText("Connected")
            .setSmallIcon(R.drawable.ic_notification)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(heartbeatRunnable)
        wakeLock?.release()
        serviceScope.cancel()
    }

    companion object {
        private const val CHANNEL_ID = "embow_tv_service_channel"
        private const val NOTIFICATION_ID = 1
        private const val HEARTBEAT_INTERVAL_MS = 20000L
    }
}
