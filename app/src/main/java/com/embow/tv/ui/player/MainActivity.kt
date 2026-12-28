package com.embow.tv.ui.player

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.embow.tv.BuildConfig
import com.embow.tv.data.models.Video
import com.embow.tv.data.network.ApiClient
import com.embow.tv.data.repository.EmbowRepository
import com.embow.tv.data.storage.SecureStorage
import com.embow.tv.databinding.ActivityMainBinding
import com.embow.tv.player.PlayerState
import com.embow.tv.service.HeartbeatService
import com.embow.tv.ui.pairing.PairingActivity
import com.embow.tv.util.QRCodeGenerator
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * F2/F2b · Player activity.
 *
 * Publishes live playback state into PlayerState (read by
 * HeartbeatService): current video, position, playing, window focus
 * (foreground) and volume. The foreground signal is part of the
 * integrity evidence — the server rejects plays whose app left the
 * foreground while claiming to play.
 *
 * Also renders the two server-driven overlays:
 *  - the rotating witness claim QR (claim_url from tv-heartbeat)
 *  - the morning activation banner (today's code while PENDING)
 * and executes server commands delivered through PlayerState.
 *
 * F2d · There are NO local playback controls (the layout's
 * PlayerView has use_controller=false): this screen is a managed
 * node and the server governs playback. What remains is not user
 * control: the Android lifecycle (pause when the window is gone)
 * and server commands (PAUSE/RESUME/REFRESH). The only deliberate
 * on-screen action is «Cerrar» — a clean exit that stops playback
 * and the heartbeat service; presence then expires by the
 * server's 60 s rule (the button declares nothing).
 *
 * F2d · While the server has not certified this screen's alta,
 * the playlist comes back empty with certification_status
 * PENDING: the screen shows «ESPERANDO CERTIFICACIÓN» and keeps
 * polling — the moment certification lands, the next poll brings
 * the real playlist and playback fires by itself.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var repository: EmbowRepository
    private var player: ExoPlayer? = null
    private var currentVideos: List<Video> = emptyList()
    private var currentVideoIndex = 0

    private val stateHandler = Handler(Looper.getMainLooper())
    private val stateUpdater = object : Runnable {
        override fun run() {
            publishPlayerState()
            stateHandler.postDelayed(this, STATE_UPDATE_MS)
        }
    }

    // F2d · While waiting for certification, re-poll the playlist:
    // certification is a server act and the player must fire by
    // itself on the first poll that brings content.
    private val certRetry = object : Runnable {
        override fun run() {
            loadPlaylist()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val secureStorage = SecureStorage(this)
        val apiClient = ApiClient(
            supabaseUrl = BuildConfig.SUPABASE_URL,
            supabaseAnonKey = BuildConfig.SUPABASE_ANON_KEY
        )
        repository = EmbowRepository(apiClient, secureStorage)

        if (!repository.isDeviceActivated()) {
            navigateToPairing()
            return
        }

        binding.btnClosePlayer.setOnClickListener { closePlayer() }

        registerPlayerStateBridge()
        validateTokenAndStart()
    }

    /**
     * F2d · «Cerrar»: the deliberate exit. Stops playback and —
     * through onDestroy — the heartbeat service and the shared
     * state. No goodbye is sent: presence expires by the server's
     * canonical 60 s rule, exactly as with a power cut.
     */
    private fun closePlayer() {
        stateHandler.removeCallbacks(certRetry)
        player?.stop()
        finish()
    }

    private fun registerPlayerStateBridge() {
        PlayerState.commandHandler = { command ->
            when (command.type) {
                "REFRESH" -> refreshPlaylist()
                "PAUSE" -> pausePlayback()
                "RESUME" -> resumePlayback()
                // REBOOT is handled by HeartbeatService itself.
            }
        }
        PlayerState.onDisplayUpdate = { refreshOverlays() }
        PlayerState.isForeground = hasWindowFocus()
        stateHandler.post(stateUpdater)
    }

    private fun publishPlayerState() {
        PlayerState.isPlaying = player?.isPlaying ?: false
        PlayerState.positionMs = player?.currentPosition ?: 0L
        PlayerState.currentVideoId = getCurrentVideoId()
        val audio = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (audio != null) {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (max > 0) {
                PlayerState.volumePercent =
                    (audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100) / max
            }
        }
    }

    private fun refreshOverlays() {
        // Witness claim QR: visible only while the claim is unexpired.
        val claim = PlayerState.claim
        val claimValid = claim != null && try {
            Instant.parse(claim.expires_at).isAfter(Instant.now())
        } catch (e: Exception) {
            false
        }
        if (claimValid && claim != null) {
            binding.ivClaimQr.setImageBitmap(QRCodeGenerator.generateQRCode(claim.claim_url, 400))
            binding.claimQrContainer.visibility = View.VISIBLE
        } else {
            binding.claimQrContainer.visibility = View.GONE
        }

        // Morning activation banner: only while today's event is
        // PENDING and the server handed us the code to show.
        val activation = PlayerState.dailyActivation
        if (activation != null && activation.status == "PENDING" && !activation.code.isNullOrBlank()) {
            binding.tvDailyActivation.text =
                "Código de activación de hoy: ${activation.code} — confírmalo en tu panel EMBOW"
            binding.tvDailyActivation.visibility = View.VISIBLE
        } else {
            binding.tvDailyActivation.visibility = View.GONE
        }
    }

    private fun validateTokenAndStart() {
        lifecycleScope.launch {
            val result = repository.validateDeviceToken()
            result.fold(
                onSuccess = { isValid ->
                    if (isValid) {
                        initializePlayer()
                        loadPlaylist()
                        startHeartbeatService()
                    } else {
                        navigateToPairing()
                    }
                },
                onFailure = {
                    Toast.makeText(
                        this@MainActivity,
                        "Token validation failed, returning to pairing",
                        Toast.LENGTH_SHORT
                    ).show()
                    navigateToPairing()
                }
            )
        }
    }

    private fun navigateToPairing() {
        val intent = Intent(this, PairingActivity::class.java)
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        startActivity(intent)
        finish()
    }

    private fun initializePlayer() {
        player = ExoPlayer.Builder(this).build().also { exoPlayer ->
            binding.playerView.player = exoPlayer

            exoPlayer.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    when (playbackState) {
                        Player.STATE_ENDED -> {
                            playNextVideo()
                        }
                    }
                }
            })

            exoPlayer.prepare()
        }
    }

    private fun loadPlaylist() {
        lifecycleScope.launch {
            val result = repository.getPlaylist()
            result.fold(
                onSuccess = { playlist ->
                    currentVideos = playlist.videos
                    if (currentVideos.isNotEmpty()) {
                        // Certified (or content available): the
                        // waiting state, if shown, lifts and
                        // playback fires by itself.
                        stateHandler.removeCallbacks(certRetry)
                        binding.layoutCertPending.visibility = View.GONE
                        playVideo(0)
                    } else if (playlist.certification_status == "PENDING") {
                        // F2d · The gate is closed: no content may
                        // arrive for this screen yet. Say so on a
                        // full screen — never a dead screen or a
                        // silent error — and keep polling.
                        binding.layoutCertPending.visibility = View.VISIBLE
                        stateHandler.removeCallbacks(certRetry)
                        stateHandler.postDelayed(certRetry, CERT_POLL_MS)
                    } else {
                        Toast.makeText(
                            this@MainActivity,
                            "No videos in playlist",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                },
                onFailure = { exception ->
                    Toast.makeText(
                        this@MainActivity,
                        "Failed to load playlist: ${exception.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            )
        }
    }

    private fun playVideo(index: Int) {
        if (index < 0 || index >= currentVideos.size) return

        currentVideoIndex = index
        val video = currentVideos[index]

        val mediaItem = MediaItem.fromUri(video.url)
        player?.setMediaItem(mediaItem)
        player?.prepare()
        player?.play()

        binding.tvVideoTitle.text = video.title
        PlayerState.currentVideoId = video.id
    }

    private fun playNextVideo() {
        val nextIndex = (currentVideoIndex + 1) % currentVideos.size
        playVideo(nextIndex)
    }

    // F2d · playPreviousVideo() is gone with the rest of the local
    // transport controls: no pause/seek/next exists on this node.
    // pausePlayback/resumePlayback below are SERVER commands
    // (PlayerState bridge), not user controls.

    fun pausePlayback() {
        player?.pause()
    }

    fun resumePlayback() {
        player?.play()
    }

    fun refreshPlaylist() {
        loadPlaylist()
    }

    fun getCurrentVideoId(): String? {
        return if (currentVideoIndex < currentVideos.size) {
            currentVideos[currentVideoIndex].id
        } else null
    }

    fun getCurrentPosition(): Long {
        return player?.currentPosition ?: 0L
    }

    fun isPlaying(): Boolean {
        return player?.isPlaying ?: false
    }

    private fun startHeartbeatService() {
        val intent = Intent(this, HeartbeatService::class.java)
        startService(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // The integrity layer's foreground signal: window focus, not
        // just lifecycle. An overlay stealing focus pauses the claim
        // of "playing in front of the audience".
        PlayerState.isForeground = hasFocus
    }

    override fun onDestroy() {
        super.onDestroy()
        stateHandler.removeCallbacks(stateUpdater)
        stateHandler.removeCallbacks(certRetry)
        // F2c · The heartbeat dies with the player. HeartbeatService
        // is START_STICKY and would otherwise keep reporting idle
        // every 20 s, refreshing the screen's last_seen_at on the
        // server and making a closed player look present forever.
        // Stop it explicitly and wipe the shared state; presence
        // then expires by the canonical 60 s rule. No goodbye
        // heartbeat is sent on purpose: a power or network cut
        // cannot say goodbye either, so expiry — never farewell —
        // is the source of truth.
        stopService(Intent(this, HeartbeatService::class.java))
        PlayerState.reset()
        player?.release()
        player = null
    }

    override fun onPause() {
        super.onPause()
        player?.pause()
        PlayerState.isPlaying = false
    }

    override fun onResume() {
        super.onResume()
        player?.play()
    }

    companion object {
        private const val STATE_UPDATE_MS = 2000L
        private const val CERT_POLL_MS = 20000L
    }
}
