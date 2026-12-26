package com.sfj3861.bandpulse

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var bpmView: TextView
    private lateinit var statusView: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() {
            bpmView.text = BandPulseService.latestBpm?.let { "$it BPM" } ?: "-- BPM"
            statusView.text = BandPulseService.status
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bpmView = TextView(this).apply { textSize = 42f; gravity = Gravity.CENTER; text = "-- BPM" }
        statusView = TextView(this).apply { textSize = 14f; gravity = Gravity.CENTER; text = "Desconectado" }
        val start = Button(this).apply {
            text = "Iniciar monitorización"
            setOnClickListener {
                if (hasPermissions()) startMonitor()
                else requestPermissions(requiredPermissions(), 41)
            }
        }
        val overlay = Button(this).apply {
            text = "Activar ventana flotante"
            setOnClickListener {
                if (Settings.canDrawOverlays(this@MainActivity)) {
                    val serviceIntent = Intent(this@MainActivity, BandPulseService::class.java).apply { action = BandPulseService.ACTION_SHOW_OVERLAY }
                    if (Build.VERSION.SDK_INT >= 26) startForegroundService(serviceIntent) else startService(serviceIntent)
                } else {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                }
            }
        }
        val stop = Button(this).apply {
            text = "Detener"
            setOnClickListener { stopService(Intent(this@MainActivity, BandPulseService::class.java)) }
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(28, 28, 28, 28)
            addView(TextView(this@MainActivity).apply { text = "BANDPULSE"; textSize = 22f; gravity = Gravity.CENTER })
            addView(bpmView)
            addView(statusView)
            addView(start)
            addView(overlay)
            addView(stop)
            addView(TextView(this@MainActivity).apply {
                text = "Activa Share HR en la pulsera. Esta versión necesita que anuncie el servicio BLE estándar 0x180D."
                textSize = 13f
                gravity = Gravity.CENTER
            })
        }
        setContentView(root)
    }

    private fun requiredPermissions(): Array<String> {
        val permissions = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            permissions += Manifest.permission.BLUETOOTH_SCAN
            permissions += Manifest.permission.BLUETOOTH_CONNECT
        } else permissions += Manifest.permission.ACCESS_FINE_LOCATION
        if (Build.VERSION.SDK_INT >= 33) permissions += Manifest.permission.POST_NOTIFICATIONS
        return permissions.toTypedArray()
    }

    private fun hasPermissions() = requiredPermissions().all {
        checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }

    private fun startMonitor() {
        val intent = Intent(this, BandPulseService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        if (requestCode == 41 && results.isNotEmpty() && results.all { it == PackageManager.PERMISSION_GRANTED }) startMonitor()
    }

    override fun onResume() { super.onResume(); handler.post(refresh) }
    override fun onPause() { handler.removeCallbacks(refresh); super.onPause() }
}
