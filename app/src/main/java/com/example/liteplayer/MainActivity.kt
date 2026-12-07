package com.example.liteplayer

import android.app.AlertDialog
import android.graphics.Color
import androidx.media3.ui.CaptionStyleCompat
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewGroup
import android.widget.FrameLayout
import android.view.View
import android.view.KeyEvent
import android.widget.Button
import android.widget.TextView
import android.widget.ProgressBar
import android.widget.EditText
import android.text.InputType
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import android.widget.Toast
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import android.widget.LinearLayout
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.security.MessageDigest
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import com.example.liteplayer.audio.IecAudioOutputProvider
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(UnstableApi::class)
class MainActivity : ComponentActivity() {

    private companion object {
        const val EXTERNAL_SUB_LABEL = "external-sub"
    }

    private lateinit var playerView: PlayerView

    // Reflite GPU rendering is opt-in and disabled by default.
    // Never change the established hardware-decoder SurfaceView path for HDR/4K.
    private var referenceScalerEnabled = false
    private var activeHdrUpscale = true
    private var referenceDiagnosticEnabled = false
    private var scalerView: ReferenceScalerView? = null
    private var neuralSubtitleOverlay: SubtitleView? = null

    private fun styleNeuralSubtitleOverlay() {
        neuralSubtitleOverlay?.apply {
            setApplyEmbeddedStyles(true)
            setApplyEmbeddedFontSizes(false)
            setStyle(CaptionStyleCompat(Color.WHITE, Color.TRANSPARENT,
                Color.TRANSPARENT, CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                Color.BLACK, null))
            setFractionalTextSize(subtitleSizes[selectedSubtitleIndex()])
            applyCustomSubtitleStyle(this)
        }
    }
    private var currentVideoFormat: Format? = null

    private fun resolvedScalerFormat(): Format? {
        // Media3 may deliver selected-track changes before/after decoded output.
        // ExoPlayer.videoFormat is the authoritative format currently being rendered.
        return player?.videoFormat ?: currentVideoFormat
    }

    private fun allowedForReferenceScaler(f: Format?): Boolean {
        if (f == null || f.width > 1920 || f.height > 1080 || f.width <= 0 || f.height <= 0) return false
        // Letterboxed/cropped movie files often store 1920x800, 1280x534 etc.
        // Classify by stored frame dimensions, not height alone.
        if (f.width < 960 && f.height < 540) return false
        if (f.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION) return false
        val transfer = f.colorInfo?.colorTransfer
        if (transfer == C.COLOR_TRANSFER_ST2084 || transfer == C.COLOR_TRANSFER_HLG) return false
        return true
    }

    private fun showRefliteScalerDialog() {
        val choices = arrayOf(
            "Original (no upscaling)",
            "Upscaling (SDR)",
            "Upscaling + HDR10 (SDR up to 1080p)"
        )
        AlertDialog.Builder(this)
            .setTitle("Reflite video rendering")
            .setSingleChoiceItems(choices, if (!referenceScalerEnabled) 0 else if (activeHdrUpscale) 2 else 1) { dialog, which ->
                val settings = getSharedPreferences("reflite_video", MODE_PRIVATE)
                val wantHdr = which == 2
                val active = player
                val format = resolvedScalerFormat()
                if (hdrSwitchBusy) {
                    dialog.dismiss()
                    return@setSingleChoiceItems
                }
                if (which != 0 && referenceScalerEnabled && scalerView != null &&
                    activeHdrUpscale != wantHdr && active != null &&
                    allowedForReferenceScaler(format)) {
                    settings.edit().putBoolean("neural_enabled", true)
                        .putBoolean("hdr_upscale", wantHdr).apply()
                    dialog.dismiss()
                    switchHdrUpscale(wantHdr)
                    return@setSingleChoiceItems
                }
                activeHdrUpscale = wantHdr
                referenceScalerEnabled = which != 0
                settings.edit().putBoolean("neural_enabled", referenceScalerEnabled)
                    .putBoolean("hdr_upscale", wantHdr).apply()
                referenceDiagnosticEnabled = false
                if (referenceScalerEnabled && !allowedForReferenceScaler(resolvedScalerFormat())) {
                    val fmt = resolvedScalerFormat()
                    val info = if (fmt == null) "video format not reported yet" else
                        "${fmt.width}×${fmt.height}, transfer=${fmt.colorInfo?.colorTransfer ?: -1}"
                    Toast.makeText(this, "Scaler cannot activate: $info", Toast.LENGTH_LONG).show()
                    referenceScalerEnabled = false
                }
                applyRefliteScaler()
                dialog.dismiss()
            }
            .setNeutralButton("Picture profile") { _, _ ->
                val prefs = getSharedPreferences("reflite_video", MODE_PRIVATE)
                AlertDialog.Builder(this)
                    .setTitle("Picture profile (720p / 1080p SDR)")
                    .setSingleChoiceItems(arrayOf("Source faithful", "Enhanced"), if (ShiningPresentation.enhanced) 1 else 0) { d, index ->
                        ShiningPresentation.enhanced = index == 1
                        prefs.edit().putBoolean("shining_enhanced", index == 1).apply()
                        d.dismiss()
                    }.setNegativeButton("Cancel", null).show()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private var cinemaPendingPlayer: androidx.media3.common.Player? = null
    private var cinemaGatePassed = false
    private var cinemaGateEpoch = 0
    private var hdrSwitchBusy = false
    private var hdrSwitchToken = 0

    // Only the explicit 720p SDR/HDR toggle uses this path. Normal startup,
    // 1080p, native HDR and original AFR scheduling remain unchanged.
    private fun switchHdrUpscale(wantHdr: Boolean) {
        val active = player ?: return
        if (hdrSwitchBusy) return
        hdrSwitchBusy = true
        val token = ++hdrSwitchToken
        val resume = active.playWhenReady
        val pos = active.currentPosition
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        active.playWhenReady = false
        // While paused, detach the old GPU view through the existing safe
        // release path, then create the new EGL surface using the proven code.
        referenceScalerEnabled = false
        applyRefliteScaler()
        activeHdrUpscale = wantHdr
        referenceScalerEnabled = true
        lastFrameRateSurface = null
        applyRefliteScaler()
        val next = scalerView
        val deadline = android.os.SystemClock.uptimeMillis() + 5000L
        var stableSince = 0L
        var lastMode = -1
        val settle = object : Runnable {
            override fun run() {
                if (token != hdrSwitchToken) return
                if (player !== active || isFinishing) {
                    hdrSwitchBusy = false
                    return
                }
                val now = android.os.SystemClock.uptimeMillis()
                val d = window.decorView.display
                val mode = d?.mode
                val fps = resolvedScalerFormat()?.frameRate?.takeIf { it > 0f && it.isFinite() }
                    ?: videoFps
                val hz = mode?.refreshRate ?: 0f
                val multiple = if (fps > 0f) kotlin.math.round(hz/fps).coerceAtLeast(1f) else 1f
                val cadenceOk = fps > 0f && kotlin.math.abs(hz-fps*multiple) <= .15f &&
                    (kotlin.math.abs(fps-25f) >= .25f || kotlin.math.abs(hz-50f) < .25f)
                val ready = next != null && scalerView === next &&
                    next.decoderSurface?.isValid == true &&
                    next.holder.surface.isValid && lastFrameRateSurface === next.holder.surface
                if (ready && cadenceOk && mode != null) {
                    if (lastMode != mode.modeId || stableSince == 0L) {
                        lastMode = mode.modeId
                        stableSince = now
                    }
                } else stableSince = 0L
                if ((stableSince != 0L && now-stableSince >= 500L) || now >= deadline) {
                    if (!ready) {
                        referenceScalerEnabled = false
                        applyRefliteScaler()
                    } else {
                        next?.resetDisplayTiming()
                    }
                    hdrSwitchBusy = false
                    if (active.isCurrentMediaItemSeekable) active.seekTo(pos)
                    active.playWhenReady = resume
                    return
                }
                handler.postDelayed(this, 50L)
            }
        }
        handler.post(settle)
    }

    private fun applyRefliteScaler() {
        val activePlayer = player
        if ((!referenceScalerEnabled && !hdrSwitchBusy) || activePlayer == null) {
            cinemaGateEpoch++
            cinemaPendingPlayer = null
            cinemaGatePassed = false
        }
        if (!referenceScalerEnabled || !allowedForReferenceScaler(resolvedScalerFormat()) || activePlayer == null) {
            if (scalerView != null) {
                // Restore the established decoder target before releasing GPU resources.
                (playerView.videoSurfaceView as? SurfaceView)?.let { activePlayer?.setVideoSurfaceView(it) }
                neuralSubtitleOverlay?.let { overlay ->
                    (overlay.parent as? ViewGroup)?.removeView(overlay)
                }
                neuralSubtitleOverlay = null
                val old = scalerView
                scalerView = null
                old?.onSurfaceReady = null
                (old?.parent as? ViewGroup)?.removeView(old)
                old?.onPause()
                old?.close()
            }
            return
        }
        resolvedScalerFormat()?.let { fmt ->
            val existing = scalerView
            if (existing != null) {
                existing.setSourceSize(fmt.width, fmt.height)
                existing.setDiagnostic(referenceDiagnosticEnabled)
                return
            }
            // A replacement video Surface arriving after playback started can
            // leave audio ahead while neural GPU initialization catches up.
            // Pause ONLY on initial 1080p neural-surface creation, retaining the
            // player's original requested play/pause state for restoration.
            if (fmt.width == 1920 && fmt.height == 1080) {
                if (cinemaPendingPlayer !== activePlayer) {
                    cinemaPendingPlayer = activePlayer
                    cinemaGatePassed = false
                    val gateEpoch = ++cinemaGateEpoch
                    val h = android.os.Handler(android.os.Looper.getMainLooper())
                    val deadline = android.os.SystemClock.uptimeMillis() + 20000L
                    var stableSince = 0L
                    var requested = false
                    var lastModeRequest = 0L
                    val waitForMode = object : Runnable {
                        override fun run() {
                            if (gateEpoch != cinemaGateEpoch) return
                            if (player !== activePlayer || !referenceScalerEnabled || isFinishing ||
                                cinemaPendingPlayer !== activePlayer) {
                                if (cinemaPendingPlayer === activePlayer) cinemaPendingPlayer = null
                                return
                            }
                            val fps = resolvedScalerFormat()?.frameRate?.takeIf { it > 0f && it.isFinite() }
                                ?: videoFps.takeIf { it > 0f && it.isFinite() }
                            val hz = window.decorView.display?.refreshRate
                            val now = android.os.SystemClock.uptimeMillis()
                            if (fps != null && hz != null) {
                                if (!requested || (!cinemaGatePassed && now-lastModeRequest >= 3000L && stableSince == 0L)) {
                                    requested = true
                                    lastModeRequest = now
                                    lastFrameRateSurface = null
                                    applyFrameRate()
                                }
                                val multiple = kotlin.math.round(hz / fps).coerceAtLeast(1f)
                                val match = kotlin.math.abs(hz - multiple * fps) <= 0.25f
                                if (match && activePlayer.playbackState != Player.STATE_IDLE && activePlayer.playbackState != Player.STATE_ENDED) {
                                    if (stableSince == 0L) stableSince = now
                                    if (now - stableSince >= 500L) {
                                        cinemaGatePassed = true
                                        applyRefliteScaler()
                                        return
                                    }
                                } else stableSince = 0L
                            }
                            if (now < deadline) h.postDelayed(this, 100L)
                            else {
                                cinemaPendingPlayer = null
                                referenceScalerEnabled = false
                                Toast.makeText(this@MainActivity, "1080p upscaling deferred: display not ready", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    h.post(waitForMode)
                }
                if (!cinemaGatePassed) return
            }
            val resume1080AfterSurface = fmt.height > 800 && activePlayer.playWhenReady
            val gpu = ReferenceScalerView(this, activeHdrUpscale && allowedForReferenceScaler(fmt) && android.os.Build.VERSION.SDK_INT >= 28)
            scalerView = gpu
            gpu.setSourceSize(fmt.width, fmt.height)
            gpu.setDiagnostic(referenceDiagnosticEnabled)
            gpu.onFailure = { failure ->
                if (scalerView === gpu) {
                    referenceScalerEnabled = false
                    applyRefliteScaler()
                    if (resume1080AfterSurface && player === activePlayer) {
                        activePlayer.playWhenReady = true
                    }
                    Toast.makeText(this, "GPU fallback: " + failure, Toast.LENGTH_LONG).show()
                }
            }
            gpu.onSurfaceReady = { surface ->
                if (referenceScalerEnabled && scalerView === gpu && player === activePlayer) {
                    activePlayer.setVideoSurface(surface)
                    if (!(fmt.width == 1920 && fmt.height == 1080 && cinemaGatePassed)) applyFrameRate()
                    if (resume1080AfterSurface) {
                        activePlayer.playWhenReady = true
                    }
                    if (fmt.width == 1920 && fmt.height == 1080) {
                                                gpu.onCinemaReady = cinemaReady@{
                            if (player !== activePlayer || scalerView !== gpu ||
                                !referenceScalerEnabled || isFinishing) {
                                gpu.onCinemaReady = null
                                return@cinemaReady
                            }
                            val fps = resolvedScalerFormat()?.frameRate?.takeIf { it > 0f && it.isFinite() }
                                ?: videoFps.takeIf { it > 0f && it.isFinite() }
                                ?: return@cinemaReady
                            val hz = window.decorView.display?.refreshRate ?: return@cinemaReady
                            val multiple = kotlin.math.round(hz / fps).coerceAtLeast(1f)
                            if (kotlin.math.abs(hz - multiple * fps) > 0.25f) {
                                return@cinemaReady
                            }
                            val distance = (6000.0 / fps).toLong().coerceAtLeast(1L)
                            val position = activePlayer.currentPosition
                            if (!activePlayer.isPlaying || position < distance) return@cinemaReady
                            gpu.onCinemaReady = null
                            activePlayer.seekTo(position - distance)
                        }
                    } else if (fmt.height > 800) {
                        gpu.onFirstNeuralFrame = {
                            gpu.onFirstNeuralFrame = null
                            val fps = fmt.frameRate.takeIf { it > 0f }
                                ?: videoFps.takeIf { it > 0f } ?: 24f
                            val distance = (6000.0 / fps).toLong().coerceAtLeast(1L)
                            val handler = android.os.Handler(android.os.Looper.getMainLooper())
                            val deadline = android.os.SystemClock.uptimeMillis() + 10000L
                            val rewindWhenReady = object : Runnable {
                                override fun run() {
                                    if (player !== activePlayer || scalerView !== gpu ||
                                        !referenceScalerEnabled || isFinishing ||
                                        android.os.SystemClock.uptimeMillis() >= deadline) return
                                    val position = activePlayer.currentPosition
                                    if (activePlayer.playWhenReady && activePlayer.isPlaying &&
                                        position >= distance) {
                                        activePlayer.seekTo(position - distance)
                                    } else {
                                        handler.postDelayed(this, 40L)
                                    }
                                }
                            }
                            rewindWhenReady.run()
                        }
                    }
                }
            }
            // Add above video surface but below transport controls.
            val parent = playerView.parent as? FrameLayout
            if (parent == null) {
                referenceScalerEnabled = false
                scalerView = null
                if (resume1080AfterSurface && player === activePlayer) {
                    activePlayer.playWhenReady = true
                }
                Toast.makeText(this, "GPU overlay unavailable", Toast.LENGTH_LONG).show()
                return
            }
            val index = parent.indexOfChild(playerView)
            parent.addView(gpu, index + 1,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            // Unlike PlayerView subtitles, this dedicated Android view is above
            // the neural SurfaceView in the parent. It supports SRT and PGS cues.
            val subtitleOverlay = SubtitleView(this)
            subtitleOverlay.isClickable = false
            subtitleOverlay.isFocusable = false
            neuralSubtitleOverlay = subtitleOverlay
            parent.addView(subtitleOverlay, index + 2,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            styleNeuralSubtitleOverlay()
            subtitleOverlay.setCues(activePlayer.currentCues.cues)
        }
    }
    private lateinit var openButton: Button
    private lateinit var infoText: TextView
    private lateinit var subtitleButton: Button
    private lateinit var seekIndicator: View
    private lateinit var homePanel: View
    private var smbAccess: SmbAccess? = null
    private var lastSmbFolder: String? = null

    // jcifs holds persistent SMB transports beyond individual SmbFile.close().
    // Close the entire context on a worker thread when it is no longer used.
    private fun installSmbAccess(next: SmbAccess) {
        val previous = smbAccess
        smbAccess = next
        if (previous != null && previous !== next) {
            Thread { previous.disconnect() }.start()
        }
    }

    private fun clearSmbAccess() {
        val previous = smbAccess
        smbAccess = null
        if (previous != null) {
            Thread { previous.disconnect() }.start()
        }
    }
    // Some TV remotes deliver the end of a dialog's OK press to the home-screen button.
    // Prevent it from opening Android's file picker after an SMB Connect action.
    private var suppressLocalPickerUntil = 0L
    private lateinit var seekTimeLabel: TextView
    private lateinit var seekProgressBar: ProgressBar
    private val hideSeekIndicator = Runnable { seekIndicator.visibility = View.GONE }
    private var lastRemoteSeekAt = 0L
    private var lastRemoteSeekKey = KeyEvent.KEYCODE_UNKNOWN
    private var heldSeekPlayer: ExoPlayer? = null
    private var heldSeekTarget = -1L
    private var lastRemoteTarget = -1L
    private val commitHeldSeek = Runnable { finishHeldSeek() }
    private fun finishHeldSeek() {
        playerView.removeCallbacks(commitHeldSeek)
        val active = heldSeekPlayer
        val target = heldSeekTarget
        heldSeekPlayer = null
        heldSeekTarget = -1L
        lastRemoteTarget = -1L
        if (active != null && player === active && target >= 0L && !isFinishing && !isDestroyed) {
            active.seekTo(target)
        }
    }
    // Android TV remotes send repeated key-down events while a button is held.
    // Throttle seek requests to avoid flooding the decoder while scrubbing.
    private fun seekFromRemote(keyCode: Int, repeatCount: Int, seconds: Int) {
        val now = SystemClock.uptimeMillis()
        if (repeatCount == 0 || keyCode != lastRemoteSeekKey || now - lastRemoteSeekAt >= 180L) {
            val active = player ?: return
            if (repeatCount == 0 || keyCode != lastRemoteSeekKey) {
                finishHeldSeek()
                seekRelative(seconds)
            } else {
                val duration = active.duration.takeIf { it > 0 && it != C.TIME_UNSET }
                val base = if (heldSeekPlayer === active && heldSeekTarget >= 0L) heldSeekTarget
                    else lastRemoteTarget.takeIf { it >= 0L } ?: active.currentPosition
                val target = (base + seconds * 1000L).coerceAtLeast(0L)
                    .let { if (duration != null) it.coerceAtMost(duration) else it }
                heldSeekPlayer = active
                heldSeekTarget = target
                showSeekFeedback(target,duration)
                playerView.removeCallbacks(commitHeldSeek)
                playerView.postDelayed(commitHeldSeek,350L)
            }
            lastRemoteSeekAt = now
            lastRemoteSeekKey = keyCode
        }
    }

    private fun installHoldToSeek(button: Button, seconds: () -> Int) {
        button.setOnKeyListener { _, code, event ->
            if (code != KeyEvent.KEYCODE_DPAD_CENTER &&
                code != KeyEvent.KEYCODE_ENTER &&
                code != KeyEvent.KEYCODE_NUMPAD_ENTER) return@setOnKeyListener false
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    seekFromRemote(code, event.repeatCount, seconds())
                    scheduleHide()
                    true
                }
                KeyEvent.ACTION_UP -> {
                    finishHeldSeek()
                    lastRemoteSeekKey = KeyEvent.KEYCODE_UNKNOWN
                    true // Avoid an additional Button click on release.
                }
                else -> false
            }
        }
    }
    private lateinit var revealControls: View
    private lateinit var controlPanel: LinearLayout
    private lateinit var playPauseButton: Button
    private lateinit var rewindButton: Button
    private lateinit var forwardButton: Button
    private lateinit var seekSettingsButton: Button
    private val progressHandler = Handler(Looper.getMainLooper())
    private val progressSaver = object : Runnable {
        override fun run() {
            saveProgress()
            progressHandler.postDelayed(this, 60000L)
        }
    }
    private val hideControls = Runnable { concealControls() }
    private var player: ExoPlayer? = null
    private var audioDecoderName = "not reported"
    private var audioInputFormat = "not selected"
    private val audioAnalytics = object : AnalyticsListener {
        override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
            if (state == Player.STATE_BUFFERING || state == Player.STATE_READY) {
                android.util.Log.i("RefliteBuffer", "state=$state bufferedMs=" + (player?.totalBufferedDuration ?: -1L))
            }
        }
        override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
            android.util.Log.i("RefliteBuffer", "dropped=$droppedFrames elapsedMs=$elapsedMs bufferedMs=" + (player?.totalBufferedDuration ?: -1L))
        }

        override fun onAudioDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long
        ) {
            audioDecoderName = decoderName
        }
    }


    private var uri: Uri? = null
    private var position = 0L
    private var playWhenReady = true

    @Volatile private var videoFps = 0f
    private var lastFrameRateSurface: Surface? = null
    private var lastRequestedFrameRate = 0f
    private val afrDisplayManager by lazy {
        getSystemService(android.content.Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager
    }
    private var afrListenerRegistered = false
    private var afrActualModeId = -1
    private var afrActualHz = 0f
    private var afrRequestModeAtStart = -1
    private var afrRequestFps = 0f
    private var afrRequestedModeId = 0
    private var afrRequestedHz = 0f
    private var afrChangedSinceRequest = false
    private val afrListener = object : android.hardware.display.DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            val d = window.decorView.display ?: return
            if (d.displayId != displayId) return
            val mode = d.mode
            val changed = mode.modeId != afrActualModeId || kotlin.math.abs(mode.refreshRate-afrActualHz)>0.1f
            if (!changed) return
            afrActualModeId = mode.modeId
            afrActualHz = mode.refreshRate
            if (afrRequestFps > 0f && mode.modeId != afrRequestModeAtStart) afrChangedSinceRequest = true
            scalerView?.resetDisplayTiming()
            publishAfrReport("display changed")
        }
    }
    private fun publishAfrReport(event: String) {
        val status = when {
            afrRequestFps <= 0f -> "idle"
            afrRequestedModeId == 0 -> "system selection"
            afrActualModeId == afrRequestedModeId -> "confirmed"
            else -> "not confirmed"
        }
        val report = "fps=" + afrRequestFps + " requestedMode=" + afrRequestedModeId +
            " requestedHz=" + afrRequestedHz + " actualMode=" + afrActualModeId +
            " actualHz=" + afrActualHz + " changed=" + afrChangedSinceRequest + " " + status
        scalerView?.updateAfrReport(report)
        android.util.Log.i("Reflite AFR", event + ": " + report)
    }
    private fun recordAfrRequest(fps: Float) {
        val d = window.decorView.display ?: return
        val mode = d.mode
        val preferred = window.attributes.preferredDisplayModeId
        val same = kotlin.math.abs(afrRequestFps-fps)<0.001f && afrRequestedModeId==preferred
        if (!same) {
            afrRequestModeAtStart = mode.modeId
            afrChangedSinceRequest = false
        }
        afrActualModeId = mode.modeId
        afrActualHz = mode.refreshRate
        afrRequestFps = fps
        afrRequestedModeId = preferred
        afrRequestedHz = d.supportedModes.firstOrNull { it.modeId == preferred }?.refreshRate ?: 0f
        publishAfrReport("request")
    }
    private fun clearAfrPreference() {
        if (window.attributes.preferredDisplayModeId != 0)
            window.attributes = window.attributes.apply { preferredDisplayModeId = 0 }
        afrRequestFps = 0f
        afrRequestedModeId = 0
        afrRequestedHz = 0f
        afrChangedSinceRequest = false
        afrRequestModeAtStart = -1
    }
    private fun releaseIncompatibleAfrPreference(fps: Float) {
        val id = window.attributes.preferredDisplayModeId
        if (id == 0) return
        val mode = window.decorView.display?.supportedModes?.firstOrNull { it.modeId == id }
        val hz = mode?.refreshRate ?: 0f
        val multiple = kotlin.math.round(hz/fps).coerceAtLeast(1f)
        if (mode == null || kotlin.math.abs(hz-fps*multiple)>0.15f)
            window.attributes = window.attributes.apply { preferredDisplayModeId = 0 }
    }

    @Volatile private var estimateDone = false
    private val frameTimes = ArrayList<Long>()

    private var activeIdentity: String? = null
    private var cachedProgressIdentity: String? = null
    private var cachedProgressKey: String? = null
    private var externalStartPosition = 0L
    private var lastKnownDuration = 0L
    private var launchedExternally = false
    private var ended = false

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it == null) {
            openButton.visibility = View.VISIBLE
            return@registerForActivityResult
        }
        it.let { picked ->
            runCatching {
                contentResolver.takePersistableUriPermission(picked, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            releasePlayer()
            rememberRecent(picked)
            openStandalone(picked)

        }
    }

    // Fallback for streams that don't declare a frame rate: measure it from the first decoded frames.
    private val frameListener = VideoFrameMetadataListener { pts, _, _, _ ->
        if (!estimateDone && videoFps <= 0f) {
            var fps = 0f
            synchronized(frameTimes) {
                frameTimes.add(pts)
                if (frameTimes.size >= 48) {
                    val sorted = frameTimes.sorted()
                    val span = sorted.last() - sorted.first()
                    if (span > 0) fps = snapFps((sorted.size - 1) * 1_000_000f / span)
                    frameTimes.clear()
                    estimateDone = true
                }
            }
            val found = fps
            if (found > 0f) runOnUiThread {
                val fmt = resolvedScalerFormat()
                val declared = fmt?.frameRate?.takeIf { it > 0f && it.isFinite() }
                if (referenceScalerEnabled && fmt?.width == 1920 && fmt.height == 1080 && declared != null) {
                    videoFps = declared
                } else videoFps = found
                applyFrameRate()
            }
        }
    }

    private val listener = object : Player.Listener {
        override fun onTracksChanged(tracks: Tracks) {
            val format = tracks.groups
                .firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
                ?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let(g::getTrackFormat) }
            videoFps = format?.frameRate?.takeIf { it > 0f } ?: 0f
            estimateDone = videoFps > 0f
            synchronized(frameTimes) { frameTimes.clear() }
            currentVideoFormat = format
            applyHdr(format)
            applyRefliteScaler()
            applyFrameRate()
            val audio = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
                ?.let { group -> (0 until group.length).firstOrNull { group.isTrackSelected(it) }?.let(group::getTrackFormat) }
            audioInputFormat = audio?.let { "${it.sampleMimeType} codecs=${it.codecs ?: "?"} ${it.channelCount}ch" } ?: "none selected"
            selectBestAudioIfNeeded(tracks)
            selectSingleTextTrackIfNeeded(tracks)
            // Do not clear active cues here: the player will send the appropriate CueGroup.
            // SubtitleView may be refreshed when tracks change; restore the saved user size.
            restoreSubtitleStyleAfterRefresh()
        }

        override fun onCues(cueGroup: CueGroup) {
            // A stream may emit separate text cues at exactly the same screen
            // position; SubtitleView then draws two sentences over one another.
            // Keep the last cue at a colliding placement, but preserve true
            // multiline text inside one cue, cues positioned separately, and
            // image-based (PGS/VobSub) subtitles.
            val cues = cueGroup.cues
            neuralSubtitleOverlay?.setCues(cues)
            if (cues.size < 2) return
            val toShow = ArrayList<Cue>(cues.size)
            var hasCollision = false
            for (cue in cues) {
                if (cue.text != null) {
                    val older = toShow.indexOfFirst { existing ->
                        existing.text != null &&
                            existing.line == cue.line &&
                            existing.lineType == cue.lineType &&
                            existing.lineAnchor == cue.lineAnchor &&
                            existing.position == cue.position &&
                            existing.positionAnchor == cue.positionAnchor
                    }
                    if (older >= 0) {
                        toShow.removeAt(older)
                        hasCollision = true
                    }
                }
                toShow.add(cue)
            }
            if (hasCollision) {
                val active = player
                // PlayerView receives the same event; apply the filtered set
                // after its regular subtitle update has completed.
                playerView.post {
                    if (active != null && active === player) {
                        playerView.subtitleView?.setCues(toShow)
                        neuralSubtitleOverlay?.setCues(toShow)
                    }
                }
            }
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            val failed = player
            val deadOutput = generateSequence(error as Throwable?) { it.cause }
                .any { it.message.orEmpty().contains("AudioTrack write failed: -6") }
            if (failed != null && deadOutput && !audioRecoveryAttempted &&
                getSharedPreferences("settings", MODE_PRIVATE).getBoolean("audioPassthrough", true)) {
                audioRecoveryAttempted = true
                val resumeAt = failed.currentPosition.coerceAtLeast(0L)
                val expectedUri = uri
                playerView.postDelayed({
                    if (!isFinishing && !isDestroyed && player === failed && uri == expectedUri) {
                        failed.seekTo(resumeAt)
                        failed.prepare()
                    }
                }, 350L)
                return
            }

            if (uri?.scheme != "smb") return
            val details = generateSequence(error as Throwable?) { it.cause }
                .take(5)
                .joinToString("\nCaused by: ") { cause ->
                    "${cause.javaClass.simpleName}: ${cause.message ?: "(no message)"}"
                }
            val failedUri = uri?.toString().orEmpty()
            AlertDialog.Builder(this@MainActivity)
                .setTitle("Cannot open network video")
                .setMessage("File: ${failedUri.substringAfterLast('/')}\n\n" +
                    details.take(800))
                .setPositiveButton("Back to folder") { _, _ ->
                    exitToCaller()
                }
                .setNegativeButton("Close", null)
                .show()
        }

        override fun onRenderedFirstFrame() {
            // Start with a clean picture. A tap on the video reveals PlayerView controls.
            infoText.visibility = View.GONE
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED) {
                ended = true
                clearProgress()
                // When another app (e.g. Plezy) launched us, hand control back when the video finishes.
                if (launchedExternally) {
                    finish()
                } else {
                    val parent = if (uri?.scheme == "smb") lastSmbFolder else null
                    showHome()
                    if (parent != null && smbAccess != null) browseSmb(parent)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::playerView.isInitialized) restoreSubtitleStyleAfterRefresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Diagnostic build: save the exception type and top frames when Android
        // terminates the app on an uncaught Java/Kotlin exception. This does
        // not intercept native crashes or process kills, and never suppresses
        // Android's normal crash handling.
        val crashPrefs = applicationContext.getSharedPreferences("diagnostics", MODE_PRIVATE)
        val priorHandler = Thread.getDefaultUncaughtExceptionHandler()
        if (priorHandler !is RefliteCrashHandler) Thread.setDefaultUncaughtExceptionHandler(RefliteCrashHandler(crashPrefs, priorHandler))
        /*
            try {
                val summary = generateSequence(failure as Throwable?) { it.cause }
                    .take(4).joinToString("\\nCaused by: ") {
                        "${it.javaClass.name}: ${it.message.orEmpty()}"
                    }
                val frames = failure.stackTrace.take(7).joinToString("\\n") {
                    "${it.className}.${it.methodName}:${it.lineNumber}"
                }
                getSharedPreferences("diagnostics", MODE_PRIVATE).edit()
                    .putString("lastCrash", (summary + "\\n" + frames).take(1800))
                    .commit()
            } catch (_: Throwable) { }
            if (priorHandler != null) priorHandler.uncaughtException(thread, failure)
            else android.os.Process.killProcess(android.os.Process.myPid())
        }
        */
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        val diagnostics = getSharedPreferences("diagnostics", MODE_PRIVATE)
        val lastCrash = diagnostics.getString("lastCrash", null)
        if (!lastCrash.isNullOrBlank()) {
            diagnostics.edit().remove("lastCrash").apply()
            window.decorView.post {
                if (!isFinishing && !isDestroyed) {
                    AlertDialog.Builder(this)
                        .setTitle("Previous LitePlayer crash")
                        .setMessage(lastCrash)
                        .setPositiveButton("OK", null).show()
                }
            }
        }
        playerView = findViewById(R.id.playerView)
        // Do not automatically show controls when playback starts. A tap reveals them;
        // PlayerView hides them again after this timeout.
        playerView.useController = false
        playerView.controllerAutoShow = false
        playerView.controllerShowTimeoutMs = 3000
        revealControls = findViewById(R.id.revealControls)
        revealControls.setOnClickListener { revealControls() }
        openButton = findViewById(R.id.openButton)
        infoText = findViewById(R.id.infoText)
        subtitleButton = findViewById(R.id.subtitleButton)
        seekIndicator = findViewById(R.id.seekIndicator)
        seekTimeLabel = findViewById(R.id.seekTimeLabel)
        seekProgressBar = findViewById(R.id.seekProgressBar)
        homePanel = findViewById(R.id.homePanel)
        findViewById<Button>(R.id.browseFilesButton).setOnClickListener {
            if (SystemClock.uptimeMillis() >= suppressLocalPickerUntil) {
                picker.launch(arrayOf("video/*", "audio/*"))
            }
        }
        findViewById<Button>(R.id.networkFilesButton).setOnClickListener {
    AlertDialog.Builder(this).setTitle("Network shares")
        .setItems(arrayOf("SMB / NAS", "DLNA / UPnP")) { _, choice ->
            if (choice == 0) scanForSmb()
            else DlnaBrowser(this) { next ->
                releasePlayer()
                rememberRecent(next)
                openStandalone(next, true)
            }.also { activeDlnaBrowser = it }.open()
        }.setNegativeButton("Cancel", null).show()
}
        findViewById<Button>(R.id.openUrlButton).setOnClickListener { promptForUrl() }
        findViewById<Button>(R.id.recentVideosButton).setOnClickListener { showRecents() }
        // Always reachable from the manually revealed transport panel.
        findViewById<Button>(R.id.audioSettingsButton).setOnClickListener { showAudioTracksDialog() }
        subtitleButton.setOnClickListener { showSubtitleDialog() }
        controlPanel = findViewById(R.id.controlPanel)
        playPauseButton = findViewById(R.id.playPauseButton)
        rewindButton = findViewById(R.id.rewindButton)
        forwardButton = findViewById(R.id.forwardButton)
        seekSettingsButton = findViewById(R.id.seekSettingsButton)
        playPauseButton.setOnClickListener {
            player?.let { it.playWhenReady = !it.playWhenReady }
            refreshPlayButton(); scheduleHide()
        }
        rewindButton.setOnClickListener { seekRelative(-seekBackSeconds); scheduleHide() }
        forwardButton.setOnClickListener { seekRelative(seekForwardSeconds); scheduleHide() }
        installHoldToSeek(rewindButton) { -seekBackSeconds }
        installHoldToSeek(forwardButton) { seekForwardSeconds }
        seekSettingsButton.setOnClickListener { showSeekSettingsDialog() }
        referenceScalerEnabled = getSharedPreferences("reflite_video", MODE_PRIVATE)
            .getBoolean("neural_enabled", false)
        activeHdrUpscale = getSharedPreferences("reflite_video", MODE_PRIVATE).getBoolean("hdr_upscale", true)
        ShiningPresentation.enhanced = getSharedPreferences("reflite_video", MODE_PRIVATE).getBoolean("shining_enhanced", true)
        findViewById<Button>(R.id.refliteScalerButton).setOnClickListener { showRefliteScalerDialog() }
        refreshSeekLabels()
        concealControls("startup")
        applySubtitleSize()
        openButton.setOnClickListener { picker.launch(arrayOf("video/*", "audio/*")) }

        (playerView.videoSurfaceView as? SurfaceView)?.holder?.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = applyFrameRate()
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) {}
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                lastFrameRateSurface = null
                lastRequestedFrameRate = 0f
            }
        })

        savedInstanceState?.let {
            uri = it.getString("uri")?.let(Uri::parse)
            position = it.getLong("pos")
            playWhenReady = it.getBoolean("play", true)
        }
        launchedExternally = intent?.action == Intent.ACTION_VIEW
        // Reconstruct the same identity after activity recreation so saves and restores
        // always address the same entry in SharedPreferences.
        if (uri != null) activeIdentity = identityFor(uri!!, intent)
        if (uri == null) {
            uri = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data
            uri?.let { activeIdentity = identityFor(it, intent); position = startingPosition(it, intent) }
        }
        applyImmersive(resources.configuration)
        // Standalone launches show the TV home. External players launch directly to video.
        if (uri == null) showHome() else homePanel.visibility = View.GONE
        if (launchedExternally) uri?.let { rememberExternalRecent(it, intent) }

    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.data?.let { nextUri ->
            // Keep the video/audio pipeline alive for consecutive external playback requests.
            // Save the outgoing episode before changing its identity or URL.
            saveProgress()
            launchedExternally = intent.action == Intent.ACTION_VIEW
            homePanel.visibility = View.GONE
            concealControls("external playback")
            setIntent(intent)
            audioRecoveryAttempted = false
        uri = nextUri
            activeIdentity = identityFor(nextUri, intent)
            position = startingPosition(nextUri, intent)
            if (launchedExternally) rememberExternalRecent(nextUri, intent)
            ended = false
            playWhenReady = true
            manualAudioChoice = false
            lastAutoAudioKey = null
            val existing = player
            if (existing != null) {
                existing.setMediaItem(buildMediaItemWithSubtitles(nextUri))
                // Explicitly seek even when position is zero: a new episode must not
                // inherit the last video's playback position.
                existing.seekTo(position)
                existing.playWhenReady = true
                existing.prepare()
            } else {
                startPlayer()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val d = window.decorView.display
        afrActualModeId = d?.mode?.modeId ?: -1
        afrActualHz = d?.refreshRate ?: 0f
        if (!afrListenerRegistered) {
            afrDisplayManager.registerDisplayListener(afrListener, android.os.Handler(android.os.Looper.getMainLooper()))
            afrListenerRegistered = true
        }
        startPlayer()
        progressHandler.removeCallbacks(progressSaver)
        progressHandler.postDelayed(progressSaver, 60000L)
    }
    override fun onPause() {
        saveProgress()
        super.onPause()
    }
    override fun onStop() {
        activeDlnaBrowser?.cancel()
        saveProgress()
        progressHandler.removeCallbacks(progressSaver)
        releasePlayer()
        clearSmbAccess()
        if (afrListenerRegistered) {
            afrDisplayManager.unregisterDisplayListener(afrListener)
            afrListenerRegistered = false
        }
        clearAfrPreference()
        super.onStop()
    }

    // Plex streaming URLs can carry changing tokens, while display titles can vary.
    // Prefer a stable Plex media/part identifier from the path or caller metadata.
    private fun identityFor(u: Uri, source: Intent?): String {
        val path = u.path.orEmpty()
        val plexId = Regex("/(?:library/)?(?:parts|metadata|media)/([0-9]+)").find(path)
            ?.groupValues?.get(1)
        if (plexId != null) return "plex:$plexId"
        val callerId = listOf("media_id", "ratingKey", "rating_key", "metadata_id", "key")
            .firstNotNullOfOrNull { key -> source?.getStringExtra(key)?.takeIf { it.isNotBlank() } }
        if (callerId != null) return "media:$callerId"
        // Ignore ephemeral URL query parameters (tokens, auth, timestamps).
        // Do not use title as the primary identity: titles can differ across launches.
        return "url:${u.scheme}://${u.authority}${u.path}"
    }

    private fun progressKey(u: Uri): String {
        val identity = activeIdentity ?: identityFor(u, null)
        if (cachedProgressIdentity == identity) cachedProgressKey?.let { return it }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(identity.toByteArray(Charsets.UTF_8))
        val key = digest.joinToString("") { "%02x".format(it) }
        cachedProgressIdentity = identity
        cachedProgressKey = key
        return key
    }

    private fun startingPosition(u: Uri, source: Intent?): Long {
        // Plezy sends from_start=true for "Play from beginning" and omits
        // position/startfrom entirely. Do not load an old local bookmark then.
        // This flag is also used by VLC-style external-player intents.
        if (source?.getBooleanExtra("from_start", false) == true) {
            externalStartPosition = 0L
            return 0L
        }
        val supplied = listOf("position", "startfrom", "extra_position", "start_position", "startPosition", "resume_position", "resumePosition")
            .firstNotNullOfOrNull { key ->
                if (source?.hasExtra(key) == true) {
                    when (val v = source.extras?.get(key)) {
                        is Number -> v.toLong()
                        is String -> v.toLongOrNull()
                        else -> null
                    }
                } else null
            }
        externalStartPosition = supplied?.coerceAtLeast(0L) ?: 0L
        // Prefer the position explicitly supplied by Plezy. Fall back to
        // LitePlayer's local bookmark only when no start policy was supplied.
        return when {
            supplied != null && supplied > 0L -> supplied
            else -> restoredPosition(u)
        }
    }

    private fun restoredPosition(u: Uri): Long =
        getSharedPreferences("playback_progress", MODE_PRIVATE).getLong(progressKey(u), 0L)

    private fun clearProgress() {
        uri?.let { getSharedPreferences("playback_progress", MODE_PRIVATE).edit().remove(progressKey(it)).apply() }
    }

    private fun saveProgress() {
        val u = uri ?: return
        val p = player ?: return
        val duration = p.duration
        if (duration > 0 && duration != C.TIME_UNSET) lastKnownDuration = duration
        if (ended || p.playbackState == Player.STATE_ENDED) {
            clearProgress()
        } else if (p.currentPosition > 0L) {
            val prefs = getSharedPreferences("playback_progress", MODE_PRIVATE)
                val key = progressKey(u)
                val pos = p.currentPosition
                if (prefs.getLong(key, -1L) != pos) prefs.edit().putLong(key, pos).apply()
        }
    }

    // Report back to the calling app (Plezy, MX Player-style and VLC-style results).
    override fun finish() {
        saveProgress()
        if (launchedExternally) {
            val pos = (player?.currentPosition ?: position)
                .takeIf { it > 0L } ?: uri?.let { restoredPosition(it) } ?: 0L
            val dur = player?.duration?.takeIf { it > 0 && it != C.TIME_UNSET } ?: lastKnownDuration
            // Plezy's Android ExternalPlayerChannel recognizes playback_completion
            // only when the result action is the MX Player result action. A VLC
            // result action with end_by is treated as an ordinary stop instead.
            setResult(RESULT_OK, Intent("com.mxtech.intent.result.VIEW").apply {
                putExtra("end_by", if (ended) "playback_completion" else "user")
                putExtra("position", pos.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt())
                putExtra("playback_position", pos)
                putExtra("duration", dur.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt())
                // Preserve VLC-compatible extras for other external launchers.
                putExtra("extra_position", pos)
                putExtra("extra_duration", dur)
            })
        }
        super.finish()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        player?.let { position = it.currentPosition; playWhenReady = it.playWhenReady }
        out.putString("uri", uri?.toString())
        out.putLong("pos", position)
        out.putBoolean("play", playWhenReady)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyImmersive(newConfig)
    }

    private fun startPlayer() {
        val u = uri ?: return
        if (player != null) return
        manualAudioChoice = false
        lastAutoAudioKey = null
        openButton.visibility = View.GONE
        homePanel.visibility = View.GONE

        val passthroughEnabled = getSharedPreferences("settings", MODE_PRIVATE).getBoolean("audioPassthrough", true)
        audioDecoderName = "not reported"
        audioInputFormat = "not selected"
        // For Auto passthrough, exclude the FFmpeg extension audio decoder.
        // The Android core audio renderer can send encoded audio to DefaultAudioSink
        // when the HDMI route advertises support; it may still decode to PCM otherwise.
        // The PCM mode retains its separately configured audio sink.
        val factory: DefaultRenderersFactory = if (passthroughEnabled) {
            // Shield TV / HDMI: Nova's "Force passthrough" works even when
            // Android's reported HDMI capabilities are incomplete. Tell the
            // Media3 audio sink which compressed formats to attempt directly.
            // Use the no-context builder deliberately: a context-backed sink
            // re-queries Android's capabilities and ignores this override.
            object : DefaultRenderersFactory(this@MainActivity) {
                override fun buildAudioSink(
                    context: android.content.Context,
                    enableFloatOutput: Boolean,
                    enableAudioOutputPlaybackParams: Boolean
                ): AudioSink {
                    val forced = AudioCapabilities(
                        intArrayOf(
                            C.ENCODING_PCM_16BIT,
                            C.ENCODING_AC3,
                            C.ENCODING_E_AC3,
                            C.ENCODING_E_AC3_JOC,
                            C.ENCODING_DTS,
                            C.ENCODING_DTS_HD,
                            C.ENCODING_DOLBY_TRUEHD
                        ),
                        8
                    )
                    // Diagnose SMB-only AC-3/DTS-HD AudioTrack (-6) failure.
                    // Use Android's default HDMI route instead of the custom
                    // IEC carrier wrapper. Keep the established Plezy sink
                    // completely unchanged. This is a compatibility test:
                    // supported formats may passthrough, others may decode.
                    if (u.scheme == "smb") {
                        return DefaultAudioSink.Builder(this@MainActivity)
                            .setEnableFloatOutput(false)
                            .build()
                    }
                    return DefaultAudioSink.Builder(this@MainActivity)
                        .setAudioOutputProvider(
                            IecAudioOutputProvider(
                                AudioTrackAudioOutputProvider.Builder(this@MainActivity).build()
                            )
                        )
                        .setEnableFloatOutput(false)
                        .build()
                }
            }.apply {
                // Keep MediaCodec video rendering unchanged; don't let the
                // FFmpeg extension turn compressed audio into PCM first.
                setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
                setEnableDecoderFallback(true)
                setEnableAudioFloatOutput(false)
            }
        } else {
            object : DefaultRenderersFactory(this@MainActivity) {
                override fun buildAudioSink(
                    context: android.content.Context,
                    enableFloatOutput: Boolean,
                    enableAudioOutputPlaybackParams: Boolean
                ): AudioSink {
                    return DefaultAudioSink.Builder()
                        .setAudioCapabilities(AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES)
                        .build()
                }
            }.apply {
                setEnableDecoderFallback(true)
            }
        }

        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val loadControl = DefaultLoadControl.Builder()
            // Increase buffering only for SMB videos; leave Plezy and other playback unchanged.
            .setBufferDurationsMs(
                60_000,
                120_000,
                2_500,
                10_000
            )
            .setTargetBufferBytes(64 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        val builder = ExoPlayer.Builder(this, factory)
            .setLoadControl(loadControl)
        if (u.scheme == "smb") {
            val access = smbAccess
            if (access == null) {
                Toast.makeText(this, "Reconnect to your SMB share", Toast.LENGTH_LONG).show()
                showHome()
                return
            }
            builder.setMediaSourceFactory(DefaultMediaSourceFactory(access.factory())) 
        } else if (dlnaPlayback) {
            val http = androidx.media3.datasource.DefaultHttpDataSource.Factory()
                .setConnectTimeoutMs(15000)
                .setReadTimeoutMs(30000)
            builder.setMediaSourceFactory(DefaultMediaSourceFactory(http))
        }
        player = builder
            .setAudioAttributes(audioAttrs, true)
            .build()
            .also {
                it.setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
                it.setVideoFrameMetadataListener(frameListener)
                it.addListener(listener)
                it.addAnalyticsListener(audioAnalytics)
                playerView.player = it
                restoreSubtitleStyleAfterRefresh()
                it.setMediaItem(buildMediaItemWithSubtitles(u))
                if (position > 0L) it.seekTo(position)
                it.playWhenReady = playWhenReady
                it.prepare()
                // No playback-state callback is permitted to show controls.
            }
    }

    // Follow Just Player's MediaItem.SubtitleConfiguration approach for subtitles
    // explicitly supplied by the launching app. Embedded MKV subtitles are handled
    // automatically by Media3 and require no additional configuration.
    private fun buildMediaItemWithSubtitles(videoUri: Uri): MediaItem {
        // Subtitle files supplied by the launching app are ignored. Only subtitles built into
        // the video are used, so any double lines should stop if the extra file was the cause.
        return MediaItem.fromUri(videoUri)
    }

    private fun releasePlayer() {
        if (::playerView.isInitialized) playerView.removeCallbacks(commitHeldSeek)
        heldSeekPlayer = null
        heldSeekTarget = -1L
        lastRemoteTarget = -1L
        lastRemoteSeekKey = KeyEvent.KEYCODE_UNKNOWN
        saveProgress()
        player?.let {
            position = it.currentPosition
            if (it.duration > 0 && it.duration != C.TIME_UNSET) lastKnownDuration = it.duration
            playWhenReady = it.playWhenReady
            it.release()
        }
        referenceScalerEnabled = false
        applyRefliteScaler()
        referenceScalerEnabled = getSharedPreferences("reflite_video", MODE_PRIVATE)
            .getBoolean("neural_enabled", false)
        activeHdrUpscale = getSharedPreferences("reflite_video", MODE_PRIVATE).getBoolean("hdr_upscale", true)
        ShiningPresentation.enhanced = getSharedPreferences("reflite_video", MODE_PRIVATE).getBoolean("shining_enhanced", true)
        currentVideoFormat = null
        player = null
        playerView.player = null
        videoFps = 0f
        lastFrameRateSurface = null
        lastRequestedFrameRate = 0f
        applyHdr(null)
    }

    // ---- Info readout (shows for a few seconds so you can see what is happening) --------------

    private fun showInfo() {
        val hz = window.decorView.display?.refreshRate ?: 0f
        val src = if (videoFps > 0f) String.format(Locale.US, "%.3f fps", videoFps) else "unknown"
        val sb = StringBuilder(String.format(Locale.US, "Video: %s  |  Screen: %.1f Hz", src, hz))
        player?.audioFormat?.let { f ->
            val codec = f.sampleMimeType?.substringAfter('/') ?: "?"
            val ch = if (f.channelCount > 0) "  ${f.channelCount}ch" else ""
            sb.append("\nAudio: ").append(codec).append(ch)
        }
        sb.append("\nOutput can pass through: ").append(passthroughSupport())
        infoText.text = sb.toString()
        infoText.visibility = View.VISIBLE
        infoText.removeCallbacks(hideInfo)
        infoText.postDelayed(hideInfo, 8000)
    }

    // Which bitstream formats the connected audio output (HDMI, USB, ...) accepts untouched.
    private fun passthroughSupport(): String {
        if (Build.VERSION.SDK_INT < 29) return "unknown (needs Android 10+)"
        val attrs = android.media.AudioAttributes.Builder()
            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE)
            .build()
        val formats = listOf(
            "AC3" to AudioFormat.ENCODING_AC3,
            "E-AC3" to AudioFormat.ENCODING_E_AC3,
            "DTS" to AudioFormat.ENCODING_DTS,
            "DTS-HD" to AudioFormat.ENCODING_DTS_HD,
            "TrueHD" to AudioFormat.ENCODING_DOLBY_TRUEHD
        )
        val ok = formats.filter { (_, enc) ->
            val f = AudioFormat.Builder()
                .setEncoding(enc)
                .setSampleRate(48000)
                .setChannelMask(AudioFormat.CHANNEL_OUT_5POINT1)
                .build()
            AudioTrack.isDirectPlaybackSupported(f, attrs)
        }.map { it.first }
        return if (ok.isEmpty()) "none (audio is decoded)" else ok.joinToString(", ")
    }

    private var audioRecoveryAttempted = false
    private var manualAudioChoice = false
    private var lastAutoAudioKey: String? = null

    private fun audioQuality(f: Format): Int {
        val mime = f.sampleMimeType.orEmpty().lowercase(Locale.US)
        val codec = f.codecs.orEmpty().lowercase(Locale.US)
        val tier = when {
            "dts.hd" in mime || "dts-hd" in codec -> 700
            "truehd" in mime || "mlp" in mime -> 720
            "flac" in mime || "alac" in mime || "raw" in mime -> 600
            "eac3" in mime || "e-ac3" in mime -> 400
            "dts" in mime -> 350
            "ac3" in mime -> 300
            else -> 100
        }
        val commentary = f.label.orEmpty().lowercase(Locale.US).let {
            "commentary" in it || "description" in it || "descriptive" in it
        }
        val languageBonus = if (f.language.equals("en", true) || f.language?.startsWith("en-", true) == true) 2000 else 0
        return languageBonus + tier + f.channelCount.coerceAtLeast(0).coerceAtMost(8) * 5 - if (commentary) 3000 else 0
    }

    // Only one subtitle track may be shown at a time. If the file has embedded subtitles and the
    // launching app also supplies a subtitle file, or a file has forced + full tracks, Media3 can
    // select several at once and they render on top of each other. Keep one: the launcher's file
    // first, then a normal (non-forced) track. Single choices made by the user are left alone.
    private fun selectSingleTextTrackIfNeeded(tracks: Tracks) {
        val p = player ?: return
        val selected = tracks.groups.flatMap { group ->
            if (group.type != C.TRACK_TYPE_TEXT) emptyList() else
                (0 until group.length).filter { group.isTrackSelected(it) }
                    .map { index -> Triple(group, index, group.getTrackFormat(index)) }
        }
        if (selected.size <= 1) return
        val best = selected.minByOrNull { (_, _, f) ->
            when {
                f.label == EXTERNAL_SUB_LABEL -> 0
                (f.selectionFlags and C.SELECTION_FLAG_FORCED) == 0 -> 1
                else -> 2
            }
        } ?: return
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(best.first.mediaTrackGroup, listOf(best.second)))
            .build()
    }

    private fun selectBestAudioIfNeeded(tracks: Tracks) {
        if (manualAudioChoice) return
        val choices = tracks.groups.flatMap { group ->
            if (group.type != C.TRACK_TYPE_AUDIO) emptyList() else
                (0 until group.length).filter { group.isTrackSupported(it) }
                    .map { index -> Triple(group, index, audioQuality(group.getTrackFormat(index))) }
        }
        val best = choices.maxByOrNull { it.third } ?: return
        val key = "${best.first.mediaTrackGroup.id}:${best.second}"
        if (key == lastAutoAudioKey) return
        lastAutoAudioKey = key
        player?.trackSelectionParameters = player!!.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(best.first.mediaTrackGroup, listOf(best.second)))
            .build()
    }

    private fun showAudioTracksDialog() {
        val current = player ?: return
        val choices = current.currentTracks.groups.flatMap { group ->
            if (group.type != C.TRACK_TYPE_AUDIO) emptyList() else
                (0 until group.length).filter { group.isTrackSupported(it) }
                    .map { index -> Pair(group, index) }
        }
        if (choices.isEmpty()) {
            showAudioModeDialog()
            return
        }
        val labels = choices.map { (group, index) ->
            val f = group.getTrackFormat(index)
            "${f.language ?: "Unknown"} · ${f.label ?: f.sampleMimeType ?: "Audio"} · ${f.channelCount}ch"
        }.toTypedArray()
        val selected = choices.indexOfFirst { (group, index) -> group.isTrackSelected(index) }
        AlertDialog.Builder(this).setTitle("Audio tracks")
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                val (group, index) = choices[which]
                manualAudioChoice = true
                current.trackSelectionParameters = current.trackSelectionParameters.buildUpon()
                    .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, listOf(index)))
                    .build()
                dialog.dismiss()
                scheduleHide()
            }
            .setNeutralButton("Auto best") { _, _ ->
                manualAudioChoice = false
                lastAutoAudioKey = null
                current.trackSelectionParameters = current.trackSelectionParameters.buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_AUDIO).build()
                selectBestAudioIfNeeded(current.currentTracks)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showAudioModeDialog() {
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val current = if (prefs.getBoolean("audioPassthrough", true)) 0 else 1
        AlertDialog.Builder(this)
            .setTitle("Audio output")
            .setSingleChoiceItems(arrayOf("Auto passthrough (when supported)", "Decode to PCM (no passthrough)"), current) { dialog, which ->
                val enabled = which == 0
                prefs.edit().putBoolean("audioPassthrough", enabled).apply()
                dialog.dismiss()
                // Recreate the player so the selected output mode takes effect immediately.
                player?.let {
                    position = it.currentPosition
                    playWhenReady = it.playWhenReady
                    releasePlayer()
                    startPlayer()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // The controller is not attached until the user explicitly requests it. This avoids
    // the initial PlayerView controller flash during prepare/buffering/track changes.
    private fun concealControls(reason: String = "timeout/back") {
        playerView.removeCallbacks(hideControls)
        playerView.useController = false
        controlPanel.removeCallbacks(toolbarTicker)
        controlPanel.visibility = View.GONE
        subtitleButton.visibility = View.GONE
        revealControls.visibility = View.VISIBLE
    }

    private fun revealControls() {
        revealControls.visibility = View.GONE
        controlPanel.visibility = View.VISIBLE
        controlPanel.removeCallbacks(toolbarTicker)
        toolbarTicker.run()
        refreshPlayButton()
        subtitleButton.visibility = View.VISIBLE
        // TV D-pad: OK must focus Play/Pause, never the rewind button.
        playPauseButton.isFocusableInTouchMode = true
        playPauseButton.requestFocus()
        scheduleHide()
    }

    private fun scheduleHide() {
        playerView.removeCallbacks(hideControls)
        playerView.postDelayed(hideControls, 3000L)
    }

    private val toolbarTicker = object : Runnable {
        override fun run() {
            if (controlPanel.visibility != View.VISIBLE) return
            val active = player ?: return
            val duration = active.duration
            val pos = active.currentPosition.coerceAtLeast(0L)
            findViewById<android.widget.TextView>(R.id.toolbarElapsed).text = formatSeekTime(pos)
            findViewById<android.widget.TextView>(R.id.toolbarDuration).text = if (duration > 0) formatSeekTime(duration) else "--:--"
            findViewById<android.widget.ProgressBar>(R.id.toolbarProgress).progress = if (duration > 0) (1000.0 * pos / duration).toInt().coerceIn(0,1000) else 0
            controlPanel.postDelayed(this, 500L)
        }
    }

    private fun refreshPlayButton() {
        playPauseButton.text = if (player?.playWhenReady == true) "Pause" else "Play"
        playPauseButton.setCompoundDrawablesWithIntrinsicBounds(0, if (player?.playWhenReady == true) R.drawable.toolbar_playpausebutton else R.drawable.toolbar_play, 0, 0)
    }

    private fun formatSeekTime(ms: Long): String {
        val total = ms.coerceAtLeast(0L) / 1000L
        val h = total / 3600L
        val m = (total / 60L) % 60L
        val sec = total % 60L
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
            else String.format(Locale.US, "%02d:%02d", m, sec)
    }

    // Seek feedback is independent of the hidden player controls. Repeated
    // remote presses refresh this lightweight overlay without displaying menus.
    private fun seekRelative(seconds: Int) {
        val active = player ?: return
        val duration = active.duration.takeIf { it > 0 && it != C.TIME_UNSET }
        val target = (active.currentPosition + seconds * 1000L)
            .coerceAtLeast(0L)
            .let { if (duration != null) it.coerceAtMost(duration) else it }
        lastRemoteTarget = target
        active.seekTo(target)
        showSeekFeedback(target,duration)
    }

    private fun showSeekFeedback(target: Long, duration: Long?) {
        seekTimeLabel.text = if (duration != null)
            "${formatSeekTime(target)} / ${formatSeekTime(duration)}"
        else formatSeekTime(target)
        seekProgressBar.progress = if (duration != null)
            ((target.toDouble() / duration.toDouble()) * seekProgressBar.max)
                .roundToInt().coerceIn(0, seekProgressBar.max)
        else 0
        seekIndicator.visibility = View.VISIBLE
        seekIndicator.removeCallbacks(hideSeekIndicator)
        seekIndicator.postDelayed(hideSeekIndicator, 1800L)
    }

    // Return to Plezy on external playback; return to LitePlayer home for local playback.
    private fun exitToCaller() {
        // Back on the standalone home screen must leave the app, not re-open home.
        if (homePanel.visibility == View.VISIBLE) {
            finish()
            return
        }
        saveProgress()
        player?.playWhenReady = false
        if (launchedExternally) {
            // Release Media3 synchronously before returning control to Plezy,
            // preventing audio from lingering after the external activity closes.
            releasePlayer()
            finish()
        } else {
            // A standalone SMB video must return to its containing folder.
            // The old implementation unconditionally called showHome().
            val previousUri = uri
            val smbFolder = if (previousUri?.scheme == "smb") lastSmbFolder else null
            val returnToDlna = dlnaPlayback
            dlnaPlayback = false
            showHome()
            if (returnToDlna && activeDlnaBrowser?.resume() == true) return
            if (smbFolder != null && smbAccess != null) {
                browseSmb(smbFolder)
            }
        }
    }

    // Catch remote Back before the player view or its controls can consume it.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (controlPanel.visibility == View.VISIBLE) {
                    concealControls("Back: hide playback controls")
                } else {
                    exitToCaller()
                }
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    @Deprecated("Handled explicitly for Android TV remote Back")
    override fun onBackPressed() {
        if (controlPanel.visibility == View.VISIBLE) concealControls("Back")
        else exitToCaller()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // Home is a normal TV menu, not a playback surface.
        if (homePanel.visibility == View.VISIBLE) return super.onKeyDown(keyCode, event)
        // With the overlay hidden, LEFT/RIGHT seek without showing controls.
        // When controls are open, retain standard D-pad navigation and focus.
        if (controlPanel.visibility != View.VISIBLE) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    seekFromRemote(keyCode, event.repeatCount, -seekBackSeconds)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    seekFromRemote(keyCode, event.repeatCount, seekForwardSeconds)
                    return true
                }
            }
        }
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            // dispatchKeyEvent handles Down once; avoid duplicate navigation.
            return true
        }

        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            if (controlPanel.visibility != View.VISIBLE) {
                revealControls()
                return true
            }
        }
        if (controlPanel.visibility == View.VISIBLE) scheduleHide()
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            finishHeldSeek()
            lastRemoteSeekKey = KeyEvent.KEYCODE_UNKNOWN
            if (controlPanel.visibility != View.VISIBLE) return true
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun showHome() {
        if (player != null) releasePlayer()
        uri = null
        activeIdentity = null
        cachedProgressIdentity = null
        cachedProgressKey = null
        position = 0L
        ended = false
        seekIndicator.removeCallbacks(hideSeekIndicator)
        seekIndicator.visibility = View.GONE
        playerView.removeCallbacks(hideControls)
        controlPanel.removeCallbacks(toolbarTicker)
        controlPanel.visibility = View.GONE
        subtitleButton.visibility = View.GONE
        revealControls.visibility = View.GONE
        openButton.visibility = View.GONE
        homePanel.visibility = View.VISIBLE
        findViewById<Button>(R.id.networkFilesButton).requestFocus()
    }

    private var dlnaPlayback = false
    private var activeDlnaBrowser: DlnaBrowser? = null
    private fun openStandalone(next: Uri, fromDlna: Boolean = false) {
        dlnaPlayback = fromDlna
        rememberRecent(next)
        launchedExternally = false
        homePanel.visibility = View.GONE
        concealControls("standalone playback")
        audioRecoveryAttempted = false
        uri = next
        activeIdentity = identityFor(next, null)
        position = restoredPosition(next)
        playWhenReady = true
        ended = false
        startPlayer()
        if (next.scheme == "smb") {
            // A stalled SMB data source can remain BUFFERING without raising a
            // PlaybackException. Report it rather than leaving a black screen.
            val started = player
            playerView.postDelayed({
                if (!isFinishing && !isDestroyed && started != null &&
                    player === started && uri == next && !started.isPlaying &&
                    started.playbackState != Player.STATE_READY) {
                    val state = when (started.playbackState) {
                        Player.STATE_IDLE -> "Idle"
                        Player.STATE_BUFFERING -> "Buffering"
                        Player.STATE_ENDED -> "Ended"
                        else -> "Unknown"
                    }
                    val cause = (started.playerError?.message ?: "No Media3 error reported") +
                        "\n" + SmbAccess.networkStatus()
                    AlertDialog.Builder(this)
                        .setTitle("Network playback has not started")
                        .setMessage("File: ${next.lastPathSegment.orEmpty()}\n" +
                            "Player state: ${state}\nDetails: ${cause}")
                        .setPositiveButton("Back to folder") { _, _ -> exitToCaller() }
                        .setNegativeButton("Keep trying", null)
                        .show()
                }
            }, 15_000L)
        }
    }

    private fun promptForUrl() {
        val input = EditText(this).apply {
            hint = "https://example.com/movie.mkv"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
        }
        AlertDialog.Builder(this).setTitle("Open stream URL")
            .setView(input)
            .setPositiveButton("Play") { _, _ ->
                val value = input.text.toString().trim()
                val parsed = Uri.parse(value)
                if ((parsed.scheme == "https" || parsed.scheme == "http") && !parsed.host.isNullOrBlank()) {
                    openStandalone(parsed)
                } else Toast.makeText(this, "Enter a valid http:// or https:// URL", Toast.LENGTH_LONG).show()
            }
            .setNegativeButton("Cancel", null).show()
    }

    // Record only files explicitly selected by the user. Never retain Plezy tokens.
    private fun rememberRecent(chosen: Uri) {
        if (chosen.scheme !in listOf("content","file","smb","http","https")) return
        if (chosen.userInfo != null || chosen.encodedQuery != null || chosen.fragment != null) return
        if (chosen.scheme in listOf("http","https") && chosen.path.orEmpty().contains("/library/parts/", true)) return

        val prefs = getSharedPreferences("recent_files", MODE_PRIVATE)
        val current = runCatching { JSONArray(prefs.getString("items", "[]")) }.getOrDefault(JSONArray())
        val next = JSONArray()
        val name = runCatching {
            contentResolver.query(chosen, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull() ?: chosen.lastPathSegment ?: "Video"
        next.put(JSONObject().put("uri", chosen.toString()).put("name", name))
        for (i in 0 until current.length()) {
            val entry = current.optJSONObject(i) ?: continue
            if (entry.optString("uri") != chosen.toString() && next.length() < 8) next.put(entry)
        }
        prefs.edit().putString("items", next.toString()).apply()
    }

    private fun reopenRecent(next: Uri) {
        if (next.scheme != "smb") { openStandalone(next); return }
        val pending = AlertDialog.Builder(this).setMessage("Reconnecting to network video…").setCancelable(false).create()
        pending.show()
        val existing = smbAccess
        Thread {
            var selected: SmbAccess? = null
            if (existing != null && runCatching { existing.probeVideo(next.toString()) }.isSuccess) selected = existing
            if (selected == null) {
                for (mode in listOf("anonymous","guest","empty-ntlm","nova-guest")) {
                    val trial = runCatching { SmbAccess("", "", authMode = mode) }.getOrNull() ?: continue
                    if (runCatching { trial.probeVideo(next.toString()) }.isSuccess) { selected = trial; break }
                    trial.disconnect()
                }
            }
            val access = selected
            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    if (access != null && access !== existing) Thread { access.disconnect() }.start()
                    return@runOnUiThread
                }
                pending.dismiss()
                if (access == null) {
                    Toast.makeText(this, "Reconnect through Network shares to enter credentials", Toast.LENGTH_LONG).show()
                } else {
                    installSmbAccess(access)
                    lastSmbFolder = next.toString().substringBeforeLast('/') + "/"
                    openStandalone(next)
                }
            }
        }.start()
    }
    private fun rememberExternalRecent(u: Uri, source: Intent) {
        val id = progressKey(u)
        val name = listOf("title","extra_title","display_name","android.intent.extra.TITLE")
            .firstNotNullOfOrNull { key -> (source.extras?.get(key) as? String)?.takeIf { it.isNotBlank() } }
            ?: u.lastPathSegment?.takeIf { it.contains(".") } ?: "External video"
        val prefs = getSharedPreferences("recent_files", MODE_PRIVATE)
        val current = runCatching { JSONArray(prefs.getString("items", "[]")) }.getOrDefault(JSONArray())
        val next = JSONArray()
        val entry = JSONObject().put("external", true).put("id", id).put("name", name.take(200))
        callingPackage?.let { entry.put("caller", it) }
        next.put(entry)
        for (i in 0 until current.length()) {
            val old = current.optJSONObject(i) ?: continue
            if (old.optString("id") != id && next.length() < 8) next.put(old)
        }
        prefs.edit().putString("items", next.toString()).apply()
    }

    private fun openExternalRecent(entry: JSONObject) {
        val caller = entry.optString("caller")
        val launch = if (caller.isNotBlank()) packageManager.getLeanbackLaunchIntentForPackage(caller)
            ?: packageManager.getLaunchIntentForPackage(caller) else null
        AlertDialog.Builder(this).setTitle(entry.optString("name"))
            .setMessage("Open the video again in its original app to obtain a fresh playback session. Your local resume bookmark is retained.")
            .setPositiveButton("OK") { _, _ -> if (launch != null) runCatching { startActivity(launch) } }
            .show()
    }

    private fun showRecents() {
        val saved = getSharedPreferences("recent_files", MODE_PRIVATE).getString("items", "[]")
        val items = runCatching { JSONArray(saved) }.getOrDefault(JSONArray())
        if (items.length() == 0) {
            Toast.makeText(this, "No recent files yet", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = Array(items.length()) { items.optJSONObject(it)?.optString("name").orEmpty() }
        AlertDialog.Builder(this).setTitle("Recent files")
            .setItems(labels) { _, index ->
                val path = items.optJSONObject(index)?.optString("uri").orEmpty()
                val entry = items.optJSONObject(index)
                if (entry?.optBoolean("external") == true) openExternalRecent(entry)
                else if (path.isNotBlank()) reopenRecent(Uri.parse(path))
            }.setNegativeButton("Cancel", null).show()
    }

    // Discover SMB hosts on the same local IPv4 subnet, without requiring
    // server addresses, SMB prefixes or a third-party file manager.
    // TCP 445 discovery is used because Android TV has no general SMB discovery API.
    private fun scanForSmb() {
        suppressLocalPickerUntil = SystemClock.uptimeMillis() + 4000L
        val cancelled = AtomicBoolean(false)
        val progress = AlertDialog.Builder(this)
            .setTitle("Find network computers")
            .setMessage("Scanning your local network for SMB shares…")
            .setNegativeButton("Cancel") { _, _ -> cancelled.set(true) }
            .create()
        progress.setOnCancelListener { cancelled.set(true) }
        progress.show()
        Thread {
            val result = runCatching {
                val prefixes = linkedSetOf<String>()
                val interfaces = NetworkInterface.getNetworkInterfaces()
                while (interfaces.hasMoreElements()) {
                    val nic = interfaces.nextElement()
                    if (!nic.isUp || nic.isLoopback || nic.isVirtual ||
                        nic.name.startsWith("tun") || nic.name.startsWith("tap")) continue
                    val addresses = nic.inetAddresses
                    while (addresses.hasMoreElements()) {
                        val address = addresses.nextElement()
                        if (address is Inet4Address && address.isSiteLocalAddress) {
                            val parts = address.hostAddress?.split('.') ?: continue
                            if (parts.size == 4) {
                                prefixes.add(parts.take(3).joinToString("."))
                            }
                        }
                    }
                }
                if (prefixes.isEmpty()) throw IllegalStateException(
                    "No local IPv4 network found. Check Shield Ethernet or Wi-Fi."
                )
                val candidates = prefixes.take(2).flatMap { prefix ->
                    (1..254).map { host -> prefix + "." + host }
                }
                val pool = Executors.newFixedThreadPool(28)
                try {
                    val tasks = candidates.map { ip -> Callable {
                        if (cancelled.get()) null
                        else try {
                            Socket().use { socket ->
                                socket.connect(InetSocketAddress(ip, 445), 260)
                                ip
                            }
                        } catch (_: Exception) { null }
                    } }
                    val futures = pool.invokeAll(tasks, 13L, TimeUnit.SECONDS)
                    futures.mapNotNull { future ->
                        if (future.isCancelled) null
                        else runCatching { future.get() }.getOrNull()
                    }.sortedWith(compareBy { ip ->
                        ip.split('.').map { it.toIntOrNull() ?: 0 }
                            .fold(0L) { acc, octet -> acc * 256 + octet }
                    })
                } finally {
                    pool.shutdownNow()
                }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                progress.dismiss()
                if (cancelled.get()) return@runOnUiThread
                result.onFailure { problem ->
                    AlertDialog.Builder(this)
                        .setTitle("Network scan unavailable")
                        .setMessage(problem.message ?: "Unable to scan this network.")
                        .setPositiveButton("Enter address") { _, _ -> connectSmb() }
                        .setNegativeButton("Cancel", null).show()
                }.onSuccess { hosts ->
                    if (hosts.isEmpty()) {
                        AlertDialog.Builder(this)
                            .setTitle("No SMB computers found")
                            .setMessage("No device responded on SMB port 445 on this local network. You can still enter a computer name or IP address.")
                            .setPositiveButton("Enter address") { _, _ -> connectSmb() }
                            .setNeutralButton("Scan again") { _, _ -> scanForSmb() }
                            .setNegativeButton("Cancel", null).show()
                    } else {
                        AlertDialog.Builder(this)
                            .setTitle("Choose your computer or NAS")
                            .setItems(hosts.toTypedArray()) { _, selection ->
                                openDiscoveredSmb(hosts[selection])
                            }
                            .setPositiveButton("Enter address") { _, _ -> connectSmb() }
                            .setNeutralButton("Scan again") { _, _ -> scanForSmb() }
                            .setNegativeButton("Cancel", null).show()
                    }
                }
            }
        }.start()
    }

    // First attempt the same one-click flow users expect from a network browser.
    // No password prompt unless the server explicitly rejects anonymous access.
    private fun openDiscoveredSmb(host: String) {
        val folder = "smb://${host}/"
        val progress = AlertDialog.Builder(this)
            .setMessage("Opening shared folders…")
            .setCancelable(false).create()
        progress.show()
        Thread {
            // Nova Video Player's JcifsUtils uses
            // BaseContext.withGuestCrendentials() when no credentials were entered.
            // This is SMB session authentication, not a request to enable the
            // built-in Windows Guest account. Close failed contexts immediately.
            val attempts = listOf("nova-guest")
            var success: SmbAccess? = null
            var listing: List<Pair<String, Boolean>>? = null
            val problems = mutableListOf<String>()
            for (mode in attempts) {
                var trial: SmbAccess? = null
                val result = runCatching {
                    val access = SmbAccess("", "", authMode = mode)
                    trial = access
                    val entries = access.entries(folder)
                    access to entries
                }
                result.onSuccess { pair ->
                    success = pair.first
                    listing = pair.second
                }.onFailure { ex ->
                    trial?.disconnect()
                    val reason = generateSequence(ex as Throwable?) { it.cause }
                        .take(4)
                        .joinToString(" → ") { cause ->
                            "${cause.javaClass.simpleName}: ${cause.message.orEmpty()}"
                        }
                    problems.add("${mode}: ${reason.take(550)}")
                }
                if (success != null) break
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) {
                    progress.dismiss()
                    return@runOnUiThread
                }
                progress.dismiss()
                val access = success
                if (access != null) {
                    installSmbAccess(access)
                    browseSmb(folder, listing)
                } else {
                    AlertDialog.Builder(this)
                        .setTitle("Cannot list shared folders")
                        .setMessage("The computer was found, but SMB share enumeration failed.\n\n" +
                            problems.joinToString("\n\n").take(1100))
                        .setPositiveButton("Use Windows login") { _, _ -> connectSmb(host) }
                        .setNeutralButton("Scan again") { _, _ -> scanForSmb() }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            }
        }.start()
    }

    private fun connectSmb(prefillHost: String = "") {
        val prefs = getSharedPreferences("smb_connection", MODE_PRIVATE)
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 12, 36, 12)
        }
        val server = EditText(this).apply {
            hint = "Computer name or IP address"
            setSingleLine(true)
            setText(if (prefillHost.isNotBlank()) prefillHost else prefs.getString("share", ""))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val username = EditText(this).apply {
            hint = "Windows username (blank for anonymous)"
            setSingleLine(true)
            setText(prefs.getString("user", ""))
        }
        val password = EditText(this).apply {
            hint = "Windows account password (not PIN)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        fields.addView(server)
        fields.addView(username)
        fields.addView(password)
        AlertDialog.Builder(this)
            .setTitle("Connect to SMB / NAS")
            .setMessage("Leave both login fields empty for anonymous access, use guest for guest login, or enter your Windows account name and password. Windows PINs do not work for SMB.")
            .setView(fields)
            .setPositiveButton("Connect") { _, _ ->
                suppressLocalPickerUntil = SystemClock.uptimeMillis() + 2500L
                val entered = server.text.toString().trim().replace('\\', '/')
                val withScheme = if (entered.startsWith("smb://", ignoreCase = true)) entered
                                 else "smb://${entered.removePrefix("//")}"
                val folder = if (withScheme.endsWith("/")) withScheme else "${withScheme}/"
                val parsed = Uri.parse(folder)
                if (parsed.scheme != "smb" || parsed.host.isNullOrBlank() ||
                    parsed.userInfo != null) {
                    Toast.makeText(this, "Enter your computer name or IP address", Toast.LENGTH_LONG).show()
                } else {
                    val user = username.text.toString().trim()
                    // Save only the server/share path and username, never the password.
                    prefs.edit().putString("share", folder).putString("user", user).apply()
                    // jcifs-ng initializes network-dependent configuration during
                    // construction. Never initialize it on the Android UI thread.
                    val suppliedPassword = password.text.toString()
                    val pending = AlertDialog.Builder(this)
                        .setMessage("Connecting to network computer…")
                        .setCancelable(false).create()
                    pending.show()
                    Thread {
                        val connected = runCatching { SmbAccess(user, suppliedPassword) }
                        runOnUiThread {
                            if (isFinishing || isDestroyed) {
                                pending.dismiss()
                                return@runOnUiThread
                            }
                            pending.dismiss()
                            connected.onSuccess {
                                installSmbAccess(it)
                                browseSmb(folder)
                            }.onFailure { error ->
                                val details = generateSequence(error as Throwable?) { it.cause }
                                    .take(5)
                                    .joinToString("\nCaused by: ") { cause ->
                                        "${cause.javaClass.name}: ${cause.message ?: "(no message)"}"
                                    }
                                AlertDialog.Builder(this)
                                    .setTitle("SMB client initialization failed")
                                    .setMessage("Could not initialize the SMB client.\n\n" +
                                        details)
                                    .setPositiveButton("Change login") { _, _ -> connectSmb(prefillHost) }
                                    .setNegativeButton("Cancel", null).show()
                            }
                        }
                    }.start()
                }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun browseSmb(folder: String, preloadedEntries: List<Pair<String, Boolean>>? = null) {
        val access = smbAccess ?: return connectSmb()
        val pending = AlertDialog.Builder(this).setMessage("Opening network folder…")
            .setCancelable(false).create()
        pending.show()
        Thread {
            val result = runCatching { preloadedEntries ?: access.entries(folder) }
            runOnUiThread {
                if (isFinishing || isDestroyed) { pending.dismiss(); return@runOnUiThread }
                pending.dismiss()
                result.onFailure { error ->
                    val causeChain = generateSequence(error as Throwable?) { it.cause }
                        .mapNotNull { it.message }.joinToString(" | ")
                    val denied = causeChain.contains("LOGON_FAILURE", ignoreCase = true) ||
                        causeChain.contains("ACCESS_DENIED", ignoreCase = true) ||
                        causeChain.contains("authentication", ignoreCase = true) ||
                        causeChain.contains("STATUS_LOGON", ignoreCase = true)
                    val help = if (denied)
                        "The computer rejected the login. 'Everyone' sharing permission does not remove Windows account authentication. Use your Windows account password (not a PIN), or confirm that the server explicitly permits anonymous/guest access."
                    else "Check that SMB sharing is enabled and the selected computer is reachable."
                    AlertDialog.Builder(this)
                        .setTitle(if (denied) "SMB login rejected" else "SMB connection failed")
                        .setMessage("${help}\n\nDetails: ${causeChain.take(450)}")
                        .setPositiveButton("Change login") { _, _ ->
                            connectSmb(folder.substringAfter("smb://").substringBefore('/'))
                        }
                        .setNeutralButton("Retry") { _, _ -> browseSmb(folder) }
                        .setNegativeButton("Cancel", null).show()
                }.onSuccess { entries ->
                    val showUp = folder.substringAfter("smb://").trimEnd('/').contains('/')
                    val filtered = entries.filter {
                        it.second || it.first.substringAfterLast('.').lowercase() in
                            setOf("mkv", "mp4", "avi", "mov", "m4v", "ts", "m2ts", "webm", "mpg", "mpeg")
                    }
                    val labels = (if (showUp) listOf("..  Up one folder") else emptyList()) +
                        filtered.map { (name, dir) ->
                            (if (dir) "📁  " else "▶  ") + name.trimEnd('/')
                        }
                    val folderDialog = AlertDialog.Builder(this).setTitle(folder)
                        .setItems(labels.toTypedArray()) { _, which ->
                            if (showUp && which == 0) {
                                val up = folder.trimEnd('/').substringBeforeLast('/') + "/"
                                browseSmb(up)
                            } else {
                                val (name, isDir) = filtered[which - (if (showUp) 1 else 0)]
                                // Nova's SMB browser preserves ordinary spaces in
                                // child paths; only URI path delimiters need escaping.
                                // Percent-encoding every character here can produce
                                // nonexistent SMB names with jcifs-ng.
                                val childName = name.trimEnd('/')
                                    .replace("#", "%23").replace("?", "%3F")
                                val url = folder + childName + if (isDir) "/" else ""
                                if (isDir) browseSmb(url)
                                else {
                                    val verify = AlertDialog.Builder(this)
                                        .setMessage("Opening network video…")
                                        .setCancelable(false).create()
                                    verify.show()
                                    Thread {
                                        val check = runCatching { access.probeVideo(url) }
                                        runOnUiThread {
                                            if (isFinishing || isDestroyed) {
                                                verify.dismiss()
                                                return@runOnUiThread
                                            }
                                            verify.dismiss()
                                            check.onSuccess {
                                                lastSmbFolder = folder
                                                releasePlayer()
                                                openStandalone(Uri.parse(url))
                                            }.onFailure { error ->
                                                val details = generateSequence(error as Throwable?) { it.cause }
                                                    .take(5).joinToString("\nCaused by: ") {
                                                        cause -> "${cause.javaClass.simpleName}: ${cause.message.orEmpty()}"
                                                    }
                                                AlertDialog.Builder(this)
                                                    .setTitle("Cannot open network video")
                                                    .setMessage("File: ${name.trimEnd('/')}\n\n" + details.take(700))
                                                    .setPositiveButton("Back to folder") { _, _ ->
                                                        browseSmb(folder)
                                                    }
                                                    .setNegativeButton("Home", null).show()
                                            }
                                        }
                                    }.start()
                                }
                            }
                        }
                        .setPositiveButton("Back") { _, _ ->
                            if (showUp) {
                                val parent = folder.trimEnd('/').substringBeforeLast('/') + "/"
                                browseSmb(parent)
                            } else {
                                scanForSmb()
                            }
                        }
                        .setNegativeButton("Home", null).create()
                    folderDialog.setOnCancelListener {
                        if (showUp) {
                            val parent = folder.trimEnd('/').substringBeforeLast('/') + "/"
                            browseSmb(parent)
                        } else {
                            scanForSmb()
                        }
                    }
                    // Intercept the actual Android TV remote Back key in this
                    // directory dialog, instead of letting Activity exit home.
                    folderDialog.setOnKeyListener { _, keyCode, event ->
                        if (keyCode == KeyEvent.KEYCODE_BACK) {
                            if (event.action == KeyEvent.ACTION_UP) {
                                folderDialog.dismiss()
                                if (showUp) {
                                    val parent = folder.trimEnd('/').substringBeforeLast('/') + "/"
                                    browseSmb(parent)
                                } else scanForSmb()
                            }
                            true
                        } else false
                    }
                    folderDialog.show()
                }
            }
        }.start()
    }

    // ---- Subtitle size -----------------------------------------------------------------------

    // Denser spacing between Small and Medium; stored separately so older indices
    // never silently select a different size after an app upgrade.
    private val subtitleSizes = floatArrayOf(0.012f, 0.017f, 0.022f, 0.028f, 0.034f, 0.040f, 0.046f, 0.0533f, 0.070f, 0.090f)
    private val subtitleNames = arrayOf("Tiny", "Very small", "Small", "Small +", "Medium -", "Medium", "Medium +", "Large", "Extra large", "Huge")
    private fun selectedSubtitleIndex(): Int {
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        if (prefs.contains("subSizeV2")) return prefs.getInt("subSizeV2", 4).coerceIn(subtitleSizes.indices)
        if (!prefs.contains("subSize")) return 4 // Medium - is the first-run default.
        val old = prefs.getInt("subSize", 2).coerceIn(0, 6)
        return intArrayOf(0, 1, 2, 7, 8, 9, 9)[old]
    }

    private val seekChoices = intArrayOf(5, 10, 15, 20, 30, 60, 120)
    private val seekBackSeconds: Int get() = getSharedPreferences("settings", MODE_PRIVATE).getInt("seekBack", 10)
    private val seekForwardSeconds: Int get() = getSharedPreferences("settings", MODE_PRIVATE).getInt("seekForward", 30)

    private fun refreshSeekLabels() {
        rewindButton.text = "-${seekBackSeconds}s"
        forwardButton.text = "+${seekForwardSeconds}s"
    }

    private fun showSeekSettingsDialog() {
        val items = arrayOf("Rewind: ${seekBackSeconds}s", "Forward: ${seekForwardSeconds}s", "Diagnostics")
        AlertDialog.Builder(this).setTitle("Settings")
            .setItems(items) { _, which ->
                if (which == 2) {
                    val view = scalerView
                    if (view == null) {
                        AlertDialog.Builder(this).setTitle("Diagnostics").setMessage("Enable upscaling first.").setPositiveButton("OK",null).show()
                    } else {
                        AlertDialog.Builder(this).setTitle("GPU diagnostics")
                            .setMessage(view.gpuDiagnosticReport())
                            .setPositiveButton("Start / reset") { _, _ ->
                                val fps = resolvedScalerFormat()?.frameRate?.takeIf { it > 0f } ?: videoFps
                                view.startGpuDiagnostics(fps)
                            }
                            .setNeutralButton("Stop") { _, _ -> view.stopGpuDiagnostics() }
                            .setNegativeButton("Close",null).show()
                    }
                    return@setItems
                }
                val key = if (which == 0) "seekBack" else "seekForward"
                val current = if (which == 0) seekBackSeconds else seekForwardSeconds
                val labels = seekChoices.map { "${it} seconds" }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle(if (which == 0) "Rewind interval" else "Forward interval")
                    .setSingleChoiceItems(labels, seekChoices.indexOf(current)) { dialog, index ->
                        getSharedPreferences("settings", MODE_PRIVATE).edit()
                            .putInt(key, seekChoices[index]).apply()
                        refreshSeekLabels()
                        dialog.dismiss()
                        scheduleHide()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }.setNegativeButton("Cancel", null).show()
    }

    // Media3 may recreate/refresh SubtitleView styling after a player attach or cue update.
    // Reapply the persisted preference on the next frame and after the refresh settles.
    private fun restoreSubtitleStyleAfterRefresh() {
        applySubtitleSize()
        playerView.post { applySubtitleSize() }
        playerView.postDelayed({ applySubtitleSize() }, 250L)
        playerView.postDelayed({ applySubtitleSize() }, 1000L)
    }

    private fun applySubtitleSize() {
        styleNeuralSubtitleOverlay()
        val idx = selectedSubtitleIndex()
        playerView.subtitleView?.apply {
            // Preserve SRT text styling, including italics and Unicode glyphs.
            // Suppress the opaque caption background while retaining a readable outline.
            setApplyEmbeddedStyles(true)
            setApplyEmbeddedFontSizes(false)
            setStyle(CaptionStyleCompat(
                Color.WHITE,
                Color.TRANSPARENT,
                Color.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                Color.BLACK,
                null
            ))
            setFractionalTextSize(subtitleSizes[idx])
            applyCustomSubtitleStyle(this)
        }
    }

    private fun showSubtitleDialog() {
        val current = player
        if (current == null) { showSubtitleSizeDialog(); return }
        val choices = current.currentTracks.groups.flatMap { group ->
            if (group.type != C.TRACK_TYPE_TEXT) emptyList() else
                (0 until group.length).filter { group.isTrackSupported(it) }.map { Pair(group, it) }
        }
        val labels = listOf("Off", "Auto") + choices.map { (group, index) ->
            val f = group.getTrackFormat(index)
            val forced = if ((f.selectionFlags and C.SELECTION_FLAG_FORCED) != 0) " (forced)" else ""
            "${f.language ?: "Unknown"} · ${f.label ?: f.sampleMimeType ?: "Subtitle"}$forced"
        }
        val selected = choices.indexOfFirst { (group, index) -> group.isTrackSelected(index) }
        AlertDialog.Builder(this).setTitle("Subtitle tracks")
            .setSingleChoiceItems(labels.toTypedArray(), if (selected >= 0) selected + 2 else 0) { d, which ->
                val b = current.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, which == 0)
                if (which >= 2) {
                    val (group, index) = choices[which - 2]
                    b.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, listOf(index)))
                }
                current.trackSelectionParameters = b.build()
                d.dismiss()
                scheduleHide()
            }.setNeutralButton("Style") { _, _ -> showSubtitleStyleMenu() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun showSubtitleStyleMenu() {
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val names = arrayOf("Size", "Colour", "Outline / shadow", "Background", "Vertical position", "Reset style")
        AlertDialog.Builder(this).setTitle("Subtitle style").setItems(names) { _, which ->
            when (which) {
                0 -> showSubtitleSizeDialog()
                5 -> {
                    prefs.edit().remove("subColour").remove("subEdge").remove("subBg").remove("subPosition").remove("subSizeV2").remove("subSize").apply()
                    restoreSubtitleStyleAfterRefresh()
                }
                else -> {
                    val keys = arrayOf("", "subColour", "subEdge", "subBg", "subPosition")
                    val options = when (which) {
                        1 -> arrayOf("White", "Yellow", "Light grey")
                        2 -> arrayOf("Outline", "Shadow", "None")
                        3 -> arrayOf("Transparent", "Translucent", "Black")
                        else -> arrayOf("Default", "Higher", "Lower")
                    }
                    val key = keys[which]
                    AlertDialog.Builder(this).setTitle(names[which])
                        .setSingleChoiceItems(options, prefs.getInt(key, 0)) { d, value ->
                            prefs.edit().putInt(key, value).apply()
                            restoreSubtitleStyleAfterRefresh()
                            d.dismiss()
                        }.setNegativeButton("Cancel", null).show()
                }
            }
        }.setNegativeButton("Cancel", null).show()
    }

    private fun applyCustomSubtitleStyle(view: androidx.media3.ui.SubtitleView) {
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        val colour = when (prefs.getInt("subColour", 0)) { 1 -> Color.YELLOW; 2 -> Color.LTGRAY; else -> Color.WHITE }
        val edge = when (prefs.getInt("subEdge", 0)) { 1 -> CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW; 2 -> CaptionStyleCompat.EDGE_TYPE_NONE; else -> CaptionStyleCompat.EDGE_TYPE_OUTLINE }
        val bg = when (prefs.getInt("subBg", 0)) { 1 -> 0x99000000.toInt(); 2 -> Color.BLACK; else -> Color.TRANSPARENT }
        view.setStyle(CaptionStyleCompat(colour, bg, Color.TRANSPARENT, edge, Color.BLACK, null))
        view.setBottomPaddingFraction(when (prefs.getInt("subPosition", 0)) { 1 -> 0.14f; 2 -> 0.03f; else -> 0.08f })
    }

    private fun showSubtitleSizeDialog() {
        val prefs = getSharedPreferences("settings", MODE_PRIVATE)
        AlertDialog.Builder(this)
            .setTitle("Subtitle size")
            .setSingleChoiceItems(subtitleNames, selectedSubtitleIndex()) { d, which ->
                prefs.edit().putInt("subSizeV2", which).commit()
                restoreSubtitleStyleAfterRefresh()
                d.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }


    private val hideInfo = Runnable { infoText.visibility = View.GONE }

    // ---- HDR -------------------------------------------------------------------------------

    private fun applyHdr(format: Format?) {
        if (Build.VERSION.SDK_INT < 26) return
        val transfer = format?.colorInfo?.colorTransfer
        val hdr = transfer == C.COLOR_TRANSFER_ST2084 ||
            transfer == C.COLOR_TRANSFER_HLG ||
            format?.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION
        window.colorMode = if (hdr) ActivityInfo.COLOR_MODE_HDR else ActivityInfo.COLOR_MODE_DEFAULT
    }

    // ---- Frame-rate matching -----------------------------------------------------------------

    private fun snapFps(raw: Float): Float {
        val common = floatArrayOf(23.976f, 24f, 25f, 29.97f, 30f, 47.952f, 48f, 50f, 59.94f, 60f)
        val best = common.minByOrNull { abs(it - raw) / it } ?: return raw
        return if (abs(best - raw) / best < 0.02f) best else raw
    }

    private fun applyFrameRate() {
        val fmt = resolvedScalerFormat()
        val cinema = referenceScalerEnabled &&
            fmt?.width == 1920 && fmt.height == 1080
        val fps = if (cinema) fmt?.frameRate?.takeIf { it > 0f && it.isFinite() } ?: videoFps else videoFps
        if (fps <= 0f || !fps.isFinite()) return
        val surface = scalerView?.holder?.surface ?: (playerView.videoSurfaceView as? SurfaceView)?.holder?.surface
        if (surface == null || !surface.isValid) return
        // Track requests per Surface: track callbacks can repeat the same FPS.
        // Never suppress the first request on a newly created Surface.
        if (surface === lastFrameRateSurface && abs(fps - lastRequestedFrameRate) < 0.001f) return
        lastFrameRateSurface = surface
        lastRequestedFrameRate = fps
        if (Build.VERSION.SDK_INT >= 31 && !(cinema || kotlin.math.abs(fps-25f)<0.25f))
            releaseIncompatibleAfrPreference(fps)
        when {
            Build.VERSION.SDK_INT >= 31 -> surface.setFrameRate(
                fps, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE, Surface.CHANGE_FRAME_RATE_ALWAYS
            )
            Build.VERSION.SDK_INT >= 30 -> {
                surface.setFrameRate(fps, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
                pickDisplayMode(fps)
            }
            else -> pickDisplayMode(fps)
        }
        // Android 12+ does not always select a clean multiple for an external
        // GPU overlay. Keep the actual source at 25 fps, but prefer a display
        // refresh of 50 Hz (2:2 repeat) instead of 30 Hz (uneven cadence).
        // All other source rates keep the proven existing Android matching.
        if (Build.VERSION.SDK_INT >= 31 && (cinema || kotlin.math.abs(fps-25f) < 0.25f)) {
            pickDisplayMode(fps)
        }
        recordAfrRequest(fps)
    }

    private fun pickDisplayMode(fps: Float) {
        val display = window.decorView.display ?: return
        val cur = display.mode
        val modes = display.supportedModes
            .filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
        // Some 4K displays expose multiple 25 fps-compatible modes. Select
        // an actual 50 Hz mode first, not 25/30/other-mode heuristics.
        val best = if (kotlin.math.abs(fps-25f) < 0.25f) {
            modes.filter { kotlin.math.abs(it.refreshRate-50f) < 0.25f }
                .minByOrNull { kotlin.math.abs(it.refreshRate-50f) }
                ?: modes.minByOrNull { m ->
                    val k = (m.refreshRate / fps).roundToInt().coerceAtLeast(1)
                    kotlin.math.abs(m.refreshRate - fps * k) * 100f + k
                }
        } else {
            modes.minByOrNull { m ->
                val k = (m.refreshRate / fps).roundToInt().coerceAtLeast(1)
                kotlin.math.abs(m.refreshRate - fps * k) * 100f + k
            }
        } ?: return
        if (window.attributes.preferredDisplayModeId != best.modeId)
            window.attributes = window.attributes.apply { preferredDisplayModeId = best.modeId }
        Unit
    }

    private fun applyImmersive(cfg: Configuration) {
        val c = WindowInsetsControllerCompat(window, window.decorView)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (cfg.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
        } else c.show(WindowInsetsCompat.Type.systemBars())
    }
}

private class RefliteCrashHandler(
    private val prefs: android.content.SharedPreferences,
    private val previous: Thread.UncaughtExceptionHandler?
) : Thread.UncaughtExceptionHandler {
    override fun uncaughtException(thread: Thread, failure: Throwable) {
        try {
            val summary = failure.javaClass.name
            val frames = failure.stackTrace.take(7).joinToString("\n")
            prefs.edit().putString("lastCrash", (summary + "\n" + frames).take(1800)).commit()
        } catch (_: Throwable) {}
        if (previous != null) previous.uncaughtException(thread, failure)
        else android.os.Process.killProcess(android.os.Process.myPid())
    }
}
