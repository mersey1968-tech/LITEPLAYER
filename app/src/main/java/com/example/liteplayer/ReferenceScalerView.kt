package com.example.liteplayer

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.util.Log
import android.view.Surface
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.egl.EGLSurface
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** Experimental trained neural SDR renderer. Default playback never uses this. */
class ReferenceScalerView(context: Context, private val hdrRequested: Boolean = false) : GLSurfaceView(context), GLSurfaceView.Renderer {
    @Volatile var decoderSurface: Surface? = null
        private set
    var onSurfaceReady: ((Surface) -> Unit)? = null
    var onFirstNeuralFrame: (() -> Unit)? = null
    private var firstNeuralFrameReported = false
    var onFailure: ((String) -> Unit)? = null
    private var hdrConfigFloat = false
    @Volatile private var hdrSurfaceActive = false
    private var texVideo = 0
    private var neuralPipeline: FsrcnnxPipeline? = null
    private var surfaceTexture: SurfaceTexture? = null
    private val pending = AtomicBoolean(false)
    @Volatile private var gpuDiagEnabled = false
    @Volatile private var gpuDiagEpoch = 0
    private var gpuSeenEpoch = -1
    private var gpuQueryEpoch = -1
    private var gpuQuery = 0
    private var gpuQueryPending = false
    private var gpuQueryActive = false
    private var gpuDiagFresh = 0
    @Volatile private var gpuCount = 0L
    @Volatile private var gpuTotal = 0L
    @Volatile private var gpuMax = 0L
    @Volatile private var gpuOverBudget = 0L
    @Volatile private var gpuDisjoint = 0L
    @Volatile private var gpuDiagStatus = "Off"
    @Volatile private var gpuBudgetNs = 0L
    private external fun gpuTimerCreate(): Int
    private external fun gpuTimerBegin(id: Int)
    private external fun gpuTimerEnd()
    private external fun gpuTimerPoll(id: Int): Long
    fun startGpuDiagnostics(fps: Float) {
        gpuBudgetNs = if (fps > 0f && fps.isFinite()) (1000000000.0/fps).toLong() else 0L
        gpuDiagEpoch++
        gpuDiagStatus = "Starting"
        gpuDiagEnabled = true
    }
    fun stopGpuDiagnostics() { gpuDiagEnabled = false }
    fun gpuDiagnosticReport(): String {
        val n = gpuCount
        val mean = if (n > 0L) gpuTotal.toDouble()/n/1000000.0 else 0.0
        val budget = gpuBudgetNs/1000000.0
        val ratio = if (n > 0 && budget > 0) "%.1f%%".format(java.util.Locale.US,100.0*mean/budget) else "unknown"
        return "GPU timer: " + gpuDiagStatus + (if(gpuDiagEnabled) " (sampling)" else " (stopped)") +
            "\nHDR EGL: " + hdrSurfaceActive +
            "\nProfile: " + (if(ShiningPresentation.enhanced) "Enhanced" else "Source faithful") +
            "\nGPU samples: " + n + "\nMean GPU ms: " + "%.2f".format(java.util.Locale.US,mean) +
            "\nMax sampled GPU ms: " + "%.2f".format(java.util.Locale.US,gpuMax/1000000.0) +
            "\nSource frame budget ms: " + "%.2f".format(java.util.Locale.US,budget) +
            "\nSampled render time / budget: " + ratio +
            "\nSamples exceeding budget: " + gpuOverBudget + "\nDiscarded disjoint samples: " + gpuDisjoint +
            "\nNot total GPU utilization; excludes buffer swap and system composition." +
            "\n\nCumulative playback counters:\n" + diagnosticReport()
    }
    private fun sampleGpuTimer(newFrame: Boolean) {
        if (!gpuDiagEnabled || !newFrame) return
        if (gpuSeenEpoch != gpuDiagEpoch) {
            gpuSeenEpoch=gpuDiagEpoch;gpuDiagFresh=0
            gpuCount=0;gpuTotal=0;gpuMax=0;gpuOverBudget=0;gpuDisjoint=0
        }
        if (++gpuDiagFresh % 16 != 0) return
        try {
            if (gpuQuery == 0) {
                val ext = GLES30.glGetString(GLES30.GL_EXTENSIONS).orEmpty().split(" ")
                if ("GL_EXT_disjoint_timer_query" !in ext) {
                    gpuDiagStatus="GPU timer extension unavailable";gpuDiagEnabled=false;return
                }
                System.loadLibrary("shining_gpu")
                gpuQuery=gpuTimerCreate()
                if(gpuQuery==0) { gpuDiagStatus="GPU timer entry points unavailable";gpuDiagEnabled=false;return }
            }
            if (gpuQueryPending) {
                val t=gpuTimerPoll(gpuQuery)
                if(t == -1L) return
                gpuQueryPending=false
                if(gpuQueryEpoch==gpuSeenEpoch) {
                    if(t>=0L) {
                        gpuTotal+=t;gpuMax=maxOf(gpuMax,t)
                        if(gpuBudgetNs>0 && t>gpuBudgetNs)gpuOverBudget++
                        gpuCount++
                    } else gpuDisjoint++
                }
            }
            gpuDiagStatus="EXT_disjoint_timer_query"
            gpuQueryEpoch=gpuSeenEpoch
            gpuTimerBegin(gpuQuery);gpuQueryActive=true
        } catch (_: Throwable) {gpuDiagStatus="GPU timer unavailable";gpuDiagEnabled=false}
    }
    private fun finishGpuTimer() {
        if (!gpuQueryActive) return
        gpuQueryActive=false
        try { gpuTimerEnd();gpuQueryPending=true }
        catch (_: Throwable) {gpuDiagStatus="GPU timer unavailable";gpuDiagEnabled=false}
    }

    private val arrivals = java.util.concurrent.atomic.AtomicLong()
    @Volatile private var draws = 0L
    @Volatile private var fresh = 0L
    @Volatile private var overruns = 0L
    @Volatile private var maxDrawNs = 0L
    @Volatile private var totalDrawNs = 0L
    @Volatile private var timestampGaps = 0L
    private var lastStamp = 0L
    private var lastFreshWall = 0L
    @Volatile private var refreshPeriod = 20000000L
    @Volatile private var refreshAnchor = 0L
    @Volatile private var refreshHz = 0f
    private val refreshSamples = LongArray(31)
    private var refreshCount = 0
    private var refreshIndex = 0
    private var priorVsync = 0L
    @Volatile private var timingEpoch = 0
    private var renderTimingEpoch = -1
    @Volatile private var afrReport = "not requested"
    fun updateAfrReport(report: String) { afrReport = report }
    // UI-thread only: the GL thread owns its own cadence state.
    fun resetDisplayTiming() {
        refreshAnchor = 0L
        refreshPeriod = 20000000L
        refreshCount = 0
        refreshIndex = 0
        priorVsync = 0L
        refreshHz = display?.refreshRate ?: 0f
        timingEpoch++
    }

    private var gridTarget = 0L
    private var priorStamp = 0L
    private var gridFresh = false
    private var cadenceConfidence = 0
    @Volatile private var gridFrames = 0L
    @Volatile private var gridResets = 0L
    private val refreshObserver = object : android.view.Choreographer.FrameCallback {
        override fun doFrame(t: Long) {
            val hz = display?.refreshRate ?: 0f
            if (kotlin.math.abs(hz-refreshHz)>0.1f) {
                resetDisplayTiming()
            }
            refreshHz=hz
            if (priorVsync>0L && kotlin.math.abs(hz-50f)<0.2f) {
                val delta=t-priorVsync
                val ticks=((delta+10000000L)/20000000L).coerceAtLeast(1L)
                val sample=delta/ticks
                if (sample in 19000000L..21000000L) {
                    refreshSamples[refreshIndex]=sample
                    refreshIndex=(refreshIndex+1)%refreshSamples.size
                    refreshCount=(refreshCount+1).coerceAtMost(refreshSamples.size)
                    if (refreshCount>=5 && refreshIndex%5==0) {
                        val sorted=refreshSamples.copyOf(refreshCount).sortedArray()
                        refreshPeriod=sorted[sorted.size/2]
                    }
                }
            }
            priorVsync=t
            refreshAnchor=t
            if (isAttachedToWindow) android.view.Choreographer.getInstance().postFrameCallback(this)
        }
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        android.view.Choreographer.getInstance().postFrameCallback(refreshObserver)
    }
    override fun onDetachedFromWindow() {
        android.view.Choreographer.getInstance().removeFrameCallback(refreshObserver)
        super.onDetachedFromWindow()
    }
    private fun scheduleMidpoint() {
        if (!gridFresh) return
        val epoch = timingEpoch
        if (renderTimingEpoch != epoch) {
            renderTimingEpoch = epoch
            gridTarget = 0L
            priorStamp = 0L
            cadenceConfidence = 0
        }
        if (srcH!=720 || kotlin.math.abs(refreshHz-50f)>0.2f ||
            !eglTiming.contains("presentation=true")) {
            gridTarget=0L; priorStamp=0L; cadenceConfidence=0; return
        }
        val stamp=surfaceTexture?.timestamp ?: return
        val delta=stamp-priorStamp
        priorStamp=stamp
        if (delta in 30000000L..50000000L) cadenceConfidence=(cadenceConfidence+1).coerceAtMost(12)
        else if (delta<=0L || delta>160000000L) {
            gridTarget=0L; cadenceConfidence=0; return
        } else cadenceConfidence=(cadenceConfidence-1).coerceAtLeast(0)
        if (cadenceConfidence<6) { gridTarget=0L; return }
        val now=System.nanoTime()
        val anchor=refreshAnchor
        val period=refreshPeriod
        if (anchor<=0L || now-anchor !in 0L..100000000L) { gridTarget=0L; return }
        val earliest=anchor+((now-anchor+period*2+period-1)/period)*period-period/2
        var target=gridTarget+period*2
        if (gridTarget==0L || target<now+period/4 || target>now+period*4) {
            target=earliest
            gridResets++
        } else {
            val phase=(target-anchor+period/2)%period
            val error=if (phase>period/2) phase-period else phase
            target-=error.coerceIn(-250000L,250000L)
        }
        if (epoch != timingEpoch) return
        gridTarget=target
        if (android.opengl.EGLExt.eglPresentationTimeANDROID(
            android.opengl.EGL14.eglGetCurrentDisplay(),
            android.opengl.EGL14.eglGetCurrentSurface(android.opengl.EGL14.EGL_DRAW),target)) gridFrames++
    }

    private val frameIds = java.util.ArrayDeque<Long>()
    private var lastPresented = 0L
    private val cinemaIntervals = java.util.concurrent.atomic.AtomicLongArray(102)
    private val histogram = java.util.concurrent.atomic.AtomicLongArray(12)
    @Volatile private var present20 = 0L
    @Volatile private var present40 = 0L
    @Volatile private var present60 = 0L
    @Volatile private var presentOther = 0L
    @Volatile private var presentUnavailable = 0L
    @Volatile private var presentStatus = "waiting"
    private var nativeTiming = false
    private fun measurePresentation() {
        if (!gpuDiagEnabled) { frameIds.clear(); lastPresented=0L; return }
        if ((srcH != 720 && srcH != 1080) || !eglTiming.contains("timestamps=true")) return
        if (presentStatus == "waiting") {
            nativeTiming = try {
                System.loadLibrary("reflite_timing")
                enableTiming()
            } catch (e: Throwable) { false }
            presentStatus = if (nativeTiming) "enabled" else "unavailable"
        }
        if (!nativeTiming) return
        while (frameIds.size > 4) {
            val t = actualTime(frameIds.peekFirst())
            if (t == -2L && frameIds.size < 24) break
            frameIds.removeFirst()
            if (t <= 0L) { presentUnavailable++; lastPresented=0L; continue }
            if (lastPresented > 0L) {
                val dt = t-lastPresented
                    if (srcH == 1080) cinemaIntervals.incrementAndGet(((dt+500000L)/1000000L).coerceIn(0L,101L).toInt())
                val bucket = if (dt < 0L) 0 else if (dt == 0L) 1 else ((dt+2500000L)/5000000L).toInt().coerceIn(1,10)+1
                histogram.incrementAndGet(bucket)
                when (dt) {
                    in 15000000L..25000000L -> present20++
                    in 35000000L..45000000L -> present40++
                    in 55000000L..65000000L -> present60++
                    else -> presentOther++
                }
            }
            lastPresented=t
        }
        val id=nextFrame()
        if (id>=0L) frameIds.addLast(id)
    }
    private external fun enableTiming(): Boolean
    private external fun nextFrame(): Long
    private external fun actualTime(id: Long): Long

    @Volatile private var earlyIntervals = 0L
    @Volatile private var lateIntervals = 0L
    @Volatile private var sourceIrregular = 0L
    @Volatile private var clockMatches = 0L
    @Volatile private var eglTiming = "unchecked"

    fun diagnosticReport(): String {
        val n = draws.coerceAtLeast(1L)
        return "AFR: " + afrReport + "\nSource: " + srcW + "x" + srcH + "\nFrame callbacks: " + arrivals.get() +
            "\nGL draws: " + draws + "\nFresh frames: " + fresh +
            "\nDraws over 40ms: " + overruns + "\nMean draw ms: " + (totalDrawNs / n / 1000000.0) +
            "\nMax draw ms: " + (maxDrawNs / 1000000.0) + "\nTimestamp gaps >60ms: " + timestampGaps +
            "\nDraw intervals <30ms / >50ms: " + earlyIntervals + " / " + lateIntervals +
            "\nSource intervals outside 35-45ms: " + sourceIrregular +
            "\nTimestamp near monotonic clock: " + clockMatches +
            "\nEGL timing: " + eglTiming + "\nActual present: " + presentStatus +
            "\n20/40/60ms: " + present20 + "/" + present40 + "/" + present60 +
            "\nOther / unavailable: " + presentOther + "/" + presentUnavailable + (if (srcH == 1080) "\n1080p intervals (ms:count): " + (0..101).filter { cinemaIntervals.get(it)>0 }.joinToString(" ") { it.toString()+":"+cinemaIntervals.get(it) } else "") + "\nMidpoint frames/resets: " + gridFrames + "/" + gridResets + "\nHistogram neg/zero/5..45/50+: " + (0..11).joinToString("/") { histogram.get(it).toString() }
    }

    private val transform = FloatArray(16)
    private var srcW = 1920
    private var srcH = 1080
    private var outW = 0
    private var outH = 0
    private var failed = false
    // Reduce the neural network workload on sustained slow frames. The original
    // decoder image remains full resolution for chroma and the final composite.
    private var neuralScale = 1.0f
    private var temporal720: Temporal720? = null
    private var temporal720Failed = false
    private var temporal720Announced = false
    private var temporal1080: Temporal1080? = null
    private var temporal1080Failed = false
    private var temporal1080Announced = false
    @Volatile var onCinemaReady: (() -> Unit)? = null
    private var cinemaFrameCount = 0
    private var neural16Pipeline: FsrcnnxPipeline? = null
    private var neural16Unavailable = false
    private var lastModelName = ""
    private var slowFrames = 0
    private var fastFrames = 0
    private var presentedFrames = 0
    private var hasVideoFrame = false
    @Volatile private var diagnosticEnabled = false
    fun setDiagnostic(enabled: Boolean) {
        diagnosticEnabled = enabled
        requestRender()
    }
    init {
        setEGLContextClientVersion(3)
        if (hdrRequested) {
            setEGLConfigChooser(object : GLSurfaceView.EGLConfigChooser {
                override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
                    val extensions = egl.eglQueryString(display, EGL10.EGL_EXTENSIONS).orEmpty().split(" ")
                    fun choose(attrs: IntArray): List<EGLConfig> {
                        val count = IntArray(1)
                        if (!egl.eglChooseConfig(display, attrs, null, 0, count) || count[0] == 0) return emptyList()
                        val configs = arrayOfNulls<EGLConfig>(count[0])
                        if (!egl.eglChooseConfig(display, attrs, configs, configs.size, count)) return emptyList()
                        return configs.take(count[0]).filterNotNull()
                    }
                    fun attribute(cfg: EGLConfig, key: Int): Int {
                        val value = IntArray(1)
                        return if (egl.eglGetConfigAttrib(display, cfg, key, value)) value[0] else -1
                    }
                    if ("EGL_EXT_pixel_format_float" in extensions &&
                        "EGL_EXT_gl_colorspace_bt2020_pq" in extensions &&
                        "EGL_EXT_surface_SMPTE2086_metadata" in extensions) {
                        val floatConfigs = choose(intArrayOf(
                            0x3040, 0x40, 0x3033, 4,
                            0x3339, 0x333B,
                            EGL10.EGL_RED_SIZE,16,EGL10.EGL_GREEN_SIZE,16,
                            EGL10.EGL_BLUE_SIZE,16,EGL10.EGL_ALPHA_SIZE,16,EGL10.EGL_NONE))
                        val fp16 = floatConfigs.firstOrNull { attribute(it,0x3339)==0x333B }
                        if (fp16 != null) {
                            hdrConfigFloat = true
                            return fp16
                        }
                    }
                    hdrConfigFloat = false
                    val fixed = choose(intArrayOf(0x3040,0x40,0x3033,4,
                        EGL10.EGL_RED_SIZE,8,EGL10.EGL_GREEN_SIZE,8,
                        EGL10.EGL_BLUE_SIZE,8,EGL10.EGL_ALPHA_SIZE,0,EGL10.EGL_NONE))
                    return fixed.firstOrNull { attribute(it,EGL10.EGL_RED_SIZE)==8 &&
                        attribute(it,EGL10.EGL_GREEN_SIZE)==8 && attribute(it,EGL10.EGL_BLUE_SIZE)==8 }
                        ?: fixed.firstOrNull() ?: error("No GLES3 SDR window config")
                }
            })
            setEGLWindowSurfaceFactory(object : GLSurfaceView.EGLWindowSurfaceFactory {
                override fun createWindowSurface(egl: EGL10, display: EGLDisplay, config: EGLConfig, nativeWindow: Any): EGLSurface {
                    hdrSurfaceActive = false
                    if (hdrConfigFloat) {
                        val pq = egl.eglCreateWindowSurface(display,config,nativeWindow,
                            intArrayOf(0x309D,0x3340,EGL10.EGL_NONE))
                        if (pq != null && pq != EGL10.EGL_NO_SURFACE) {
                            hdrSurfaceActive = true
                            return pq
                        }
                        val failure = egl.eglGetError()
                        post { android.widget.Toast.makeText(context,"FP16 found; PQ EGL error 0x"+failure.toString(16),android.widget.Toast.LENGTH_LONG).show() }
                    } else {
                        post { android.widget.Toast.makeText(context,"No floating-point HDR EGL config; using SDR",android.widget.Toast.LENGTH_LONG).show() }
                    }
                    return egl.eglCreateWindowSurface(display,config,nativeWindow,null)
                }
                override fun destroySurface(egl: EGL10, display: EGLDisplay, surface: EGLSurface) {
                    hdrSurfaceActive = false
                    egl.eglDestroySurface(display,surface)
                }
            })
        }
        setRenderer(this)
        renderMode = RENDERMODE_WHEN_DIRTY
        setZOrderMediaOverlay(false)
        holder.setFixedSize(3840,2160)
    }

    fun setSourceSize(w: Int, h: Int) {
        if (w !in 1..1920 || h !in 1..1080 || (w < 960 && h < 540)) return
        queueEvent { srcW = w; srcH = h; surfaceTexture?.setDefaultBufferSize(w,h) }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        gpuQuery=0;gpuQueryPending=false;gpuQueryActive=false;gpuSeenEpoch=-1
        frameIds.clear();lastPresented=0L;presentStatus="waiting";nativeTiming=false
        if (hdrRequested && hdrSurfaceActive) {
            val d = android.opengl.EGL14.eglGetCurrentDisplay()
            val surface = android.opengl.EGL14.eglGetCurrentSurface(android.opengl.EGL14.EGL_DRAW)
            // P3-D65 mastering primaries inside a BT.2020 container; nominal 600-nit display.
            val metadata = intArrayOf(34000,16000,13250,34500,7500,3000,15635,16450,30000000,50)
            var applied = 0
            for (i in metadata.indices) {
                if (android.opengl.EGL14.eglSurfaceAttrib(d,surface,0x3341+i,metadata[i])) applied++
            }
            val bits = IntArray(1)
            android.opengl.GLES30.glGetIntegerv(0x0D52,bits,0)
            val msg = "FP16 PQ surface: R="+bits[0]+" bits; metadata "+applied+"/10"
            post { android.widget.Toast.makeText(context,msg,android.widget.Toast.LENGTH_LONG).show() }
        }
        try {
            failed = false
            temporal720 = null
            temporal720Failed = false
            temporal720Announced = false
            temporal1080 = null
            temporal1080Failed = false
            temporal1080Announced = false
            cinemaFrameCount = 0
            firstNeuralFrameReported = false
            val ids = IntArray(1)
            GLES30.glGenTextures(1,ids,0)
            texVideo = ids[0]
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,texVideo)
            for (p in intArrayOf(GLES30.GL_TEXTURE_MIN_FILTER,GLES30.GL_TEXTURE_MAG_FILTER))
                GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,p,GLES30.GL_LINEAR)
            val trainedModel = context.assets.open("reflite/FSRCNNX_x2_8-0-4-1.glsl")
                .bufferedReader().use { it.readText() }
            neuralPipeline = FsrcnnxPipeline(trainedModel)
            // Precompile the stronger model BEFORE opening the decoder surface.
            // The previous version compiled 26 shaders synchronously while the
            // first decoded video frame was waiting to be rendered.
            if (srcH <= 800 && neural16Pipeline == null && !neural16Unavailable) {
                try {
                    val model16 = context.assets.open(
                        "reflite/FSRCNNX_x2_16-0-4-1.glsl")
                        .bufferedReader().use { it.readText() }
                    neural16Pipeline = FsrcnnxPipeline(model16)
                    Unit
                } catch (error: Throwable) {
                    neural16Unavailable = true
                    Unit
                }
            }
            // 1080p occasionally began playback while allocating eight-channel
            // neural render targets for the first decoded frame. Perform those
            // allocations before giving the decoder its replacement Surface.
            // 720p uses its known-good preparation and timing path unchanged.
            if (srcH > 800) {
                neuralPipeline?.prepareTargets(srcW,srcH)
            }
            surfaceTexture = SurfaceTexture(texVideo).also { st ->
                st.setDefaultBufferSize(srcW, srcH)
                st.setOnFrameAvailableListener { arrivals.incrementAndGet(); pending.set(true); requestRender() }
            }
            val s = Surface(surfaceTexture)
            decoderSurface = s
            post { onSurfaceReady?.invoke(s) }
        } catch (ex: Throwable) { fail("GPU initialization failed: " + ex.message) }
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        outW = w
        outH = h
    }

    override fun onDrawFrame(gl: GL10?) {
        val drawStart = System.nanoTime()
        gridFresh=false
        draws++
        if (failed || outW < 1 || outH < 1) return
        try {
            val newFrame = pending.getAndSet(false)
            if (newFrame) fresh++
            gridFresh=newFrame
            if (newFrame && (srcH == 720 || srcH == 1080)) {
                val now = System.nanoTime()
                if (lastFreshWall != 0L) {
                    val dt = now-lastFreshWall
                    if (dt < 30000000L) earlyIntervals++
                    if (dt > 50000000L) lateIntervals++
                }
                lastFreshWall = now
                if (eglTiming == "unchecked") {
                    val ext = android.opengl.EGL14.eglQueryString(android.opengl.EGL14.eglGetCurrentDisplay(), android.opengl.EGL14.EGL_EXTENSIONS).orEmpty()
                    eglTiming = "timestamps=" + ext.contains("EGL_ANDROID_get_frame_timestamps") +
                        ", presentation=" + ext.contains("EGL_ANDROID_presentation_time")
                }
            }

            if (newFrame) {
                surfaceTexture?.updateTexImage()
                val stamp = surfaceTexture?.timestamp ?: 0L
                if (lastStamp > 0L && stamp-lastStamp > 60000000L) timestampGaps++
                if (srcH == 720 && lastStamp > 0L && stamp-lastStamp !in 35000000L..45000000L) sourceIrregular++
                if (srcH == 720 && kotlin.math.abs(System.nanoTime()-stamp) < 250000000L) clockMatches++
                lastStamp = stamp

                surfaceTexture?.getTransformMatrix(transform)
                hasVideoFrame = true
                
            }
            if (!hasVideoFrame) return
            sampleGpuTimer(newFrame)
            
            val workW = (srcW * neuralScale).toInt().coerceAtLeast(1)
            val workH = (srcH * neuralScale).toInt().coerceAtLeast(1)
            // Full GPU fences on every frame add CPU/GPU stalls and can cause
            // video to lag audio. Sample completion only every eighth new frame.
            val sampleGpu = newFrame && (++presentedFrames % 8 == 0)
            val start = if (sampleGpu) System.nanoTime() else 0L
            // 26-layer, 16-channel reconstruction for difficult TV
            // sources. Keep the lower-cost 8-channel net for 1080p films.
            val selected = if (srcH <= 800 && !neural16Unavailable) {
                if (neural16Pipeline == null) {
                    try {
                        val neuralModel16 = context.assets.open(
                            "reflite/FSRCNNX_x2_16-0-4-1.glsl")
                            .bufferedReader().use { it.readText() }
                        neural16Pipeline = FsrcnnxPipeline(neuralModel16)
                        Unit
                    } catch (e: Throwable) {
                        neural16Unavailable = true
                        Unit
                    }
                }
                neural16Pipeline ?: neuralPipeline
            } else neuralPipeline
            val modelName = if (selected === neural16Pipeline && selected != null)
                "16-channel" else "8-channel"
            if (modelName != lastModelName) {
                lastModelName = modelName
                Unit
            }
            var temporalRendered = false
            if (srcW == 1280 && srcH == 720 && !diagnosticEnabled && !temporal720Failed) {
                try {
                    val temporal = temporal720 ?: Temporal720(hdrRequested && hdrSurfaceActive).also { temporal720 = it }
                    temporal.render(texVideo, transform, outW, outH,
                        surfaceTexture?.timestamp ?: 0L, newFrame)
                    temporalRendered = true
                    if (!temporal720Announced) {
                        temporal720Announced = true
                        post { android.widget.Toast.makeText(context, "Temporal 720p active", android.widget.Toast.LENGTH_SHORT).show() }
                    }
                } catch (error: Throwable) {
                    temporal720Failed = true
                    post { android.widget.Toast.makeText(context, "Temporal unavailable: FSRCNNX fallback", android.widget.Toast.LENGTH_LONG).show() }
                    temporal720?.close()
                    temporal720 = null
                    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                    while (GLES30.glGetError() != GLES30.GL_NO_ERROR) { }
                }
            } else {
                temporal720?.invalidate()
            }
            if (srcW == 1920 && srcH == 1080 && !diagnosticEnabled && !temporal1080Failed) {
                try {
                    val temporal = temporal1080 ?: Temporal1080(hdrRequested && hdrSurfaceActive).also { temporal1080 = it }
                    temporal.render(texVideo, transform, outW, outH,
                        surfaceTexture?.timestamp ?: 0L, newFrame)
                    temporalRendered = true
                    if (newFrame && onCinemaReady != null) {
                        cinemaFrameCount++
                        if (cinemaFrameCount % 48 == 0 && cinemaFrameCount <= 480) {
                            GLES30.glFinish()
                            post { onCinemaReady?.invoke() }
                        }
                    }
                    if (!temporal1080Announced) {
                        temporal1080Announced = true
                        post { android.widget.Toast.makeText(context, "Temporal 1080p Cinema active", android.widget.Toast.LENGTH_SHORT).show() }
                    }
                } catch (error: Throwable) {
                    temporal1080Failed = true
                    post { android.widget.Toast.makeText(context, "Temporal 1080p unavailable: FSRCNNX fallback", android.widget.Toast.LENGTH_LONG).show() }
                    temporal1080?.close()
                    temporal1080 = null
                    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                    repeat(16) { if (GLES30.glGetError() == GLES30.GL_NO_ERROR) return@repeat }
                }
            } else {
                temporal1080?.invalidate()
            }
            if (!temporalRendered) {
                selected?.render(texVideo, transform, workW, workH, outW, outH,
                    diagnosticEnabled, (hdrRequested && hdrSurfaceActive), originalFrameHeight=srcH, reuseInference=!newFrame)
            }
            if (newFrame && !firstNeuralFrameReported) {
                firstNeuralFrameReported = true
                if (srcH > 800) GLES30.glFinish()
                post { onFirstNeuralFrame?.invoke() }
            }
            if (sampleGpu) {
                GLES30.glFinish()
                val elapsedMs = (System.nanoTime() - start) / 1_000_000.0
                // Start at native source size. If rendering repeatedly misses a
                // 30fps budget, progressively back off: 1080p -> ~810p -> 540p.
                if (elapsedMs > 29.0) { slowFrames++; fastFrames = 0 }
                else if (elapsedMs < 13.0) { fastFrames++; slowFrames = 0 }
                else { slowFrames = 0; fastFrames = 0 }
                // Preserve the original tested fallback. Sustained full-size
                // FSRCNNX inference on 1080p can stall GPU composition and
                // leave the audio running while the video stops presenting.
                if (slowFrames >= 2 && neuralScale > 0.51f) {
                    neuralScale = if (neuralScale > 0.9f) 0.75f else 0.5f
                    slowFrames = 0
                    Unit
                }
                // Avoid oscillation: recover quality only after prolonged headroom.
                if (fastFrames >= 30 && neuralScale < 1.0f) {
                    neuralScale = if (neuralScale < 0.6f) 0.75f else 1.0f
                    fastFrames = 0
                }
            }
        } catch (ex: Throwable) { fail("GPU rendering failed: " + ex.message) } finally {
            finishGpuTimer()
                    scheduleMidpoint()
                    measurePresentation()
                    val elapsed = System.nanoTime()-drawStart
            totalDrawNs += elapsed
            if (elapsed > maxDrawNs) maxDrawNs = elapsed
            if (elapsed > 40000000L) overruns++
        }
    }

    private fun fail(msg:String) {
        failed=true
        Unit
        post { onFailure?.invoke(msg) }
    }

    fun close() {
        onSurfaceReady=null
        val old=decoderSurface;decoderSurface=null
        old?.release()
        queueEvent {
            surfaceTexture?.setOnFrameAvailableListener(null)
            surfaceTexture?.release()
            surfaceTexture=null
            temporal720?.close()
            temporal720 = null
            temporal1080?.close()
            temporal1080 = null
            neural16Pipeline?.close()
            neural16Pipeline=null
            neuralPipeline?.close()
            neuralPipeline=null

        }
    }

}
