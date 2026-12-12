package com.ffcapture.studio

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.view.*
import android.widget.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import java.io.File
import kotlin.math.abs

class FloatingOverlayService : Service() {
    private lateinit var windowManager: WindowManager
    private lateinit var params: WindowManager.LayoutParams
    private lateinit var rootView: FrameLayout
    private lateinit var fullContainer: LinearLayout
    private lateinit var miniBubble: LinearLayout
    private lateinit var miniText: TextView

    private lateinit var listContainer: LinearLayout
    private lateinit var listScroll: ScrollView
    private lateinit var squadBanner: TextView
    private lateinit var statusTxt: TextView
    private lateinit var detailView: ScrollView
    private lateinit var detailText: TextView

    private var selectedCat = "all"
    private var selectedPacket: CapturedPacketItem? = null
    private var curTab = "decoded"
    private var isMini = false
    private var fullW = 0
    private var fullH = 0
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startOverlayForeground()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        buildFloatingWindow()
        observeData()
    }

    private fun startOverlayForeground() {
        val chId = "ff_overlay_ch"
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(chId, "FF Floating Overlay", NotificationManager.IMPORTANCE_LOW)
        )
        val n = Notification.Builder(this, chId)
            .setContentTitle("FF Floating Capture Ready")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(102, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(102, n)
        }
    }

    private fun buildFloatingWindow() {
        fullW = (resources.displayMetrics.widthPixels * 0.88).toInt()
        fullH = (resources.displayMetrics.heightPixels * 0.56).toInt()

        params = WindowManager.LayoutParams(
            fullW,
            fullH,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 24; y = 110 }

        rootView = FrameLayout(this)

        fullContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 16, 20, 16)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#EB07111B"))
                cornerRadius = 26f
                setStroke(3, Color.parseColor("#00E5FF"))
            }
        }

        val topBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        statusTxt = TextView(this).apply {
            text = "FF • 0 pkts"
            setTextColor(Color.parseColor("#00E5FF"))
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        topBar.addView(statusTxt)
        topBar.addView(makeMiniBtn("Mini", "#0284C7") { toggleMiniMode(true) })
        topBar.addView(makeMiniBtn("Save", "#10B981") { saveCapturedFiles() })
        topBar.addView(makeMiniBtn("X", "#EF4444") { stopSelf() })
        enableDrag(topBar, onTap = null)
        fullContainer.addView(topBar)

        val filterScroll = HorizontalScrollView(this).apply { setPadding(0, 10, 0, 8) }
        val filterRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("all" to "All", "auth" to "Auth", "team" to "Team", "match" to "Match", "ffanti_gin" to "FFANTI/GIN", "udp" to "UDP").forEach { (k, lbl) ->
            filterRow.addView(makeMiniBtn(lbl, "#132A3E") { selectedCat = k; renderPackets(CaptureRepository.packets.value) })
        }
        filterScroll.addView(filterRow)
        fullContainer.addView(filterScroll)

        squadBanner = TextView(this).apply {
            text = "Waiting for Squad / Match packets..."
            setTextColor(Color.parseColor("#6EE7B7"))
            textSize = 11f
            setPadding(12, 8, 12, 8)
            background = GradientDrawable().apply { setColor(Color.parseColor("#2210B981")); cornerRadius = 14f }
        }
        fullContainer.addView(squadBanner)

        listScroll = ScrollView(this).apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f) }
        listContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 10, 0, 10) }
        listScroll.addView(listContainer)
        fullContainer.addView(listScroll)

        detailView = ScrollView(this).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            background = GradientDrawable().apply { setColor(Color.parseColor("#FF03070B")); cornerRadius = 16f }
        }
        val dWrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(14, 14, 14, 14) }
        val dTabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        dTabs.addView(makeMiniBtn("Back", "#475569") { detailView.visibility = View.GONE; listScroll.visibility = View.VISIBLE })
        dTabs.addView(makeMiniBtn("Decode", "#0EA5E9") { curTab = "decoded"; updateDetailText() })
        dTabs.addView(makeMiniBtn("Replay", "#10B981") { curTab = "replay"; updateDetailText() })
        dTabs.addView(makeMiniBtn("Hex", "#F59E0B") { curTab = "hex"; updateDetailText() })
        dTabs.addView(makeMiniBtn("Copy", "#334155") { copyDetail() })
        detailText = TextView(this).apply {
            setTextColor(Color.parseColor("#C7F9CC")); textSize = 11f; typeface = Typeface.MONOSPACE; setPadding(0, 10, 0, 0)
        }
        dWrap.addView(dTabs); dWrap.addView(detailText)
        detailView.addView(dWrap)
        fullContainer.addView(detailView)

        miniBubble = LinearLayout(this).apply {
            visibility = View.GONE
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24, 14, 24, 14)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F0071724"))
                cornerRadius = 999f
                setStroke(3, Color.parseColor("#00E5FF"))
            }
        }
        miniText = TextView(this).apply {
            text = "FF • 0"
            setTextColor(Color.parseColor("#00E5FF"))
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
        }
        miniBubble.addView(miniText)
        enableDrag(miniBubble, onTap = { toggleMiniMode(false) })

        rootView.addView(fullContainer)
        rootView.addView(miniBubble)
        windowManager.addView(rootView, params)
    }

    private fun toggleMiniMode(mini: Boolean) {
        isMini = mini
        if (mini) {
            fullContainer.visibility = View.GONE
            miniBubble.visibility = View.VISIBLE
            params.width = WindowManager.LayoutParams.WRAP_CONTENT
            params.height = WindowManager.LayoutParams.WRAP_CONTENT
        } else {
            miniBubble.visibility = View.GONE
            fullContainer.visibility = View.VISIBLE
            params.width = fullW
            params.height = fullH
            renderPackets(CaptureRepository.packets.value)
        }
        windowManager.updateViewLayout(rootView, params)
    }

    private fun observeData() {
        scope.launch {
            var lastRenderMs = 0L
            CaptureRepository.packets.collect { pkts ->
                val active = CaptureRepository.vpnRunning.value
                statusTxt.text = "${if (active) "VPN ON" else "IDLE"} • ${pkts.size} pkts"
                miniText.text = "${if (active) "● " else ""}FF • ${pkts.size}"
                val now = System.currentTimeMillis()
                if (!isMini && detailView.visibility != View.VISIBLE && now - lastRenderMs > 300) {
                    lastRenderMs = now
                    renderPackets(pkts)
                }
            }
        }
        scope.launch {
            combine(CaptureRepository.squad, CaptureRepository.matchInfo) { sq, mf ->
                buildString {
                    if (sq != null) append("Squad Code: ${sq.teamCode} | Members: ${sq.members.size}\n")
                    if (mf != null) append("Match: ${mf.serverIpPort} | Code: ${mf.matchCode}")
                    if (isEmpty()) append("Waiting for Squad / Match packets...")
                }.trim()
            }.collect { squadBanner.text = it }
        }
    }

    private fun renderPackets(pkts: List<CapturedPacketItem>) {
        listContainer.removeAllViews()
        val filtered = pkts.filter { selectedCat == "all" || it.category == selectedCat }.take(60)
        for (p in filtered) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(16, 12, 16, 12)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = 10 }
                background = GradientDrawable().apply { setColor(Color.parseColor("#FF0E1D2D")); cornerRadius = 14f; setStroke(1, Color.parseColor("#3300E5FF")) }
                setOnClickListener {
                    selectedPacket = p
                    detailView.visibility = View.VISIBLE
                    listScroll.visibility = View.GONE
                    updateDetailText()
                }
            }
            card.addView(TextView(this).apply {
                text = "#${p.id} [${p.dir} ${p.prefix}] ${p.title}"
                setTextColor(if (p.dir == "RX") Color.parseColor("#6EE7B7") else Color.parseColor("#00E5FF"))
                textSize = 12f; setTypeface(null, Typeface.BOLD)
            })
            card.addView(TextView(this).apply {
                text = "${p.timeStr} • ${p.subtitle}"
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 10.5f
            })
            listContainer.addView(card)
        }
    }

    private fun updateDetailText() {
        val p = selectedPacket ?: return
        detailText.text = when (curTab) {
            "replay" -> p.replayPy
            "hex" -> p.wireHex
            else -> p.decodedPy
        }
    }

    private fun copyDetail() {
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("FFCapture", detailText.text))
        Toast.makeText(this, "Copied!", Toast.LENGTH_SHORT).show()
    }

    private fun saveCapturedFiles() {
        val ts = System.currentTimeMillis()
        val dir = File(getExternalFilesDir(null), "captures/decoded_$ts").apply { mkdirs() }
        val summarySb = StringBuilder()
        for (p in CaptureRepository.packets.value) {
            val catDir = File(dir, p.category).apply { mkdirs() }
            File(catDir, "${p.id}_decoded.py").writeText(p.decodedPy)
            File(catDir, "${p.id}_replay.py").writeText(p.replayPy)
            File(catDir, "${p.id}_hex.txt").writeText(p.wireHex)
            summarySb.append("#${p.id} [${p.dir} ${p.prefix}] ${p.title}\nHEX: ${p.wireHex}\n${p.decodedPy}\n\n")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val cv = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, "FFCapture_$ts.txt")
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, "Download/FFCapture")
                }
                val uri: Uri? = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                uri?.let { contentResolver.openOutputStream(it)?.use { os -> os.write(summarySb.toString().toByteArray()) } }
            } catch (_: Exception) {}
        }
        Toast.makeText(this, "Saved to Download/FFCapture & App Folder!", Toast.LENGTH_LONG).show()
    }

    private fun makeMiniBtn(txt: String, bgHex: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = txt; setTextColor(Color.WHITE); textSize = 11f; setTypeface(null, Typeface.BOLD)
            setPadding(16, 8, 16, 8)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = 8 }
            background = GradientDrawable().apply { setColor(Color.parseColor(bgHex)); cornerRadius = 12f }
            setOnClickListener { onClick() }
        }
    }

    private fun enableDrag(view: View, onTap: (() -> Unit)?) {
        var initX = 0; var initY = 0; var downX = 0f; var downY = 0f; var moved = false
        view.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x; initY = params.y
                    downX = ev.rawX; downY = ev.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (abs(dx) > 10 || abs(dy) > 10) moved = true
                    params.x = initX + dx.toInt()
                    params.y = initY + dy.toInt()
                    windowManager.updateViewLayout(rootView, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) onTap?.invoke()
                    true
                }
                else -> false
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        try { windowManager.removeView(rootView) } catch (_: Exception) {}
        super.onDestroy()
    }
}
