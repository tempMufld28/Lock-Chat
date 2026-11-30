package com.lockchat.app.transport

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log
import com.lockchat.app.data.transport.TransportManager
import com.lockchat.app.data.transport.lora.LoRaUsbTransport
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Receptor de eventos USB — notifica al TransportManager cuando se conecta,
 * desconecta o se concede permiso a un dispositivo USB serial (ESP32 LoRa).
 */
@AndroidEntryPoint
class UsbEventReceiver : BroadcastReceiver() {

    @Inject
    lateinit var transportManager: TransportManager

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                Log.i("UsbEventReceiver", "USB conectado — verificando LoRa")
                transportManager.onUsbDeviceAttached()
            }
            UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                Log.i("UsbEventReceiver", "USB desconectado")
                transportManager.onUsbDeviceDetached()
            }
            LoRaUsbTransport.ACTION_USB_PERMISSION -> {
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
}
