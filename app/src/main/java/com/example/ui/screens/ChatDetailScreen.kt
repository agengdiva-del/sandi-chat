package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.DecryptedMessage
import com.example.data.model.MessageType
import com.example.data.model.PublicUser
import com.example.data.model.UiState
import com.example.ui.SandiChatViewModel
import com.example.ui.components.CipherInspectorDialog
import com.example.ui.components.SecurityVerificationSheet
import com.example.ui.components.UserAvatar
import com.example.ui.components.formatCallDuration
import com.example.ui.components.formatTimeShort
import com.example.ui.theme.BubbleIncomingDark
import com.example.ui.theme.BubbleIncomingLight
import com.example.ui.theme.BubbleOutgoingDark
import com.example.ui.theme.BubbleOutgoingLight
import com.example.ui.theme.CrimsonCallEnd
import com.example.ui.theme.EmeraldDeep
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.MintGlow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatDetailScreen(
    chatId: String,
    peerId: String,
    viewModel: SandiChatViewModel,
    onBack: () -> Unit,
    onStartVoiceCall: (PublicUser) -> Unit
) {
    val context = LocalContext.current
    val usersState by viewModel.discoverableUsersState.collectAsStateWithLifecycle()
    val messagesState by viewModel.activeMessagesState.collectAsStateWithLifecycle()
    val privateUser by viewModel.privateUserState.collectAsStateWithLifecycle()
    val identityKey by viewModel.identityKey.collectAsStateWithLifecycle()

    val isRecording by viewModel.isRecordingVoiceNote.collectAsStateWithLifecycle()
    val recordingSec by viewModel.recordingDurationSec.collectAsStateWithLifecycle()
    val recordingAmp by viewModel.recordingAmplitude.collectAsStateWithLifecycle()
    val playingMsgId by viewModel.audioEngine.playingMessageId.collectAsStateWithLifecycle()
    val playbackProgress by viewModel.audioEngine.playbackProgress.collectAsStateWithLifecycle()

    val isSelfChat = peerId == viewModel.currentUserId
    val peer = (usersState as? UiState.Success)?.data
        ?.firstOrNull { it.userId == peerId }
        ?: PublicUser(
            userId = peerId,
            displayName = if (isSelfChat) "Catatan Tersandi (Anda)" else "Kontak",
            publicKeyBase64 = identityKey?.publicKeyBase64.orEmpty(),
            keyFingerprint = identityKey?.fingerprint.orEmpty()
        )
    val displayPeer = if (isSelfChat) peer.copy(displayName = "Catatan Tersandi (Anda)") else peer
    val isPeerVerified = isSelfChat || (privateUser?.verifiedPeerIds?.contains(peerId) == true)

    var messageInput by remember { mutableStateOf("") }
    var showVerificationSheet by remember { mutableStateOf(false) }
    var inspectedMessage by remember { mutableStateOf<DecryptedMessage?>(null) }
    var pendingRecordAfterPermission by remember { mutableStateOf(false) }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && pendingRecordAfterPermission) {
            viewModel.startVoiceNoteRecording()
        }
        pendingRecordAfterPermission = false
    }

    LaunchedEffect(chatId, peerId) {
        viewModel.openChat(chatId, peerId)
    }

    DisposableEffect(chatId) {
        onDispose { viewModel.closeChat() }
    }

    val listState = rememberLazyListState()
    val messageCount = (messagesState as? UiState.Success)?.data?.size ?: 0
    LaunchedEffect(messageCount) {
        if (messageCount > 0) {
            listState.animateScrollToItem(messageCount)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = EmeraldDeep,
                    titleContentColor = Color.White,
                    navigationIconContentColor = Color.White,
                    actionIconContentColor = Color.White
                ),
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("chat_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Kembali")
                    }
                },
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showVerificationSheet = true }
                    ) {
                        UserAvatar(
                            name = displayPeer.displayName,
                            online = displayPeer.online,
                            isSelf = isSelfChat,
                            size = 38.dp
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = displayPeer.displayName,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (isPeerVerified) {
                                    Spacer(Modifier.width(5.dp))
                                    Icon(
                                        imageVector = Icons.Filled.VerifiedUser,
                                        contentDescription = "Terverifikasi",
                                        tint = MintGlow,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                            Text(
                                text = if (isSelfChat) "Catatan Pribadi E2EE" else if (displayPeer.online) "Online • E2EE" else "Terenkripsi ujung-ke-ujung",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.78f)
                            )
                        }
                    }
                },
                actions = {
                    IconButton(
                        onClick = { onStartVoiceCall(displayPeer) },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("voice_call_button")
                    ) {
                        Icon(Icons.Filled.Call, contentDescription = "Panggilan suara")
                    }
                    IconButton(
                        onClick = { showVerificationSheet = true },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("e2ee_info_button")
                    ) {
                        Icon(Icons.Filled.Lock, contentDescription = "Info enkripsi ujung-ke-ujung")
                    }
                }
            )
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 4.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
            ) {
                if (isRecording) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        IconButton(
                            onClick = { viewModel.cancelVoiceNoteRecording() },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Icon(Icons.Filled.Delete, contentDescription = "Batalkan rekaman", tint = CrimsonCallEnd)
                        }
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(CrimsonCallEnd)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = formatCallDuration(recordingSec),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.width(12.dp))
                        LinearProgressIndicator(
                            progress = { recordingAmp.coerceAtLeast(0.08f) },
                            modifier = Modifier
                                .weight(1f)
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                        )
                        Spacer(Modifier.width(10.dp))
                        IconButton(
                            onClick = { viewModel.finishAndSendVoiceNote(chatId, displayPeer) },
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(EmeraldPrimary)
                                .testTag("send_voice_note_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = "Kirim pesan suara",
                                tint = Color.White
                            )
                        }
                    }
                } else {
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        OutlinedTextField(
                            value = messageInput,
                            onValueChange = { messageInput = it },
                            placeholder = { Text("Ketik pesan terenkripsi…") },
                            maxLines = 4,
                            shape = RoundedCornerShape(24.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                                focusedBorderColor = MaterialTheme.colorScheme.primary,
                                unfocusedBorderColor = MaterialTheme.colorScheme.surfaceVariant
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("message_input")
                        )
                        Spacer(Modifier.width(8.dp))
                        if (messageInput.isBlank()) {
                            IconButton(
                                onClick = {
                                    val granted = ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.RECORD_AUDIO
                                    ) == PackageManager.PERMISSION_GRANTED
                                    if (granted) {
                                        viewModel.startVoiceNoteRecording()
                                    } else {
                                        pendingRecordAfterPermission = true
                                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    }
                                },
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(EmeraldPrimary)
                                    .testTag("voice_note_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Mic,
                                    contentDescription = "Rekam pesan suara",
                                    tint = Color.White
                                )
                            }
                        } else {
                            IconButton(
                                onClick = {
                                    val textToSend = messageInput
                                    messageInput = ""
                                    viewModel.sendTextMessage(chatId, displayPeer, textToSend)
                                },
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(EmeraldPrimary)
                                    .testTag("send_message_button")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Send,
                                    contentDescription = "Kirim pesan",
                                    tint = Color.White
                                )
                            }
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(innerPadding)
        ) {
            when (val state = messagesState) {
                is UiState.Loading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                is UiState.Error -> {
                    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        Text(state.message, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                    }
                }
                is UiState.Success -> {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        item(key = "e2ee_notice_banner") {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                                    .clickable { showVerificationSheet = true }
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(12.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Lock,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = "Pesan dan panggilan suara dilindungi enkripsi ujung-ke-ujung (ECDH P-256 + AES-256-GCM). Ketuk untuk verifikasi kode keamanan.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                            }
                        }

                        items(state.data, key = { it.id }) { msg ->
                            MessageBubble(
                                message = msg,
                                isPlaying = playingMsgId == msg.id,
                                playbackProgress = if (playingMsgId == msg.id) playbackProgress else 0f,
                                onTogglePlayVoice = {
                                    msg.decryptedVoiceBytes?.let { bytes ->
                                        viewModel.togglePlayVoiceNote(msg.id, bytes)
                                    }
                                },
                                onInspectCipher = { inspectedMessage = msg }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showVerificationSheet) {
        SecurityVerificationSheet(
            peer = displayPeer,
            myFingerprint = identityKey?.fingerprint.orEmpty(),
            safetyNumber = viewModel.computeSafetyNumber(displayPeer.publicKeyBase64),
            isVerified = isPeerVerified,
            onToggleVerify = { viewModel.togglePeerVerification(peerId, isPeerVerified) },
            onDismiss = { showVerificationSheet = false }
        )
    }

    inspectedMessage?.let { msg ->
        CipherInspectorDialog(
            message = msg,
            onDismiss = { inspectedMessage = null }
        )
    }
}

@Composable
private fun MessageBubble(
    message: DecryptedMessage,
    isPlaying: Boolean,
    playbackProgress: Float,
    onTogglePlayVoice: () -> Unit,
    onInspectCipher: () -> Unit
) {
    val dark = isSystemInDarkTheme()
    val bubbleColor = when {
        message.isFromMe && dark -> BubbleOutgoingDark
        message.isFromMe -> BubbleOutgoingLight
        dark -> BubbleIncomingDark
        else -> BubbleIncomingLight
    }
    val bubbleShape = RoundedCornerShape(
        topStart = 18.dp,
        topEnd = 18.dp,
        bottomStart = if (message.isFromMe) 18.dp else 4.dp,
        bottomEnd = if (message.isFromMe) 4.dp else 18.dp
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (message.isFromMe) Arrangement.End else Arrangement.Start
    ) {
        Surface(
            color = bubbleColor,
            shape = bubbleShape,
            shadowElevation = 1.dp,
            modifier = Modifier
                .widthIn(max = 310.dp)
                .clip(bubbleShape)
                .clickable(onClick = onInspectCipher)
                .testTag("message_bubble_${message.id}")
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                if (message.type == MessageType.VOICE) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.width(220.dp)
                    ) {
                        IconButton(
                            onClick = onTogglePlayVoice,
                            enabled = message.decryptedVoiceBytes != null,
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                        ) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = if (isPlaying) "Jeda pesan suara" else "Putar pesan suara",
                                tint = Color.White
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            LinearProgressIndicator(
                                progress = { if (isPlaying) playbackProgress else 0f },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(3.dp))
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "Pesan suara • ${formatCallDuration(message.durationSec)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    Text(
                        text = message.plaintext,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                Spacer(Modifier.height(4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End,
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = "Inspeksi ciphertext",
                        tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.75f),
                        modifier = Modifier.size(11.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = formatTimeShort(message.timestamp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (message.isFromMe) {
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            imageVector = Icons.Filled.DoneAll,
                            contentDescription = "Terkirim terenkripsi",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }
        }
    }
}
