package com.ffcapture.studio

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : AppCompatActivity() {
    private var targetPkg = "com.dts.freefireth"
    private lateinit var infoTxt: TextView
    private lateinit var keyInput: EditText
    private lateinit var ivInput: EditText

    private val notifLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        requestAllAndStart()
    }

    private val vpnLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == RESULT_OK) startVpnAndOverlay()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this).apply { setBackgroundColor(Color.parseColor("#050B12")) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(44, 72, 44, 48)
        }
        val title = TextView(this).apply {
            text = "FF Capture Studio"
            setTextColor(Color.parseColor("#00E5FF")); textSize = 24f; setTypeface(null, Typeface.BOLD)
        }
        val pkgInput = EditText(this).apply {
            setText(targetPkg); setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
            hint = "Target Package (com.dts.freefireth)"
        }
        keyInput = EditText(this).apply {
            setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
            hint = "Optional Session AES Key (32 hex chars)"
        }
        ivInput = EditText(this).apply {
            setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
            hint = "Optional Session AES IV (32 hex chars)"
        }
        val btnStart = Button(this).apply {
            text = "START CAPTURE + OVERLAY"
            setOnClickListener {
                targetPkg = pkgInput.text.toString().trim().ifEmpty { "com.dts.freefireth" }
                val sk = PacketCryptoProto.hexToBytes(keyInput.text.toString())
                val siv = PacketCryptoProto.hexToBytes(ivInput.text.toString())
                CaptureRepository.sessionKey = if (sk.size == 16) sk else null
                CaptureRepository.sessionIv = if (siv.size == 16) siv else null
                requestAllAndStart()
            }
        }
        val btnStop = Button(this).apply {
            text = "STOP CAPTURE"
            setOnClickListener {
                startService(Intent(this@MainActivity, CaptureVpnService::class.java).setAction(CaptureVpnService.ACTION_STOP))
                stopService(Intent(this@MainActivity, FloatingOverlayService::class.java))
            }
        }
        val btnExport = Button(this).apply {
            text = "EXPORT PCAP TO DOWNLOADS"
            setOnClickListener { exportPcapToDownloads() }
        }
        infoTxt = TextView(this).apply {
            setTextColor(Color.parseColor("#94A3B8")); textSize = 13f; setPadding(0, 28, 0, 0)
        }

        root.addView(title); root.addView(pkgInput); root.addView(keyInput); root.addView(ivInput)
        root.addView(btnStart); root.addView(btnStop); root.addView(btnExport); root.addView(infoTxt)
        scroll.addView(root)
        setContentView(scroll)

        lifecycleScope.launch {
            combine(CaptureRepository.vpnRunning, CaptureRepository.packets, CaptureRepository.savedPath) { running, pkts, path ->
                "Status: ${if (running) "VPN ACTIVE" else "STOPPED"}\nPackets: ${pkts.size}\nPCAP File: $path"
            }.collect { infoTxt.text = it }
        }
    }

    private fun exportPcapToDownloads() {
        val path = CaptureRepository.savedPath.value
        val f = File(path)
        if (path.isEmpty() || !f.exists()) {
            Toast.makeText(this, "No PCAP file captured yet!", Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val cv = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, f.name)
                put(MediaStore.Downloads.MIME_TYPE, "application/vnd.tcpdump.pcap")
                put(MediaStore.Downloads.RELATIVE_PATH, "Download/FFCapture")
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
            uri?.let {
                contentResolver.openOutputStream(it)?.use { os -> f.inputStream().use { ins -> ins.copyTo(os) } }
                Toast.makeText(this, "Exported to Download/FFCapture/${f.name}", Toast.LENGTH_LONG).show()
            }
        } else {
            Toast.makeText(this, "PCAP Path: ${f.absolutePath}", Toast.LENGTH_LONG).show()
        }
    }

    private fun requestAllAndStart() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        val vpnIntent = VpnService.prepare(this)
        if (vpnIntent != null) vpnLauncher.launch(vpnIntent) else startVpnAndOverlay()
    }

    private fun startVpnAndOverlay() {
        startForegroundService(Intent(this, CaptureVpnService::class.java).apply {
            action = CaptureVpnService.ACTION_START
            putExtra(CaptureVpnService.EXTRA_TARGET_PKG, targetPkg)
        })
        startForegroundService(Intent(this, FloatingOverlayService::class.java))
    }
}
