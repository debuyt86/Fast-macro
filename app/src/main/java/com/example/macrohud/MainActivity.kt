
package com.example.macrohud

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku

class MainActivity : Activity() {

    private lateinit var serviceStatus: TextView
    private lateinit var permissionStatus: TextView
    private lateinit var overlayStatus: TextView

    private val permissionRequestCode = 4102

    private val permissionListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->

            if (requestCode == permissionRequestCode) {
                refreshStatuses()

                Toast.makeText(
                    this,
                    if (grantResult == PackageManager.PERMISSION_GRANTED)
                        "Shizuku Permission Granted"
                    else
                        "Permission Denied",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

    private val binderReceived =
        Shizuku.OnBinderReceivedListener {
            refreshStatuses()
        }

    private val binderDead =
        Shizuku.OnBinderDeadListener {
            refreshStatuses()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        Shizuku.addRequestPermissionResultListener(permissionListener)
        Shizuku.addBinderReceivedListenerSticky(binderReceived)
        Shizuku.addBinderDeadListener(binderDead)

        buildDashboard()
    }

    private fun buildDashboard() {

        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(28, 40, 28, 28)
            setBackgroundColor(0xFF10151D.toInt())
        }

        fun label(text: String, size: Float = 16f): TextView {
            return TextView(this).apply {
                this.text = text
                textSize = size
                setTextColor(0xFFEAF2FA.toInt())
                setPadding(0, 12, 0, 12)
            }
        }

        page.addView(label("MacroHUD", 30f))
        page.addView(label("Floating Game HUD Utility"))

        serviceStatus = label("")
        permissionStatus = label("")
        overlayStatus = label("")

        page.addView(serviceStatus)
        page.addView(permissionStatus)
        page.addView(overlayStatus)

        fun action(title: String, run: () -> Unit) {
            page.addView(Button(this).apply {
                text = title
                setOnClickListener { run() }
            })
        }

        action("1. Grant Shizuku Permission") {

            try {
                if (!Shizuku.pingBinder()) {

                    Toast.makeText(
                        this,
                        "Start Shizuku Service First",
                        Toast.LENGTH_LONG
                    ).show()

                } else if (
                    Shizuku.checkSelfPermission() ==
                    PackageManager.PERMISSION_GRANTED
                ) {

                    Toast.makeText(
                        this,
                        "Permission Already Granted",
                        Toast.LENGTH_SHORT
                    ).show()

                } else {
                    Shizuku.requestPermission(permissionRequestCode)
                }

            } catch (e: Exception) {
                Toast.makeText(
                    this,
                    "Shizuku Error: ${e.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        action("2. Allow Display Over Other Apps") {

            if (!Settings.canDrawOverlays(this)) {

                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )

                startActivity(intent)

            } else {
                Toast.makeText(
                    this,
                    "Overlay Permission Already Granted",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        action("3. Start MacroHUD Overlay") {

            if (!Settings.canDrawOverlays(this)) {

                Toast.makeText(
                    this,
                    "Allow Display Over Other Apps First",
                    Toast.LENGTH_LONG
                ).show()

            } else {

                try {
                    val intent = Intent(
                        this,
                        OverlayHudService::class.java
                    )

                    androidx.core.content.ContextCompat
                        .startForegroundService(this, intent)

                } catch (e: Exception) {

                    Toast.makeText(
                        this,
                        "Service Error: ${e.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }

        action("Stop MacroHUD") {
            stopService(
                Intent(this, OverlayHudService::class.java)
            )
        }

        page.addView(
            label(
                "MacroHUD - Shizuku Based HUD Utility",
                13f
            )
        )

        setContentView(page)

        refreshStatuses()
    }

    private fun refreshStatuses() {

        if (!::serviceStatus.isInitialized) return

        val running = try {
            Shizuku.pingBinder()
        } catch (e: Exception) {
            false
        }

        val granted = try {
            running &&
            Shizuku.checkSelfPermission() ==
            PackageManager.PERMISSION_GRANTED
        } catch (e: Exception) {
            false
        }

        serviceStatus.text =
            "Shizuku Service: " +
            if (running) "CONNECTED" else "NOT RUNNING"

        permissionStatus.text =
            "Shizuku Permission: " +
            if (granted) "GRANTED" else "NOT GRANTED"

        overlayStatus.text =
            "Overlay Permission: " +
            if (Settings.canDrawOverlays(this))
                "GRANTED"
            else
                "NOT GRANTED"
    }

    override fun onResume() {
        super.onResume()
        refreshStatuses()
    }

    override fun onDestroy() {

        Shizuku.removeRequestPermissionResultListener(
            permissionListener
        )

        Shizuku.removeBinderReceivedListener(
            binderReceived
        )

        Shizuku.removeBinderDeadListener(
            binderDead
        )

        super.onDestroy()
    }
}
