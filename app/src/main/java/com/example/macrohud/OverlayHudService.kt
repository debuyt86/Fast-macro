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
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max

class OverlayHudService : Service() {
    private lateinit var wm: WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val views = mutableListOf<View>()
    private val buttons = linkedMapOf<Int, HudButton>()
    private var mainButton: TextView? = null
    private var lockButton: TextView? = null
    private var timerButton: TextView? = null
    private var positionsLocked = false
    private var sequenceGeneration = 0
    private val sequenceRunning = AtomicBoolean(false)
    private var lastRunAt = 0L
    @Volatile private var serviceDestroyed = false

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
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun createNotification() {
        val id = "macrohud_service"
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(id, "MacroHUD Overlay", NotificationManager.IMPORTANCE_LOW))
        }
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, id) else Notification.Builder(this)
        val notification = builder.setContentTitle("MacroHUD is Active")
            .setContentText("Floating controls are running")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(22, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else startForeground(22, notification)
    }

    private fun params(x: Int, y: Int, w: Int, h: Int, touchable: Boolean = true): WindowManager.LayoutParams {
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
        // Split multi-touch pointers between the game and this overlay.
        // NOT_TOUCH_MODAL lets touches outside each small HUD window pass through.
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_SPLIT_TOUCH or
            if (!touchable) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0
        return WindowManager.LayoutParams(w, h, type, flags, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }
    }

    private fun addOverlay(v: View, p: WindowManager.LayoutParams) {
        try { wm.addView(v, p); views.add(v) }
        catch (_: Exception) { toast("Overlay permission or display error") }
    }

    private fun circle(text: String, color: Int, textSize: Float = 13f): TextView = TextView(this).apply {
        this.text = text
        this.textSize = textSize
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setPadding(dp(5), dp(5), dp(5), dp(5))
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            setStroke(dp(2), Color.WHITE)
        }
        isClickable = true
        isFocusable = false
    }

    private fun createHud() {
        val dm = resources.displayMetrics
        val sw = dm.widthPixels
        val sh = dm.heightPixels

        timerButton = circle("TIME", 0xDD263445.toInt(), 11f).also {
            addOverlay(it, params(dp(8), dp(24), dp(58), dp(58)))
            it.setOnClickListener { showTimingDialog() }
        }
        lockButton = circle("UNLOCK", 0xDD263445.toInt(), 10f).also {
            addOverlay(it, params(max(dp(8), sw - dp(70)), dp(24), dp(62), dp(62)))
            it.setOnClickListener { setPositionsLocked(!positionsLocked) }
        }

        val d = dp(58)
        val gap = dp(8)
        val total = d * 3 + gap * 2
        val startX = max(dp(6), (sw - total) / 2)
        val y = (sh * 0.72f).toInt().coerceIn(dp(90), max(dp(90), sh - d - dp(20)))
        for (id in 1..3) addSequenceButton(id, startX + (id - 1) * (d + gap), y, d)

        val mainSize = dp(112)
        val mx = max(dp(8), sw - mainSize - dp(12))
        val my = (sh * 0.43f).toInt().coerceIn(dp(95), max(dp(95), sh - mainSize - dp(25)))
        mainButton = circle("HOLD &\nDRAG", 0xCCDD5A35.toInt(), 16f).also {
            addOverlay(it, params(mx, my, mainSize, mainSize))
            attachMainTouch(it)
        }
        setPositionsLocked(false)
    }

    private fun addSequenceButton(id: Int, x: Int, y: Int, size: Int) {
        val v = circle("BUTTON\n$id", 0xDD34495E.toInt(), 9.5f)
        val item = HudButton(id, v, x, y, prefs.getLong("delay_$id", 400L).coerceIn(100L, 3000L))
        buttons[id] = item
        addOverlay(v, params(x, y, size, size, touchable = true))
        attachMarkerTouch(item)
    }

    private fun attachMarkerTouch(item: HudButton) {
        var downX = 0f; var downY = 0f; var originX = 0; var originY = 0; var moved = false
        item.view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    val lp = v.layoutParams as WindowManager.LayoutParams
                    originX = lp.x; originY = lp.y; moved = false
                    animateDown(v)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!positionsLocked) {
                        if (abs(e.rawX - downX) > dp(5) || abs(e.rawY - downY) > dp(5)) moved = true
                        if (moved) {
                            val lp = v.layoutParams as WindowManager.LayoutParams
                            lp.x = originX + (e.rawX - downX).toInt()
                            lp.y = originY + (e.rawY - downY).toInt()
                            clamp(lp, v.width, v.height)
                            item.x = lp.x; item.y = lp.y
                            runCatching { wm.updateViewLayout(v, lp) }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    animateRelease(v)
                    true
                }
                else -> true
            }
        }
    }

    private fun attachMainTouch(v: TextView) {
        var downX = 0f; var downY = 0f; var originX = 0; var originY = 0; var moved = false
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    val lp = view.layoutParams as WindowManager.LayoutParams
                    originX = lp.x; originY = lp.y; moved = false
                    animateDown(view)
                    animateSparkAt(originX + view.width / 2, originY + view.height / 2)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!positionsLocked) {
                        if (abs(e.rawX - downX) > dp(5) || abs(e.rawY - downY) > dp(5)) moved = true
                        if (moved) {
                            val lp = view.layoutParams as WindowManager.LayoutParams
                            lp.x = originX + (e.rawX - downX).toInt()
                            lp.y = originY + (e.rawY - downY).toInt()
                            clamp(lp, view.width, view.height)
                            runCatching { wm.updateViewLayout(view, lp) }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    animateRelease(view)
                    if (e.actionMasked == MotionEvent.ACTION_UP && !moved) {
                        if (positionsLocked) runSequence()
                        else toast("Set BUTTON 1-3 positions, then tap LOCK before running")
                    }
                    true
                }
                else -> true
            }
        }
    }

    private fun animateDown(v: View) {
        v.animate().cancel()
        v.animate().scaleX(0.92f).scaleY(0.92f).alpha(0.82f).setDuration(75L).start()
        if (Build.VERSION.SDK_INT >= viewApiO) v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
    }

    private val viewApiO: Int get() = Build.VERSION_CODES.O

    private fun animateRelease(v: View) {
        v.animate().cancel()
        v.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(120L).start()
    }

    private fun animateMarker(item: HudButton) {
        val v = item.view
        animateSparkAt(item.x + v.width / 2, item.y + v.height / 2)
        v.animate().cancel()
        v.scaleX = 1f; v.scaleY = 1f
        v.animate().scaleX(1.16f).scaleY(1.16f).alpha(0.55f).setDuration(110L)
            .withEndAction {
                v.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(140L).start()
            }.start()
    }

    private fun animateSparkAt(centerX: Int, centerY: Int) {
        val spark = TextView(this).apply {
            text = "✦"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(0xFFFFD76A.toInt())
            setShadowLayer(dp(4).toFloat(), 0f, 0f, 0xFFFFA000.toInt())
        }
        val size = dp(28)
        val lp = params(centerX - size / 2, centerY - size / 2, size, size, touchable = false)
        try {
            wm.addView(spark, lp)
            views.add(spark)
            spark.alpha = 0f
            spark.scaleX = 0.45f
            spark.scaleY = 0.45f
            spark.animate().alpha(1f).scaleX(1.35f).scaleY(1.35f)
                .translationY(-dp(12).toFloat()).setDuration(180L)
                .withEndAction {
                    spark.animate().alpha(0f).scaleX(0.7f).scaleY(0.7f)
                        .setDuration(130L).withEndAction {
                            runCatching { if (spark.isAttachedToWindow) wm.removeView(spark) }
                            views.remove(spark)
                        }.start()
                }.start()
        } catch (_: Exception) { }
    }

    private fun setPositionsLocked(locked: Boolean) {
        positionsLocked = locked
        lockButton?.text = if (locked) "LOCKED" else "UNLOCK"
        lockButton?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (locked) 0xFF176B55.toInt() else 0xDD263445.toInt())
            setStroke(dp(2), Color.WHITE)
        }
        buttons.values.forEach { item ->
            val lp = item.view.layoutParams as? WindowManager.LayoutParams ?: return@forEach
            lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_SPLIT_TOUCH or
                if (locked) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0
            runCatching { wm.updateViewLayout(item.view, lp) }
        }
        mainButton?.alpha = 1f
        toast(if (locked) "Positions locked. Macro ready." else "Positions unlocked. Drag BUTTON 1-3 to set targets.")
    }

    private fun shizukuReady(): Boolean = try {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Exception) { false }

    // Sends one FIRE tap first, then BUTTON 1 -> BUTTON 2 -> BUTTON 3.
    // All taps run one after another on a single worker thread.
    private fun runSequence() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastRunAt < 700L || !sequenceRunning.compareAndSet(false, true)) return
        lastRunAt = now

        if (!positionsLocked) {
            sequenceRunning.set(false)
            toast("Lock positions before running")
            return
        }
        if (!shizukuReady()) {
            sequenceRunning.set(false)
            toast("Open Shizuku and grant MacroHUD permission")
            return
        }

        val main = mainButton
        if (main == null) {
            sequenceRunning.set(false)
            return
        }
        val ordered = buttons.values.sortedBy { it.id }
        if (ordered.isEmpty()) {
            sequenceRunning.set(false)
            return
        }

        val mainLp = main.layoutParams as? WindowManager.LayoutParams
        if (mainLp == null) {
            sequenceRunning.set(false)
            return
        }

        // Capture all target coordinates on the main thread before starting the worker.
        val fireX = mainLp.x + main.width / 2
        val fireY = mainLp.y + main.height / 2
        val targets = ordered.map { item ->
            Triple(item, item.x + item.view.width / 2, item.y + item.view.height / 2)
        }

        sequenceGeneration++
        val generation = sequenceGeneration
        animateDown(main)
        handler.postDelayed({ if (!serviceDestroyed) animateRelease(main) }, 130L)

        worker.execute {
            try {
                if (serviceDestroyed || generation != sequenceGeneration) return@execute

                // The physical ACTION_UP has already happened. Temporarily make
                // the main HUD window pass-through so the injected FIRE tap reaches
                // the game instead of being intercepted by MacroHUD.
                setMainOverlayTouchable(false)
                try {
                    injectTap(fireX, fireY, "FIRE")
                } finally {
                    setMainOverlayTouchable(true)
                }

                targets.forEach { (item, x, y) ->
                    if (serviceDestroyed || generation != sequenceGeneration) return@forEach

                    Thread.sleep(item.delayMs.coerceIn(100L, 3000L))
                    if (serviceDestroyed || generation != sequenceGeneration) return@forEach

                    handler.post {
                        if (!serviceDestroyed && generation == sequenceGeneration) animateMarker(item)
                    }
                    injectTap(x, y, "BUTTON ${item.id}")
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } finally {
                sequenceRunning.set(false)
            }
        }
    }


    // WindowManager changes must run on the main thread. Wait briefly so the
    // touchability change is applied before/after the injected tap.
    private fun setMainOverlayTouchable(touchable: Boolean) {
        val latch = java.util.concurrent.CountDownLatch(1)
        handler.post {
            try {
                val main = mainButton
                val lp = main?.layoutParams as? WindowManager.LayoutParams
                if (main != null && lp != null && !serviceDestroyed) {
                    val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_SPLIT_TOUCH
                    lp.flags = baseFlags or
                        if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    wm.updateViewLayout(main, lp)
                }
            } catch (_: Exception) {
            } finally {
                latch.countDown()
            }
        }
        try {
            latch.await(700L, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun injectTap(x: Int, y: Int, label: String) {
        var process: Process? = null
        try {
            process = Shizuku.newProcess(arrayOf("sh", "-c", "input tap $x $y"), null, null)
            process.outputStream.close()
            val exitCode = process.waitFor()
            if (exitCode != 0) handler.post { if (!serviceDestroyed) toast("$label tap failed") }
        } catch (_: Exception) {
            handler.post { if (!serviceDestroyed) toast("$label injection failed") }
        } finally {
            runCatching { process?.inputStream?.close() }
            runCatching { process?.errorStream?.close() }
            runCatching { process?.outputStream?.close() }
        }
    }

    private fun showTimingDialog() {
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(8), dp(18), dp(8)) }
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
        val dialog = AlertDialog.Builder(this).setTitle("Button timing")
            .setView(ScrollView(this).apply { addView(panel) })
            .setPositiveButton("Save") { _, _ ->
                fields.forEach { (id, f) ->
                    val value = f.text.toString().toLongOrNull()?.coerceIn(100L, 3000L) ?: 400L
                    buttons[id]?.delayMs = value
                    prefs.edit().putLong("delay_$id", value).apply()
                }
            }.setNegativeButton("Cancel", null).create()
        dialog.show()
        dialog.window?.setType(if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE)
    }

    private fun clamp(lp: WindowManager.LayoutParams, w: Int, h: Int) {
        val dm = resources.displayMetrics
        lp.x = lp.x.coerceIn(0, max(0, dm.widthPixels - max(1, w)))
        lp.y = lp.y.coerceIn(0, max(0, dm.heightPixels - max(1, h)))
    }

    private fun toast(message: String) {
        handler.post { if (!serviceDestroyed) Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        views.toList().forEach { v ->
            runCatching {
                val lp = v.layoutParams as WindowManager.LayoutParams
                clamp(lp, v.width, v.height)
                wm.updateViewLayout(v, lp)
            }
        }
    }

    override fun onDestroy() {
        serviceDestroyed = true
        sequenceGeneration++
        sequenceRunning.set(false)
        worker.shutdownNow()
        views.toList().forEach { v -> runCatching { if (v.isAttachedToWindow) wm.removeView(v) } }
        views.clear()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
