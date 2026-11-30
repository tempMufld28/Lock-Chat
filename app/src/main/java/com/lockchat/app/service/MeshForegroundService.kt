package com.lockchat.app.service

import android.app.*
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.lockchat.app.MainActivity
import com.lockchat.app.data.transport.TransportManager
import com.lockchat.app.data.transport.lora.LoRaUsbTransport
import com.lockchat.app.domain.model.TransportUiState
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import javax.inject.Inject

/**
 * MeshForegroundService — servicio en primer plano que mantiene el transporte BLE + LoRa USB activo.
 */
@AndroidEntryPoint
class MeshForegroundService : Service() {

    @Inject
    lateinit var transportManager: TransportManager

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var receiversRegistered = false

    companion object {
        const val CHANNEL_ID = "lockchat_transport"
        const val NOTIF_ID   = 1001
        const val ACTION_STOP = "com.lockchat.app.STOP_SERVICE"
    }

    private val systemTransportReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    Log.i("MeshForegroundService", "USB_DEVICE_ATTACHED recibido")
                    transportManager.onUsbDeviceAttached()
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    Log.i("MeshForegroundService", "USB_DEVICE_DETACHED recibido")
                    transportManager.onUsbDeviceDetached()
                }
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                    if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF) {
                        transportManager.onBluetoothStateChanged(false)
                    } else if (state == BluetoothAdapter.STATE_ON) {
                        transportManager.onBluetoothStateChanged(true)
                    }
                }
            }
        }
    }

    private val usbPermissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == LoRaUsbTransport.ACTION_USB_PERMISSION) {
                val device: UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                }
                val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                transportManager.onUsbPermissionResult(device, granted)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification("Iniciando..."))
        registerTransportReceivers()
        try {
            transportManager.start()
        } catch (e: Exception) {
            Log.e("MeshForegroundService", "Error al iniciar TransportManager", e)
        }

        scope.launch {
            transportManager.activeTransport.collectLatest { transport ->
                val label = when (transport) {
                    TransportUiState.HYBRID         -> "BLE + LoRa USB activos"
                    TransportUiState.LORA_USB       -> "LoRa USB activo"
                    TransportUiState.BLE_DIRECT     -> "BLE activo"
                    TransportUiState.SIN_TRANSPORTE -> "Sin conexión"
                }
                val mgr = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
                mgr.notify(NOTIF_ID, buildNotification(label))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            transportManager.stop()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterTransportReceivers()
        transportManager.stop()
        scope.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun registerTransportReceivers() {
        if (receiversRegistered) return
        val systemFilter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        ContextCompat.registerReceiver(
            this,
            systemTransportReceiver,
            systemFilter,
            ContextCompat.RECEIVER_EXPORTED
        )

        val permFilter = IntentFilter(LoRaUsbTransport.ACTION_USB_PERMISSION)
        ContextCompat.registerReceiver(
            this,
            usbPermissionReceiver,
            permFilter,
            ContextCompat.RECEIVER_EXPORTED
        )
        receiversRegistered = true
    }

    private fun unregisterTransportReceivers() {
        if (!receiversRegistered) return
        runCatching { unregisterReceiver(systemTransportReceiver) }
        runCatching { unregisterReceiver(usbPermissionReceiver) }
        receiversRegistered = false
    }

    private fun buildNotification(status: String): Notification {
        val tapIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingTap = PendingIntent.getActivity(
            this, 0, tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, MeshForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val pendingStop = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Lock-Chat")
            .setContentText(status)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setOngoing(true)
            .setContentIntent(pendingTap)
            .addAction(android.R.drawable.ic_delete, "Detener", pendingStop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Lock-Chat — Transporte",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Estado del transporte BLE/LoRa de Lock-Chat"
            setShowBadge(false)
        }
        val mgr = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        mgr.createNotificationChannel(channel)
    }
}
