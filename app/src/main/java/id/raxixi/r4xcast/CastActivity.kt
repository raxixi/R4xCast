package id.raxixi.r4xcast

import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class CastActivity : AppCompatActivity(), SurfaceHolder.Callback {

    private lateinit var rootLayout: FrameLayout
    private lateinit var surfaceView: SurfaceView
    private lateinit var tvOverlay: TextView
    private var client: ScrcpyClient? = null
    private var lastBackMs = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_cast)

        rootLayout = findViewById(R.id.rootLayout)
        surfaceView = findViewById(R.id.surfaceView)
        tvOverlay = findViewById(R.id.tvOverlay)

        surfaceView.holder.addCallback(this)
        surfaceView.setOnTouchListener { v, event ->
            val c = client ?: return@setOnTouchListener false
            c.sendMotionEvent(event, v.width, v.height)
            true
        }
        surfaceView.setOnGenericMotionListener { v, event ->
            val c = client ?: return@setOnGenericMotionListener false
            if (event.action == MotionEvent.ACTION_SCROLL) {
                c.sendScroll(
                    event.x, event.y, v.width, v.height,
                    event.getAxisValue(MotionEvent.AXIS_HSCROLL),
                    event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                )
                true
            } else {
                false
            }
        }

        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        findViewById<Button>(R.id.btnVolDown).setOnClickListener {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
        }
        findViewById<Button>(R.id.btnVolUp).setOnClickListener {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
        }

        hideSystemUi()
    }

    private fun hideSystemUi() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            )
    }

    private fun fitSurfaceToVideo(videoW: Int, videoH: Int) {
        if (videoW <= 0 || videoH <= 0) return
        rootLayout.post {
            val parentW = rootLayout.width
            val parentH = rootLayout.height
            if (parentW <= 0 || parentH <= 0) return@post

            val videoRatio = videoW.toFloat() / videoH.toFloat()
            val parentRatio = parentW.toFloat() / parentH.toFloat()

            val targetW: Int
            val targetH: Int
            if (parentRatio > videoRatio) {
                targetH = parentH
                targetW = (parentH * videoRatio).toInt()
            } else {
                targetW = parentW
                targetH = (parentW / videoRatio).toInt()
            }

            val lp = FrameLayout.LayoutParams(targetW, targetH, Gravity.CENTER)
            surfaceView.layoutParams = lp
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        val cfg = CastConfig(
            host = intent.getStringExtra("host") ?: "192.168.8.12",
            port = intent.getIntExtra("port", 5555),
            dexMode = intent.getBooleanExtra("dex_mode", true),
            maxSize = intent.getIntExtra("max_size", 1080),
            fps = intent.getIntExtra("fps", 60),
            bitrateMbps = intent.getIntExtra("bitrate", 6),
            audioMode = intent.getStringExtra("audio_mode") ?: "tv",
            audioUidFilter = intent.getStringExtra("audio_filter") ?: "",
            nativeWidth = maxOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels),
            nativeHeight = minOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        )

        client = ScrcpyClient(
            context = this,
            config = cfg,
            onStatus = { msg ->
                runOnUiThread {
                    if (msg.isEmpty()) {
                        tvOverlay.visibility = View.GONE
                    } else {
                        tvOverlay.visibility = View.VISIBLE
                        tvOverlay.text = msg
                    }
                }
            },
            onVideoSize = { w, h -> fitSurfaceToVideo(w, h) },
            onError = { err ->
                runOnUiThread {
                    tvOverlay.visibility = View.VISIBLE
                    tvOverlay.text = "Error: $err"
                }
            }
        ).also {
            it.start(holder.surface)
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        client?.stop()
        client = null
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
            event.keyCode == KeyEvent.KEYCODE_VOLUME_MUTE) {
            return super.dispatchKeyEvent(event)
        }
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastBackMs < 600) {
                    finish()
                    return true
                }
                lastBackMs = now
                Toast.makeText(this, "Tekan Back lagi untuk keluar", Toast.LENGTH_SHORT).show()
                client?.sendBackOrScreenOn(KeyEvent.ACTION_DOWN)
                client?.sendBackOrScreenOn(KeyEvent.ACTION_UP)
            }
            return true
        }
        client?.let {
            if (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP) {
                it.sendKey(event.action, event.keyCode, event.metaState)
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        client?.stop()
        super.onDestroy()
    }
}
