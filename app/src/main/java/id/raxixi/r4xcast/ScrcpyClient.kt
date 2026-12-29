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
import java.util.concurrent.Executors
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
    val audioUidFilter: String,
    val nativeWidth: Int = 1920,
    val nativeHeight: Int = 1080
)

data class AppUidEntry(
    val packageName: String,
    val uid: Int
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

        fun loadOrCreateKeyPair(context: Context): AdbKeyPair {
            val priv = File(context.filesDir, "adbkey")
            val pub = File(context.filesDir, "adbkey.pub")
            if (!priv.exists() || !pub.exists()) {
                AdbKeyPair.generate(priv, pub)
            }
            return AdbKeyPair.read(priv, pub)
        }

        fun fetchInstalledApps(context: Context, host: String, port: Int): List<AppUidEntry> {
            val keyPair = loadOrCreateKeyPair(context)
            Dadb.create(host, port, keyPair).use { conn ->
                val resp = conn.shell("cmd package list packages -U -3")
                val result = mutableListOf<AppUidEntry>()
                for (rawLine in resp.output.lineSequence()) {
                    val line = rawLine.trim()
                    if (!line.startsWith("package:")) continue
                    val pkgPart = line.substringAfter("package:").substringBefore(" uid:").trim()
                    val uidStr = line.substringAfter("uid:", "").substringBefore(",").trim()
                    val uid = uidStr.toIntOrNull() ?: continue
                    if (pkgPart.isNotEmpty() && uid >= 10000) {
                        result.add(AppUidEntry(pkgPart, uid))
                    }
                }
                return result.sortedBy { it.packageName.lowercase() }
            }
        }
    }

    private val running = AtomicBoolean(false)
    private val controlExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "r4x-control").apply { isDaemon = true }
    }

    private var dadb: Dadb? = null
    private var serverStream: AdbStream? = null
    private var videoStream: AdbStream? = null
    private var audioStream: AdbStream? = null
    private var controlStream: AdbStream? = null
    @Volatile private var controlOut: DataOutputStream? = null
    @Volatile private var videoWidth: Int = if (config.maxSize >= 1080) 1920 else 1280
    @Volatile private var videoHeight: Int = if (config.maxSize >= 1080) 1080 else 720

    fun start(surface: Surface) {
        if (!running.compareAndSet(false, true)) return

        Thread({
            try {
                onStatus("Membuka koneksi ADB ke ${config.host}:${config.port}...")
                val keyPair = loadOrCreateKeyPair(context)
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
                    "video_codec_options=i-frame-interval=1",
                    "video_bit_rate=${config.bitrateMbps * 1_000_000}",
                    "max_fps=${config.fps}",
                    "audio=$enableAudio",
                    "control=true",
                    "cleanup=true",
                    "log_level=info"
                )

                if (config.dexMode) {
                    val w: Int
                    val h: Int
                    val dpi: Int
                    if (config.maxSize == 0) {
                        w = (config.nativeWidth / 8) * 8
                        h = (config.nativeHeight / 8) * 8
                        dpi = if (h >= 1000) 240 else 200
                    } else if (config.maxSize >= 1080) {
                        w = 1920; h = 1080; dpi = 240
                    } else {
                        w = 1280; h = 720; dpi = 180
                    }
                    args.add("new_display=${w}x${h}/${dpi}")
                    args.add("vd_system_decorations=false")
                    args.add("vd_destroy_content=true")
                } else if (config.maxSize > 0) {
                    args.add("max_size=${config.maxSize}")
                }

                if (enableAudio) {
                    args.add("audio_codec=raw")
                    if (config.audioMode == "both") {
                        args.add("audio_source=playback")
                        if (!config.audioUidFilter.trim().equals("auto:dex", ignoreCase = true)) {
                            args.add("audio_dup=true")
                        }
                    } else {
                        args.add("audio_source=output")
                    }
                }

                val cmd = args.joinToString(" ")
                Log.i(TAG, "Launching server: $cmd")
                onStatus("Menjalankan server di HP...")
                serverStream = conn.open("shell:$cmd")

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

                // Polling cepat 50ms agar R4xDeX langsung dibuka di layar virtual begitu siap
                if (config.dexMode) {
                    Thread({
                        runCatching {
                            val regex = Regex("""mBaseDisplayInfo=DisplayInfo\{.*?displayId\s+(\d+)""")
                            var targetId: Int? = null
                            for (attempt in 0 until 40) {
                                if (!running.get()) return@runCatching
                                val out = conn.shell("dumpsys display").output
                                val ids = regex.findAll(out)
                                    .mapNotNull { it.groupValues[1].toIntOrNull() }
                                    .filter { it != 0 }
                                    .toList()
                                targetId = ids.maxOrNull()
                                if (targetId != null) break
                                SystemClock.sleep(50)
                            }
                            if (targetId != null) {
                                conn.shell("am start --display $targetId -f 0x14000000 -n id.raxixi.r4xdex/.DesktopActivity || true")
                            }
                        }
                    }, "r4x-launch-dex").start()
                }

                Thread({ runVideoLoop(vStream, surface) }, "r4x-video").start()
                audioStream?.let { aStream ->
                    Thread({ runAudioLoop(aStream) }, "r4x-audio").start()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Start error", e)
                if (running.get()) {
                    onError("${e.javaClass.simpleName}: ${e.message ?: "Koneksi gagal"}")
                }
                stop()
            }
        }, "r4x-starter").start()
    }

    private fun runVideoLoop(stream: AdbStream, surface: Surface) {
        var codec: MediaCodec? = null
        try {
            val dis = DataInputStream(stream.source.inputStream())
            val dummy = dis.readUnsignedByte()
            Log.i(TAG, "Dummy byte: $dummy")

            val nameBuf = ByteArray(64)
            dis.readFully(nameBuf)
            val devName = String(nameBuf).trim { it <= ' ' || it == '\u0000' }
            Log.i(TAG, "Connected device: $devName")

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
                if (Build.VERSION.SDK_INT >= 30) {
                    fmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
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
                    // scrcpy 5.0.1 session meta is 12 bytes: [flags:4][width:4][height:4]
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

    fun sendMotionEvent(event: MotionEvent, viewW: Int, viewH: Int) {
        if (controlOut == null || viewW <= 0 || viewH <= 0) return
        val actionMasked = event.actionMasked
        val buttonState = event.buttonState

        val normalizedAction = when (actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> MotionEvent.ACTION_DOWN
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> MotionEvent.ACTION_UP
            MotionEvent.ACTION_MOVE -> MotionEvent.ACTION_MOVE
            else -> return
        }

        val indices: List<Int> = when (actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> listOf(event.actionIndex)
            MotionEvent.ACTION_MOVE -> (0 until event.pointerCount).toList()
            else -> listOf(0)
        }

        val vw = viewW.toFloat()
        val vh = viewH.toFloat()
        val w = videoWidth
        val h = videoHeight
        val pressure = if (normalizedAction == MotionEvent.ACTION_UP) 0 else 0xFFFF

        // Snapshot coordinates before posting to FIFO executor
        val items = indices.map { idx ->
            val pid = event.getPointerId(idx).toLong()
            val px = (event.getX(idx) / vw * w).toInt().coerceIn(0, w)
            val py = (event.getY(idx) / vh * h).toInt().coerceIn(0, h)
            Triple(pid, px, py)
        }

        controlExecutor.execute {
            val out = controlOut ?: return@execute
            try {
                for ((pid, px, py) in items) {
                    out.writeByte(TYPE_INJECT_TOUCH)
                    out.writeByte(normalizedAction)
                    out.writeLong(pid)
                    out.writeInt(px)
                    out.writeInt(py)
                    out.writeShort(w)
                    out.writeShort(h)
                    out.writeShort(pressure)
                    out.writeInt(buttonState)
                    out.writeInt(buttonState)
                }
                out.flush()
            } catch (_: Exception) { }
        }
    }

    fun sendScroll(x: Float, y: Float, viewW: Int, viewH: Int, hScroll: Float, vScroll: Float) {
        if (controlOut == null || viewW <= 0 || viewH <= 0) return
        val w = videoWidth
        val h = videoHeight
        val devX = (x / viewW * w).toInt().coerceIn(0, w)
        val devY = (y / viewH * h).toInt().coerceIn(0, h)
        val hs = ((hScroll / 16f).coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        val vs = ((vScroll / 16f).coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        controlExecutor.execute {
            val out = controlOut ?: return@execute
            try {
                out.writeByte(TYPE_INJECT_SCROLL)
                out.writeInt(devX)
                out.writeInt(devY)
                out.writeShort(w)
                out.writeShort(h)
                out.writeShort(hs.toInt())
                out.writeShort(vs.toInt())
                out.writeInt(0)
                out.flush()
            } catch (_: Exception) { }
        }
    }

    fun sendKey(action: Int, keyCode: Int, metaState: Int = 0) {
        if (controlOut == null) return
        controlExecutor.execute {
            val out = controlOut ?: return@execute
            try {
                out.writeByte(TYPE_INJECT_KEYCODE)
                out.writeByte(action)
                out.writeInt(keyCode)
                out.writeInt(0)
                out.writeInt(metaState)
                out.flush()
            } catch (_: Exception) { }
        }
    }

    fun sendBackOrScreenOn(action: Int) {
        if (controlOut == null) return
        controlExecutor.execute {
            val out = controlOut ?: return@execute
            try {
                out.writeByte(TYPE_BACK_OR_SCREEN_ON)
                out.writeByte(action)
                out.flush()
            } catch (_: Exception) { }
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        controlOut = null
        controlExecutor.shutdownNow()
        runCatching { videoStream?.close() }
        runCatching { audioStream?.close() }
        runCatching { controlStream?.close() }
        runCatching { serverStream?.close() }
        runCatching { dadb?.close() }
    }
}
