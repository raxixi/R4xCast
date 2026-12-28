package id.raxixi.r4xcast

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.Surface
import dadb.AdbKeyPair
import dadb.AdbStream
import dadb.Dadb
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

data class CastConfig(
    val host: String,
    val port: Int,
    val dexMode: Boolean,
    val maxSize: Int,
    val fps: Int,
    val bitrateMbps: Int,
    val audioMode: String, // "off", "tv", "both"
    val audioUidFilter: String
)

class ScrcpyClient(
    private val context: Context,
    private val config: CastConfig,
    private val onStatus: (String) -> Unit,
    private val onVideoSize: (Int, Int) -> Unit,
    private val onError: (String) -> Unit
) {
    companion object {
        private const val TAG = "R4xCast"
        private const val SCRCPY_VERSION = "5.0.1"
        private const val REMOTE_SERVER = "/data/local/tmp/scrcpy-server.jar"
        private const val UID_FILTER_FILE = "/data/local/tmp/rapscrcpy_audio_uid"
        private const val PACKET_FLAG_SESSION = 1L shl 63
        private const val PACKET_FLAG_CONFIG = 1L shl 62
        private const val PACKET_FLAG_KEY_FRAME = 1L shl 61
        private const val PTS_MASK = PACKET_FLAG_SESSION.inv() and PACKET_FLAG_CONFIG.inv() and PACKET_FLAG_KEY_FRAME.inv()

        private const val TYPE_INJECT_KEYCODE = 0
        private const val TYPE_INJECT_TOUCH = 2
        private const val TYPE_INJECT_SCROLL = 3
        private const val TYPE_BACK_OR_SCREEN_ON = 4
    }

    private val running = AtomicBoolean(false)
    private var dadb: Dadb? = null
    private var serverStream: AdbStream? = null
    private var videoStream: AdbStream? = null
    private var audioStream: AdbStream? = null
    private var controlStream: AdbStream? = null
    @Volatile private var controlOut: DataOutputStream? = null
    @Volatile private var videoWidth: Int = if (config.maxSize >= 1080) 1920 else 1280
    @Volatile private var videoHeight: Int = if (config.maxSize >= 1080) 1080 else 720

    private val workers = mutableListOf<Thread>()

    private fun loadOrCreateKeyPair(): AdbKeyPair {
        val priv = File(context.filesDir, "adbkey")
        val pub = File(context.filesDir, "adbkey.pub")
        if (!priv.exists() || !pub.exists()) {
            AdbKeyPair.generate(priv, pub)
        }
        return AdbKeyPair.read(priv, pub)
    }

    fun start(surface: Surface) {
        if (!running.compareAndSet(false, true)) return

        val starter = Thread({
            try {
                onStatus("Membuka koneksi ADB ke ${config.host}:${config.port}...")
                val keyPair = loadOrCreateKeyPair()
                val conn = Dadb.create(config.host, config.port, keyPair)
                dadb = conn

                onStatus("Menyiapkan scrcpy-server $SCRCPY_VERSION...")
                val localServer = File(context.cacheDir, "scrcpy-server.jar")
                context.assets.open("scrcpy-server.jar").use { input ->
                    localServer.outputStream().use { output -> input.copyTo(output) }
                }
                conn.push(localServer, REMOTE_SERVER)

                val filterTrim = config.audioUidFilter.trim()
                if (filterTrim.isNotEmpty()) {
                    val safeFilter = filterTrim.replace("'", "")
                    conn.shell("printf '%s' '$safeFilter' > $UID_FILTER_FILE")
                } else if (config.audioMode != "both") {
                    conn.shell("rm -f $UID_FILTER_FILE")
                }

                val scid = Random.nextInt(1, 0x7FFFFFFF)
                val scidHex = String.format("%08x", scid)
                val socketName = "localabstract:scrcpy_$scidHex"
                val enableAudio = config.audioMode != "off"

                val args = mutableListOf(
                    "CLASSPATH=$REMOTE_SERVER",
                    "app_process", "/", "com.genymobile.scrcpy.Server", SCRCPY_VERSION,
                    "scid=$scidHex",
                    "tunnel_forward=true",
                    "send_dummy_byte=true",
                    "send_device_meta=true",
                    "send_stream_meta=true",
                    "send_frame_meta=true",
                    "video_codec=h264",
                    "video_bit_rate=${config.bitrateMbps * 1_000_000}",
                    "max_fps=${config.fps}",
                    "audio=$enableAudio",
                    "control=true",
                    "cleanup=true",
                    "log_level=info"
                )

                if (config.dexMode) {
                    val w = if (config.maxSize >= 1080) 1920 else 1280
                    val h = if (config.maxSize >= 1080) 1080 else 720
                    val dpi = if (config.maxSize >= 1080) 240 else 180
                    args.add("new_display=${w}x${h}/${dpi}")
                    args.add("vd_destroy_content=false")
                } else {
                    args.add("max_size=${config.maxSize}")
                }

                if (enableAudio) {
                    args.add("audio_codec=raw")
                    if (config.audioMode == "both") {
                        args.add("audio_source=playback")
                        args.add("audio_dup=true")
                    } else {
                        args.add("audio_source=output")
                    }
                }

                val cmd = args.joinToString(" ")
                Log.i(TAG, "Launching server: $cmd")
                onStatus("Menjalankan server di HP...")
                serverStream = conn.open("shell:$cmd")

                // Retry opening abstract sockets while app_process boots
                var vStream: AdbStream? = null
                var lastErr: Exception? = null
                for (i in 0 until 30) {
                    if (!running.get()) return@Thread
                    try {
                        vStream = conn.open(socketName)
                        break
                    } catch (e: Exception) {
                        lastErr = e
                        SystemClock.sleep(250)
                    }
                }
                if (vStream == null) {
                    throw IOException("Gagal terhubung ke socket video: ${lastErr?.message}")
                }
                videoStream = vStream

                if (enableAudio) {
                    audioStream = conn.open(socketName)
                }
                val cStream = conn.open(socketName)
                controlStream = cStream
                controlOut = DataOutputStream(cStream.sink.outputStream())

                onStatus("Menerima stream...")

                // Start video decoder thread
                val vThread = Thread({ runVideoLoop(vStream, surface) }, "r4x-video")
                workers.add(vThread)
                vThread.start()

                // Start audio player thread if enabled
                audioStream?.let { aStream ->
                    val aThread = Thread({ runAudioLoop(aStream) }, "r4x-audio")
                    workers.add(aThread)
                    aThread.start()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Start error", e)
                if (running.get()) {
                    onError(e.message ?: "Koneksi gagal")
                }
                stop()
            }
        }, "r4x-starter")
        workers.add(starter)
        starter.start()
    }

    private fun runVideoLoop(stream: AdbStream, surface: Surface) {
        var codec: MediaCodec? = null
        try {
            val dis = DataInputStream(stream.source.inputStream())
            // dummy byte (0x00)
            val dummy = dis.readUnsignedByte()
            Log.i(TAG, "Dummy byte: $dummy")

            // 64-byte device name
            val nameBuf = ByteArray(64)
            dis.readFully(nameBuf)
            val devName = String(nameBuf).trim { it <= ' ' || it == '\u0000' }
            Log.i(TAG, "Connected device: $devName")

            // 4-byte codec id
            val codecId = dis.readInt()
            if (codecId == 0 || codecId == 1) {
                throw IOException("Video stream ditolak oleh server (code=$codecId)")
            }

            var configured = false
            var width = videoWidth
            var height = videoHeight

            fun initCodec(w: Int, h: Int) {
                codec?.let {
                    runCatching { it.stop() }
                    runCatching { it.release() }
                }
                videoWidth = w
                videoHeight = h
                onVideoSize(w, h)
                val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h)
                if (Build.VERSION.SDK_INT >= 30) { fmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1) }
                val mc = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                mc.configure(fmt, surface, null, 0)
                mc.start()
                codec = mc
                configured = true
                onStatus("")
                Log.i(TAG, "MediaCodec started ${w}x${h}")
            }

            val info = MediaCodec.BufferInfo()
            var dataBuf = ByteArray(256 * 1024)

            while (running.get()) {
                val ptsAndFlags = dis.readLong()
                if ((ptsAndFlags and PACKET_FLAG_SESSION) != 0L) {
                    // scrcpy 5.0.1 session meta is 12 bytes total: [flags:4][width:4][height:4]
                    // readLong() already consumed [flags:4][width:4].
                    width = (ptsAndFlags and 0xFFFFFFFFL).toInt()
                    height = dis.readInt()
                    Log.i(TAG, "Session meta: ${width}x${height}")
                    if (width > 0 && height > 0) {
                        initCodec(width, height)
                    }
                    continue
                }

                val packetSize = dis.readInt()
                if (packetSize <= 0 || packetSize > 16 * 1024 * 1024) {
                    throw IOException("Invalid video packet size: $packetSize")
                }
                if (dataBuf.size < packetSize) {
                    dataBuf = ByteArray(packetSize)
                }
                dis.readFully(dataBuf, 0, packetSize)

                if (!configured) {
                    initCodec(width, height)
                }

                val mc = codec ?: continue
                val isConfig = (ptsAndFlags and PACKET_FLAG_CONFIG) != 0L
                val pts = if (isConfig) 0L else (ptsAndFlags and PTS_MASK)
                val flags = if (isConfig) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0

                val inIdx = mc.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val inBuf: ByteBuffer? = mc.getInputBuffer(inIdx)
                    inBuf?.clear()
                    inBuf?.put(dataBuf, 0, packetSize)
                    mc.queueInputBuffer(inIdx, 0, packetSize, pts, flags)
                }

                var outIdx = mc.dequeueOutputBuffer(info, 0)
                while (outIdx >= 0) {
                    mc.releaseOutputBuffer(outIdx, true)
                    outIdx = mc.dequeueOutputBuffer(info, 0)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Video loop ended", e)
            if (running.get()) {
                onError("Video terputus: ${e.javaClass.simpleName}: ${e.message ?: "no detail"}")
            }
        } finally {
            codec?.let {
                runCatching { it.stop() }
                runCatching { it.release() }
            }
        }
    }

    private fun runAudioLoop(stream: AdbStream) {
        var track: AudioTrack? = null
        try {
            val dis = DataInputStream(stream.source.inputStream())
            val codecId = dis.readInt()
            if (codecId == 0 || codecId == 1) {
                Log.w(TAG, "Audio disabled by server (code=$codecId)")
                return
            }

            val sampleRate = 48000
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)

            val at = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            at.play()
            track = at

            var buf = ByteArray(16384)
            while (running.get()) {
                dis.readLong() // ptsAndFlags
                val size = dis.readInt()
                if (size <= 0 || size > 1024 * 1024) continue
                if (buf.size < size) buf = ByteArray(size)
                dis.readFully(buf, 0, size)
                at.write(buf, 0, size)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Audio loop ended: ${e.message}")
        } finally {
            track?.let {
                runCatching { it.stop() }
                runCatching { it.release() }
            }
        }
    }

    fun sendTouch(action: Int, x: Float, y: Float, viewW: Int, viewH: Int, buttonState: Int) {
        val out = controlOut ?: return
        if (viewW <= 0 || viewH <= 0) return
        val devX = (x / viewW * videoWidth).toInt().coerceIn(0, videoWidth)
        val devY = (y / viewH * videoHeight).toInt().coerceIn(0, videoHeight)
        val pressure = if (action == MotionEvent.ACTION_UP) 0 else 0xFFFF
        Thread {
            try {
                synchronized(this) {
                    out.writeByte(TYPE_INJECT_TOUCH)
                    out.writeByte(action)
                    out.writeLong(-2L) // POINTER_ID_GENERIC_FINGER / mouse
                    out.writeInt(devX)
                    out.writeInt(devY)
                    out.writeShort(videoWidth)
                    out.writeShort(videoHeight)
                    out.writeShort(pressure)
                    out.writeInt(buttonState)
                    out.writeInt(buttonState)
                    out.flush()
                }
            } catch (_: Exception) { }
        }.start()
    }

    fun sendScroll(x: Float, y: Float, viewW: Int, viewH: Int, hScroll: Float, vScroll: Float) {
        val out = controlOut ?: return
        if (viewW <= 0 || viewH <= 0) return
        val devX = (x / viewW * videoWidth).toInt().coerceIn(0, videoWidth)
        val devY = (y / viewH * videoHeight).toInt().coerceIn(0, videoHeight)
        val hs = ((hScroll / 16f).coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        val vs = ((vScroll / 16f).coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        Thread {
            try {
                synchronized(this) {
                    out.writeByte(TYPE_INJECT_SCROLL)
                    out.writeInt(devX)
                    out.writeInt(devY)
                    out.writeShort(videoWidth)
                    out.writeShort(videoHeight)
                    out.writeShort(hs.toInt())
                    out.writeShort(vs.toInt())
                    out.writeInt(0)
                    out.flush()
                }
            } catch (_: Exception) { }
        }.start()
    }

    fun sendKey(action: Int, keyCode: Int, metaState: Int = 0) {
        val out = controlOut ?: return
        Thread {
            try {
                synchronized(this) {
                    out.writeByte(TYPE_INJECT_KEYCODE)
                    out.writeByte(action)
                    out.writeInt(keyCode)
                    out.writeInt(0)
                    out.writeInt(metaState)
                    out.flush()
                }
            } catch (_: Exception) { }
        }.start()
    }

    fun sendBackOrScreenOn(action: Int) {
        val out = controlOut ?: return
        Thread {
            try {
                synchronized(this) {
                    out.writeByte(TYPE_BACK_OR_SCREEN_ON)
                    out.writeByte(action)
                    out.flush()
                }
            } catch (_: Exception) { }
        }.start()
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        controlOut = null
        runCatching { videoStream?.close() }
        runCatching { audioStream?.close() }
        runCatching { controlStream?.close() }
        runCatching { serverStream?.close() }
        runCatching { dadb?.close() }
    }
}
