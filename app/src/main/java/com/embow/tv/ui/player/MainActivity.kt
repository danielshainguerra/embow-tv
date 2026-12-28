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

        registerPlayerStateBridge()
        validateTokenAndStart()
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
                        playVideo(0)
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

    private fun playPreviousVideo() {
        val prevIndex = if (currentVideoIndex > 0) currentVideoIndex - 1 else currentVideos.size - 1
        playVideo(prevIndex)
    }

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
    }
}
