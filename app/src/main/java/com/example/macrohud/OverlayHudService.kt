
package com.example.macrohud

import android.app.*
import android.content.*
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.*
import android.provider.Settings
import android.view.*
import android.widget.*
import android.text.InputType
import android.content.pm.PackageManager
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess
import kotlin.math.max
import kotlin.math.abs

class OverlayHudService : Service() {

    private lateinit var wm: WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val views = mutableListOf<View>()

    private val sequence = linkedMapOf<Int, SequenceButton>()

    private var mainButton: TextView? = null
    private var lockButton: TextView? = null
    private var timerButton: TextView? = null

    private var mainLocked = false
    private var activeHold: ShizukuRemoteProcess? = null

    private var downX = 0f
    private var downY = 0f
    private var startX = 0
    private var startY = 0

    private var sequenceGeneration = 0

    private val prefs by lazy {
        getSharedPreferences("hud", MODE_PRIVATE)
    }

    data class SequenceButton(
        val id: Int,
        var view: TextView,
        var locked: Boolean = false,
        var x: Int = 0,
        var y: Int = 0,
        var delayMs: Long = 150L,
        var longPress: Runnable? = null
    )

    override fun onCreate() {
        super.onCreate()

        wm = getSystemService(WINDOW_SERVICE) as WindowManager

        createNotification()
        createHud()
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int
    ): Int = START_STICKY

    private fun createNotification() {

        val channelId = "macrohud_service"

        if (Build.VERSION.SDK_INT >= 26) {

            val channel = NotificationChannel(
                channelId,
                "MacroHUD Overlay",
                NotificationManager.IMPORTANCE_LOW
            )

            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }

        val notification = Notification.Builder(this, channelId)
            .setContentTitle("MacroHUD is Active")
            .setContentText("Floating HUD Controls Running")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                22,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(22, notification)
        }
    }

    private fun params(
        x: Int,
        y: Int,
        size: Int = 58
    ): WindowManager.LayoutParams {

        val type =
            if (Build.VERSION.SDK_INT >= 26)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                WindowManager.LayoutParams.TYPE_PHONE

        return WindowManager.LayoutParams(
            size,
            size,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {

            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }
    }

    private fun addView(
        view: View,
        p: WindowManager.LayoutParams
    ) {
        try {
            wm.addView(view, p)
            views.add(view)
        } catch (e: Exception) {
            toast("Unable to add floating button")
        }
    }

    private fun pill(
        text: String,
        color: Int,
        size: Int = 14
    ): TextView {

        return TextView(this).apply {

            this.text = text
            textSize = size.toFloat()
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)

            background = shape(
                color,
                Color.WHITE,
                3f
            )

            setPadding(8, 5, 8, 5)
        }
    }

    private fun shape(
        fill: Int,
        stroke: Int,
        width: Float
    ): GradientDrawable {

        return GradientDrawable().apply {

            shape = GradientDrawable.OVAL
            setColor(fill)
            setStroke(width.toInt(), stroke)
        }
    }

    private fun createHud() {

        val dm = resources.displayMetrics

        timerButton = pill(
            "⏱️ Time",
            0xDD263445.toInt()
        ).also {

            addView(it, params(12, 24, 92).apply {
                height = 44
            })

            it.setOnClickListener {
                showTimingDialog()
            }
        }

        lockButton = pill(
            "🔓 B4",
            0xDD263445.toInt()
        ).also {

            addView(
                it,
                params(
                    max(12, dm.widthPixels - 105),
                    24,
                    88
                ).apply {
                    height = 44
                }
            )

            it.setOnClickListener {

                mainLocked = !mainLocked
                updateMainAppearance()
            }
        }

        mainButton = pill(
            "HOLD\nDRAG",
            0xCCDD5A35.toInt(),
            13
        ).also {

            addView(
                it,
                params(
                    max(16, dm.widthPixels - 100),
                    dm.heightPixels / 2,
                    76
                )
            )

            attachMainTouch(it)
        }

        val count = prefs.getInt("count", 3).coerceIn(1, 4)

        for (i in 1..count) {
            addSequenceButton(
                i,
                24 + (i - 1) * 70,
                dm.heightPixels / 2 + 100
            )
        }

        updateMainAppearance()
    }

    private fun attachMainTouch(view: TextView) {

        view.setOnTouchListener { v, event ->

            when (event.actionMasked) {

                MotionEvent.ACTION_DOWN -> {

                    downX = event.rawX
                    downY = event.rawY

                    val lp =
                        v.layoutParams as WindowManager.LayoutParams

                    startX = lp.x
                    startY = lp.y

                    if (mainLocked) {

                        cancelSequence()

                        beginHold(
                            lp.x + v.width / 2,
                            lp.y + v.height / 2
                        )
                    }

                    true
                }

                MotionEvent.ACTION_MOVE -> {

                    if (!mainLocked) {

                        val lp =
                            v.layoutParams as WindowManager.LayoutParams

                        lp.x =
                            startX + (event.rawX - downX).toInt()

                        lp.y =
                            startY + (event.rawY - downY).toInt()

                        clamp(lp, v.width, v.height)

                        try {
                            wm.updateViewLayout(v, lp)
                        } catch (_: Exception) {
                        }

                    } else {

                        moveHold(
                            event.rawX.toInt(),
                            event.rawY.toInt()
                        )
                    }

                    true
                }

                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {

                    if (mainLocked) {

                        endHold()
                        runLockedSequence()
                    }

                    true
                }

                else -> true
            }
        }
    }

    private fun beginHold(x: Int, y: Int) {

        if (!shizukuReady()) {
            toast("Connect Shizuku and grant permission")
            return
        }

        try {

            activeHold = Shizuku.newProcess(
                arrayOf(
                    "sh",
                    "-c",
                    "input swipe $x $y $x $y 600000"
                ),
                null,
                null
            )

        } catch (e: Exception) {

            toast("Input injection failed")
        }
    }

    private fun moveHold(x: Int, y: Int) {

        // Live pointer tracking is not implemented.
        // Repeated shell swipe commands are not safe for
        // persistent multi-touch input.
    }

    private fun endHold() {

        try {
            activeHold?.destroy()
        } catch (_: Exception) {
        }

        activeHold = null
    }

    private fun shizukuReady(): Boolean {

        return try {

            Shizuku.pingBinder() &&
                Shizuku.checkSelfPermission() ==
                PackageManager.PERMISSION_GRANTED

        } catch (_: Exception) {
            false
        }
    }

    private fun runLockedSequence() {

        cancelSequence()

        val generation = sequenceGeneration

        val steps = sequence.values
            .filter { it.locked }
            .sortedBy { it.id }

        var accumulated = 0L

        steps.forEach { item ->

            accumulated += item.delayMs.coerceIn(0, 10000)

            handler.postDelayed({

                if (
                    generation == sequenceGeneration &&
                    shizukuReady()
                ) {
                    injectTap(
                        item.x + 28,
                        item.y + 28
                    )
                }

            }, accumulated)
        }
    }

    private fun injectTap(x: Int, y: Int) {

        try {

            Shizuku.newProcess(
                arrayOf(
                    "sh",
                    "-c",
                    "input tap $x $y"
                ),
                null,
                null
            )

        } catch (e: Exception) {

            toast("Sequence step failed")
        }
    }

    private fun cancelSequence() {

        sequenceGeneration++

        handler.removeCallbacksAndMessages(null)
    }

    private fun addSequenceButton(
        id: Int,
        x: Int,
        y: Int
    ) {

        if (sequence.size >= 4 ||
            sequence.containsKey(id)
        ) return

        val button = pill(
            "B$id",
            0xDD34495E.toInt(),
            16
        )

        val item = SequenceButton(
            id,
            button,
            false,
            x,
            y,
            prefs.getLong("delay_$id", 150L)
        )

        sequence[id] = item

        addView(button, params(x, y, 56))

        attachSequenceTouch(item)
        updateSequenceAppearance(item)
    }

    private fun attachSequenceTouch(
        item: SequenceButton
    ) {

        var sx = 0f
        var sy = 0f
        var px = 0
        var py = 0
        var moved = false
        var downAt = 0L

        item.view.setOnTouchListener { v, e ->

            when (e.actionMasked) {

                MotionEvent.ACTION_DOWN -> {

                    sx = e.rawX
                    sy = e.rawY

                    moved = false

                    downAt =
                        SystemClock.elapsedRealtime()

                    val lp =
                        v.layoutParams as WindowManager.LayoutParams

                    px = lp.x
                    py = lp.y

                    val task = Runnable {

                        if (!moved) {

                            item.locked = !item.locked

                            updateSequenceAppearance(item)

                            toast(
                                "B${item.id} " +
                                    if (item.locked)
                                        "LOCKED"
                                    else
                                        "UNLOCKED"
                            )
                        }
                    }

                    item.longPress = task

                    handler.postDelayed(task, 4500)

                    true
                }

                MotionEvent.ACTION_MOVE -> {

                    if (
                        abs(e.rawX - sx) > 10 ||
                        abs(e.rawY - sy) > 10
                    ) {

                        moved = true

                        item.longPress?.let {
                            handler.removeCallbacks(it)
                        }
                    }

                    if (!item.locked && moved) {

                        val lp =
                            v.layoutParams as WindowManager.LayoutParams

                        lp.x =
                            px + (e.rawX - sx).toInt()

                        lp.y =
                            py + (e.rawY - sy).toInt()

                        clamp(lp, v.width, v.height)

                        item.x = lp.x
                        item.y = lp.y

                        try {
                            wm.updateViewLayout(v, lp)
                        } catch (_: Exception) {
                        }
                    }

                    true
                }

                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {

                    item.longPress?.let {
                        handler.removeCallbacks(it)
                    }

                    if (
                        !moved &&
                        !item.locked &&
                        SystemClock.elapsedRealtime() - downAt < 4500L
                    ) {

                        if (sequence.size > 1) {

                            try {
                                wm.removeView(item.view)
                            } catch (_: Exception) {
                            }

                            views.remove(item.view)
                            sequence.remove(item.id)

                            prefs.edit()
                                .putInt("count", sequence.size)
                                .apply()

                        } else {

                            toast("At least one button required")
                        }
                    }

                    true
                }

                else -> true
            }
        }
    }

    private fun updateSequenceAppearance(
        item: SequenceButton
    ) {

        item.view.background = shape(

            if (item.locked)
                0xFF176B55.toInt()
            else
                0xDD34495E.toInt(),

            if (item.locked)
                0xFF54F0B5.toInt()
            else
                Color.WHITE,

            3f
        )

        item.view.text =
            if (item.locked)
                "B${item.id} 🔒"
            else
                "B${item.id} −"
    }

    private fun updateMainAppearance() {

        lockButton?.text =
            if (mainLocked) "🔒 B4" else "🔓 B4"

        mainButton?.alpha =
            if (mainLocked) 1f else 0.82f
    }

    private fun showTimingDialog() {

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 8, 24, 8)
        }

        val fields =
            mutableMapOf<Int, EditText>()

        sequence.values.sortedBy { it.id }.forEach { item ->

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            row.addView(
                TextView(this).apply {
                    text = "B${item.id} delay (ms)"
                    setTextColor(Color.WHITE)
                    textSize = 15f
                }
            )

            val input = EditText(this).apply {

                setText(item.delayMs.toString())

                inputType =
                    InputType.TYPE_CLASS_NUMBER

                setTextColor(Color.WHITE)
                setSingleLine(true)
            }

            row.addView(
                input,
                LinearLayout.LayoutParams(140, 52)
            )

            fields[item.id] = input

            panel.addView(row)
        }

        val add = Button(this).apply {
            text = "+ Add Button (${sequence.size}/4)"
        }

        panel.addView(add)

        add.setOnClickListener {

            if (sequence.size < 4) {

                val id =
                    (1..4).first {
                        !sequence.containsKey(it)
                    }

                addSequenceButton(
                    id,
                    24 + sequence.size * 70,
                    resources.displayMetrics.heightPixels / 2 + 100
                )

                showTimingDialog()

            } else {
                toast("Maximum 4 buttons")
            }
        }

        val scroll = ScrollView(this).apply {
            addView(panel)
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("⏱️ Sequence Timing")
            .setView(scroll)

            .setPositiveButton("Save") { _, _ ->

                fields.forEach { (id, field) ->

                    val value =
                        field.text.toString()
                            .toLongOrNull()
                            ?.coerceIn(0, 10000)
                            ?: 150L

                    sequence[id]?.delayMs = value

                    prefs.edit()
                        .putLong("delay_$id", value)
                        .apply()
                }

                prefs.edit()
                    .putInt("count", sequence.size)
                    .apply()
            }

            .setNegativeButton("Cancel", null)
            .create()

        dialog.show()

        dialog.window?.setType(
            if (Build.VERSION.SDK_INT >= 26)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                WindowManager.LayoutParams.TYPE_PHONE
        )
    }

    private fun clamp(
        lp: WindowManager.LayoutParams,
        w: Int,
        h: Int
    ) {

        val dm = resources.displayMetrics

        lp.x = lp.x.coerceIn(
            0,
            max(0, dm.widthPixels - max(1, w))
        )

        lp.y = lp.y.coerceIn(
            0,
            max(0, dm.heightPixels - max(1, h))
        )
    }

    private fun toast(message: String) {

        handler.post {

            Toast.makeText(
                this,
                message,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    override fun onConfigurationChanged(
        newConfig: Configuration
    ) {

        super.onConfigurationChanged(newConfig)

        val dm = resources.displayMetrics

        views.forEach { view ->

            try {

                val lp =
                    view.layoutParams as WindowManager.LayoutParams

                clamp(lp, view.width, view.height)

                wm.updateViewLayout(view, lp)

            } catch (_: Exception) {
            }
        }

        timerButton?.let {

            val lp =
                it.layoutParams as WindowManager.LayoutParams

            lp.x = 12
            lp.y = 24

            try {
                wm.updateViewLayout(it, lp)
            } catch (_: Exception) {
            }
        }

        lockButton?.let {

            val lp =
                it.layoutParams as WindowManager.LayoutParams

            lp.x = max(12, dm.widthPixels - 105)
            lp.y = 24

            try {
                wm.updateViewLayout(it, lp)
            } catch (_: Exception) {
            }
        }
    }

    override fun onDestroy() {

        cancelSequence()

        handler.removeCallbacksAndMessages(null)

        endHold()

        sequence.values.forEach {
            it.longPress?.let { task ->
                handler.removeCallbacks(task)
            }
        }

        views.toList().forEach {

            try {
                if (it.isAttachedToWindow) {
                    wm.removeView(it)
                }
            } catch (_: Exception) {
            }
        }

        views.clear()

        stopForeground(STOP_FOREGROUND_REMOVE)

        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
