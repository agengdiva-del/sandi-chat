package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.model.CallStatus
import com.example.ui.SandiChatViewModel
import com.example.ui.components.UserAvatar
import com.example.ui.components.formatCallDuration
import com.example.ui.theme.CrimsonCallEnd
import com.example.ui.theme.EmeraldDeep
import com.example.ui.theme.EmeraldVibrant
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.MintGlow
import com.example.ui.theme.MintSoft
import com.example.ui.theme.SlateObsidian
import kotlinx.coroutines.delay

@Composable
fun VoiceCallScreen(
    callId: String,
    viewModel: SandiChatViewModel,
    onCallClosed: () -> Unit
) {
    val context = LocalContext.current
    val call by viewModel.activeCall.collectAsStateWithLifecycle()
    val durationSec by viewModel.activeCallDurationSec.collectAsStateWithLifecycle()
    val isMuted by viewModel.isMicMuted.collectAsStateWithLifecycle()
    val isSpeaker by viewModel.isSpeakerOn.collectAsStateWithLifecycle()
    val micAmplitude by viewModel.audioEngine.micAmplitude.collectAsStateWithLifecycle()

    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val micLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPermission = granted
        if (granted) {
            viewModel.startMicAfterPermissionGranted()
        }
    }

    LaunchedEffect(callId) {
        viewModel.attachToCall(callId, hasMicPermission)
        if (!hasMicPermission) {
            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val status = CallStatus.fromRaw(call?.status)
    LaunchedEffect(status) {
        if (call != null && status.isTerminal) {
            delay(1200L)
            onCallClosed()
        }
    }

    DisposableEffect(callId) {
        onDispose { viewModel.detachFromCall() }
    }

    val peerName = if (call?.callerId == viewModel.currentUserId) {
        call?.calleeName ?: "Kontak"
    } else {
        call?.callerName ?: "Kontak"
    }

    val animatedRingScale by animateFloatAsState(
        targetValue = 1f + (micAmplitude * 0.45f),
        animationSpec = spring(stiffness = 300f),
        label = "voiceRing"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(EmeraldDeep, SlateObsidian)))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top E2EE Call Verification Pill
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Surface(
                    color = Color.White.copy(alpha = 0.1f),
                    shape = RoundedCornerShape(50),
                    modifier = Modifier.border(1.dp, MintGlow.copy(alpha = 0.35f), RoundedCornerShape(50))
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Lock,
                            contentDescription = null,
                            tint = MintGlow,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Panggilan Suara Terenkripsi AES-256-GCM",
                            style = MaterialTheme.typography.labelMedium,
                            color = MintSoft
                        )
                    }
                }

                if (!call?.sasCode.isNullOrBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Surface(
                        color = EmeraldVibrant.copy(alpha = 0.18f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.VerifiedUser,
                                contentDescription = null,
                                tint = MintGlow,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "Kode SAS: ${call?.sasCode}",
                                fontFamily = JetBrainsMonoFamily,
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White
                            )
                        }
                    }
                }
            }

            // Center Avatar + Voice Amplitude Rings
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(170.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(150.dp)
                            .scale(animatedRingScale)
                            .clip(CircleShape)
                            .background(MintGlow.copy(alpha = 0.14f))
                    )
                    Box(
                        modifier = Modifier
                            .size(124.dp)
                            .scale(1f + (micAmplitude * 0.25f))
                            .clip(CircleShape)
                            .background(MintGlow.copy(alpha = 0.22f))
                    )
                    UserAvatar(
                        name = peerName,
                        online = true,
                        isSelf = call?.callerId == call?.calleeId,
                        size = 104.dp
                    )
                }

                Spacer(Modifier.height(22.dp))
                Text(
                    text = peerName,
                    style = MaterialTheme.typography.headlineMedium,
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(6.dp))
                val statusLabel = when (status) {
                    CallStatus.RINGING -> if (call?.callerId == viewModel.currentUserId) "Memanggil…" else "Panggilan masuk…"
                    CallStatus.ACTIVE -> "Tersambung • ${formatCallDuration(durationSec)}"
                    CallStatus.DECLINED -> "Panggilan ditolak"
                    CallStatus.MISSED -> "Tidak terjawab"
                    CallStatus.ENDED -> "Panggilan berakhir"
                }
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.titleMedium,
                    color = MintSoft
                )

                if (!hasMicPermission) {
                    Spacer(Modifier.height(16.dp))
                    Surface(
                        color = Color.White.copy(alpha = 0.1f),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(14.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.mic_permission_required),
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White,
                                textAlign = TextAlign.Center
                            )
                            Spacer(Modifier.height(8.dp))
                            Button(
                                onClick = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = EmeraldVibrant,
                                    contentColor = SlateObsidian
                                )
                            ) {
                                Text(stringResource(R.string.action_grant_mic))
                            }
                        }
                    }
                }
            }

            // Bottom Call Controls
            Surface(
                color = Color.White.copy(alpha = 0.08f),
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 18.dp, horizontal = 12.dp)
                ) {
                    CallActionButton(
                        icon = if (isMuted) Icons.Filled.MicOff else Icons.Filled.Mic,
                        label = if (isMuted) "Dibisukan" else "Mikrofon",
                        active = isMuted,
                        onClick = { viewModel.toggleCallMute() },
                        testTag = "call_mute_button"
                    )

                    IconButton(
                        onClick = {
                            viewModel.endCurrentCall()
                            onCallClosed()
                        },
                        modifier = Modifier
                            .size(66.dp)
                            .clip(CircleShape)
                            .background(CrimsonCallEnd)
                            .testTag("call_end_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CallEnd,
                            contentDescription = "Akhiri panggilan",
                            tint = Color.White,
                            modifier = Modifier.size(30.dp)
                        )
                    }

                    CallActionButton(
                        icon = Icons.AutoMirrored.Filled.VolumeUp,
                        label = "Speaker",
                        active = isSpeaker,
                        onClick = { viewModel.toggleSpeakerphone() },
                        testTag = "call_speaker_button"
                    )
                }
            }
        }
    }
}

@Composable
private fun CallActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        IconButton(
            onClick = onClick,
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(if (active) Color.White else Color.White.copy(alpha = 0.14f))
                .testTag(testTag)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (active) SlateObsidian else Color.White,
                modifier = Modifier.size(26.dp)
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.85f)
        )
    }
}
