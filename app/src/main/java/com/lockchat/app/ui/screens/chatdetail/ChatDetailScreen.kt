package com.lockchat.app.ui.screens.chatdetail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lockchat.app.domain.model.Direction
import com.lockchat.app.domain.model.MessageStatus
import com.lockchat.app.domain.model.MessageUi
import com.lockchat.app.domain.model.TransportChannel
import com.lockchat.app.ui.theme.LockChatTheme
import com.lockchat.app.ui.theme.TerminalFontFamily
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@Composable
fun ChatDetailScreen(
    contactId: String,
    viewModel: ChatDetailViewModel = hiltViewModel(),
    onNavigateBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.messages.size) {
        if (state.messages.isNotEmpty()) {
            scope.launch { listState.animateScrollToItem(state.messages.size - 1) }
        }
    }

    LaunchedEffect(state.sendError) {
        val err = state.sendError ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(err)
        viewModel.onErrorDismissed()
    }

    LaunchedEffect(Unit) {
        viewModel.onScreenEntered()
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
                .navigationBarsPadding()
                .imePadding()
        ) {
            ChatDetailTopBar(
                handle          = state.contactHandle,
                nodeIdFormatted = state.nodeIdFormatted,
                isOnline        = state.isOnline,
                activeChannel   = state.activeChannel,
                onBackClick     = onNavigateBack
            )

            ChannelInfoBanner(
                channelLabel  = state.channelInfo,
                activeChannel = state.activeChannel
            )

            LazyColumn(
                state               = listState,
                modifier            = Modifier.weight(1f),
                contentPadding      = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                itemsIndexed(state.messages, key = { _, msg -> msg.id }) { index, msg ->
                    val currentDay = dayLabel(msg.timestampMillis)
                    val prevDay = if (index > 0) dayLabel(state.messages[index - 1].timestampMillis) else null
                    if (currentDay != prevDay) {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = currentDay,
                                style = MaterialTheme.typography.labelSmall,
                                color = LockChatTheme.colors.outline
                            )
                        }
                    }
                    MessageBubble(
                        message = msg,
                        onRetry = { viewModel.onRetryMessage(msg.id) }
                    )
                }
            }

            MessageInput(
                text         = state.inputText,
                onTextChange = viewModel::onInputChange,
                onSendClick  = viewModel::onSend,
                isSending    = state.isSending
            )
        }
    }
}

private fun dayLabel(ts: Long): String {
    if (ts <= 0L) return "HOY"
    val calMsg = Calendar.getInstance().apply { timeInMillis = ts }
    val calNow = Calendar.getInstance()
    if (calMsg.get(Calendar.YEAR) == calNow.get(Calendar.YEAR) &&
        calMsg.get(Calendar.DAY_OF_YEAR) == calNow.get(Calendar.DAY_OF_YEAR)
    ) {
        return "HOY"
    }
    calNow.add(Calendar.DAY_OF_YEAR, -1)
    if (calMsg.get(Calendar.YEAR) == calNow.get(Calendar.YEAR) &&
        calMsg.get(Calendar.DAY_OF_YEAR) == calNow.get(Calendar.DAY_OF_YEAR)
    ) {
        return "AYER"
    }
    return SimpleDateFormat("dd MMM yyyy", Locale("es", "MX")).format(Date(ts)).uppercase()
}

@Composable
private fun ChatDetailTopBar(
    handle: String,
    nodeIdFormatted: String,
    isOnline: Boolean,
    activeChannel: TransportChannel,
    onBackClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(LockChatTheme.colors.surface)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        IconButton(onClick = onBackClick) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Atrás",
                tint = LockChatTheme.colors.primary
            )
        }

        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(LockChatTheme.colors.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Text(
                handle.take(2).uppercase(),
                color = LockChatTheme.colors.primary,
                fontFamily = TerminalFontFamily,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    handle,
                    style = MaterialTheme.typography.titleSmall,
                    color = LockChatTheme.colors.onBackground
                )
                if (isOnline) {
                    val statusColor = if (activeChannel == TransportChannel.LORA) {
                        LockChatTheme.colors.lora
                    } else {
                        LockChatTheme.colors.primary
                    }
                    Text(
                        "● ${activeChannel.name}",
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor,
                        fontFamily = TerminalFontFamily
                    )
                }
            }
            Text(
                nodeIdFormatted,
                style = MaterialTheme.typography.labelSmall,
                color = LockChatTheme.colors.outline
            )
        }
    }
}

@Composable
private fun ChannelInfoBanner(
    channelLabel: String,
    activeChannel: TransportChannel
) {
    val textColor = when (activeChannel) {
        TransportChannel.LORA -> LockChatTheme.colors.lora
        TransportChannel.BLE -> LockChatTheme.colors.primary
        TransportChannel.NONE -> LockChatTheme.colors.warning
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(LockChatTheme.colors.surface.copy(alpha = 0.7f))
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Text(
            "[$channelLabel]",
            style = MaterialTheme.typography.labelSmall,
            color = textColor,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun MessageBubble(
    message: MessageUi,
    onRetry: () -> Unit
) {
    val isOutgoing = message.direction == Direction.OUTGOING
    val canRetry = isOutgoing && (message.status == MessageStatus.FAILED || message.status == MessageStatus.QUEUED)

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isOutgoing) Alignment.End else Alignment.Start
    ) {
        Text(
            text = if (isOutgoing) "Tú" else (message.senderHandle ?: ""),
            style = MaterialTheme.typography.labelSmall,
            color = if (isOutgoing) LockChatTheme.colors.outline else LockChatTheme.colors.primary,
            modifier = Modifier.padding(horizontal = 4.dp)
        )

        Box(
            modifier = Modifier
                .widthIn(max = 280.dp)
                .then(if (canRetry) Modifier.clickable(onClick = onRetry) else Modifier)
                .background(
                    color = if (isOutgoing) LockChatTheme.colors.background
                    else LockChatTheme.colors.surfaceVariant,
                    shape = RoundedCornerShape(
                        topStart = 12.dp, topEnd = 12.dp,
                        bottomStart = if (isOutgoing) 12.dp else 2.dp,
                        bottomEnd   = if (isOutgoing) 2.dp else 12.dp
                    )
                )
                .then(
                    if (isOutgoing)
                        Modifier.background(
                            color = LockChatTheme.colors.background,
                            shape = RoundedCornerShape(12.dp, 12.dp, 2.dp, 12.dp)
                        ).padding(1.dp).background(
                            color = LockChatTheme.colors.primary.copy(alpha = 0.08f),
                            shape = RoundedCornerShape(11.dp, 11.dp, 1.dp, 11.dp)
                        )
                    else Modifier
                )
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Column {
                Text(
                    message.content,
                    style = MaterialTheme.typography.bodyMedium,
                    color = LockChatTheme.colors.onBackground
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment     = Alignment.CenterVertically,
                    modifier              = Modifier.align(Alignment.End)
                ) {
                    Text(
                        text = message.transportChannel,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (message.transportChannel == "LORA") LockChatTheme.colors.lora
                        else LockChatTheme.colors.outline,
                        fontSize = 9.sp
                    )
                    Text(
                        message.timestamp,
                        style = MaterialTheme.typography.labelSmall,
                        color = LockChatTheme.colors.outline,
                        fontSize = 10.sp
                    )
                    if (isOutgoing) {
                        Text(
                            text = when (message.status) {
                                MessageStatus.QUEUED    -> "◷"
                                MessageStatus.SENDING   -> "○"
                                MessageStatus.SENT      -> "✓"
                                MessageStatus.DELIVERED -> "✓✓"
                                MessageStatus.FAILED    -> "✗"
                            },
                            color = when (message.status) {
                                MessageStatus.FAILED -> LockChatTheme.colors.error
                                MessageStatus.QUEUED -> LockChatTheme.colors.queued
                                else                 -> LockChatTheme.colors.primary
                            },
                            fontSize = 11.sp,
                            fontFamily = TerminalFontFamily
                        )
                    }
                }
                if (message.status == MessageStatus.FAILED) {
                    Text(
                        text = "Tocar para reintentar",
                        style = MaterialTheme.typography.labelSmall,
                        color = LockChatTheme.colors.error,
                        fontSize = 9.sp,
                        modifier = Modifier.align(Alignment.End).padding(top = 2.dp)
                    )
                }
            }
        }
        Spacer(Modifier.height(2.dp))
    }
}

@Composable
private fun MessageInput(
    text: String,
    onTextChange: (String) -> Unit,
    onSendClick: () -> Unit,
    isSending: Boolean
) {
    val byteCount = text.toByteArray(Charsets.UTF_8).size
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(LockChatTheme.colors.surface)
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        if (byteCount > 160) {
            Text(
                text = "$byteCount/220 B (umbral óptimo LoRa)",
                style = MaterialTheme.typography.labelSmall,
                color = if (byteCount > 220) LockChatTheme.colors.warning else LockChatTheme.colors.outline,
                modifier = Modifier.align(Alignment.End).padding(bottom = 4.dp)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value         = text,
                onValueChange = onTextChange,
                modifier      = Modifier.weight(1f),
                placeholder   = {
                    Text(
                        "> escribe un mensaje...",
                        color = LockChatTheme.colors.outline,
                        fontFamily = TerminalFontFamily,
                        fontSize = 13.sp
                    )
                },
                maxLines = 4,
                shape    = RoundedCornerShape(4.dp),
                colors   = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor      = LockChatTheme.colors.primary,
                    unfocusedBorderColor    = LockChatTheme.colors.outline.copy(alpha = 0.4f),
                    focusedTextColor        = LockChatTheme.colors.onBackground,
                    unfocusedTextColor      = LockChatTheme.colors.onBackground,
                    cursorColor             = LockChatTheme.colors.primary,
                    focusedContainerColor   = LockChatTheme.colors.surfaceVariant,
                    unfocusedContainerColor = LockChatTheme.colors.surfaceVariant
                ),
                textStyle = MaterialTheme.typography.bodyMedium
            )

            IconButton(
                onClick  = onSendClick,
                enabled  = text.isNotBlank() && !isSending,
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(
                        if (text.isNotBlank()) LockChatTheme.colors.primary
                        else LockChatTheme.colors.outline.copy(alpha = 0.3f)
                    )
            ) {
                if (isSending) {
                    CircularProgressIndicator(
                        Modifier.size(20.dp),
                        color = LockChatTheme.colors.onPrimary,
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(
                        Icons.Default.Send,
                        contentDescription = "Enviar",
                        tint = LockChatTheme.colors.onPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}
