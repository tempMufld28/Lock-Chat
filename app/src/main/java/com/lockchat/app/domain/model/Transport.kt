package com.lockchat.app.domain.model

import kotlinx.coroutines.flow.StateFlow

// ─────────────────────────────────────────────────
// Transport — interfaz común a todos los transportes
//
// Implementaciones:
//   Fase 2: BleDirectTransport
//   Fase 3: LoRaUsbTransport
// ─────────────────────────────────────────────────

interface Transport {
    val state: StateFlow<TransportState>
    suspend fun send(packet: ByteArray): Result<Unit>
    fun setOnPacketReceived(listener: (ByteArray) -> Unit)
    suspend fun connect(): Result<Unit>
    suspend fun disconnect()
}

enum class TransportState {
    DISCONNECTED,
    SCANNING,
    CONNECTING,
    CONNECTED,
    ERROR
}

// Estado del TransportManager (UI-facing)
enum class TransportUiState {
    LORA_USB,        // ESP32 conectada vía USB
    BLE_DIRECT,      // Bluetooth directo entre dos Android
    HYBRID,          // LoRa USB y BLE activos simultáneamente
    SIN_TRANSPORTE   // Sin conexión activa
}

// ─────────────────────────────────────────────────
// Modelos híbridos BLE + LoRa USB
// ─────────────────────────────────────────────────

enum class TransportChannel {
    BLE,
    LORA,
    NONE
}

enum class TransportPolicy {
    AUTO,
    BLE_ONLY,
    LORA_ONLY
}

enum class UsbConnectionState {
    DISCONNECTED,
    DETECTED_NO_PERMISSION,
    PERMISSION_DENIED,
    CONNECTING,
    HANDSHAKING,
    HEALTHY,
    UNRESPONSIVE,
    ERROR
}

data class UsbDeviceInfo(
    val deviceName: String,
    val productName: String,
    val vendorId: Int,
    val productId: Int,
    val driverName: String,
    val baudRate: Int
)

data class LinkMetric(
    val nodeId: String,
    val bleConnected: Boolean = false,
    val bleRssiEwma: Int? = null,
    val loraRssi: Int? = null,
    val loraSnr: Float? = null,
    val lastRttMs: Long? = null,
    val activeChannel: TransportChannel = TransportChannel.NONE,
    val updatedAt: Long = System.currentTimeMillis()
)

enum class PacketType {
    MSG,
    ACK,
    PING,
    PONG,
    PAIR_HELLO
}

data class MeshPacket(
    val version: Int = 2,
    val msgId: String,
    val type: PacketType,
    val fromNodeId: String,
    val fromHandle: String,
    val payload: String
)

data class IncomingPacket(
    val packet: MeshPacket,
    val channel: TransportChannel,
    val rssi: Int? = null,
    val snr: Float? = null,
    val sourceAddress: String = ""
)

sealed class TransportEvent {
    data class SwitchedToLora(val nodeId: String, val reason: String) : TransportEvent()
    data class SwitchedToBle(val nodeId: String, val reason: String) : TransportEvent()
    data class UsbFallbackToBle(val reason: String) : TransportEvent()
    data class UsbReady(val deviceInfo: UsbDeviceInfo) : TransportEvent()
}

// ─────────────────────────────────────────────────
// Ping models
// ─────────────────────────────────────────────────

data class PingStats(
    val sent: Int          = 0,
    val received: Int      = 0,
    val minMs: Int?        = null,
    val maxMs: Int?        = null,
    val avgMs: Int?        = null,
    val lossPercent: Float = 0f
)

data class LatencySample(
    val seq: Int,
    val latencyMs: Int?,   // null = TIMEOUT
    val channel: TransportChannel = TransportChannel.BLE
)

data class PacketLogEntry(
    val timestamp: String,  // "11:51:18 a.m."
    val seq: Int,
    val nodeId: String,
    val latencyMs: Int?,    // null = TIMEOUT
    val isTimeout: Boolean,
    val channel: TransportChannel = TransportChannel.BLE
)
