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
    private var lastWritten = 0L

    @Volatile private var connected = false
    private var delayBefore = 0.0

    /** The audio delay last sent to VLC (or adopted from the user's change); `null` before the first. */
    private var sentDelay: Double? = null
    private var sentAt = 0L

    /** The user's own correction on top of −latency: a change of the audio delay on the remote meanwhile. */
    private var userOffset = 0.0
    private var offlineSince = 0L

    fun setEnabled(enabled: Boolean) = if (enabled) start() else stop()

    private fun start() {
        if (_on.value) return
        _on.value = true
        delayBefore = controller.state.value.delays.audio
        sentDelay = null
        userOffset = 0.0
        offlineSince = 0L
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
        // Put the delay back only if it is still ours (VLC resets it for another file).
        val ours = sentDelay
        if (ours != null && abs(controller.state.value.delays.audio - ours) < SAME_S) {
            controller.send(PlayerCommand.Delay(TrackKind.AUDIO, delayBefore))
        }
        _latencyMs.value = null
    }

    private suspend fun run() {
        val samples = ArrayDeque<Int>()
        var ticks = 0
        while (scope.isActive && _on.value) {
            if (!controller.connection.value.isOnline) {
                if (!waitOffline()) return
            } else if (!connected) {
                offlineSince = 0L
                controller.phoneAudioUrl()?.let(::openStream)
                delay(RECONNECT_MS)
            } else {
                offlineSince = 0L
                delay(TICK_MS)
                if (++ticks % REPORT_EVERY == 0) report()
                measure(samples)
            }
        }
    }

    /**
     * Measure only while sound comes and a file plays: with nothing coming the queue drains to 0, and a stopped VLC shows
     * the audio delay as 0 whatever was sent (it would be sent again and again). The samples are kept meanwhile, so the
     * next file gets its delay at once.
     */
    private fun measure(samples: ArrayDeque<Int>) {
        val written = framesWritten
        val flowing = written != lastWritten
        lastWritten = written
        val state = controller.state.value
        if (!flowing || !state.vlc.running || state.isStopped) return
        measureLatencyMs()?.let { sample(samples, it) }
    }

    /**
     * No link to the PC: the PC has given the TV its sound back. After a while stop trying, so that the TV is not muted
     * again by surprise when the phone comes back. `false` once given up.
     */
    private suspend fun waitOffline(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (offlineSince == 0L) {
            offlineSince = now
        } else if (now - offlineSince > GIVE_UP_MS) {
            Log.i(TAG, "the PC is gone: phone headphones off")
            stop()
            return false
        }
        delay(RECONNECT_MS)
        return true
    }

    private fun sample(samples: ArrayDeque<Int>, latency: Int) {
        samples.addLast(latency)
        if (samples.size > AVERAGE_OF) samples.removeFirst()
        if (samples.size < AVERAGE_OF) return
        val avg = samples.average().roundToInt()
        _latencyMs.value = avg
        applyDelay(avg)
    }

    /**
     * Sets VLC's audio delay to −latency + the user's own correction. A change of the delay on the remote is adopted as
     * that correction; a delay back at 0 means VLC reset it (another file) or the user did: −latency again.
     */
    private fun applyDelay(latencyMs: Int) {
        val now = SystemClock.elapsedRealtime()
        val sent = sentDelay
        if (sent != null && now - sentAt < SETTLE_MS) return // the PC's state lags behind what was sent
        val current = controller.state.value.delays.audio
        var force = sent == null
        if (sent != null && abs(current - sent) > SAME_S) {
            if (abs(current) < SAME_S) {
                userOffset = 0.0
                force = true
            } else {
                userOffset += current - sent
                sentDelay = current
                Log.i(TAG, "own correction: ${"%.3f".format(userOffset)} s")
            }
        }
        val desired = ((-(latencyMs + PC_SIDE_MS) / 1000.0 + userOffset) * 1000).roundToInt() / 1000.0
        val base = sentDelay
        if (!force && base != null && abs(desired - base) < REAPPLY_S) return
        Log.i(TAG, "latency $latencyMs ms → VLC audio delay $desired s (own correction $userOffset)")
        sentDelay = desired
        sentAt = now
        controller.send(PlayerCommand.Delay(TrackKind.AUDIO, desired))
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
        const val MAX_QUEUE_FRAMES = SAMPLE_RATE * 3 / 20 // above 150 ms queued, incoming sound is dropped
        const val START_FRAMES = SAMPLE_RATE / 12 // ~80 ms: room for Wi-Fi's jitter
        const val GIVE_UP_MS = 20_000L
        const val SAME_S = 0.002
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
