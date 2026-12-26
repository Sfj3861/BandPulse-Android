package com.sfj3861.bandpulse

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.graphics.Color
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.TextView
import android.os.Handler
import android.os.Looper
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.ParcelUuid
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.util.Log
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class BandPulseService : Service() {
    companion object {
        @Volatile var latestBpm: Int? = null
        @Volatile var status: String = "Desconectado"
        private const val TAG = "BandPulse"
        private const val CHANNEL = "bandpulse-monitor"
        const val ACTION_SHOW_OVERLAY = "com.sfj3861.bandpulse.SHOW_OVERLAY"
        const val ACTION_HIDE_OVERLAY = "com.sfj3861.bandpulse.HIDE_OVERLAY"
        private val HR_SERVICE = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb")
        private val HR_MEASUREMENT = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb")
        private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }

    private var gatt: BluetoothGatt? = null
    private var scanner: BluetoothLeScanner? = null
    private var server: LocalServerSocket? = null
    private var client: LocalSocket? = null
    private val running = AtomicBoolean(false)
    private val clientLock = Any()
    private val uiHandler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var overlayView: TextView? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private val overlayRefresh = object : Runnable {
        override fun run() {
            overlayView?.text = latestBpm?.let { "$it BPM" } ?: "-- BPM"
            if (overlayView != null) uiHandler.postDelayed(this, 500)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotificationChannel()
        startForeground(7, notification())
        if (running.compareAndSet(false, true)) {
            startSocketServer()
            startBleScan()
        }
        when (intent?.action) {
            ACTION_SHOW_OVERLAY -> showOverlay()
            ACTION_HIDE_OVERLAY -> hideOverlay()
        }
        return START_STICKY
    }

    private fun notification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        return builder.setContentTitle("BandPulse")
            .setContentText("Monitorización cardíaca BLE activa")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "BandPulse", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun startBleScan() {
        try {
            val manager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
            scanner = manager.adapter.bluetoothLeScanner
            val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(HR_SERVICE)).build()
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            scanner?.startScan(listOf(filter), settings, scanCallback)
            status = "Buscando servicio cardíaco BLE…"
        } catch (e: SecurityException) {
            status = "Falta permiso Bluetooth"
            Log.e(TAG, "Bluetooth permission missing", e)
        } catch (e: Exception) {
            status = "Bluetooth no disponible"
            Log.e(TAG, "Unable to start BLE scan", e)
        }
    }

    private val scanCallback: ScanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (gatt != null) return
            try {
                scanner?.stopScan(this)
                status = "Conectando a dispositivo BLE…"
                gatt = if (Build.VERSION.SDK_INT >= 23) {
                    result.device.connectGatt(this@BandPulseService, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
                } else result.device.connectGatt(this@BandPulseService, false, gattCallback)
            } catch (e: Exception) {
                status = "No se pudo conectar"
                Log.e(TAG, "GATT connection failed", e)
            }
        }

        override fun onScanFailed(errorCode: Int) { status = "Error de escaneo BLE: $errorCode" }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, statusCode: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                status = "Conectado; buscando servicio…"
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                status = "Desconectado; última lectura conservada"
                g.close()
                if (gatt === g) gatt = null
                try { scanner?.startScan(scanCallback) } catch (_: Exception) {}
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, statusCode: Int) {
            val characteristic = g.getService(HR_SERVICE)?.getCharacteristic(HR_MEASUREMENT)
            if (statusCode != BluetoothGatt.GATT_SUCCESS || characteristic == null) {
                status = "No se encontró Heart Rate Measurement"
                return
            }
            val enabled = g.setCharacteristicNotification(characteristic, true)
            val descriptor = characteristic.getDescriptor(CCCD)
            if (enabled && descriptor != null) {
                if (Build.VERSION.SDK_INT >= 33) {
                    g.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                } else {
                    @Suppress("DEPRECATION")
                    descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    @Suppress("DEPRECATION")
                    g.writeDescriptor(descriptor)
                }
                status = "Esperando pulsaciones…"
            } else status = "No se pudo activar la notificación"
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (characteristic.uuid == HR_MEASUREMENT) parseMeasurement(value)
        }

        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (characteristic.uuid == HR_MEASUREMENT) parseMeasurement(characteristic.value ?: return)
        }
    }

    private fun parseMeasurement(data: ByteArray) {
        if (data.size < 2) return
        val flags = data[0].toInt() and 0xff
        val bpm = if ((flags and 1) != 0) {
            if (data.size < 3) return
            (data[1].toInt() and 0xff) or ((data[2].toInt() and 0xff) shl 8)
        } else data[1].toInt() and 0xff
        if (bpm in 25..240) {
            latestBpm = bpm
            status = "Recibiendo datos · conectado"
            sendToClient("BPM=$bpm\n")
        }
    }

    private fun showOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            status = "Concede permiso para la ventana flotante"
            return
        }
        if (overlayView != null) return
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val view = TextView(this).apply {
            text = latestBpm?.let { "$it BPM" } ?: "-- BPM"
            textSize = 25f
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setShadowLayer(5f, 1f, 1f, Color.BLACK)
            setPadding(12, 8, 12, 8)
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 180
        }
        var lastX = 0f
        var lastY = 0f
        view.setOnTouchListener { touched, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> { lastX = event.rawX; lastY = event.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    params.x += (event.rawX - lastX).toInt()
                    params.y += (event.rawY - lastY).toInt()
                    lastX = event.rawX; lastY = event.rawY
                    try { windowManager?.updateViewLayout(touched, params) } catch (_: Exception) {}
                    true
                }
                else -> false
            }
        }
        try {
            windowManager?.addView(view, params)
            overlayView = view
            overlayParams = params
            uiHandler.post(overlayRefresh)
        } catch (e: Exception) {
            status = "No se pudo crear la ventana flotante"
            Log.e(TAG, "Overlay creation failed", e)
        }
    }

    private fun hideOverlay() {
        uiHandler.removeCallbacks(overlayRefresh)
        try { overlayView?.let { windowManager?.removeView(it) } } catch (_: Exception) {}
        overlayView = null
        overlayParams = null
    }

    private fun startSocketServer() {
        Thread {
            try {
                server = LocalServerSocket("bandpulse")
                while (running.get()) {
                    val socket = server?.accept() ?: break
                    synchronized(clientLock) {
                        try { client?.close() } catch (_: Exception) {}
                        client = socket
                    }
                    latestBpm?.let { sendToClient("BPM=$it\n") }
                }
            } catch (e: IOException) {
                if (running.get()) Log.e(TAG, "Local socket server failed", e)
            }
        }.apply { name = "BandPulseSocket"; isDaemon = true }.start()
    }

    private fun sendToClient(line: String) {
        synchronized(clientLock) {
            try {
                val active = client ?: return
                active.outputStream.write(line.toByteArray(Charsets.UTF_8))
                active.outputStream.flush()
            } catch (e: IOException) {
                try { client?.close() } catch (_: Exception) {}
                client = null
            }
        }
    }

    override fun onDestroy() {
        running.set(false)
        hideOverlay()
        try { scanner?.stopScan(scanCallback) } catch (_: Exception) {}
        try { gatt?.disconnect(); gatt?.close() } catch (_: Exception) {}
        try { server?.close() } catch (_: Exception) {}
        synchronized(clientLock) { try { client?.close() } catch (_: Exception) {}; client = null }
        status = "Servicio detenido"
        super.onDestroy()
    }
}
