package app.lumio.player

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import app.lumio.data.Item
import app.lumio.data.Prefs
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Robuster Player: adaptive Bitrate, vorsichtiges Hochschalten, Stall-Watchdog (senkt Qualitaet),
 * endloser Retry mit Backoff, sofortiger Neuversuch bei zurueckkehrendem Netz,
 * Wiederaufnahme an der letzten Stelle.
 */
class Engine(private val ctx: Context, private val prefs: Prefs) {
    val status = MutableStateFlow("")
    private val h = Handler(Looper.getMainLooper())
    private val lowRam = (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager)
        .let { it.isLowRamDevice || it.memoryClass <= 96 }

    private val selector = DefaultTrackSelector(ctx, AdaptiveTrackSelection.Factory(15_000, 8_000, 25_000, 0.7f)).apply {
        setParameters(buildUponParameters().apply { if (lowRam) setMaxVideoSize(1280, 720) })
    }
    private val http = DefaultHttpDataSource.Factory()
        .setUserAgent("Lumio/1.0")
        .setConnectTimeoutMs(8_000)
        .setReadTimeoutMs(8_000)
        .setAllowCrossProtocolRedirects(true)

    val player: ExoPlayer = ExoPlayer.Builder(ctx)
        .setTrackSelector(selector)
        .setMediaSourceFactory(DefaultMediaSourceFactory(http))
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(20_000, if (lowRam) 30_000 else 60_000, 2_000, 5_000)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build()
        ).build()

    private var url = ""
    private var live = true
    private var lastPos = 0L
    private var attempt = 0
    private var retryPending = false
    private var capped = false
    private var bufferingSince = 0L
    private var stableSince = 0L
    private var saveTick = 0

    private val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val retryRun = Runnable { resume() }
    private val net = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            h.post { if (retryPending) { h.removeCallbacks(retryRun); resume() } }
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            when (player.playbackState) {
                Player.STATE_READY -> {
                    bufferingSince = 0
                    if (stableSince == 0L) stableSince = now
                    if (player.playWhenReady) {
                        if (!live) {
                            lastPos = player.currentPosition
                            if (++saveTick % 5 == 0) prefs.setPos(url, lastPos)
                        }
                        attempt = 0
                        if (!retryPending) status.value = ""
                    }
                    if (capped && now - stableSince > 60_000) setCap(false)
                }
                Player.STATE_BUFFERING -> {
                    stableSince = 0
                    if (bufferingSince == 0L) bufferingSince = now
                    else if (now - bufferingSince > 30_000 && !retryPending) scheduleRetry()
                    else if (now - bufferingSince > 12_000 && !capped) {
                        setCap(true)
                        status.value = "Schwache Leitung - Qualitaet gesenkt"
                    }
                }
                else -> {}
            }
            h.postDelayed(this, 1000)
        }
    }

    init {
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    player.seekToDefaultPosition()
                    player.prepare()
                    return
                }
                if (!live) lastPos = maxOf(player.currentPosition, lastPos)
                scheduleRetry()
            }
        })
        try { cm.registerDefaultNetworkCallback(net) } catch (_: Exception) {}
        h.post(tick)
    }

    fun play(item: Item) {
        url = item.url
        live = item.isLive
        attempt = 0
        retryPending = false
        h.removeCallbacks(retryRun)
        setCap(false)
        lastPos = if (live) 0 else prefs.pos(url)
        player.setMediaItem(MediaItem.fromUri(url), if (live || lastPos < 5000) C.TIME_UNSET else lastPos)
        player.prepare()
        player.playWhenReady = true
        status.value = if (!live && lastPos >= 5000) "Weiter bei ${lastPos / 60000} min" else ""
    }

    private fun scheduleRetry() {
        if (retryPending) return
        retryPending = true
        attempt++
        // Server ohne HLS-Unterstuetzung: nach 3 Fehlversuchen auf rohen MPEG-TS-Stream wechseln
        if (live && attempt == 3 && url.endsWith(".m3u8")) url = url.removeSuffix(".m3u8") + ".ts"
        val delay = minOf(1000L shl minOf(attempt - 1, 4), 15_000L)
        status.value = "Verbindung wackelt - neuer Versuch $attempt"
        h.postDelayed(retryRun, delay)
    }

    private fun resume() {
        retryPending = false
        bufferingSince = 0
        player.setMediaItem(MediaItem.fromUri(url), if (live || lastPos < 1000) C.TIME_UNSET else lastPos)
        player.prepare()
        player.playWhenReady = true
    }

    private fun setCap(on: Boolean) {
        capped = on
        selector.setParameters(
            selector.buildUponParameters().apply {
                if (on) setMaxVideoSize(854, 480)
                else if (lowRam) setMaxVideoSize(1280, 720)
                else clearVideoSizeConstraints()
            }
        )
    }

    fun release() {
        if (!live) prefs.setPos(url, player.currentPosition)
        h.removeCallbacksAndMessages(null)
        try { cm.unregisterNetworkCallback(net) } catch (_: Exception) {}
        player.release()
    }
}
