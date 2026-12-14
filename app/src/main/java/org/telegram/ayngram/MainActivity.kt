package org.telegram.ayngram

import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.sin

class MainActivity : AppCompatActivity() {

    companion object {
        const val DEFAULT_API_ID = 34663048
        const val DEFAULT_API_HASH = "a82138418db39d786af064208883a8a7"
        const val SECRET_ADMIN_PASS = "ayanbro123"
        const val OWNER_TITLE = "Ayan Bro"
    }

    private lateinit var prefs: SharedPreferences
    private var serverUrl = "http://127.0.0.1:8765"
    private var userToken = ""
    private var userPhone = ""

    private lateinit var chatListContainer: LinearLayout
    private lateinit var emptyText: TextView
    private lateinit var appTitleText: TextView
    private lateinit var searchInput: EditText

    private var allMessages = ArrayList<JSONObject>()
    private var lastData: JSONObject? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("ayngram_prefs", Context.MODE_PRIVATE)
        serverUrl = prefs.getString("server_url", "http://127.0.0.1:8765") ?: "http://127.0.0.1:8765"
        userToken = prefs.getString("user_token", "") ?: ""
        userPhone = prefs.getString("user_phone", "") ?: ""

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0E1621")) // Telegram Dark Background
        }

        // ================= Official Telegram Top Bar =================
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#17212B")) // Telegram Surface Header
            setPadding(32, 42, 24, 24)
            elevation = 8f
        }

        // Hamburger Menu (Tap -> Sound & Options)
        val btnMenu = TextView(this).apply {
            text = "☰"
            setTextColor(Color.parseColor("#7E8C99"))
            textSize = 22f
            setPadding(8, 4, 24, 4)
            setOnClickListener {
                playTelegramClick()
                showMenuDialog()
            }
        }

        // Official App Title (Long Press -> SECRET ADMIN PANEL)
        appTitleText = TextView(this).apply {
            text = "Telegram"
            setTextColor(Color.WHITE)
            textSize = 19f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

            setOnLongClickListener {
                playHaptic()
                promptSecretAdminLogin()
                true
            }
        }

        val btnSearch = TextView(this).apply {
            text = "🔍"
            setTextColor(Color.parseColor("#7E8C99"))
            textSize = 17f
            setPadding(12, 4, 8, 4)
            setOnClickListener {
                playTelegramClick()
                toggleSearch()
            }
        }

        topBar.addView(btnMenu)
        topBar.addView(appTitleText)
        topBar.addView(btnSearch)
        root.addView(topBar)

        // Search Bar (Hidden by default)
        searchInput = EditText(this).apply {
            hint = "Search chats or messages..."
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#7E8C99"))
            textSize = 13f
            visibility = View.GONE
            setPadding(32, 18, 32, 18)
            setBackgroundColor(Color.parseColor("#131D27"))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { filterChats(s.toString()) }
                override fun afterTextChanged(s: android.text.Editable?) {}
            })
        }
        root.addView(searchInput)

        // ================= Chat Feed (Scrollable) =================
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            setBackgroundColor(Color.parseColor("#0E1621"))
        }

        chatListContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        emptyText = TextView(this).apply {
            text = "No personal messages yet.\nChannels & public group chatter are completely filtered!"
            setTextColor(Color.parseColor("#7E8C99"))
            textSize = 13.5f
            gravity = Gravity.CENTER
            setPadding(40, 160, 40, 40)
            visibility = View.GONE
        }
        chatListContainer.addView(emptyText)
        scroll.addView(chatListContainer)
        root.addView(scroll)

        setContentView(root)

        if (userToken.isEmpty()) {
            showTelegramLoginDialog()
        } else {
            startLiveInboxSync()
        }
    }

    private fun toggleSearch() {
        if (searchInput.visibility == View.VISIBLE) {
            searchInput.visibility = View.GONE
            searchInput.setText("")
            filterChats("")
        } else {
            searchInput.visibility = View.VISIBLE
            searchInput.requestFocus()
        }
    }

    // ==========================================================================
    // Telegram-Style Login Dialog (Phone -> OTP -> Login)
    // ==========================================================================
    private fun showTelegramLoginDialog() {
        val view = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#17212B"))
            setPadding(44, 36, 44, 36)
        }

        view.addView(TextView(this).apply {
            text = "Your Phone"
            setTextColor(Color.WHITE)
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, 6)
        })

        view.addView(TextView(this).apply {
            text = "Please enter your number in international format to sign in."
            setTextColor(Color.parseColor("#7E8C99"))
            textSize = 12.5f
            setPadding(0, 0, 0, 20)
        })

        val inPhone = makeTelegramInput("Phone number (+880...)", "+880")
        view.addView(inPhone)

        val btnNext = Button(this).apply {
            text = "NEXT"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#2481CC"))
            setTypeface(null, Typeface.BOLD)
        }
        view.addView(btnNext)

        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .setCancelable(false)
            .create()

        btnNext.setOnClickListener {
            playTelegramClick()
            val phone = inPhone.text.toString().trim()
            if (phone.length < 9) {
                Toast.makeText(this, "Please enter valid phone number", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            btnNext.isEnabled = false
            btnNext.text = "SENDING CODE..."

            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    val res = httpPost("$serverUrl/api/auth/send_code", JSONObject().apply {
                        put("api_id", DEFAULT_API_ID)
                        put("api_hash", DEFAULT_API_HASH)
                        put("phone", phone)
                    })
                    withContext(Dispatchers.Main) {
                        btnNext.isEnabled = true
                        btnNext.text = "NEXT"
                        if (res.optBoolean("ok")) {
                            userPhone = phone
                            val token = res.getString("token")
                            dialog.dismiss()
                            showOtpCodeDialog(token, phone)
                        } else {
                            Toast.makeText(this@MainActivity, res.optString("error", "Failed to send code"), Toast.LENGTH_LONG).show()
                        }
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        btnNext.isEnabled = true
                        btnNext.text = "NEXT"
                        Toast.makeText(this@MainActivity, "Server connection failed: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        dialog.show()
    }

    private fun showOtpCodeDialog(token: String, phone: String) {
        val view = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#17212B"))
            setPadding(44, 36, 44, 36)
        }

        view.addView(TextView(this).apply {
            text = "Enter Code"
            setTextColor(Color.WHITE)
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, 6)
        })

        view.addView(TextView(this).apply {
            text = "We have sent the login code to your Telegram app for $phone"
            setTextColor(Color.parseColor("#7E8C99"))
            textSize = 12.5f
            setPadding(0, 0, 0, 20)
        })

        val inCode = makeTelegramInput("Code", "")
        val inPass = makeTelegramInput("2-Step Password (optional)", "")
        view.addView(inCode)
        view.addView(inPass)

        val btnConfirm = Button(this).apply {
            text = "VERIFY"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#2481CC"))
            setTypeface(null, Typeface.BOLD)
        }
        view.addView(btnConfirm)

        val dialog = AlertDialog.Builder(this)
            .setView(view)
            .setCancelable(false)
            .create()

        btnConfirm.setOnClickListener {
            playTelegramClick()
            val code = inCode.text.toString().trim()
            val pass = inPass.text.toString().trim()
            if (code.isEmpty()) return@setOnClickListener

            btnConfirm.isEnabled = false
            btnConfirm.text = "VERIFYING..."

            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    val res = httpPost("$serverUrl/api/auth/verify_code", JSONObject().apply {
                        put("token", token)
                        put("code", code)
                        if (pass.isNotEmpty()) put("password", pass)
                    })
                    withContext(Dispatchers.Main) {
                        btnConfirm.isEnabled = true
                        btnConfirm.text = "VERIFY"
                        if (res.optBoolean("ok")) {
                            userToken = token
                            prefs.edit().putString("user_token", token).putString("user_phone", userPhone).apply()
                            dialog.dismiss()
                            Toast.makeText(this@MainActivity, "Connected to Telegram!", Toast.LENGTH_SHORT).show()
                            startLiveInboxSync()
                        } else {
                            Toast.makeText(this@MainActivity, res.optString("error", "Invalid code"), Toast.LENGTH_LONG).show()
                        }
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        btnConfirm.isEnabled = true
                        btnConfirm.text = "VERIFY"
                        Toast.makeText(this@MainActivity, "Error: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        dialog.show()
    }

    // ==========================================================================
    // Live Polling & Chat List Rendering
    // ==========================================================================
    private fun startLiveInboxSync() {
        lifecycleScope.launch(Dispatchers.IO) {
            while (true) {
                if (userToken.isNotEmpty()) {
                    try {
                        val d = httpGet("$serverUrl/api/user/inbox?token=$userToken")
                        lastData = d
                        withContext(Dispatchers.Main) {
                            val arr = d.optJSONArray("messages")
                            val list = ArrayList<JSONObject>()
                            if (arr != null) {
                                for (i in 0 until arr.length()) list.add(arr.getJSONObject(i))
                            }
                            allMessages = list
                            filterChats(searchInput.text.toString())
                        }
                    } catch (_: Exception) {}
                }
                delay(2200)
            }
        }
    }

    private fun filterChats(query: String) {
        chatListContainer.removeAllViews()
        val q = query.trim().lowercase()
        val filtered = allMessages.filter {
            val name = it.optString("sender_name", "").lowercase()
            val text = it.optString("text", "").lowercase()
            q.isEmpty() || name.contains(q) || text.contains(q)
        }

        if (filtered.isEmpty()) {
            emptyText.visibility = View.VISIBLE
            chatListContainer.addView(emptyText)
            return
        }
        emptyText.visibility = View.GONE

        for (m in filtered) {
            val row = buildTelegramChatRow(m)
            chatListContainer.addView(row)
        }
    }

    // ==========================================================================
    // Exact Telegram Chat Row Design
    // ==========================================================================
    private fun buildTelegramChatRow(m: JSONObject): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#0E1621"))
            setPadding(28, 18, 28, 18)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                playTelegramClick()
                showChatConversationDialog(m)
            }
        }

        val sName = m.optString("sender_name", "User")
        val isGrp = m.optString("kind") == "GROUP_REPLY"

        // Telegram Circular Avatar with Initials
        val avatar = TextView(this).apply {
            text = sName.take(2).uppercase()
            setTextColor(Color.WHITE)
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(116, 116).apply { rightMargin = 28 }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(pickAvatarColor(sName))
            }
        }
        row.addView(avatar)

        // Center Content (Title + Last Message)
        val center = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val nameText = TextView(this).apply {
            text = sName
            setTextColor(Color.WHITE)
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val timeText = TextView(this).apply {
            text = m.optString("time_str", "")
            setTextColor(Color.parseColor("#7E8C99"))
            textSize = 11.5f
        }
        titleRow.addView(nameText)
        titleRow.addView(timeText)
        center.addView(titleRow)

        val snippetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val snippetText = TextView(this).apply {
            text = m.optString("text", "")
            setTextColor(Color.parseColor("#7E8C99"))
            textSize = 13.5f
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        snippetRow.addView(snippetText)

        if (isGrp) {
            val badge = TextView(this).apply {
                text = "REPLY"
                setTextColor(Color.parseColor("#F59E0B"))
                textSize = 9.5f
                setTypeface(null, Typeface.BOLD)
                setPadding(10, 2, 10, 2)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#26F59E0B"))
                    cornerRadius = 8f
                }
            }
            snippetRow.addView(badge)
        }
        center.addView(snippetRow)
        row.addView(center)

        return row
    }

    // ==========================================================================
    // Telegram Bubble Chat & Reply Dialog
    // ==========================================================================
    private fun showChatConversationDialog(m: JSONObject) {
        val dialogView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0E1621"))
        }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#17212B"))
            setPadding(28, 24, 28, 24)
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(TextView(this).apply {
            text = m.optString("sender_name")
            setTextColor(Color.WHITE)
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        dialogView.addView(top)

        // Incoming Bubble (Left)
        val bubbleScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 500)
            setPadding(24, 20, 24, 20)
        }
        val bubbleWrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val incomingBubble = TextView(this).apply {
            text = m.optString("text")
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding(24, 18, 24, 18)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#182533")) // Telegram Incoming Message Bubble
                cornerRadius = 24f
            }
        }
        bubbleWrap.addView(incomingBubble)
        bubbleScroll.addView(bubbleWrap)
        dialogView.addView(bubbleScroll)

        // Bottom Input Row
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#17212B"))
            setPadding(20, 14, 20, 14)
            gravity = Gravity.CENTER_VERTICAL
        }
        val inMsg = EditText(this).apply {
            hint = "Message..."
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#7E8C99"))
            textSize = 13.5f
            setBackgroundColor(Color.TRANSPARENT)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnSend = TextView(this).apply {
            text = "➤"
            setTextColor(Color.parseColor("#2481CC"))
            textSize = 20f
            setPadding(20, 8, 20, 8)
        }
        bar.addView(inMsg)
        bar.addView(btnSend)
        dialogView.addView(bar)

        val alert = AlertDialog.Builder(this)
            .setView(dialogView)
            .create()

        btnSend.setOnClickListener {
            val replyText = inMsg.text.toString().trim()
            if (replyText.isEmpty()) return@setOnClickListener
            playTelegramClick()
            inMsg.setText("")

            // Append outgoing bubble locally
            val outgoingBubble = TextView(this).apply {
                text = replyText
                setTextColor(Color.WHITE)
                textSize = 14f
                setPadding(24, 18, 24, 18)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    gravity = Gravity.END
                    topMargin = 16
                }
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#2B5278")) // Telegram Outgoing Message Bubble
                    cornerRadius = 24f
                }
            }
            bubbleWrap.addView(outgoingBubble)

            lifecycleScope.launch(Dispatchers.IO) {
                httpPost("$serverUrl/api/user/reply", JSONObject().apply {
                    put("token", userToken)
                    put("chat_id", m.optLong("chat_id"))
                    put("reply_to", m.optInt("msg_id"))
                    put("text", replyText)
                })
            }
        }

        alert.show()
    }

    // ==========================================================================
    // Secret Hidden Admin Panel (Only triggered by Long-Pressing "Telegram")
    // ==========================================================================
    private fun promptSecretAdminLogin() {
        val inPass = EditText(this).apply {
            hint = "Enter Admin Password"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#17212B"))
            setPadding(24, 20, 24, 20)
        }
        AlertDialog.Builder(this)
            .setTitle("👑 Owner Verification")
            .setView(inPass)
            .setPositiveButton("Enter") { _, _ ->
                if (inPass.text.toString().trim() == SECRET_ADMIN_PASS) {
                    playTelegramClick()
                    showMasterAdminDialog()
                } else {
                    Toast.makeText(this, "Access Denied", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showMasterAdminDialog() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121921"))
            setPadding(32, 28, 32, 28)
        }

        root.addView(TextView(this).apply {
            text = "⚡ Ayan Bro Master Control"
            setTextColor(Color.parseColor("#F5B942"))
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
        })

        val txtStats = TextView(this).apply {
            text = "Loading Server Stats..."
            setTextColor(Color.WHITE)
            textSize = 12.5f
            setPadding(0, 14, 0, 14)
        }
        root.addView(txtStats)

        val inAnn = makeTelegramInput("Broadcast notice to all app users", "")
        val btnAnn = Button(this).apply {
            text = "SEND ANNOUNCEMENT"
            setBackgroundColor(Color.parseColor("#F5B942"))
            setTextColor(Color.parseColor("#171108"))
        }
        root.addView(inAnn)
        root.addView(btnAnn)

        val alert = AlertDialog.Builder(this)
            .setView(root)
            .setPositiveButton("Close", null)
            .create()

        btnAnn.setOnClickListener {
            val msg = inAnn.text.toString().trim()
            if (msg.isEmpty()) return@setOnClickListener
            lifecycleScope.launch(Dispatchers.IO) {
                httpPost("$serverUrl/api/admin/announcement", JSONObject().apply {
                    put("announcement", msg)
                }, SECRET_ADMIN_PASS)
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Broadcast sent!", Toast.LENGTH_SHORT).show()
                    inAnn.setText("")
                }
            }
        }

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val stats = httpGet("$serverUrl/api/admin/stats?admin_key=$SECRET_ADMIN_PASS")
                withContext(Dispatchers.Main) {
                    txtStats.text = "Owner: $OWNER_TITLE\nTotal Registered Users: ${stats.optInt("total_registered_users")}\nActive Sessions: ${stats.optInt("total_active_sessions")}\nMessages Filtered: ${stats.optInt("total_messages_processed")}"
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { txtStats.text = "Stats load failed: ${e.message}" }
            }
        }

        alert.show()
    }

    // ==========================================================================
    // Menu & Auto-Reply Settings Dialog
    // ==========================================================================
    private fun showMenuDialog() {
        val view = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#17212B"))
            setPadding(32, 28, 32, 28)
        }

        view.addView(TextView(this).apply {
            text = "Settings & Auto-Reply"
            setTextColor(Color.WHITE)
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, 14)
        })

        val settings = lastData?.optJSONObject("settings") ?: JSONObject()
        val sw = Switch(this).apply {
            text = "Offline Auto-Reply"
            setTextColor(Color.WHITE)
            isChecked = settings.optBoolean("auto_reply_enabled", false)
        }
        val inMsg = makeTelegramInput("Away Message", settings.optString("away_message", "আমি এখন অফলাইনে আছি, পরে কথা বলব।"))

        val btnSave = Button(this).apply {
            text = "SAVE SETTINGS"
            setBackgroundColor(Color.parseColor("#2481CC"))
            setTextColor(Color.WHITE)
        }
        val btnLogout = Button(this).apply {
            text = "LOGOUT ACCOUNT"
            setBackgroundColor(Color.parseColor("#EF4444"))
            setTextColor(Color.WHITE)
        }

        view.addView(sw)
        view.addView(inMsg)
        view.addView(btnSave)
        view.addView(Space(this).apply { layoutParams = LinearLayout.LayoutParams(1, 14) })
        view.addView(btnLogout)

        val dialog = AlertDialog.Builder(this).setView(view).create()

        btnSave.setOnClickListener {
            playTelegramClick()
            lifecycleScope.launch(Dispatchers.IO) {
                httpPost("$serverUrl/api/user/settings", JSONObject().apply {
                    put("token", userToken)
                    put("auto_reply_enabled", sw.isChecked)
                    put("away_message", inMsg.text.toString().trim())
                })
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Settings updated!", Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                }
            }
        }

        btnLogout.setOnClickListener {
            playTelegramClick()
            userToken = ""
            prefs.edit().remove("user_token").apply()
            dialog.dismiss()
            showTelegramLoginDialog()
        }

        dialog.show()
    }

    // ==========================================================================
    // Tap Sound, Vibration & Helpers
    // ==========================================================================
    private fun playTelegramClick() {
        playHaptic()
        lifecycleScope.launch(Dispatchers.Default) {
            try {
                // Synthesizes a soft, pleasant official-style click tone in pure code
                val sampleRate = 44100
                val durationMs = 18
                val numSamples = (durationMs * sampleRate) / 1000
                val buffer = ShortArray(numSamples)
                for (i in 0 until numSamples) {
                    val angle = 2.0 * Math.PI * i / (sampleRate / 920.0)
                    buffer[i] = (sin(angle) * 32767 * (1.0 - (i.toDouble() / numSamples))).toInt().toShort()
                }
                val track = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(numSamples * 2)
                    .build()
                track.write(buffer, 0, numSamples)
                track.play()
                delay(durationMs.toLong() + 10)
                track.release()
            } catch (_: Exception) {}
        }
    }

    private fun playHaptic() {
        try {
            val v = getSystemService(VIBRATOR_SERVICE) as Vibrator
            v.vibrate(VibrationEffect.createOneShot(12, 100))
        } catch (_: Exception) {
            window.decorView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        }
    }

    private fun pickAvatarColor(name: String): Int {
        val colors = intArrayOf(
            Color.parseColor("#E17076"), Color.parseColor("#FAA774"),
            Color.parseColor("#A695E7"), Color.parseColor("#7BC862"),
            Color.parseColor("#6EC9CB"), Color.parseColor("#65AADD"),
            Color.parseColor("#EE7AAE")
        )
        val hash = kotlin.math.abs(name.hashCode())
        return colors[hash % colors.size]
    }

    private fun makeTelegramInput(hintText: String, defaultText: String): EditText {
        return EditText(this).apply {
            hint = hintText
            setText(defaultText)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#7E8C99"))
            textSize = 14f
            setPadding(24, 20, 24, 20)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0E1621"))
                cornerRadius = 14f
                setStroke(2, Color.parseColor("#243142"))
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = 14 }
        }
    }

    private fun httpGet(urlStr: String): JSONObject {
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 6000
        val text = conn.inputStream.bufferedReader().use { it.readText() }
        return JSONObject(text)
    }

    private fun httpPost(urlStr: String, json: JSONObject, adminKey: String? = null): JSONObject {
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.setRequestProperty("Content-Type", "application/json")
        if (adminKey != null) conn.setRequestProperty("X-Admin-Key", adminKey)
        conn.doOutput = true
        conn.connectTimeout = 8000
        conn.outputStream.use { it.write(json.toString().toByteArray()) }
        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        val text = stream.bufferedReader().use { it.readText() }
        return JSONObject(text)
    }
}
