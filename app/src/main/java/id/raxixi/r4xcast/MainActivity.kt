package id.raxixi.r4xcast

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private var dexMode = true
    private var maxSize = 1080
    private var fps = 60
    private var bitrateMbps = 8
    private var audioMode = "tv"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val prefs = getSharedPreferences("r4xcast", MODE_PRIVATE)
        dexMode = prefs.getBoolean("dex_mode", true)
        maxSize = prefs.getInt("max_size", 1080)
        fps = prefs.getInt("fps", 60)
        bitrateMbps = prefs.getInt("bitrate", 6)
        audioMode = prefs.getString("audio_mode", "tv") ?: "tv"

        val etHost = findViewById<EditText>(R.id.etHost)
        val etPort = findViewById<EditText>(R.id.etPort)
        val etAudioFilter = findViewById<EditText>(R.id.etAudioFilter)

        etHost.setText(prefs.getString("host", "192.168.8.12"))
        etPort.setText(prefs.getInt("port", 5555).toString())
        etAudioFilter.setText(prefs.getString("audio_filter", ""))

        val btnModeDex = findViewById<Button>(R.id.btnModeDex)
        val btnModeMirror = findViewById<Button>(R.id.btnModeMirror)
        val btnRes720 = findViewById<Button>(R.id.btnRes720)
        val btnRes1080 = findViewById<Button>(R.id.btnRes1080)
        val btnFps30 = findViewById<Button>(R.id.btnFps30)
        val btnFps60 = findViewById<Button>(R.id.btnFps60)
        val btnBr6 = findViewById<Button>(R.id.btnBr6)
        val btnBr10 = findViewById<Button>(R.id.btnBr10)
        val btnAudioOff = findViewById<Button>(R.id.btnAudioOff)
        val btnAudioTv = findViewById<Button>(R.id.btnAudioTv)
        val btnAudioBoth = findViewById<Button>(R.id.btnAudioBoth)
        val btnConnect = findViewById<Button>(R.id.btnConnect)

        fun refreshChips() {
            btnModeDex.isSelected = dexMode
            btnModeMirror.isSelected = !dexMode
            btnRes720.isSelected = maxSize == 720
            btnRes1080.isSelected = maxSize == 1080
            btnFps30.isSelected = fps == 30
            btnFps60.isSelected = fps == 60
            btnBr6.isSelected = bitrateMbps == 6
            btnBr10.isSelected = bitrateMbps == 10
            btnAudioOff.isSelected = audioMode == "off"
            btnAudioTv.isSelected = audioMode == "tv"
            btnAudioBoth.isSelected = audioMode == "both"
        }

        btnModeDex.setOnClickListener { dexMode = true; refreshChips() }
        btnModeMirror.setOnClickListener { dexMode = false; refreshChips() }
        btnRes720.setOnClickListener { maxSize = 720; refreshChips() }
        btnRes1080.setOnClickListener { maxSize = 1080; refreshChips() }
        btnFps30.setOnClickListener { fps = 30; refreshChips() }
        btnFps60.setOnClickListener { fps = 60; refreshChips() }
        btnBr6.setOnClickListener { bitrateMbps = 6; refreshChips() }
        btnBr10.setOnClickListener { bitrateMbps = 10; refreshChips() }
        btnAudioOff.setOnClickListener { audioMode = "off"; refreshChips() }
        btnAudioTv.setOnClickListener { audioMode = "tv"; refreshChips() }
        btnAudioBoth.setOnClickListener { audioMode = "both"; refreshChips() }

        refreshChips()
        btnConnect.requestFocus()

        btnConnect.setOnClickListener {
            val host = etHost.text.toString().trim()
            val port = etPort.text.toString().trim().toIntOrNull() ?: 5555
            val filter = etAudioFilter.text.toString().trim()

            if (host.isEmpty()) {
                Toast.makeText(this, "Isi IP HP Android dulu", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            prefs.edit()
                .putString("host", host)
                .putInt("port", port)
                .putBoolean("dex_mode", dexMode)
                .putInt("max_size", maxSize)
                .putInt("fps", fps)
                .putInt("bitrate", bitrateMbps)
                .putString("audio_mode", audioMode)
                .putString("audio_filter", filter)
                .apply()

            startActivity(Intent(this, CastActivity::class.java).apply {
                putExtra("host", host)
                putExtra("port", port)
                putExtra("dex_mode", dexMode)
                putExtra("max_size", maxSize)
                putExtra("fps", fps)
                putExtra("bitrate", bitrateMbps)
                putExtra("audio_mode", audioMode)
                putExtra("audio_filter", filter)
            })
        }
    }
}
