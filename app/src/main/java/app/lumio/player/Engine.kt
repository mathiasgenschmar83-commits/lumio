package app.lumio.player

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.effect.Contrast
import androidx.media3.effect.HslAdjustment
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import app.lumio.data.Item
import app.lumio.data.Prefs
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Selbstheilender Player.
 *  - adaptive Bitrate mit vorsichtigem Hochschalten
 *  - Qualitaetsleiter (1080/720/480/360): bei Stocken eine Stufe runter, nach stabiler Wiedergabe schrittweise wieder hoch
 *  - Eskalations-Strategie bei Fehlern: Neuversuch -> Qualitaet runter -> Format wechseln (HLS <-> TS)
 *    -> Bildverbesserung aus -> niedrigste Bitrate erzwingen -> von vorn, mit Backoff und Sofortversuch bei Netz-Rueckkehr
 *  - merkt sich pro Server, welches Format funktioniert hat
 *  - Wiederaufnahme an der letzten Stelle
 *  - leichte Bildaufbereitung (Kontrast/Farbe), die sich bei Ueberlastung (verworfene Frames) selbst abschaltet
 */
class Engine(private val ctx: Context, private val prefs: Prefs) {
    val status = MutableStateFlow("")
    /** Wird nach jeder vollen Eskalations-Runde (5 Versuche) bei Live-TV aufgerufen - z.B. um auf
     *  dieselbe Sendung in anderer Aufloesung/einen Backup-Stream auszuweichen (zappen statt warten). */
    var onCycleExhausted: (() -> Unit)? = null
    private val h = Handler(Looper.getMainLooper())
    private val lowRam = (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager)
        .let { it.isLowRamDevice || it.memoryClass <= 96 }
    private val strongDevice = !lowRam && Runtime.getRuntime().availableProcessors() >= 4

    private val ladder = intArrayOf(Int.MAX_VALUE, 1080, 720, 480, 360)
    private val baseLevel = if (lowRam) 2 else 0
    private var level = baseLevel
    private var forceLowest = false

    private val selector = DefaultTrackSelector(ctx, AdaptiveTrackSelection.Factory(15_000, 8_000, 25_000, 0.7f))
    private val http = DefaultHttpDataSource.Factory()
        .setUserAgent("Lumio/1.0")
        .setConnectTimeoutMs(8_000)
        .setReadTimeoutMs(8_000)
        .setAllowCrossProtocolRedirects(true)

    val player: ExoPlayer = ExoPlayer.Builder(ctx, DefaultRenderersFactory(ctx).setEnableDecoderFallback(true))
        .setTrackSelector(selector)
        .setMediaSourceFactory(DefaultMediaSourceFactory(http))
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(20_000, if (lowRam) 30_000 else 60_000, 2_000, 5_000)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build()
        )
        // 10s-Spruenge, auf schwachen Geraeten/TV-Sticks fuehrt exaktes Frame-Seeking sonst zu langen Haengern
        .setSeekForwardIncrementMs(10_000)
        .setSeekBackIncrementMs(10_000)
        .build()
        .apply { setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC) }

    private var url = ""
    private var live = true
    private var lastPos = 0L
    private var attempt = 0
    private var retryPending = false
    private var bufferingSince = 0L
    private var stableSince = 0L
    private var lastStep = 0L
    private var saveTick = 0
    private var enhanceOn = false
    private var dropStrikes = 0
    private var hasStartedOnce = false // erstes Laden (Manifest+Segmente) dauert normal laenger - kein Fehlalarm

    /** Baut die Bildkorrektur live aus den aktuellen Einstellungen - nicht mehr fest verdrahtet,
     *  damit Helligkeit/Saettigung echte Regler sind statt eines einzigen An/Aus-Looks. */
    private fun buildEnhanceEffects(): List<Effect> {
        val brightness = (prefs.brightness / 100f).coerceIn(-1f, 1f) // Prefs: -30..30 -> -0.3..0.3
        val saturation = prefs.saturation.toFloat().coerceIn(-100f, 100f) // Prefs: -40..60, Standard 10 (alter fester Look)
        return listOf(
            Contrast(0.10f),
            androidx.media3.effect.Brightness(brightness),
            HslAdjustment.Builder().adjustSaturation(saturation).build(),
        )
    }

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
                        hasStartedOnce = true
                        if (!live) {
                            lastPos = player.currentPosition
                            if (++saveTick % 5 == 0) prefs.setPos(url, lastPos)
                        }
                        if (!retryPending) status.value = ""
                        val stable = now - stableSince
                        if (attempt > 0 && stable > 15_000) { rememberGoodFormat(); attempt = 0; forceLowest = false; applyQuality() }
                        // nach 45 s Ruhe wieder eine Stufe hoeher
                        if (level > baseLevel && stable > 45_000 && now - lastStep > 45_000) { level--; lastStep = now; applyQuality() }
                    }
                }
                Player.STATE_BUFFERING -> {
                    stableSince = 0
                    if (bufferingSince == 0L) bufferingSince = now
                    val waited = now - bufferingSince
                    // Erstes Laden (Manifest + erste Segmente) dauert normal laenger als ein Haenger
                    // mitten in der Wiedergabe - dafuer nicht sofort "Verbindung wackelt" anzeigen.
                    val slowThreshold = if (hasStartedOnce) 6_000 else 18_000
                    val giveUpThreshold = if (hasStartedOnce) 30_000 else 45_000
                    if (waited > giveUpThreshold && !retryPending) scheduleRetry()
                    else if (waited > slowThreshold && now - lastStep > slowThreshold && level < ladder.size - 1) {
                        level++; lastStep = now; applyQuality()
                        status.value = "Schwache Leitung - Qualitaet angepasst"
                    }
                }
                else -> {}
            }
            h.postDelayed(this, 1000)
        }
    }

    private var loud: android.media.audiofx.LoudnessEnhancer? = null
    private var bass: android.media.audiofx.BassBoost? = null
    private var dyn: android.media.audiofx.DynamicsProcessing? = null

    /** Lautstaerke-, Bass-Verstaerkung und Auto-Lautstaerke (Limiter gegen zu laute Werbung) ueber
     *  die Standard-Audio-Effekte von Android - sicherer als selbstgeschriebene Loesungen. */
    private fun applyAudioFx(sessionId: Int) {
        try { loud?.release() } catch (_: Exception) {}
        try { bass?.release() } catch (_: Exception) {}
        try { dyn?.release() } catch (_: Exception) {}
        loud = null; bass = null; dyn = null
        if (sessionId == androidx.media3.common.C.AUDIO_SESSION_ID_UNSET) return
        try {
            loud = android.media.audiofx.LoudnessEnhancer(sessionId).apply {
                setTargetGain(prefs.boost * 20) // 0..100% -> 0..2000 mB (0..20dB)
                enabled = prefs.boost > 0
            }
        } catch (_: Exception) { loud = null }
        try {
            bass = android.media.audiofx.BassBoost(0, sessionId).apply {
                setStrength((prefs.bass * 10).toInt().coerceIn(0, 1000).toShort())
                enabled = prefs.bass > 0
            }
        } catch (_: Exception) { bass = null }
        // Auto-Lautstaerke: reiner Limiter (kein EQ/Kompressor-Band aktiv), zaehmt nur ploetzliche
        // Lautstaerke-Spitzen (z.B. Werbung), laesst normale Dialoge unangetastet. API ab Android 9.
        if (prefs.autoLevel && android.os.Build.VERSION.SDK_INT >= 28) {
            try {
                val cfg = android.media.audiofx.DynamicsProcessing.Config.Builder(
                    android.media.audiofx.DynamicsProcessing.VARIANT_FAVOR_TIME_RESOLUTION, 2,
                    false, 0, false, 0, false, 0, true,
                ).build()
                dyn = android.media.audiofx.DynamicsProcessing(0, sessionId, cfg).apply {
                    val limiter = android.media.audiofx.DynamicsProcessing.Limiter(
                        true, true, 0, 3f, 160f, 4f, -3f, 0f,
                    )
                    setLimiterAllChannelsTo(limiter)
                    enabled = true
                }
            } catch (_: Exception) { dyn = null }
        }
    }

    fun refreshAudioFx() = applyAudioFx(player.audioSessionId)
    fun setEnhanceNow(on: Boolean) = setEnhance(on)

    init {
        player.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(sessionId: Int) = applyAudioFx(sessionId)
            override fun onPlayerError(error: PlaybackException) {
                android.util.Log.e("Lumio", "Playback error (code=${error.errorCode} ${error.errorCodeName}) on $url", error)
                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    player.seekToDefaultPosition()
                    player.prepare()
                    return
                }
                if (!live) lastPos = maxOf(player.currentPosition, lastPos)
                scheduleRetry()
            }
        })
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
                if (elapsedMs <= 0) return
                val perSec = droppedFrames * 1000f / elapsedMs
                if (perSec > 6f) {
                    if (++dropStrikes >= 2) {   // Geraet ueberlastet: erst Bildverbesserung weg, dann Aufloesung runter
                        dropStrikes = 0
                        if (enhanceOn) setEnhance(false)
                        else if (level < ladder.size - 1) { level++; lastStep = System.currentTimeMillis(); applyQuality() }
                    }
                } else dropStrikes = 0
            }
        })
        try { cm.registerDefaultNetworkCallback(net) } catch (_: Exception) {}
        h.post(tick)
    }

    fun play(item: Item) {
        url = item.url
        live = item.isLive
        val host = Uri.parse(url).host ?: ""
        // Format, das bei diesem Server zuletzt funktioniert hat
        when (prefs.cache("fmt_$host")) {
            "ts" -> if (live && url.endsWith(".m3u8")) url = url.removeSuffix(".m3u8") + ".ts"
            "m3u8" -> if (live && url.endsWith(".ts")) url = url.removeSuffix(".ts") + ".m3u8"
        }
        attempt = 0
        retryPending = false
        hasStartedOnce = false
        bufferingSince = 0
        h.removeCallbacks(retryRun)
        level = baseLevel
        forceLowest = false
        applyQuality()
        setEnhance(prefs.enhance == "on" || (prefs.enhance == "auto" && strongDevice))
        lastPos = if (live) 0 else prefs.pos(url)
        player.setMediaItem(MediaItem.fromUri(url), if (live || lastPos < 5000) C.TIME_UNSET else lastPos)
        player.prepare()
        player.playWhenReady = true
        status.value = if (!live && lastPos >= 5000) "Weiter bei ${lastPos / 60000} min" else ""
    }

    private fun rememberGoodFormat() {
        if (!live) return
        val host = Uri.parse(url).host ?: return
        prefs.putCache("fmt_$host", if (url.endsWith(".ts")) "ts" else "m3u8")
    }

    private fun scheduleRetry() {
        if (retryPending) return
        retryPending = true
        attempt++
        // Eskalation: jeder Versuch probiert etwas Anderes
        when ((attempt - 1) % 5) {
            0 -> {}                                                    // einfach neu verbinden
            1 -> if (level < ladder.size - 1) { level++; applyQuality() }  // niedrigere Qualitaet
            2 -> if (live) url = if (url.endsWith(".m3u8")) url.removeSuffix(".m3u8") + ".ts"
                              else if (url.endsWith(".ts")) url.removeSuffix(".ts") + ".m3u8" else url
            3 -> setEnhance(false)                                     // Last vom Geraet nehmen
            4 -> { forceLowest = true; level = ladder.size - 1; applyQuality() } // Notfall: kleinste Bitrate
        }
        val delay = minOf(1000L shl minOf(attempt - 1, 4), 15_000L)
        status.value = "Verbindung wackelt - neuer Versuch $attempt"
        if (live && attempt % 5 == 0) onCycleExhausted?.invoke()
        h.postDelayed(retryRun, delay)
    }

    private fun resume() {
        retryPending = false
        bufferingSince = 0
        player.setMediaItem(MediaItem.fromUri(url), if (live || lastPos < 1000) C.TIME_UNSET else lastPos)
        player.prepare()
        player.playWhenReady = true
    }

    private fun applyQuality() {
        val hgt = ladder[level]
        selector.setParameters(
            selector.buildUponParameters().apply {
                if (hgt == Int.MAX_VALUE) clearVideoSizeConstraints() else setMaxVideoSize(hgt * 16 / 9, hgt)
                setForceLowestBitrate(forceLowest)
            }
        )
    }

    private fun setEnhance(on: Boolean) {
        if (!on && !enhanceOn) return
        enhanceOn = on
        try { player.setVideoEffects(if (on) buildEnhanceEffects() else emptyList()) } catch (_: Exception) { enhanceOn = false }
    }

    /** Helligkeit/Saettigung geaendert, waehrend die Bildverbesserung bereits laeuft - sofort uebernehmen. */
    fun refreshEnhance() { if (enhanceOn) setEnhance(true) }

    /** Beim bewussten Verlassen alle offenen Wiederverbindungsversuche kappen, sonst kann ein spaeter
     *  feuernder alter Retry den naechsten, neu gestarteten Titel ueberschreiben. */
    fun stop() {
        h.removeCallbacks(retryRun)
        retryPending = false
        player.stop()
    }

    fun release() {
        if (!live) prefs.setPos(url, player.currentPosition)
        h.removeCallbacksAndMessages(null)
        try { cm.unregisterNetworkCallback(net) } catch (_: Exception) {}
        try { loud?.release() } catch (_: Exception) {}
        try { bass?.release() } catch (_: Exception) {}
        try { dyn?.release() } catch (_: Exception) {}
        player.release()
    }
}
