package com.ffcapture.studio

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.os.*
import android.view.*
import android.widget.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import kotlin.math.abs

class FloatingOverlayService : Service() {
    companion object {
        const val ACTION_TOGGLE_MINI = "OVL_TOGGLE_MINI"
        const val ACTION_SAVE_ALL = "OVL_SAVE_ALL"
        const val ACTION_STOP_ALL = "OVL_STOP_ALL"
        private const val NOTIF_ID = 102
        private const val CH_ID = "ff_overlay_vip_ch"
    }

    private lateinit var windowManager: WindowManager
    private lateinit var params: WindowManager.LayoutParams
    private lateinit var rootView: FrameLayout
    private lateinit var fullContainer: LinearLayout
    private lateinit var miniBubble: LinearLayout
    private lateinit var miniText: TextView

    private lateinit var listContainer: LinearLayout
    private lateinit var listScroll: ScrollView
    private lateinit var termScroll: ScrollView
    private lateinit var termText: TextView
    private lateinit var squadBanner: TextView
    private lateinit var statusTxt: TextView
    private lateinit var detailView: ScrollView
    private lateinit var detailText: TextView

    private var selectedCat = "all"
    private var selectedPacket: CapturedPacketItem? = null
    private var curTab = "decoded"
    private var isMini = false
    private var isHidden = false
    private var showTerminal = false
    private var fullW = 0
    private var fullH = 0
    private var lastNotifUpdateMs = 0L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CH_ID, "FF Capture VIP Controls", NotificationManager.IMPORTANCE_LOW)
        )
        startOverlayForeground()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        buildFloatingWindow()
        observeData()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE_MINI -> {
                if (isHidden) {
                    isHidden = false
                    rootView.visibility = View.VISIBLE
                    toggleMiniMode(false)
                } else {
                    toggleMiniMode(!isMini)
                }
            }
            ACTION_SAVE_ALL -> {
                val path = ExportEngine.exportAll(this)
                Toast.makeText(this, "Saved to $path", Toast.LENGTH_LONG).show()
            }
            ACTION_STOP_ALL -> {
                startService(Intent(this, CaptureVpnService::class.java).setAction(CaptureVpnService.ACTION_STOP))
                stopSelf()
            }
        }
        return START_STICKY
    }

    private fun buildNotification(pktCount: Int): Notification {
        val piOpen = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val piMini = PendingIntent.getService(
            this, 1, Intent(this, FloatingOverlayService::class.java).setAction(ACTION_TOGGLE_MINI),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val piSave = PendingIntent.getService(
            this, 2, Intent(this, FloatingOverlayService::class.java).setAction(ACTION_SAVE_ALL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val piStop = PendingIntent.getService(
            this, 3, Intent(this, FloatingOverlayService::class.java).setAction(ACTION_STOP_ALL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val actMini = Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_menu_view), if (isMini || isHidden) "Open Box" else "Mini", piMini).build()
        val actSave = Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_menu_save), "Save All", piSave).build()
        val actStop = Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "Stop", piStop).build()

        return Notification.Builder(this, CH_ID)
            .setContentTitle("FF Capture VIP · Owner: Ayan Bro")
            .setContentText("Captured: $pktCount pkts • Hosts: ${CaptureRepository.hosts.value.size}")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(piOpen)
            .addAction(actMini)
            .addAction(actSave)
            .addAction(actStop)
            .setOngoing(true)
            .build()
    }

    private fun startOverlayForeground() {
        val n = buildNotification(CaptureRepository.packets.value.size)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun updateNotificationThrottled(count: Int) {
        val now = System.currentTimeMillis()
        if (now - lastNotifUpdateMs < 1500L) return
        lastNotifUpdateMs = now
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(count))
    }

    private fun buildFloatingWindow() {
        fullW = (resources.displayMetrics.widthPixels * 0.90).toInt()
        fullH = (resources.displayMetrics.heightPixels * 0.58).toInt()

        params = WindowManager.LayoutParams(
            fullW, fullH,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START; x = 20; y = 100 }

        rootView = FrameLayout(this)

        fullContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 16, 20, 16)
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#F2071320"), Color.parseColor("#F2040910"))
            ).apply {
                cornerRadius = 30f
                setStroke(3, Color.parseColor("#00E5FF"))
            }
        }

        // Top Bar with Credit & Controls
        val topBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        statusTxt = TextView(this).apply {
            text = "⚡ AYAN BRO • 0 pkts"
            setTextColor(Color.parseColor("#F5B942"))
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        topBar.addView(statusTxt)
        topBar.addView(makePillBtn("Mini", "#0284C7") { toggleMiniMode(true) })
        topBar.addView(makePillBtn("Hide", "#475569") { isHidden = true; rootView.visibility = View.GONE; updateNotificationThrottled(CaptureRepository.packets.value.size) })
        topBar.addView(makePillBtn("Save", "#10B981") {
            val p = ExportEngine.exportAll(this)
            Toast.makeText(this, "Saved: $p", Toast.LENGTH_LONG).show()
        })
        topBar.addView(makePillBtn("Stop", "#EF4444") {
            startService(Intent(this, CaptureVpnService::class.java).setAction(CaptureVpnService.ACTION_STOP))
            stopSelf()
        })
        enableDrag(topBar, onTap = null)
        fullContainer.addView(topBar)

        // Filter Pills + Terminal Switch
        val filterScroll = HorizontalScrollView(this).apply { setPadding(0, 10, 0, 8) }
        val filterRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(
            "all" to "All",
            "term" to "Terminal",
            "auth" to "MajorLogin/Auth",
            "http_url" to "Server URLs",
            "team" to "Squad/Team",
            "match" to "Match",
            "ffanti_gin" to "FFANTI/GIN",
            "udp" to "UDP"
        ).forEach { (k, lbl) ->
            filterRow.addView(makePillBtn(lbl, if (k == "term") "#7C3AED" else "#12293D") {
                if (k == "term") {
                    showTerminal = true
                    detailView.visibility = View.GONE
                    listScroll.visibility = View.GONE
                    termScroll.visibility = View.VISIBLE
                    renderTerminal(CaptureRepository.terminalLogs.value)
                } else {
                    showTerminal = false
                    selectedCat = k
                    termScroll.visibility = View.GONE
                    detailView.visibility = View.GONE
                    listScroll.visibility = View.VISIBLE
                    renderPackets(CaptureRepository.packets.value)
                }
            })
        }
        filterScroll.addView(filterRow)
        fullContainer.addView(filterScroll)

        squadBanner = TextView(this).apply {
            text = "Owner: Ayan Bro • Waiting for Free Fire traffic..."
            setTextColor(Color.parseColor("#6EE7B7"))
            textSize = 11f
            setPadding(14, 8, 14, 8)
            background = GradientDrawable().apply { setColor(Color.parseColor("#2410B981")); cornerRadius = 14f }
        }
        fullContainer.addView(squadBanner)

        listScroll = ScrollView(this).apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f) }
        listContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 10, 0, 10) }
        listScroll.addView(listContainer)
        fullContainer.addView(listScroll)

        // Live Terminal Box inside Overlay
        termScroll = ScrollView(this).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            background = GradientDrawable().apply { setColor(Color.parseColor("#FF02060B")); cornerRadius = 16f; setStroke(1, Color.parseColor("#3310B981")) }
        }
        termText = TextView(this).apply {
            setTextColor(Color.parseColor("#4ADE80"))
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            setPadding(14, 12, 14, 12)
        }
        termScroll.addView(termText)
        fullContainer.addView(termScroll)

        // Detail Inspector
        detailView = ScrollView(this).apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            background = GradientDrawable().apply { setColor(Color.parseColor("#FF03070B")); cornerRadius = 16f }
        }
        val dWrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(14, 14, 14, 14) }
        val dTabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        dTabs.addView(makePillBtn("Back", "#475569") { detailView.visibility = View.GONE; listScroll.visibility = View.VISIBLE })
        dTabs.addView(makePillBtn("Decode", "#0EA5E9") { curTab = "decoded"; updateDetailText() })
        dTabs.addView(makePillBtn("Python", "#10B981") { curTab = "replay"; updateDetailText() })
        dTabs.addView(makePillBtn("Hex", "#F59E0B") { curTab = "hex"; updateDetailText() })
        dTabs.addView(makePillBtn("Copy", "#334155") { copyDetail() })
        detailText = TextView(this).apply {
            setTextColor(Color.parseColor("#C7F9CC")); textSize = 11f; typeface = Typeface.MONOSPACE; setPadding(0, 10, 0, 0)
        }
        dWrap.addView(dTabs); dWrap.addView(detailText)
        detailView.addView(dWrap)
        fullContainer.addView(detailView)

        // Mini Floating Pill
        miniBubble = LinearLayout(this).apply {
            visibility = View.GONE
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24, 14, 24, 14)
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#F2071828"), Color.parseColor("#F20A2538"))
            ).apply {
                cornerRadius = 999f
                setStroke(3, Color.parseColor("#00E5FF"))
            }
        }
        miniText = TextView(this).apply {
            text = "⚡ AYAN • 0"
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
            if (!showTerminal && detailView.visibility != View.VISIBLE) renderPackets(CaptureRepository.packets.value)
        }
        windowManager.updateViewLayout(rootView, params)
        updateNotificationThrottled(CaptureRepository.packets.value.size)
    }

    private fun observeData() {
        scope.launch {
            var lastRenderMs = 0L
            CaptureRepository.packets.collect { pkts ->
                val active = CaptureRepository.vpnRunning.value
                statusTxt.text = "${if (active) "⚡ LIVE" else "IDLE"} • ${pkts.size} pkts"
                miniText.text = "${if (active) "⚡ " else ""}AYAN • ${pkts.size}"
                updateNotificationThrottled(pkts.size)
                val now = System.currentTimeMillis()
                if (!isMini && !isHidden && !showTerminal && detailView.visibility != View.VISIBLE && now - lastRenderMs > 300) {
                    lastRenderMs = now
                    renderPackets(pkts)
                }
            }
        }
        scope.launch {
            var lastTermMs = 0L
            CaptureRepository.terminalLogs.collect { logs ->
                val now = System.currentTimeMillis()
                if (showTerminal && !isMini && !isHidden && now - lastTermMs > 250) {
                    lastTermMs = now
                    renderTerminal(logs)
                }
            }
        }
        scope.launch {
            combine(CaptureRepository.squad, CaptureRepository.matchInfo, CaptureRepository.hosts) { sq, mf, hs ->
                buildString {
                    if (sq != null) append("Squad Code: ${sq.teamCode} | Members: ${sq.members.size}\n")
                    if (mf != null) append("Match: ${mf.serverIpPort} | Code: ${mf.matchCode}\n")
                    if (hs.isNotEmpty()) append("URLs Found: ${hs.size} (Latest: https://${hs.first().host})")
                    if (isEmpty()) append("Owner: Ayan Bro • Ready to capture...")
                }.trim()
            }.collect { squadBanner.text = it }
        }
    }

    private fun renderTerminal(logs: List<String>) {
        termText.text = logs.take(80).joinToString("\n")
    }

    private fun renderPackets(pkts: List<CapturedPacketItem>) {
        listContainer.removeAllViews()
        val filtered = pkts.filter { selectedCat == "all" || it.category == selectedCat }.take(60)
        for (p in filtered) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(16, 12, 16, 12)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = 10 }
                background = GradientDrawable().apply { setColor(Color.parseColor("#FF0E1D2D")); cornerRadius = 16f; setStroke(1, Color.parseColor("#4400E5FF")) }
                setOnClickListener {
                    selectedPacket = p
                    detailView.visibility = View.VISIBLE
                    listScroll.visibility = View.GONE
                    termScroll.visibility = View.GONE
                    updateDetailText()
                }
            }
            card.addView(TextView(this).apply {
                text = "#${p.id} [${p.dir} ${p.prefix}] ${p.originalName}"
                setTextColor(if (p.dir == "RX") Color.parseColor("#6EE7B7") else if (p.dir == "TLS" || p.dir == "HTTP") Color.parseColor("#F5B942") else Color.parseColor("#00E5FF"))
                textSize = 12f; setTypeface(null, Typeface.BOLD)
            })
            card.addView(TextView(this).apply {
                text = p.purposeNote
                setTextColor(Color.parseColor("#CBD5E1"))
                textSize = 10.5f
            })
            card.addView(TextView(this).apply {
                text = "${p.timeStr} • ${p.src} -> ${p.dst}"
                setTextColor(Color.parseColor("#64748B"))
                textSize = 9.5f
            })
            listContainer.addView(card)
        }
    }

    private fun updateDetailText() {
        val p = selectedPacket ?: return
        detailText.text = when (curTab) {
            "replay" -> p.replayPy
            "hex" -> p.wireHex
            else -> "# ${p.originalName} (${p.purposeNote})\n\n${p.decodedPy}"
        }
    }

    private fun copyDetail() {
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("FFCapture", detailText.text))
        Toast.makeText(this, "Copied!", Toast.LENGTH_SHORT).show()
    }

    private fun makePillBtn(txt: String, bgHex: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = txt; setTextColor(Color.WHITE); textSize = 11f; setTypeface(null, Typeface.BOLD)
            setPadding(18, 9, 18, 9)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = 8 }
            background = GradientDrawable().apply { setColor(Color.parseColor(bgHex)); cornerRadius = 999f }
            setOnClickListener { onClick() }
        }
    }

    private fun enableDrag(view: View, onTap: (() -> Unit)?) {
        var initX = 0; var initY = 0; var downX = 0f; var downY = 0f; var moved = false
        view.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> { initX = params.x; initY = params.y; downX = ev.rawX; downY = ev.rawY; moved = false; true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX; val dy = ev.rawY - downY
                    if (abs(dx) > 10 || abs(dy) > 10) moved = true
                    params.x = initX + dx.toInt(); params.y = initY + dy.toInt()
                    windowManager.updateViewLayout(rootView, params); true
                }
                MotionEvent.ACTION_UP -> { if (!moved) onTap?.invoke(); true }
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
