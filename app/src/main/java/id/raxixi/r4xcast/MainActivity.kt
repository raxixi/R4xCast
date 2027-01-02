package id.raxixi.r4xcast

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

class MainActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var dexMode = true
    private var maxSize = 720
    private var fps = 60
    private var bitrateMbps = 10
    private var audioMode = "tv"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        UpdateChecker.check(this)
        findViewById<Button>(R.id.btnCheckUpdate).setOnClickListener {
            UpdateChecker.check(this, manual = true)
        }

        val prefs = getSharedPreferences("r4xcast", MODE_PRIVATE)
        dexMode = prefs.getBoolean("dex_mode", true)
        maxSize = prefs.getInt("max_size", 720)
        fps = prefs.getInt("fps", 60)
        bitrateMbps = prefs.getInt("bitrate", 10)
        audioMode = prefs.getString("audio_mode", "tv") ?: "tv"

        val etHost = findViewById<EditText>(R.id.etHost)
        val etPort = findViewById<EditText>(R.id.etPort)
        val etAudioFilter = findViewById<EditText>(R.id.etAudioFilter)
        val btnScanWifi = findViewById<Button>(R.id.btnScanWifi)
        val btnAutoDex = findViewById<Button>(R.id.btnAutoDex)
        val btnPickApp = findViewById<Button>(R.id.btnPickApp)

        etHost.setText(prefs.getString("host", "192.168.8.12"))
        etPort.setText(prefs.getInt("port", 5555).toString())
        etAudioFilter.setText(prefs.getString("audio_filter", ""))

        val btnModeDex = findViewById<Button>(R.id.btnModeDex)
        val btnModeMirror = findViewById<Button>(R.id.btnModeMirror)
        val btnRes720 = findViewById<Button>(R.id.btnRes720)
        val btnRes1080 = findViewById<Button>(R.id.btnRes1080)
        val btnResFull = findViewById<Button>(R.id.btnResFull)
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
            btnResFull.isSelected = maxSize == 0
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
        btnResFull.setOnClickListener { maxSize = 0; refreshChips() }
        btnFps30.setOnClickListener { fps = 30; refreshChips() }
        btnFps60.setOnClickListener { fps = 60; refreshChips() }
        btnBr6.setOnClickListener { bitrateMbps = 6; refreshChips() }
        btnBr10.setOnClickListener { bitrateMbps = 10; refreshChips() }
        btnAudioOff.setOnClickListener { audioMode = "off"; refreshChips() }
        btnAudioTv.setOnClickListener { audioMode = "tv"; refreshChips() }
        btnAudioBoth.setOnClickListener { audioMode = "both"; refreshChips() }

        refreshChips()
        btnConnect.requestFocus()

        btnScanWifi.setOnClickListener {
            btnScanWifi.isEnabled = false
            btnScanWifi.text = "Scanning..."
            scope.launch {
                val found = scanSubnetForAdb(etPort.text.toString().trim().toIntOrNull() ?: 5555)
                if (isFinishing || isDestroyed) return@launch
                btnScanWifi.isEnabled = true
                btnScanWifi.text = "Scan Wi-Fi"
                if (found.isEmpty()) {
                    Toast.makeText(this@MainActivity, "Tidak ada device ADB ditemukan di Wi-Fi", Toast.LENGTH_SHORT).show()
                } else {
                    val items = found.toTypedArray()
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Pilih Device ADB di Wi-Fi")
                        .setItems(items) { _, idx ->
                            val selected = items[idx]
                            val hostPart = selected.substringBefore(":")
                            val portPart = selected.substringAfter(":", "5555")
                            etHost.setText(hostPart)
                            etPort.setText(portPart)
                        }
                        .setNegativeButton("Batal", null)
                        .show()
                }
            }
        }

        btnAutoDex.setOnClickListener {
            etAudioFilter.setText("auto:dex")
            audioMode = "both"
            refreshChips()
            Toast.makeText(this, "Filter audio otomatis: DeX → TV, HP → HP", Toast.LENGTH_SHORT).show()
        }

        btnPickApp.setOnClickListener {
            val host = etHost.text.toString().trim()
            val port = etPort.text.toString().trim().toIntOrNull() ?: 5555
            if (host.isEmpty()) {
                Toast.makeText(this, "Isi IP HP Android dulu", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            btnPickApp.isEnabled = false
            btnPickApp.text = "Memuat..."
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching { ScrcpyClient.fetchInstalledApps(this@MainActivity, host, port) }
                }
                if (isFinishing || isDestroyed) return@launch
                btnPickApp.isEnabled = true
                btnPickApp.text = "Pilih App"
                res.onFailure { e ->
                    Toast.makeText(this@MainActivity, "Gagal ambil daftar app: ${e.message}", Toast.LENGTH_LONG).show()
                }.onSuccess { apps ->
                    if (apps.isEmpty()) {
                        Toast.makeText(this@MainActivity, "Tidak ada aplikasi user ditemukan", Toast.LENGTH_SHORT).show()
                        return@onSuccess
                    }
                    val labels = apps.map { "${it.packageName} (uid:${it.uid})" }.toTypedArray()
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Pilih Aplikasi untuk Filter Audio")
                        .setItems(labels) { _, idx ->
                            val chosen = apps[idx]
                            val modes = arrayOf(
                                "exclude:${chosen.uid} (Suara app ini TETAP di HP)",
                                "match:${chosen.uid} (HANYA app ini ke TV)"
                            )
                            AlertDialog.Builder(this@MainActivity)
                                .setTitle(chosen.packageName)
                                .setItems(modes) { _, modeIdx ->
                                    val prefix = if (modeIdx == 0) "exclude" else "match"
                                    etAudioFilter.setText("$prefix:${chosen.uid}")
                                    audioMode = "both"
                                    refreshChips()
                                }
                                .setNegativeButton("Batal", null)
                                .show()
                        }
                        .setNeutralButton("Hapus Filter") { _, _ ->
                            etAudioFilter.setText("")
                        }
                        .setNegativeButton("Batal", null)
                        .show()
                }
            }
        }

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

    private fun getLocalPrefix(): Pair<String, String>? {
        return try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) {
                            val prefix = ip.substringBeforeLast(".")
                            return prefix to ip
                        }
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun scanSubnetForAdb(port: Int): List<String> = withContext(Dispatchers.IO) {
        val (prefix, myIp) = getLocalPrefix() ?: return@withContext emptyList()
        val sem = Semaphore(48)
        (1..254).map { hostNum ->
            val ip = "$prefix.$hostNum"
            async {
                if (ip == myIp) return@async null
                sem.withPermit {
                    try {
                        Socket().use { sock ->
                            sock.connect(InetSocketAddress(ip, port), 260)
                            "$ip:$port"
                        }
                    } catch (_: Exception) {
                        null
                    }
                }
            }
        }.awaitAll().filterNotNull().sorted()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
