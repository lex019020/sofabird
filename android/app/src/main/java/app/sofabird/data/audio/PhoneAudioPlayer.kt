package app.sofabird.data.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import app.sofabird.data.player.PlayerController
import app.sofabird.protocol.backend.PlayerCommand
import app.sofabird.protocol.model.TrackKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * "Phone headphones": plays the sound of the PC's VLC (the companion's `/audio`: 48 kHz 16-bit stereo PCM) on this phone,
 * in whatever it plays through — Bluetooth or wired headphones. The companion mutes the TV meanwhile. The sound reaches
 * the ears later than VLC renders it (Wi-Fi, the phone's buffers, Bluetooth), so the picture is delayed by the same
 * amount with VLC's audio delay, measured from the phone's own output timestamps (they include the Bluetooth delay).
 * A manual change of the audio delay on the remote is kept as an offset on top.
 */
class PhoneAudioPlayer(
    private val context: Context,
    private val http: OkHttpClient,
    private val controller: PlayerController,
    private val scope: CoroutineScope,
) {
    private val _on = MutableStateFlow(false)
    val on: StateFlow<Boolean> = _on.asStateFlow()

    /** The measured delay from the PC to the ears, ms (`null` before the first measurement). */
    private val _latencyMs = MutableStateFlow<Int?>(null)
    val latencyMs: StateFlow<Int?> = _latencyMs.asStateFlow()

    private val lock = Any()
    private var track: AudioTrack? = null
    private var socket: WebSocket? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var job: Job? = null

    @Volatile private var framesWritten = 0L

    @Volatile private var connected = false
    private var delayBefore = 0.0
    private var appliedDelay: Double? = null
    private var appliedAt = 0L

    fun setEnabled(enabled: Boolean) = if (enabled) start() else stop()

    private fun start() {
        if (_on.value) return
        _on.value = true
        delayBefore = controller.state.value.delays.audio
        appliedDelay = null
        _latencyMs.value = null
        wifiLock = acquireWifi()
        job = scope.launch { run() }
    }

    fun stop() {
        if (!_on.value) return
        _on.value = false
        job?.cancel()
        job = null
        closeStream()
        wifiLock?.let { runCatching { if (it.isHeld) it.release() } }
        wifiLock = null
        controller.send(PlayerCommand.Delay(TrackKind.AUDIO, delayBefore))
        _latencyMs.value = null
    }

    private suspend fun run() {
        val samples = ArrayDeque<Int>()
        var ticks = 0
        while (scope.isActive && _on.value) {
            if (!connected) {
                val url = controller.phoneAudioUrl()
                if (url != null) openStream(url)
                delay(RECONNECT_MS)
                continue
            }
            delay(TICK_MS)
            if (++ticks % REPORT_EVERY == 0) report()
            val latency = measureLatencyMs() ?: continue
            samples.addLast(latency)
            if (samples.size > AVERAGE_OF) samples.removeFirst()
            if (samples.size < AVERAGE_OF) continue
            val avg = samples.average().roundToInt()
            _latencyMs.value = avg
            applyDelay(avg)
        }
    }

    /** Sets VLC's audio delay to −latency, keeping the user's own correction made since the last time. */
    private fun applyDelay(latencyMs: Int) {
        val target = -(latencyMs + PC_SIDE_MS) / 1000.0
        val current = controller.state.value.delays.audio
        val userOffset = appliedDelay?.let { current - it } ?: 0.0
        val last = appliedDelay
        if (last != null && SystemClock.elapsedRealtime() - appliedAt < SETTLE_MS) return // the PC's state lags
        if (last != null && abs((target + userOffset) - current) < REAPPLY_S) return
        val next = ((target + userOffset) * 1000).roundToInt() / 1000.0
        Log.i(TAG, "latency $latencyMs ms → VLC audio delay $next s (own offset $userOffset)")
        appliedDelay = target
        appliedAt = SystemClock.elapsedRealtime()
        controller.send(PlayerCommand.Delay(TrackKind.AUDIO, next))
    }

    private fun report() {
        val t = synchronized(lock) { track } ?: return
        val head = t.playbackHeadPosition.toLong() and UINT_MASK
        Log.i(
            TAG,
            "written $framesWritten, played $head, queued ${framesWritten - head}, underruns ${t.underrunCount}, " +
                "state ${t.playState}, latency ${_latencyMs.value}",
        )
    }

    /** From the write position to the frame heard now: the phone's queue + mixer + output (+ Bluetooth). */
    private fun measureLatencyMs(): Int? {
        val t = synchronized(lock) { track } ?: return null
        val ts = AudioTimestamp()
        if (!t.getTimestamp(ts)) return null
        val sinceNs = System.nanoTime() - ts.nanoTime
        val presentedNow = ts.framePosition + sinceNs * SAMPLE_RATE / NANOS_PER_SECOND
        val frames = framesWritten - presentedNow
        if (frames < 0) return null
        return (frames * 1000 / SAMPLE_RATE).toInt()
    }

    private fun openStream(url: String) {
        val t = buildTrack()
        synchronized(lock) {
            track = t
            framesWritten = 0
        }
        t.play()
        Log.i(TAG, "connecting $url")
        socket = http.newWebSocket(Request.Builder().url(url).build(), listener)
        connected = true
    }

    private fun closeStream() {
        connected = false
        socket?.close(NORMAL_CLOSE, null)
        socket = null
        synchronized(lock) {
            track?.let { runCatching { it.pause(); it.flush(); it.release() } }
            track = null
        }
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            Log.i(TAG, "streaming")
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            synchronized(lock) {
                val t = track ?: return
                val queued = framesWritten - (t.playbackHeadPosition.toLong() and UINT_MASK)
                if (queued > MAX_QUEUE_FRAMES) return // drift or a burst after a Wi-Fi stall: catch up
                val data = bytes.toByteArray()
                val n = t.write(data, 0, data.size, AudioTrack.WRITE_NON_BLOCKING)
                if (n > 0) framesWritten += n / BYTES_PER_FRAME
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            Log.w(TAG, "stream failed: ${t.message}")
            if (webSocket === socket) scope.launch { closeStream() }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (webSocket === socket) scope.launch { closeStream() }
        }
    }

    private fun buildTrack(): AudioTrack {
        val format = AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build()
        val min = AudioTrack.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build(),
            )
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(min, BUFFER_FRAMES * BYTES_PER_FRAME))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        // By default a streaming track starts only once its whole buffer is full, and the queue is kept shorter than
        // that (MAX_QUEUE_FRAMES): it would never start. Start as soon as a little sound is there.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { track.startThresholdInFrames = START_FRAMES }
                .onFailure { Log.w(TAG, "start threshold: ${it.message}") }
        }
        return track
    }

    private fun acquireWifi(): WifiManager.WifiLock? = runCatching {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            @Suppress("DEPRECATION")
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        wifi.createWifiLock(mode, TAG).apply {
            setReferenceCounted(false)
            acquire()
        }
    }.getOrNull()

    private companion object {
        const val TAG = "SofabirdPhoneAudio"
        const val SAMPLE_RATE = 48_000
        const val BYTES_PER_FRAME = 4
        const val BUFFER_FRAMES = SAMPLE_RATE / 4 // 250 ms of room
        const val MAX_QUEUE_FRAMES = SAMPLE_RATE / 10 // above 100 ms queued, incoming sound is dropped
        const val START_FRAMES = SAMPLE_RATE / 25 // 40 ms
        const val REPORT_EVERY = 20
        const val TICK_MS = 500L
        const val AVERAGE_OF = 6
        const val RECONNECT_MS = 1_000L

        /** Capture and network on the PC's side, minus the output latency VLC compensates for. */
        const val PC_SIDE_MS = 0

        /** The measured latency must move this much before the picture's delay is changed again (each change jerks). */
        const val REAPPLY_S = 0.06
        const val SETTLE_MS = 3_000L
        const val NANOS_PER_SECOND = 1_000_000_000L

        /** The playback head is an unsigned 32-bit frame count. */
        const val UINT_MASK = 0xFFFFFFFFL
        const val NORMAL_CLOSE = 1000
    }
}
