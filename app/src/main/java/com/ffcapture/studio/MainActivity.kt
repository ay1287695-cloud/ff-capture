package com.ffcapture.studio

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    private var targetPkg = "com.dts.freefireth"
    private lateinit var pkgInput: EditText
    private lateinit var keyInput: EditText
    private lateinit var ivInput: EditText
    private lateinit var stPkts: TextView
    private lateinit var stUrls: TextView
    private lateinit var stDec: TextView
    private lateinit var stUdp: TextView
    private lateinit var statusBanner: TextView
    private lateinit var terminalView: TextView

    private val notifLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { requestAllAndStart() }
    private val vpnLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == RESULT_OK) startVpnAndOverlay()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val scroll = ScrollView(this).apply { setBackgroundColor(Color.parseColor("#040911")) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 54, 36, 48)
        }

        // Premium VIP Header Card
        val headerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(30, 26, 30, 26)
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#FF0B1C2D"), Color.parseColor("#FF07111D"))
            ).apply { cornerRadius = 32f; setStroke(3, Color.parseColor("#00E5FF")) }
        }
        headerCard.addView(TextView(this).apply {
            text = "⚡ FF CAPTURE VIP STUDIO"
            setTextColor(Color.parseColor("#00E5FF")); textSize = 20f; setTypeface(null, Typeface.BOLD)
        })
        headerCard.addView(TextView(this).apply {
            text = "Original Protocol Name · Live Terminal · Python & TXT Auto-Exporter"
            setTextColor(Color.parseColor("#94A3B8")); textSize = 11.5f; setPadding(0, 6, 0, 14)
        })
        headerCard.addView(TextView(this).apply {
            text = "👑 OWNER & DEVELOPER: AYAN BRO"
            setTextColor(Color.parseColor("#F5B942")); textSize = 12f; setTypeface(null, Typeface.BOLD)
            setPadding(20, 10, 20, 10)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            background = GradientDrawable().apply { setColor(Color.parseColor("#26F5B942")); cornerRadius = 999f; setStroke(2, Color.parseColor("#F5B942")) }
        })
        root.addView(headerCard)
        addSpace(root, 20)

        // Stat Grid (4 Cards)
        val statRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        stPkts = makeStatBox(statRow, "PACKETS", "#00E5FF")
        stUrls = makeStatBox(statRow, "URLS", "#F5B942")
        stDec = makeStatBox(statRow, "VERIFIED", "#10B981")
        stUdp = makeStatBox(statRow, "UDP", "#A78BFA")
        root.addView(statRow)
        addSpace(root, 18)

        // Config Card
        val cfgCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(26, 22, 26, 22)
            background = GradientDrawable().apply { setColor(Color.parseColor("#FF0A1422")); cornerRadius = 26f; setStroke(2, Color.parseColor("#22FFFFFF")) }
        }
        val pkgChips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        pkgChips.addView(makeChip("Free Fire (Normal)") { pkgInput.setText("com.dts.freefireth") })
        pkgChips.addView(makeChip("FF MAX") { pkgInput.setText("com.dts.freefiremax") })
        cfgCard.addView(pkgChips)
        addSpace(cfgCard, 12)

        pkgInput = makeInput("Target Package", targetPkg)
        keyInput = makeInput("Optional Session AES Key (32 hex)", "")
        ivInput = makeInput("Optional Session AES IV (32 hex)", "")
        cfgCard.addView(pkgInput); addSpace(cfgCard, 10)
        cfgCard.addView(keyInput); addSpace(cfgCard, 10)
        cfgCard.addView(ivInput)
        root.addView(cfgCard)
        addSpace(root, 20)

        // Premium Gradient Action Buttons
        root.addView(makePremiumBtn("▶  START VIP CAPTURE + OVERLAY", "#00E5FF", "#10B981", "#031218") {
            targetPkg = pkgInput.text.toString().trim().ifEmpty { "com.dts.freefireth" }
            val sk = PacketCryptoProto.hexToBytes(keyInput.text.toString())
            val siv = PacketCryptoProto.hexToBytes(ivInput.text.toString())
            CaptureRepository.sessionKey = if (sk.size == 16) sk else null
            CaptureRepository.sessionIv = if (siv.size == 16) siv else null
            requestAllAndStart()
        })
        addSpace(root, 12)

        val rowBtns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnSave = makePremiumBtn("💾 SAVE ALL (TXT+PY)", "#F5B942", "#EA580C", "#180C02") {
            val path = ExportEngine.exportAll(this)
            Toast.makeText(this, "Saved to $path", Toast.LENGTH_LONG).show()
        }.apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = 10 } }
        val btnStop = makePremiumBtn("⏹ STOP VPN", "#EF4444", "#B91C1C", "#FFFFFF") {
            startService(Intent(this, CaptureVpnService::class.java).setAction(CaptureVpnService.ACTION_STOP))
            stopService(Intent(this, FloatingOverlayService::class.java))
        }.apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        rowBtns.addView(btnSave); rowBtns.addView(btnStop)
        root.addView(rowBtns)
        addSpace(root, 18)

        statusBanner = TextView(this).apply {
            text = "Status: READY | Owner: Ayan Bro"
            setTextColor(Color.parseColor("#94A3B8")); textSize = 12f
        }
        root.addView(statusBanner)
        addSpace(root, 14)

        // Live Terminal Box
        val termHeader = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        termHeader.addView(TextView(this).apply {
            text = "LIVE TERMINAL CONSOLE"
            setTextColor(Color.parseColor("#4ADE80")); textSize = 12.5f; setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        termHeader.addView(makeChip("Copy Log") {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("FFTerminal", terminalView.text))
            Toast.makeText(this, "Terminal copied!", Toast.LENGTH_SHORT).show()
        })
        termHeader.addView(makeChip("Clear") { CaptureRepository.clear() })
        root.addView(termHeader)
        addSpace(root, 8)

        val termScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 520)
            background = GradientDrawable().apply { setColor(Color.parseColor("#FF02050A")); cornerRadius = 22f; setStroke(2, Color.parseColor("#334ADE80")) }
        }
        terminalView = TextView(this).apply {
            setTextColor(Color.parseColor("#4ADE80")); textSize = 11f; typeface = Typeface.MONOSPACE; setPadding(22, 18, 22, 18)
        }
        termScroll.addView(terminalView)
        root.addView(termScroll)

        scroll.addView(root)
        setContentView(scroll)

        lifecycleScope.launch {
            combine(CaptureRepository.vpnRunning, CaptureRepository.packets, CaptureRepository.hosts, CaptureRepository.savedPath) { running, pkts, hosts, path ->
                stPkts.text = pkts.size.toString()
                stUrls.text = hosts.size.toString()
                stDec.text = pkts.count { it.verified }.toString()
                stUdp.text = pkts.count { it.category == "udp" }.toString()
                "Status: ${if (running) "🟢 VPN ACTIVE" else "⚪ STOPPED"} | Owner: Ayan Bro\nPCAP: $path"
            }.collect { statusBanner.text = it }
        }

        lifecycleScope.launch {
            CaptureRepository.terminalLogs.collect { logs ->
                terminalView.text = logs.take(80).joinToString("\n")
            }
        }
    }

    private fun makeStatBox(parent: LinearLayout, label: String, colorHex: String): TextView {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(10, 18, 10, 18)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = 10 }
            background = GradientDrawable().apply { setColor(Color.parseColor("#FF0B1523")); cornerRadius = 20f; setStroke(2, Color.parseColor("#33$colorHex".replace("##", "#").replace("#33#", "#33"))) }
        }
        val valTxt = TextView(this).apply { text = "0"; setTextColor(Color.parseColor(colorHex)); textSize = 18f; setTypeface(null, Typeface.BOLD) }
        val lblTxt = TextView(this).apply { text = label; setTextColor(Color.parseColor("#7DA0B5")); textSize = 10f; setTypeface(null, Typeface.BOLD) }
        box.addView(valTxt); box.addView(lblTxt)
        parent.addView(box)
        return valTxt
    }

    private fun makeInput(hintStr: String, initial: String): EditText {
        return EditText(this).apply {
            hint = hintStr; setText(initial); setTextColor(Color.WHITE); setHintTextColor(Color.parseColor("#64748B"))
            textSize = 13f; setPadding(24, 22, 24, 22)
            background = GradientDrawable().apply { setColor(Color.parseColor("#FF040911")); cornerRadius = 18f; setStroke(2, Color.parseColor("#2A00E5FF")) }
        }
    }

    private fun makePremiumBtn(txt: String, c1: String, c2: String, txtColor: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = txt; gravity = Gravity.CENTER; setTextColor(Color.parseColor(txtColor)); textSize = 13.5f; setTypeface(null, Typeface.BOLD)
            setPadding(24, 30, 24, 30)
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(Color.parseColor(c1), Color.parseColor(c2))).apply { cornerRadius = 22f }
            setOnClickListener { onClick() }
        }
    }

    private fun makeChip(txt: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = txt; setTextColor(Color.parseColor("#00E5FF")); textSize = 11.5f; setTypeface(null, Typeface.BOLD)
            setPadding(20, 10, 20, 10)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = 10 }
            background = GradientDrawable().apply { setColor(Color.parseColor("#1A00E5FF")); cornerRadius = 999f; setStroke(1, Color.parseColor("#5500E5FF")) }
            setOnClickListener { onClick() }
        }
    }

    private fun addSpace(parent: LinearLayout, h: Int) {
        parent.addView(Space(this).apply { layoutParams = LinearLayout.LayoutParams(1, h) })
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
