package com.lockchat.app.ui.screens.addcontact

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.lockchat.app.domain.model.Contact
import com.lockchat.app.ui.components.LockChatQrCode
import com.lockchat.app.ui.theme.LockChatTheme
import com.lockchat.app.ui.theme.TerminalFontFamily
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

@Composable
fun AddContactScreen(
    viewModel: AddContactViewModel = hiltViewModel(),
    onContactAdded: () -> Unit,
    onNavigateBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(state.isSuccess) {
        if (state.isSuccess) onContactAdded()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = LockChatTheme.colors.background
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(LockChatTheme.colors.background)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(LockChatTheme.colors.surface)
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IconButton(onClick = onNavigateBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Atrás",
                        tint = LockChatTheme.colors.primary
                    )
                }
                Text(
                    text = "Enlazar Contacto",
                    style = MaterialTheme.typography.titleMedium,
                    color = LockChatTheme.colors.onBackground,
                    fontFamily = TerminalFontFamily
                )
            }

            TabRow(
                selectedTabIndex = state.activeTab,
                containerColor   = LockChatTheme.colors.surface,
                contentColor     = LockChatTheme.colors.primary
            ) {
                listOf("ESCANEAR QR", "LLAVE", "MI QR").forEachIndexed { index, title ->
                    Tab(
                        selected = state.activeTab == index,
                        onClick  = { viewModel.onTabSelected(index) },
                        text     = {
                            Text(
                                text = title,
                                fontFamily = TerminalFontFamily,
                                fontSize   = 11.sp,
                                color      = if (state.activeTab == index) LockChatTheme.colors.primary
                                else LockChatTheme.colors.outline
                            )
                        }
                    )
                }
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when (state.activeTab) {
                    0 -> ScanQrTab(
                        previewContact = state.previewContact,
                        fingerprint    = state.previewFingerprint,
                        alreadyExists  = state.alreadyExists,
                        nearbyStatus   = state.nearbyStatus,
                        scanLockKey    = state.scanLockKey,
                        isLoading      = state.isLoading,
                        onQrScanned    = viewModel::onQrScanned,
                        onQrImageError = viewModel::onQrImageError,
                        onConfirm      = viewModel::onConfirmContact,
                        onCancel       = viewModel::onCancelPreview
                    )
                    1 -> KeyPairingTab(
                        manualKey      = state.manualKeyInput,
                        previewContact = state.previewContact,
                        fingerprint    = state.previewFingerprint,
                        alreadyExists  = state.alreadyExists,
                        nearbyStatus   = state.nearbyStatus,
                        isLoading      = state.isLoading,
                        onKeyChanged   = viewModel::onManualKeyChanged,
                        onSubmitKey    = viewModel::onSubmitManualKey,
                        onConfirm      = viewModel::onConfirmContact,
                        onCancel       = viewModel::onCancelPreview
                    )
                    2 -> MyQrTab(
                        qrData      = state.myQrData,
                        fingerprint = state.myFingerprint,
                        handle      = state.myHandle,
                        onCopied    = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } }
                    )
                }

                state.errorMessage?.let { msg ->
                    Snackbar(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(16.dp),
                        action = {
                            TextButton(onClick = viewModel::onErrorDismissed) {
                                Text("OK", color = LockChatTheme.colors.primary, fontFamily = TerminalFontFamily)
                            }
                        },
                        containerColor = LockChatTheme.colors.surfaceVariant
                    ) {
                        Text(msg, color = LockChatTheme.colors.error, fontFamily = TerminalFontFamily)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalPermissionsApi::class)
@Composable
private fun ScanQrTab(
    previewContact: Contact?,
    fingerprint: String,
    alreadyExists: Boolean,
    nearbyStatus: String?,
    scanLockKey: Int,
    isLoading: Boolean,
    onQrScanned: (String) -> Unit,
    onQrImageError: (String) -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val cameraPermissionState = rememberPermissionState(android.Manifest.permission.CAMERA)
    var torchEnabled by remember { mutableStateOf(false) }

    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val image = InputImage.fromFilePath(context, uri)
            val opts = BarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                .build()
            BarcodeScanning.getClient(opts).process(image)
                .addOnSuccessListener { barcodes ->
                    val raw = barcodes.firstOrNull { it.format == Barcode.FORMAT_QR_CODE }?.rawValue
                    if (raw != null) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onQrScanned(raw)
                    } else {
                        onQrImageError("No se encontró un código QR válido en la imagen")
                    }
                }
                .addOnFailureListener {
                    onQrImageError("Error analizando imagen QR")
                }
        }.onFailure {
            onQrImageError("No se pudo abrir la imagen seleccionada")
        }
    }

    if (previewContact != null) {
        ContactPreviewCard(
            contact       = previewContact,
            fingerprint   = fingerprint,
            alreadyExists = alreadyExists,
            nearbyStatus  = nearbyStatus,
            isLoading     = isLoading,
            onConfirm     = onConfirm,
            onCancel      = onCancel
        )
        return
    }

    if (cameraPermissionState.status.isGranted) {
        Box(modifier = Modifier.fillMaxSize()) {
            QrCameraPreview(
                scanLockKey  = scanLockKey,
                torchEnabled = torchEnabled,
                onQrDetected = { raw ->
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onQrScanned(raw)
                }
            )

            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .size(240.dp)
                        .border(2.dp, LockChatTheme.colors.primary, RoundedCornerShape(12.dp))
                )
            }

            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 32.dp, start = 16.dp, end = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilledTonalButton(
                    onClick = { torchEnabled = !torchEnabled },
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = LockChatTheme.colors.surface.copy(alpha = 0.9f),
                        contentColor = if (torchEnabled) LockChatTheme.colors.primary else LockChatTheme.colors.onSurface
                    )
                ) {
                    Icon(
                        if (torchEnabled) Icons.Default.FlashOn else Icons.Default.FlashOff,
                        contentDescription = "Linterna",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("LINTERNA", fontFamily = TerminalFontFamily, fontSize = 11.sp)
                }

                FilledTonalButton(
                    onClick = {
                        galleryLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = LockChatTheme.colors.surface.copy(alpha = 0.9f),
                        contentColor = LockChatTheme.colors.primary
                    )
                ) {
                    Icon(Icons.Default.PhotoLibrary, contentDescription = "Galería", modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("GALERÍA", fontFamily = TerminalFontFamily, fontSize = 11.sp)
                }
            }
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(LockChatTheme.colors.background)
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = LockChatTheme.colors.surface,
                border = BorderStroke(1.dp, LockChatTheme.colors.outline)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text(
                        text = "[CAMERA_ACCESS_REQUIRED]",
                        color = LockChatTheme.colors.error,
                        fontFamily = TerminalFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = "Concede acceso a la cámara para escanear QR o usa la pestaña LLAVE para enlazar sin cámara.",
                        color = LockChatTheme.colors.onSurfaceVariant,
                        fontFamily = TerminalFontFamily,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center
                    )
                    Button(
                        onClick = { cameraPermissionState.launchPermissionRequest() },
                        shape = RoundedCornerShape(4.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = LockChatTheme.colors.primary,
                            contentColor = LockChatTheme.colors.onPrimary
                        )
                    ) {
                        Text("> CONCEDER ACCESO", fontFamily = TerminalFontFamily, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun QrCameraPreview(
    scanLockKey: Int,
    torchEnabled: Boolean,
    onQrDetected: (String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scanLocked = remember { AtomicBoolean(false) }
    val lastAttemptMs = remember { AtomicLong(0L) }
    var cameraRef by remember { mutableStateOf<Camera?>(null) }
    var providerRef by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val scanner = remember {
        BarcodeScanning.getClient(
            BarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                .build()
        )
    }

    LaunchedEffect(scanLockKey) {
        scanLocked.set(false)
    }

    LaunchedEffect(torchEnabled, cameraRef) {
        cameraRef?.cameraControl?.enableTorch(torchEnabled)
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { providerRef?.unbindAll() }
            runCatching { scanner.close() }
            runCatching { executor.shutdownNow() }
        }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            val previewView = PreviewView(ctx)
            val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)

            cameraProviderFuture.addListener({
                val cameraProvider = cameraProviderFuture.get()
                providerRef = cameraProvider
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }

                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also { ia ->
                        ia.setAnalyzer(executor) { imageProxy ->
                            val mediaImage = imageProxy.image
                            val now = System.currentTimeMillis()
                            if (mediaImage != null && !scanLocked.get() && (now - lastAttemptMs.get() > 1_200L)) {
                                val image = InputImage.fromMediaImage(
                                    mediaImage, imageProxy.imageInfo.rotationDegrees
                                )
                                scanner.process(image)
                                    .addOnSuccessListener { barcodes ->
                                        val raw = barcodes.firstOrNull {
                                            it.format == Barcode.FORMAT_QR_CODE
                                        }?.rawValue
                                        if (raw != null && scanLocked.compareAndSet(false, true)) {
                                            lastAttemptMs.set(System.currentTimeMillis())
                                            onQrDetected(raw)
                                        }
                                    }
                                    .addOnCompleteListener { imageProxy.close() }
                            } else {
                                imageProxy.close()
                            }
                        }
                    }

                runCatching {
                    cameraProvider.unbindAll()
                    cameraRef = cameraProvider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview, analysis
                    )
                    cameraRef?.cameraControl?.enableTorch(torchEnabled)
                }
            }, ContextCompat.getMainExecutor(ctx))

            previewView
        }
    )
}

@Composable
private fun KeyPairingTab(
    manualKey: String,
    previewContact: Contact?,
    fingerprint: String,
    alreadyExists: Boolean,
    nearbyStatus: String?,
    isLoading: Boolean,
    onKeyChanged: (String) -> Unit,
    onSubmitKey: () -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    val clipboard = LocalClipboardManager.current

    if (previewContact != null) {
        ContactPreviewCard(
            contact       = previewContact,
            fingerprint   = fingerprint,
            alreadyExists = alreadyExists,
            nearbyStatus  = nearbyStatus,
            isLoading     = isLoading,
            onConfirm     = onConfirm,
            onCancel      = onCancel
        )
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "ENLAZAR POR LLAVE TEXTUAL",
            style = MaterialTheme.typography.titleSmall,
            color = LockChatTheme.colors.primary,
            fontFamily = TerminalFontFamily,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "Pega la llave lockchat://pair?... compartida por tu contacto o escribe nodeId:handle (ej. f1a2b3c4:ghost_77).",
            style = MaterialTheme.typography.bodySmall,
            color = LockChatTheme.colors.onSurfaceVariant
        )

        OutlinedTextField(
            value = manualKey,
            onValueChange = onKeyChanged,
            modifier = Modifier.fillMaxWidth().minHeightCompat(),
            minLines = 3,
            maxLines = 5,
            placeholder = {
                Text(
                    "lockchat://pair?v=2&id=... o nodeId:handle",
                    color = LockChatTheme.colors.outline,
                    fontFamily = TerminalFontFamily,
                    fontSize = 12.sp
                )
            },
            shape = RoundedCornerShape(4.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = LockChatTheme.colors.primary,
                unfocusedBorderColor = LockChatTheme.colors.outline,
                focusedTextColor = LockChatTheme.colors.onBackground,
                unfocusedTextColor = LockChatTheme.colors.onBackground,
                focusedContainerColor = LockChatTheme.colors.surface,
                unfocusedContainerColor = LockChatTheme.colors.surface
            ),
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = TerminalFontFamily)
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = {
                    val clipText = clipboard.getText()?.text
                    if (!clipText.isNullOrBlank()) onKeyChanged(clipText.trim())
                },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(4.dp)
            ) {
                Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("PEGAR", fontFamily = TerminalFontFamily, fontSize = 11.sp)
            }

            Button(
                onClick = onSubmitKey,
                enabled = manualKey.isNotBlank(),
                modifier = Modifier.weight(1.4f),
                shape = RoundedCornerShape(4.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = LockChatTheme.colors.primary,
                    contentColor = LockChatTheme.colors.onPrimary
                )
            ) {
                Icon(Icons.Default.Key, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("VERIFICAR LLAVE", fontFamily = TerminalFontFamily, fontWeight = FontWeight.Bold, fontSize = 11.sp)
            }
        }
    }
}

private fun Modifier.minHeightCompat() = this.defaultMinSize(minHeight = 96.dp)

@Composable
private fun ContactPreviewCard(
    contact: Contact,
    fingerprint: String,
    alreadyExists: Boolean,
    nearbyStatus: String?,
    isLoading: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = if (alreadyExists) "Actualizar contacto" else "¿Enlazar contacto?",
            style = MaterialTheme.typography.headlineSmall,
            color = LockChatTheme.colors.onBackground,
            textAlign = TextAlign.Center
        )

        Spacer(Modifier.height(24.dp))

        Box(
            modifier = Modifier
                .size(80.dp)
                .clip(CircleShape)
                .background(LockChatTheme.colors.surfaceVariant)
                .border(2.dp, LockChatTheme.colors.primary, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = contact.initials,
                color = LockChatTheme.colors.primary,
                fontFamily = TerminalFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 28.sp
            )
        }

        Spacer(Modifier.height(16.dp))

        Text(
            text = contact.handle,
            style = MaterialTheme.typography.titleLarge,
            color = LockChatTheme.colors.onBackground,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = contact.nodeIdFormatted,
            style = MaterialTheme.typography.labelSmall,
            color = LockChatTheme.colors.outline,
            fontFamily = TerminalFontFamily
        )
        if (fingerprint.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "FP: $fingerprint",
                style = MaterialTheme.typography.labelSmall,
                color = LockChatTheme.colors.primary,
                fontFamily = TerminalFontFamily
            )
        }
        if (contact.verified) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "[LLAVE VERIFICADA v2]",
                style = MaterialTheme.typography.labelSmall,
                color = LockChatTheme.colors.primary,
                fontFamily = TerminalFontFamily
            )
        }
        if (nearbyStatus != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "● $nearbyStatus",
                style = MaterialTheme.typography.labelSmall,
                color = LockChatTheme.colors.lora,
                fontFamily = TerminalFontFamily
            )
        }

        Spacer(Modifier.height(36.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedButton(
                onClick  = onCancel,
                modifier = Modifier.weight(1f),
                shape    = RoundedCornerShape(4.dp),
                colors   = ButtonDefaults.outlinedButtonColors(contentColor = LockChatTheme.colors.error)
            ) {
                Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("CANCELAR", fontFamily = TerminalFontFamily)
            }

            Button(
                onClick  = onConfirm,
                enabled  = !isLoading,
                modifier = Modifier.weight(1f),
                shape    = RoundedCornerShape(4.dp),
                colors   = ButtonDefaults.buttonColors(
                    containerColor = LockChatTheme.colors.primary,
                    contentColor   = LockChatTheme.colors.onPrimary
                )
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = LockChatTheme.colors.onPrimary,
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (alreadyExists) "ACTUALIZAR" else "ENLAZAR", fontFamily = TerminalFontFamily, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun MyQrTab(
    qrData: String,
    fingerprint: String,
    handle: String,
    onCopied: (String) -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = handle.ifBlank { "Tu nodo" },
            style = MaterialTheme.typography.headlineSmall,
            color = LockChatTheme.colors.onBackground,
            textAlign = TextAlign.Center
        )
        if (fingerprint.isNotBlank()) {
            Text(
                text = "FP: $fingerprint",
                style = MaterialTheme.typography.labelSmall,
                color = LockChatTheme.colors.primary,
                fontFamily = TerminalFontFamily
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Muéstralo o comparte tu llave de enlace v2",
            style = MaterialTheme.typography.bodySmall,
            color = LockChatTheme.colors.outline,
            textAlign = TextAlign.Center
        )

        Spacer(Modifier.height(24.dp))

        if (qrData.isNotBlank()) {
            LockChatQrCode(data = qrData, sizeDp = 240.dp)
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(qrData))
                        onCopied("Llave copiada al portapapeles")
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("COPIAR LLAVE", fontFamily = TerminalFontFamily, fontSize = 11.sp)
                }
                OutlinedButton(
                    onClick = {
                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, qrData)
                        }
                        context.startActivity(Intent.createChooser(sendIntent, "Compartir llave Lock-Chat"))
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("COMPARTIR", fontFamily = TerminalFontFamily, fontSize = 11.sp)
                }
            }
        } else {
            CircularProgressIndicator(color = LockChatTheme.colors.primary)
        }
    }
}
