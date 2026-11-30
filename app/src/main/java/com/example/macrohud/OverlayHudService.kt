package com.example.macrohud

import android.app.*
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.*
import android.text.InputType
import android.content.pm.PackageManager
import rikka.shizuku.Shizuku
import kotlin.math.abs
import kotlin.math.max

class OverlayHudService : Service() {

    private lateinit var wm: WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val views = mutableListOf<View>()
    private val buttons = linkedMapOf<Int, HudButton>()

    private var mainButton: TextView? = null
    private var lockButton: TextView? = null
    private var timerButton: TextView? = null
    private var mainPositionLocked = false
    private var sequenceGeneration = 0

    private val prefs by lazy { getSharedPreferences("hud", MODE_PRIVATE) }

    private data class HudButton(
        val id: Int,
        val view: TextView,
        var x: Int,
        var y: Int,
        var delayMs: Long
    )

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        createNotification()
        createHud()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun createNotification() {
        val channelId = "macrohud_service"
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(channelId, "MacroHUD Overlay", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, channelId) else Notification.Builder(this)
        val notification = builder
            .setContentTitle("MacroHUD is Active")
            .setContentText("Floating HUD controls are running")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(22, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(22, notification)
        }
    }

    private fun overlayParams(x: Int, y: Int, width: Int, height: Int): WindowManager.LayoutParams {
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
        return WindowManager.LayoutParams(
            width, height, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }
    }

    private fun addOverlay(view: View, params: WindowManager.LayoutParams) {
        try {
            wm.addView(view, params)
            views.add(view)
        } catch (_: Exception) {
            toast("Overlay could not be displayed. Check overlay permission.")
        }
    }

    private fun makeButton(text: String, color: Int, textSize: Float = 15f, radius: Float = 14f): TextView {
        return TextView(this).apply {
            this.text = text
            this.textSize = textSize
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(radius.toInt()).toFloat()
                setColor(color)
                setStroke(dp(2), Color.WHITE)
            }
            isClickable = true
        }
    }

    private fun createHud() {
        val dm = resources.displayMetrics
        val screenW = dm.widthPixels
        val screenH = dm.heightPixels

        timerButton = makeButton("TIME", 0xDD263445.toInt(), 13f).also { button ->
            addOverlay(button, overlayParams(dp(10), dp(22), dp(86), dp(46)))
            button.setOnClickListener { showTimingDialog() }
        }

        lockButton = makeButton("UNLOCKED", 0xDD263445.toInt(), 11f).also { button ->
            addOverlay(button, overlayParams(max(dp(10), screenW - dp(112)), dp(22), dp(102), dp(46)))
            button.setOnClickListener {
                mainPositionLocked = !mainPositionLocked
                updateMainAppearance()
                toast(if (mainPositionLocked) "Main button position locked" else "Main button can be moved")
            }
        }

        // Exactly three sequence buttons, deliberately larger than the original 56 px buttons.
        val buttonWidth = dp(104)
        val buttonHeight = dp(66)
        val gap = dp(8)
        val totalWidth = buttonWidth * 3 + gap * 2
        val startX = max(dp(8), (screenW - totalWidth) / 2)
        val rowY = (screenH * 0.72f).toInt().coerceAtMost(screenH - buttonHeight - dp(20))

        for (id in 1..3) {
            val x = startX + (id - 1) * (buttonWidth + gap)
            addSequenceButton(id, x, rowY, buttonWidth, buttonHeight)
        }

        // The main HOLD & DRAG control is intentionally the largest button.
        val mainW = dp(142)
        val mainH = dp(104)
        val mainX = max(dp(8), screenW - mainW - dp(14))
        val mainY = (screenH * 0.43f).toInt().coerceIn(dp(80), max(dp(80), screenH - mainH - dp(30)))
        mainButton = makeButton("HOLD &\nDRAG", 0xCCDD5A35.toInt(), 17f, 20f).also { button ->
            addOverlay(button, overlayParams(mainX, mainY, mainW, mainH))
            attachDraggableMain(button)
        }
        updateMainAppearance()
    }

    private fun addSequenceButton(id: Int, x: Int, y: Int, width: Int, height: Int) {
        val button = makeButton("BUTTON $id", 0xDD34495E.toInt(), 13f, 16f)
        val item = HudButton(id, button, x, y, prefs.getLong("delay_$id", 150L).coerceIn(0L, 10000L))
        buttons[id] = item
        addOverlay(button, overlayParams(x, y, width, height))
        attachDraggableSequence(item)
    }

    private fun attachDraggableMain(view: TextView) {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    val lp = v.layoutParams as WindowManager.LayoutParams
                    startX = lp.x
                    startY = lp.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!mainPositionLocked) {
                        if (abs(event.rawX - downX) > dp(5) || abs(event.rawY - downY) > dp(5)) moved = true
                        val lp = v.layoutParams as WindowManager.LayoutParams
                        lp.x = startX + (event.rawX - downX).toInt()
                        lp.y = startY + (event.rawY - downY).toInt()
                        clamp(lp, v.width, v.height)
                        runCatching { wm.updateViewLayout(v, lp) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!moved && event.actionMasked == MotionEvent.ACTION_UP) runSequence()
                    true
                }
                else -> true
            }
        }
    }

    private fun attachDraggableSequence(item: HudButton) {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        item.view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    val lp = v.layoutParams as WindowManager.LayoutParams
                    startX = lp.x
                    startY = lp.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(event.rawX - downX) > dp(5) || abs(event.rawY - downY) > dp(5)) moved = true
                    if (moved) {
                        val lp = v.layoutParams as WindowManager.LayoutParams
                        lp.x = startX + (event.rawX - downX).toInt()
                        lp.y = startY + (event.rawY - downY).toInt()
                        clamp(lp, v.width, v.height)
                        item.x = lp.x
                        item.y = lp.y
                        runCatching { wm.updateViewLayout(v, lp) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!moved && event.actionMasked == MotionEvent.ACTION_UP) injectTap(item.x + v.width / 2, item.y + v.height / 2)
                    true
                }
                else -> true
            }
        }
    }

    private fun shizukuReady(): Boolean {
        return try {
            Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Exception) {
            false
        }
    }

    // Every injected command is a single, bounded tap. No long-running swipe/held pointer is started.
    private fun injectTap(x: Int, y: Int) {
        if (!shizukuReady()) {
            toast("Open Shizuku and grant MacroHUD permission first")
            return
        }
        Thread {
            try {
                val remote = Shizuku.newProcess(arrayOf("sh", "-c", "input tap $x $y"), null, null)
                runCatching { remote.outputStream.close() }
                val exitCode = remote.waitFor()
                runCatching { remote.inputStream.close() }
                runCatching { remote.errorStream.close() }
                if (exitCode != 0) handler.post { toast("Tap command failed ($exitCode)") }
            } catch (_: Exception) {
                handler.post { toast("Shizuku tap failed") }
            }
        }.start()
    }

    private fun runSequence() {
        if (!shizukuReady()) {
            toast("Open Shizuku and grant MacroHUD permission first")
            return
        }
        cancelSequence()
        val generation = sequenceGeneration
        var elapsed = 0L
        buttons.values.sortedBy { it.id }.forEach { item ->
            elapsed += item.delayMs.coerceIn(0L, 10000L)
            handler.postDelayed({
                if (generation == sequenceGeneration && shizukuReady()) {
                    injectTap(item.x + item.view.width / 2, item.y + item.view.height / 2)
                }
            }, elapsed)
        }
    }

    private fun cancelSequence() {
        sequenceGeneration++
        // Do not clear all handler callbacks; that could cancel unrelated UI work.
    }

    private fun updateMainAppearance() {
        lockButton?.text = if (mainPositionLocked) "LOCKED" else "UNLOCKED"
        mainButton?.alpha = if (mainPositionLocked) 1f else 0.88f
    }

    private fun showTimingDialog() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(8))
        }
        val fields = mutableMapOf<Int, EditText>()
        buttons.values.sortedBy { it.id }.forEach { item ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(TextView(this).apply {
                text = "BUTTON ${item.id} delay (ms)"
                setTextColor(Color.WHITE)
                textSize = 14f
            }, LinearLayout.LayoutParams(0, dp(48), 1f))
            val input = EditText(this).apply {
                setText(item.delayMs.toString())
                inputType = InputType.TYPE_CLASS_NUMBER
                setTextColor(Color.WHITE)
                setSingleLine(true)
            }
            row.addView(input, LinearLayout.LayoutParams(dp(90), dp(48)))
            fields[item.id] = input
            panel.addView(row)
        }
        val scroll = ScrollView(this).apply { addView(panel) }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Button timing")
            .setView(scroll)
            .setPositiveButton("Save") { _, _ ->
                fields.forEach { (id, field) ->
                    val value = field.text.toString().toLongOrNull()?.coerceIn(0L, 10000L) ?: 150L
                    buttons[id]?.delayMs = value
                    prefs.edit().putLong("delay_$id", value).apply()
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialog.window?.setType(if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE)
        dialog.show()
    }

    private fun clamp(lp: WindowManager.LayoutParams, width: Int, height: Int) {
        val dm = resources.displayMetrics
        lp.x = lp.x.coerceIn(0, max(0, dm.widthPixels - max(1, width)))
        lp.y = lp.y.coerceIn(0, max(0, dm.heightPixels - max(1, height)))
    }

    private fun toast(message: String) {
        handler.post { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        views.forEach { view ->
            runCatching {
                val lp = view.layoutParams as WindowManager.LayoutParams
                clamp(lp, view.width, view.height)
                wm.updateViewLayout(view, lp)
            }
        }
    }

    override fun onDestroy() {
        cancelSequence()
        views.toList().forEach { view -> runCatching { if (view.isAttachedToWindow) wm.removeView(view) } }
        views.clear()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
