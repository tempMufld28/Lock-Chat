package com.lockchat.app

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.lockchat.app.data.local.ThemePreferences
import com.lockchat.app.data.notification.MessageNotifier
import com.lockchat.app.data.transport.TransportManager
import com.lockchat.app.service.MeshForegroundService
import com.lockchat.app.ui.navigation.LockChatNavGraph
import com.lockchat.app.ui.theme.LockChatTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    companion object {
        private const val TAG = "MainActivity"
    }

    @Inject
    lateinit var themePreferences: ThemePreferences

    @Inject
    lateinit var messageNotifier: MessageNotifier

    @Inject
    lateinit var transportManager: TransportManager

    private var serviceStarted = false
    private val pendingContactIdFlow = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIntent(intent)

        setContent {
            val isDarkMode by themePreferences.isDarkMode.collectAsState(initial = true)
            val pendingContactId by pendingContactIdFlow.collectAsState()
            LockChatTheme(isDarkMode = isDarkMode) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = LockChatTheme.colors.background
                ) {
                    LockChatNavGraph(
                        modifier = Modifier.systemBarsPadding(),
                        pendingContactId = pendingContactId,
                        onPendingContactHandled = { pendingContactIdFlow.value = null }
                    )
                }
            }
        }

        tryStartTransportService()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val contactId = intent?.getStringExtra(MessageNotifier.EXTRA_CONTACT_ID)
        if (!contactId.isNullOrBlank()) {
            pendingContactIdFlow.value = contactId
        }
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            transportManager.onUsbDeviceAttached()
        }
    }

    override fun onResume() {
        super.onResume()
        ensureBluetoothEnabled()
        tryStartTransportService()
    }

    private fun tryStartTransportService() {
        if (serviceStarted) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val blePermissions = listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_ADVERTISE
            )
            val missing = blePermissions.firstOrNull {
                ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
            }
            if (missing != null) {
                Log.d(TAG, "Sin permiso $missing — servicio diferido hasta onboarding")
                return
            }
        } else {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED
            ) {
                Log.d(TAG, "Sin permiso ACCESS_FINE_LOCATION — servicio diferido")
                return
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val hasNotifPermission = ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED

            if (!hasNotifPermission) {
                Log.d(TAG, "Sin permiso POST_NOTIFICATIONS — servicio diferido")
                return
            }
        }

        launchTransportService()
    }

    private fun launchTransportService() {
        if (serviceStarted) return
        try {
            val intent = Intent(this, MeshForegroundService::class.java)
            startForegroundService(intent)
            serviceStarted = true
            Log.i(TAG, "MeshForegroundService iniciado correctamente")
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo iniciar el servicio de transporte", e)
        }
    }

    private fun ensureBluetoothEnabled() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val hasPermission = ContextCompat.checkSelfPermission(
                this, Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasPermission) return
        }

        val btManager = getSystemService(BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btManager?.adapter
        if (adapter != null && !adapter.isEnabled) {
            val enableBtIntent = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
            try {
                startActivity(enableBtIntent)
            } catch (_: SecurityException) {
                // Ignorar si fue revocado entre el check y la llamada
            }
        }
    }
}
