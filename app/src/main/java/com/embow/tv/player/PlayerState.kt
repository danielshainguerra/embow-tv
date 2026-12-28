package com.embow.tv.player

import com.embow.tv.data.models.ClaimInfo
import com.embow.tv.data.models.Command
import com.embow.tv.data.models.DailyActivation

/**
 * F2 · Single bridge between the player UI (MainActivity) and the
 * HeartbeatService.
 *
 * The old HeartbeatService tried to reach MainActivity through
 * ActivityManager.appTasks and always got null, so every heartbeat
 * reported idle/null/null and server commands were never executed.
 * MainActivity now publishes its live playback state here and
 * registers a command handler; the service reads state and
 * dispatches commands through it. Display data flowing the other
 * way (witness claim QR, daily activation code) is published by the
 * service and rendered by the activity.
 */
object PlayerState {

    @Volatile var isPlaying: Boolean = false
    @Volatile var currentVideoId: String? = null
    @Volatile var positionMs: Long = 0L
    @Volatile var isForeground: Boolean = false
    @Volatile var volumePercent: Int? = null

    /** Latest witness claim for the open play (rotating QR target). */
    @Volatile var claim: ClaimInfo? = null

    /** Today's activation event as last reported by the server. */
    @Volatile var dailyActivation: DailyActivation? = null

    /** Set by MainActivity while it is alive; invoked on the main thread. */
    @Volatile var commandHandler: ((Command) -> Unit)? = null

    /** Set by MainActivity; invoked on the main thread when claim or
     *  dailyActivation changes so overlays can re-render. */
    @Volatile var onDisplayUpdate: (() -> Unit)? = null

    /**
     * F2c · Full reset of the shared session state.
     *
     * Called by MainActivity.onDestroy() together with stopping
     * HeartbeatService: when the player is destroyed, NOTHING may
     * keep describing this screen as playing or present. The
     * service stops sending heartbeats, the server stops seeing
     * signals, and screen presence expires by the canonical 60 s
     * rule on every surface (panel, venue app, admin) instead of
     * the service lingering in idle and refreshing last_seen_at.
     */
    fun reset() {
        isPlaying = false
        currentVideoId = null
        positionMs = 0L
        isForeground = false
        volumePercent = null
        claim = null
        dailyActivation = null
        commandHandler = null
        onDisplayUpdate = null
    }
}
