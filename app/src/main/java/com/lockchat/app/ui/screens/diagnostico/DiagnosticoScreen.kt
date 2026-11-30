package com.lockchat.app.ui.screens.diagnostico

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lockchat.app.domain.model.TransportPolicy
import com.lockchat.app.ui.theme.LockChatTheme
import com.lockchat.app.ui.theme.TerminalFontFamily
import kotlinx.coroutines.launch

@Composable
fun DiagnosticoScreen(
    viewModel: DiagnosticoViewModel = hiltViewModel(),
    onNavigateBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(LockChatTheme.colors.surface)
                    .padding(horizontal = 8.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onNavigateBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Volver",
                        tint = LockChatTheme.colors.primary
                    )
                }
                Text(
                    text = "DIAGNOSTICO BLE / LoRa USB",
                    style = MaterialTheme.typography.titleMedium,
                    color = LockChatTheme.colors.onBackground,
                    fontFamily = TerminalFontFamily,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        containerColor = LockChatTheme.colors.background
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            DiagnosticoSection("IDENTIDAD LOCAL") {
                DiagnosticoRow("handle", state.localHandle)
                DiagnosticoRow("nodeId", state.localNodeId)
            }

            DiagnosticoSection("POLÍTICA DE ENRUTAMIENTO") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        TransportPolicy.AUTO to "AUTO",
                        TransportPolicy.BLE_ONLY to "SOLO BLE",
                        TransportPolicy.LORA_ONLY to "SOLO LoRa"
                    ).forEach { (policy, label) ->
                        FilterChip(
                            selected = state.policy == policy,
                            onClick = { viewModel.setPolicy(policy) },
                            label = { Text(label, fontFamily = TerminalFontFamily, fontSize = 11.sp) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(4.dp)
                        )
                    }
                }
                DiagnosticoRow("transporteActivo", state.activeTransport.name)
                DiagnosticoRow("bleState", state.bleState.name)
                DiagnosticoRow("bluetoothOn", if (state.bluetoothEnabled) "SI" else "NO")
            }

            DiagnosticoSection("MÓDULO USB-C / LoRa") {
                DiagnosticoRow("usbState", state.usbState.name)
                state.usbDeviceInfo?.let { dev ->
                    DiagnosticoRow("dispositivo", dev.productName)
                    DiagnosticoRow(
                        "VID:PID",
                        "${dev.vendorId.toString(16)}:${dev.productId.toString(16)} (${dev.driverName})"
                    )
                    DiagnosticoRow("baudRate", "${dev.baudRate} bps")
                }
                state.nodeInfo?.let { info ->
                    DiagnosticoRow("radio", "${info.protocol} · ${info.freqMhz} MHz · SF${info.spreadFactor}")
                    DiagnosticoRow("firmware", info.firmwareVersion)
                }
                state.loraError?.let { err ->
                    Text(
                        text = "Error: $err",
                        color = LockChatTheme.colors.error,
                        fontFamily = TerminalFontFamily,
                        fontSize = 11.sp
                    )
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = viewModel::rescanUsb,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Text("RE-ESCANEAR USB", fontFamily = TerminalFontFamily, fontSize = 11.sp)
                    }
                    OutlinedButton(
                        onClick = viewModel::requestUsbPermission,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Text("PERMISOS USB", fontFamily = TerminalFontFamily, fontSize = 11.sp)
                    }
                }
            }

            DiagnosticoSection("PEERS Y MÉTRICAS (${state.peerMetrics.size})") {
                if (state.peerMetrics.isEmpty()) {
                    Text(
                        "Sin métricas de peers aún",
                        color = LockChatTheme.colors.outline,
                        fontFamily = TerminalFontFamily,
                        fontSize = 12.sp
                    )
                } else {
                    state.peerMetrics.forEach { (nodeId, metric) ->
                        val handle = state.connectedPeers[nodeId] ?: state.discoveredPeers[nodeId]?.handle ?: "?"
                        val bleRssi = metric.bleRssiEwma?.let { "${it}dBm" } ?: "—"
                        val loraSnr = metric.loraSnr?.let { "SNR ${it}dB" } ?: "—"
                        DiagnosticoRow(
                            "$handle ($nodeId)",
                            "${metric.activeChannel.name} · BLE $bleRssi · LoRa $loraSnr"
                        )
                    }
                }
            }

            DiagnosticoSection("LOG (${state.logLines.size})") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TextButton(onClick = {
                        clipboard.setText(AnnotatedString(state.logLines.joinToString("\n")))
                        scope.launch { snackbarHostState.showSnackbar("Log copiado") }
                    }) {
                        Text("COPIAR LOG", fontFamily = TerminalFontFamily, fontSize = 11.sp)
                    }
                    TextButton(onClick = viewModel::clearLog) {
                        Text("LIMPIAR", color = LockChatTheme.colors.error, fontFamily = TerminalFontFamily, fontSize = 11.sp)
                    }
                }
                if (state.logLines.isEmpty()) {
                    Text(
                        "(vacío)",
                        color = LockChatTheme.colors.outline,
                        fontFamily = TerminalFontFamily,
                        fontSize = 12.sp
                    )
                } else {
                    state.logLines.forEach { line ->
                        Text(
                            text = line,
                            color = LockChatTheme.colors.onSurfaceVariant,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun DiagnosticoSection(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = LockChatTheme.colors.surface,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall,
                color = LockChatTheme.colors.primary,
                fontFamily = TerminalFontFamily,
                fontWeight = FontWeight.Bold
            )
            HorizontalDivider(
                color = LockChatTheme.colors.outline.copy(alpha = 0.2f),
                thickness = 0.5.dp
            )
            content()
        }
    }
}

@Composable
private fun DiagnosticoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            color = LockChatTheme.colors.outline,
            fontFamily = TerminalFontFamily,
            fontSize = 11.sp
        )
        Text(
            text = value,
            color = LockChatTheme.colors.onBackground,
            fontFamily = TerminalFontFamily,
            fontSize = 11.sp
        )
    }
}
