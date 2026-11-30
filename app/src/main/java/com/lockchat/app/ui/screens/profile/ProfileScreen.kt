package com.lockchat.app.ui.screens.profile

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lockchat.app.domain.model.Contact
import com.lockchat.app.ui.components.LockChatQrCode
import com.lockchat.app.ui.theme.LockChatTheme
import com.lockchat.app.ui.theme.TerminalFontFamily
import kotlinx.coroutines.launch

@Composable
fun ProfileScreen(
    viewModel: ProfileViewModel = hiltViewModel(),
    onNavigateToAddContact: () -> Unit,
    onNavigateToDiagnostico: () -> Unit,
    onNavigateBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = LockChatTheme.colors.background
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(LockChatTheme.colors.background),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(LockChatTheme.colors.surface)
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Atrás",
                            tint = LockChatTheme.colors.primary
                        )
                    }
                    Text(
                        text = "Perfil & Llave",
                        style = MaterialTheme.typography.titleMedium,
                        color = LockChatTheme.colors.onBackground,
                        fontFamily = TerminalFontFamily
                    )
                }
            }

            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(88.dp)
                            .clip(CircleShape)
                            .background(LockChatTheme.colors.surfaceVariant)
                            .border(2.dp, LockChatTheme.colors.primary, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = state.initials,
                            color = LockChatTheme.colors.primary,
                            fontFamily = TerminalFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 32.sp
                        )
                    }

                    Spacer(Modifier.height(16.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = state.handle.ifBlank { "sin handle" },
                            style = MaterialTheme.typography.titleLarge,
                            color = LockChatTheme.colors.onBackground,
                            fontWeight = FontWeight.Bold
                        )
                        IconButton(
                            onClick  = viewModel::onEditHandle,
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                Icons.Default.Edit,
                                contentDescription = "Editar handle",
                                tint = LockChatTheme.colors.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.clickable {
                            if (state.nodeIdFormatted.isNotBlank()) {
                                clipboard.setText(AnnotatedString(state.nodeIdFormatted))
                                scope.launch { snackbarHostState.showSnackbar("Node ID copiado") }
                            }
                        }
                    ) {
                        Text(
                            text = state.nodeIdFormatted.ifBlank { "—" },
                            style = MaterialTheme.typography.labelSmall,
                            color = LockChatTheme.colors.outline,
                            fontFamily = TerminalFontFamily
                        )
                        Icon(
                            Icons.Default.ContentCopy,
                            contentDescription = "Copiar nodeId",
                            tint = LockChatTheme.colors.outline,
                            modifier = Modifier.size(12.dp)
                        )
                    }

                    if (state.fingerprint.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "FP: ${state.fingerprint}",
                            style = MaterialTheme.typography.labelSmall,
                            color = LockChatTheme.colors.primary,
                            fontFamily = TerminalFontFamily
                        )
                    }
                }
            }

            item {
                val isDarkMode by viewModel.isDarkMode.collectAsStateWithLifecycle()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp)
                ) {
                    Text(
                        text = "APARIENCIA",
                        style = MaterialTheme.typography.labelSmall,
                        color = LockChatTheme.colors.primary,
                        fontFamily = TerminalFontFamily,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(LockChatTheme.colors.surface, RoundedCornerShape(4.dp))
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text(
                                text = "Modo oscuro",
                                style = MaterialTheme.typography.bodyMedium,
                                color = LockChatTheme.colors.onBackground,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Interfaz terminal oscura",
                                style = MaterialTheme.typography.labelSmall,
                                color = LockChatTheme.colors.outline
                            )
                        }
                        Switch(
                            checked = isDarkMode,
                            onCheckedChange = viewModel::onThemeToggle,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = LockChatTheme.colors.primary,
                                checkedTrackColor = LockChatTheme.colors.primary.copy(alpha = 0.5f),
                                uncheckedThumbColor = LockChatTheme.colors.outline,
                                uncheckedTrackColor = LockChatTheme.colors.outline.copy(alpha = 0.2f)
                            )
                        )
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }

            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "TU CÓDIGO QR / LLAVE v2",
                        style = MaterialTheme.typography.labelSmall,
                        color = LockChatTheme.colors.primary,
                        fontFamily = TerminalFontFamily,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(12.dp))
                    if (state.qrData.isNotBlank()) {
                        LockChatQrCode(data = state.qrData, sizeDp = 210.dp)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "Muéstralo o comparte tu llave para enlazar comunicación",
                            style = MaterialTheme.typography.bodySmall,
                            color = LockChatTheme.colors.outline,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(state.qrData))
                                    scope.launch { snackbarHostState.showSnackbar("Llave de enlace copiada") }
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
                                        putExtra(Intent.EXTRA_TEXT, state.qrData)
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
                        CircularProgressIndicator(
                            modifier = Modifier.size(40.dp),
                            color = LockChatTheme.colors.primary
                        )
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }

            item {
                Button(
                    onClick  = onNavigateToAddContact,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp),
                    shape  = RoundedCornerShape(4.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = LockChatTheme.colors.primary,
                        contentColor   = LockChatTheme.colors.onPrimary
                    )
                ) {
                    Icon(Icons.Default.QrCodeScanner, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("AGREGAR CONTACTO", fontFamily = TerminalFontFamily, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick  = onNavigateToDiagnostico,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp),
                    shape  = RoundedCornerShape(4.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = LockChatTheme.colors.primary)
                ) {
                    Icon(Icons.Default.BugReport, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("DIAGNOSTICO BLE / LoRa", fontFamily = TerminalFontFamily, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(24.dp))
            }

            item {
                Text(
                    text = "CONTACTOS (${state.contacts.size})",
                    style = MaterialTheme.typography.labelSmall,
                    color = LockChatTheme.colors.primary,
                    fontFamily = TerminalFontFamily,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
                )
            }

            if (state.contacts.isEmpty()) {
                item {
                    Text(
                        text = "Sin contactos aún. Agrega uno escaneando su QR o pegando su llave.",
                        style = MaterialTheme.typography.bodySmall,
                        color = LockChatTheme.colors.outline,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
                    )
                }
            } else {
                items(state.contacts, key = { it.nodeId }) { contact ->
                    ContactListItem(
                        contact  = contact,
                        onDelete = { viewModel.onDeleteContact(contact.nodeId) }
                    )
                    HorizontalDivider(
                        color     = LockChatTheme.colors.outline.copy(alpha = 0.15f),
                        thickness = 0.5.dp
                    )
                }
            }
        }
    }

    if (state.isEditingHandle) {
        EditHandleDialog(
            currentHandle = state.editHandleText,
            error         = state.editHandleError,
            onTextChange  = viewModel::onHandleTextChange,
            onConfirm     = viewModel::onHandleSave,
            onDismiss     = viewModel::onDismissEditHandle
        )
    }

    if (state.showWarningDialog) {
        AlertDialog(
            onDismissRequest = viewModel::onCancelHandleChange,
            title = { Text("¿Confirmar cambio?", fontFamily = TerminalFontFamily) },
            text  = { Text("Al cambiar tu nombre de usuario, tu llave de emparejamiento se actualizará para nuevos enlaces.") },
            confirmButton = {
                TextButton(onClick = viewModel::onConfirmHandleChange) {
                    Text("CONFIRMAR", color = LockChatTheme.colors.error, fontFamily = TerminalFontFamily)
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::onCancelHandleChange) {
                    Text("CANCELAR", color = LockChatTheme.colors.outline, fontFamily = TerminalFontFamily)
                }
            },
            containerColor = LockChatTheme.colors.surface
        )
    }
}

@Composable
private fun ContactListItem(
    contact: Contact,
    onDelete: () -> Unit
) {
    var showDeleteConfirm by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(LockChatTheme.colors.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = contact.initials,
                color = LockChatTheme.colors.primary,
                fontFamily = TerminalFontFamily,
                fontWeight = FontWeight.Bold
            )
        }

        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = contact.handle,
                    style = MaterialTheme.typography.titleSmall,
                    color = LockChatTheme.colors.onBackground,
                    fontWeight = FontWeight.SemiBold
                )
                if (contact.verified) {
                    Text(
                        text = "[VERIFICADO]",
                        style = MaterialTheme.typography.labelSmall,
                        color = LockChatTheme.colors.primary,
                        fontFamily = TerminalFontFamily
                    )
                }
            }
            Text(
                text = contact.nodeIdFormatted,
                style = MaterialTheme.typography.labelSmall,
                color = LockChatTheme.colors.outline,
                fontFamily = TerminalFontFamily
            )
        }

        if (contact.isOnline) {
            Text(text = "●", color = LockChatTheme.colors.primary, fontSize = 10.sp)
        }

        IconButton(
            onClick  = { showDeleteConfirm = true },
            modifier = Modifier.size(32.dp)
        ) {
            Icon(
                Icons.Default.Delete,
                contentDescription = "Eliminar contacto",
                tint = LockChatTheme.colors.error,
                modifier = Modifier.size(18.dp)
            )
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Eliminar contacto", fontFamily = TerminalFontFamily) },
            text  = { Text("¿Eliminar a ${contact.handle}? Esta acción no se puede deshacer.") },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = false
                    onDelete()
                }) {
                    Text("ELIMINAR", color = LockChatTheme.colors.error, fontFamily = TerminalFontFamily)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text("CANCELAR", color = LockChatTheme.colors.outline, fontFamily = TerminalFontFamily)
                }
            },
            containerColor = LockChatTheme.colors.surface
        )
    }
}

@Composable
private fun EditHandleDialog(
    currentHandle: String,
    error: String?,
    onTextChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(8.dp), color = LockChatTheme.colors.surface) {
            Column(modifier = Modifier.padding(24.dp)) {
                Text(
                    "Cambiar handle",
                    style = MaterialTheme.typography.titleMedium,
                    color = LockChatTheme.colors.onBackground,
                    fontFamily = TerminalFontFamily
                )
                Spacer(Modifier.height(16.dp))
                OutlinedTextField(
                    value         = currentHandle,
                    onValueChange = onTextChange,
                    isError       = error != null,
                    singleLine    = true,
                    shape         = RoundedCornerShape(4.dp),
                    colors        = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor   = LockChatTheme.colors.primary,
                        unfocusedBorderColor = LockChatTheme.colors.outline,
                        focusedTextColor     = LockChatTheme.colors.onBackground,
                        unfocusedTextColor   = LockChatTheme.colors.onBackground,
                        cursorColor          = LockChatTheme.colors.primary,
                        focusedContainerColor   = LockChatTheme.colors.background,
                        unfocusedContainerColor = LockChatTheme.colors.background
                    ),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = TerminalFontFamily),
                    modifier = Modifier.fillMaxWidth()
                )
                if (error != null) {
                    Text(
                        text  = error,
                        style = MaterialTheme.typography.labelSmall,
                        color = LockChatTheme.colors.error,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                Spacer(Modifier.height(24.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment     = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Cancelar", color = LockChatTheme.colors.outline)
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = onConfirm,
                        shape   = RoundedCornerShape(4.dp),
                        colors  = ButtonDefaults.buttonColors(
                            containerColor = LockChatTheme.colors.primary,
                            contentColor   = LockChatTheme.colors.onPrimary
                        )
                    ) {
                        Text("GUARDAR", fontFamily = TerminalFontFamily)
                    }
                }
            }
        }
    }
}
