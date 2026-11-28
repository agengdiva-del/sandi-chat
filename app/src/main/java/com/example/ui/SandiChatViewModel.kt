package com.example.ui

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.audio.VoiceAudioEngine
import com.example.crypto.IdentityKeyInfo
import com.example.data.ChatRepository
import com.example.data.model.CallAudioFrame
import com.example.data.model.CallStatus
import com.example.data.model.ChatListEntry
import com.example.data.model.ChatPreviewType
import com.example.data.model.ChatThread
import com.example.data.model.DecryptedMessage
import com.example.data.model.MessageType
import com.example.data.model.PrivateUser
import com.example.data.model.PublicUser
import com.example.data.model.UiState
import com.example.data.model.VoiceCall
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class SandiChatViewModel(
    private val repository: ChatRepository,
    val audioEngine: VoiceAudioEngine,
    val currentUserId: String
) : ViewModel() {

    private val _identityKey = MutableStateFlow<IdentityKeyInfo?>(null)
    val identityKey: StateFlow<IdentityKeyInfo?> = _identityKey.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val _isRecordingVoiceNote = MutableStateFlow(false)
    val isRecordingVoiceNote: StateFlow<Boolean> = _isRecordingVoiceNote.asStateFlow()

    private val _recordingDurationSec = MutableStateFlow(0)
    val recordingDurationSec: StateFlow<Int> = _recordingDurationSec.asStateFlow()

    private val _recordingAmplitude = MutableStateFlow(0f)
    val recordingAmplitude: StateFlow<Float> = _recordingAmplitude.asStateFlow()

    private var recordingTickerJob: Job? = null

    val discoverableUsersState: StateFlow<UiState<List<PublicUser>>> = repository
        .observeDiscoverableUsers()
        .map<List<PublicUser>, UiState<List<PublicUser>>> { UiState.Success(it) }
        .catch { error ->
            val fsError = unwrapFirestoreException(error)
            if (fsError == null && error is CancellationException) throw error
            val root = fsError ?: error
            Log.w(TAG, "Failed observing users", root)
            emit(UiState.Error(root.localizedMessage ?: "Gagal memuat daftar kontak"))
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), UiState.Loading)

    val privateUserState: StateFlow<PrivateUser?> = repository
        .observePrivateUser(currentUserId)
        .catch { error ->
            val fsError = unwrapFirestoreException(error)
            if (fsError == null && error is CancellationException) throw error
            Log.w(TAG, "Failed observing private profile", fsError ?: error)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    private val rawChatsFlow = repository.observeChats(currentUserId)
        .catch { error ->
            val fsError = unwrapFirestoreException(error)
            if (fsError == null && error is CancellationException) throw error
            throw (fsError ?: error)
        }

    val chatListState: StateFlow<UiState<List<ChatListEntry>>> = combine(
        rawChatsFlow,
        discoverableUsersState,
        privateUserState
    ) { chats, usersState, privateUser ->
        when (usersState) {
            is UiState.Loading -> UiState.Loading
            is UiState.Error -> UiState.Error(usersState.message)
            is UiState.Success -> {
                val usersById = usersState.data.associateBy { it.userId }
                val verifiedSet = privateUser?.verifiedPeerIds?.toSet() ?: emptySet()
                val entries = chats.mapNotNull { chat ->
                    buildChatListEntry(chat, usersById, verifiedSet)
                }.sortedByDescending { it.lastActivity }
                UiState.Success(entries)
            }
        }
    }
        .catch { error ->
            val fsError = unwrapFirestoreException(error)
            if (fsError == null && error is CancellationException) throw error
            val root = fsError ?: error
            Log.w(TAG, "Failed observing chat list", root)
            emit(UiState.Error(root.localizedMessage ?: "Gagal memuat obrolan"))
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), UiState.Loading)

    val callsState: StateFlow<UiState<List<VoiceCall>>> = repository
        .observeCalls(currentUserId)
        .map<List<VoiceCall>, UiState<List<VoiceCall>>> { UiState.Success(it) }
        .catch { error ->
            val fsError = unwrapFirestoreException(error)
            if (fsError == null && error is CancellationException) throw error
            val root = fsError ?: error
            Log.w(TAG, "Failed observing calls", root)
            emit(UiState.Error(root.localizedMessage ?: "Gagal memuat riwayat panggilan"))
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), UiState.Loading)

    val incomingRingingCall: StateFlow<VoiceCall?> = callsState
        .map { state ->
            (state as? UiState.Success)?.data?.firstOrNull { call ->
                call.calleeId == currentUserId &&
                    call.callerId != currentUserId &&
                    CallStatus.fromRaw(call.status) == CallStatus.RINGING
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    // Active Chat Detail Observation
    private val activeChatIdFlow = MutableStateFlow<String?>(null)
    private var activeMessagesJob: Job? = null
    private val _activeMessagesState = MutableStateFlow<UiState<List<DecryptedMessage>>>(UiState.Loading)
    val activeMessagesState: StateFlow<UiState<List<DecryptedMessage>>> = _activeMessagesState.asStateFlow()

    // Active Voice Call Observation
    private var activeCallJob: Job? = null
    private var activeCallAudioJob: Job? = null
    private var callTimerJob: Job? = null
    private val _activeCall = MutableStateFlow<VoiceCall?>(null)
    val activeCall: StateFlow<VoiceCall?> = _activeCall.asStateFlow()

    private val _activeCallDurationSec = MutableStateFlow(0)
    val activeCallDurationSec: StateFlow<Int> = _activeCallDurationSec.asStateFlow()

    private val _isSpeakerOn = MutableStateFlow(false)
    val isSpeakerOn: StateFlow<Boolean> = _isSpeakerOn.asStateFlow()

    private val _isMicMuted = MutableStateFlow(false)
    val isMicMuted: StateFlow<Boolean> = _isMicMuted.asStateFlow()

    private val playedAudioFrameIds = mutableSetOf<String>()
    private var outboundAudioSequence = 0L

    init {
        viewModelScope.launch {
            val result = repository.ensureUserProvisioned()
            result.onSuccess { info ->
                _identityKey.value = info
            }.onFailure { err ->
                _statusBanner.value = err.localizedMessage ?: "Gagal menyiapkan kunci enkripsi"
            }
        }
    }

    private suspend fun buildChatListEntry(
        chat: ChatThread,
        usersById: Map<String, PublicUser>,
        verifiedSet: Set<String>
    ): ChatListEntry? {
        val isSelfChat = chat.memberUids.size == 1 && chat.memberUids.firstOrNull() == currentUserId
        val peerId = if (isSelfChat) {
            currentUserId
        } else {
            chat.memberUids.firstOrNull { it != currentUserId } ?: return null
        }
        val peer = usersById[peerId] ?: PublicUser(
            userId = peerId,
            displayName = if (isSelfChat) "Catatan Tersandi" else "Pengguna",
            bio = "Enkripsi ujung-ke-ujung",
            publicKeyBase64 = "",
            keyFingerprint = ""
        )
        val previewType = ChatPreviewType.fromRaw(chat.lastMessageType)
        val previewText = when {
            chat.lastMessageCiphertext.isNotBlank() && chat.lastMessageIv.isNotBlank() && peer.publicKeyBase64.isNotBlank() -> {
                repository.decryptMessageText(
                    userId = currentUserId,
                    chatId = chat.id,
                    peerPublicKeyBase64 = peer.publicKeyBase64,
                    ciphertext = chat.lastMessageCiphertext,
                    iv = chat.lastMessageIv
                ) ?: "Pesan terenkripsi"
            }
            isSelfChat -> "Simpan catatan & suara terenkripsi Anda"
            else -> "Mulai obrolan terenkripsi"
        }
        return ChatListEntry(
            chatId = chat.id,
            peerUser = if (isSelfChat) peer.copy(displayName = "Catatan Tersandi (Anda)") else peer,
            isSelfChat = isSelfChat,
            isVerified = peerId in verifiedSet || isSelfChat,
            decryptedPreview = previewText,
            previewType = previewType,
            lastActivity = chat.lastMessageAt ?: chat.updatedAt ?: chat.createdAt ?: Timestamp(0, 0)
        )
    }

    fun openChat(chatId: String, peerId: String) {
        if (activeChatIdFlow.value == chatId && activeMessagesJob?.isActive == true) return
        activeChatIdFlow.value = chatId
        activeMessagesJob?.cancel()
        _activeMessagesState.value = UiState.Loading

        activeMessagesJob = viewModelScope.launch {
            combine(
                repository.observeMessages(chatId, currentUserId),
                discoverableUsersState
            ) { rawMessages, usersState ->
                val peerPublicKey = (usersState as? UiState.Success)?.data
                    ?.firstOrNull { it.userId == peerId }
                    ?.publicKeyBase64
                    ?: _identityKey.value?.publicKeyBase64.orEmpty()

                rawMessages.map { msg ->
                    val type = MessageType.fromRaw(msg.messageType)
                    val time = msg.createdAt ?: msg.updatedAt ?: Timestamp.now()
                    if (peerPublicKey.isBlank()) {
                        DecryptedMessage(
                            id = msg.id,
                            chatId = msg.chatId,
                            senderId = msg.senderId,
                            isFromMe = msg.senderId == currentUserId,
                            type = type,
                            plaintext = "Kunci publik kontak belum tersedia",
                            decryptedVoiceBytes = null,
                            durationSec = msg.durationSec.toInt(),
                            ciphertextPreview = msg.ciphertext.take(28),
                            ivPreview = msg.iv,
                            senderKeyFingerprint = msg.senderKeyFingerprint,
                            decryptionSucceeded = false,
                            timestamp = time
                        )
                    } else if (type == MessageType.TEXT) {
                        val plain = repository.decryptMessageText(
                            userId = currentUserId,
                            chatId = chatId,
                            peerPublicKeyBase64 = peerPublicKey,
                            ciphertext = msg.ciphertext,
                            iv = msg.iv
                        )
                        DecryptedMessage(
                            id = msg.id,
                            chatId = msg.chatId,
                            senderId = msg.senderId,
                            isFromMe = msg.senderId == currentUserId,
                            type = type,
                            plaintext = plain ?: "Gagal mendekripsi pesan (kunci sesi berbeda)",
                            decryptedVoiceBytes = null,
                            durationSec = 0,
                            ciphertextPreview = msg.ciphertext.take(40),
                            ivPreview = msg.iv,
                            senderKeyFingerprint = msg.senderKeyFingerprint,
                            decryptionSucceeded = plain != null,
                            timestamp = time
                        )
                    } else {
                        val voiceBytes = repository.decryptMessageBytes(
                            userId = currentUserId,
                            chatId = chatId,
                            peerPublicKeyBase64 = peerPublicKey,
                            ciphertext = msg.ciphertext,
                            iv = msg.iv
                        )
                        DecryptedMessage(
                            id = msg.id,
                            chatId = msg.chatId,
                            senderId = msg.senderId,
                            isFromMe = msg.senderId == currentUserId,
                            type = type,
                            plaintext = "Pesan suara (${msg.durationSec}d)",
                            decryptedVoiceBytes = voiceBytes,
                            durationSec = msg.durationSec.toInt(),
                            ciphertextPreview = msg.ciphertext.take(40),
                            ivPreview = msg.iv,
                            senderKeyFingerprint = msg.senderKeyFingerprint,
                            decryptionSucceeded = voiceBytes != null,
                            timestamp = time
                        )
                    }
                }
            }
                .catch { error ->
                    val fsError = unwrapFirestoreException(error)
                    if (fsError == null && error is CancellationException) throw error
                    val root = fsError ?: error
                    Log.w(TAG, "Failed observing messages", root)
                    _activeMessagesState.value = UiState.Error(
                        root.localizedMessage ?: "Gagal memuat pesan"
                    )
                }
                .collect { decrypted ->
                    _activeMessagesState.value = UiState.Success(decrypted)
                }
        }
    }

    fun closeChat() {
        activeMessagesJob?.cancel()
        activeMessagesJob = null
        activeChatIdFlow.value = null
        cancelVoiceNoteRecording()
        audioEngine.stopVoiceNotePlayback()
    }

    fun startOrOpenChatWithPeer(peerId: String, onReady: (String, String) -> Unit) {
        viewModelScope.launch {
            repository.getOrCreateChat(peerId)
                .onSuccess { chatId -> onReady(chatId, peerId) }
                .onFailure { err ->
                    _statusBanner.value = err.localizedMessage ?: "Gagal membuka obrolan"
                }
        }
    }

    fun sendTextMessage(chatId: String, peer: PublicUser, text: String) {
        viewModelScope.launch {
            repository.sendEncryptedTextMessage(chatId, peer, text)
                .onFailure { err ->
                    _statusBanner.value = err.localizedMessage ?: "Gagal mengirim pesan terenkripsi"
                }
        }
    }

    fun startVoiceNoteRecording() {
        if (_isRecordingVoiceNote.value) return
        val started = audioEngine.startVoiceNoteRecording()
        if (!started) {
            _statusBanner.value = "Tidak dapat memulai perekam suara di perangkat ini"
            return
        }
        _isRecordingVoiceNote.value = true
        _recordingDurationSec.value = 0
        recordingTickerJob?.cancel()
        recordingTickerJob = viewModelScope.launch {
            var elapsedMs = 0L
            while (isActive && _isRecordingVoiceNote.value) {
                _recordingAmplitude.value = audioEngine.getCurrentRecordingAmplitude()
                _recordingDurationSec.value = (elapsedMs / 1000L).toInt()
                delay(120L)
                elapsedMs += 120L
                if (elapsedMs >= 30_000L) {
                    break
                }
            }
        }
    }

    fun finishAndSendVoiceNote(chatId: String, peer: PublicUser) {
        if (!_isRecordingVoiceNote.value) return
        recordingTickerJob?.cancel()
        _isRecordingVoiceNote.value = false
        _recordingAmplitude.value = 0f
        val recorded = audioEngine.stopVoiceNoteRecording()
        _recordingDurationSec.value = 0
        if (recorded == null) {
            _statusBanner.value = "Rekaman suara terlalu singkat"
            return
        }
        val (bytes, durSec) = recorded
        viewModelScope.launch {
            repository.sendEncryptedVoiceMessage(chatId, peer, bytes, durSec)
                .onFailure { err ->
                    _statusBanner.value = err.localizedMessage ?: "Gagal mengirim pesan suara"
                }
        }
    }

    fun cancelVoiceNoteRecording() {
        recordingTickerJob?.cancel()
        _isRecordingVoiceNote.value = false
        _recordingAmplitude.value = 0f
        _recordingDurationSec.value = 0
        audioEngine.cancelVoiceNoteRecording()
    }

    fun togglePlayVoiceNote(messageId: String, audioBytes: ByteArray) {
        audioEngine.togglePlayVoiceNote(messageId, audioBytes, viewModelScope)
    }

    fun togglePeerVerification(peerId: String, currentlyVerified: Boolean) {
        viewModelScope.launch {
            repository.togglePeerVerification(peerId, currentlyVerified)
                .onSuccess {
                    _statusBanner.value = if (currentlyVerified) {
                        "Verifikasi kontak dihapus"
                    } else {
                        "Kunci keamanan kontak ditandai terverifikasi"
                    }
                }
                .onFailure { err ->
                    _statusBanner.value = err.localizedMessage ?: "Gagal memperbarui verifikasi"
                }
        }
    }

    fun updateProfile(displayName: String, bio: String) {
        viewModelScope.launch {
            repository.updateProfile(displayName, bio)
                .onSuccess { _statusBanner.value = "Profil berhasil diperbarui" }
                .onFailure { err ->
                    _statusBanner.value = err.localizedMessage ?: "Gagal memperbarui profil"
                }
        }
    }

    fun initiateVoiceCall(peer: PublicUser, onCallCreated: (String) -> Unit) {
        viewModelScope.launch {
            val myName = (discoverableUsersState.value as? UiState.Success)?.data
                ?.firstOrNull { it.userId == currentUserId }
                ?.displayName ?: "Pengguna"
            repository.startVoiceCall(myName, peer)
                .onSuccess { callId -> onCallCreated(callId) }
                .onFailure { err ->
                    _statusBanner.value = err.localizedMessage ?: "Gagal memulai panggilan suara"
                }
        }
    }

    fun attachToCall(callId: String, hasMicPermission: Boolean) {
        if (_activeCall.value?.id == callId && activeCallJob?.isActive == true) return
        detachFromCall()
        playedAudioFrameIds.clear()
        outboundAudioSequence = 0L
        _activeCallDurationSec.value = 0
        _isMicMuted.value = false
        _isSpeakerOn.value = false

        activeCallJob = viewModelScope.launch {
            var ringbackStarted = false
            var liveAudioStarted = false

            repository.observeCall(callId)
                .catch { error ->
                    val fsError = unwrapFirestoreException(error)
                    if (fsError == null && error is CancellationException) throw error
                    Log.w(TAG, "Failed observing call $callId", fsError ?: error)
                }
                .collect { call ->
                    _activeCall.value = call
                    if (call == null) return@collect
                    val status = CallStatus.fromRaw(call.status)
                    when (status) {
                        CallStatus.RINGING -> {
                            if (call.callerId == currentUserId && !ringbackStarted) {
                                audioEngine.startRingbackTone()
                                ringbackStarted = true
                            }
                        }
                        CallStatus.ACTIVE -> {
                            if (ringbackStarted) {
                                audioEngine.stopRingbackTone()
                                ringbackStarted = false
                            }
                            if (!liveAudioStarted) {
                                liveAudioStarted = true
                                startCallTimer()
                                if (hasMicPermission) {
                                    startBidirectionalCallAudio(call)
                                }
                            }
                        }
                        CallStatus.ENDED, CallStatus.DECLINED, CallStatus.MISSED -> {
                            audioEngine.stopLiveCallAudio()
                            callTimerJob?.cancel()
                        }
                    }
                }
        }
    }

    fun startMicAfterPermissionGranted() {
        val call = _activeCall.value ?: return
        if (CallStatus.fromRaw(call.status) == CallStatus.ACTIVE) {
            startBidirectionalCallAudio(call)
        }
    }

    private fun startCallTimer() {
        callTimerJob?.cancel()
        callTimerJob = viewModelScope.launch {
            while (isActive) {
                delay(1000L)
                _activeCallDurationSec.value += 1
            }
        }
    }

    private fun startBidirectionalCallAudio(call: VoiceCall) {
        val peerId = if (call.callerId == currentUserId) call.calleeId else call.callerId
        val peerPubKey = (discoverableUsersState.value as? UiState.Success)?.data
            ?.firstOrNull { it.userId == peerId }
            ?.publicKeyBase64
            ?: _identityKey.value?.publicKeyBase64.orEmpty()

        if (peerPubKey.isBlank()) return

        audioEngine.startLiveCallAudio(
            scope = viewModelScope,
            isMutedProvider = { _isMicMuted.value },
            onVadAudioChunk = { pcmBytes ->
                val seq = outboundAudioSequence++
                viewModelScope.launch {
                    repository.sendEncryptedCallAudioFrame(
                        callId = call.id,
                        peerPublicKeyBase64 = peerPubKey,
                        memberUids = call.memberUids,
                        sequence = seq,
                        pcmBytes = pcmBytes
                    )
                }
            }
        )

        activeCallAudioJob?.cancel()
        activeCallAudioJob = viewModelScope.launch {
            repository.observeCallAudioFrames(call.id, currentUserId)
                .catch { error ->
                    val fsError = unwrapFirestoreException(error)
                    if (fsError == null && error is CancellationException) throw error
                    Log.w(TAG, "Audio frame stream error", fsError ?: error)
                }
                .collect { frames ->
                    for (frame in frames) {
                        if (frame.senderId != currentUserId && playedAudioFrameIds.add(frame.id)) {
                            val pcm = repository.decryptCallAudioFrame(
                                userId = currentUserId,
                                callId = call.id,
                                peerPublicKeyBase64 = peerPubKey,
                                ciphertext = frame.ciphertext,
                                iv = frame.iv
                            )
                            if (pcm != null) {
                                audioEngine.playIncomingPcmFrame(pcm)
                            }
                        }
                    }
                }
        }
    }

    fun answerIncomingCall(callId: String, onAnswered: () -> Unit) {
        viewModelScope.launch {
            repository.answerCall(callId)
                .onSuccess { onAnswered() }
                .onFailure { err ->
                    _statusBanner.value = err.localizedMessage ?: "Gagal menjawab panggilan"
                }
        }
    }

    fun declineIncomingCall(callId: String) {
        viewModelScope.launch {
            repository.declineCall(callId)
        }
    }

    fun endCurrentCall() {
        val call = _activeCall.value
        val dur = _activeCallDurationSec.value
        audioEngine.stopLiveCallAudio()
        callTimerJob?.cancel()
        if (call != null) {
            val status = CallStatus.fromRaw(call.status)
            viewModelScope.launch {
                repository.endCall(call.id, status, dur)
            }
        }
    }

    fun toggleCallMute() {
        val next = !_isMicMuted.value
        _isMicMuted.value = next
        val call = _activeCall.value ?: return
        if (CallStatus.fromRaw(call.status) == CallStatus.ACTIVE) {
            val isCaller = call.callerId == currentUserId
            viewModelScope.launch {
                repository.toggleCallMute(call.id, isCaller, next)
            }
        }
    }

    fun toggleSpeakerphone() {
        val next = !_isSpeakerOn.value
        _isSpeakerOn.value = next
        audioEngine.setSpeakerphone(next)
    }

    fun detachFromCall() {
        activeCallJob?.cancel()
        activeCallJob = null
        activeCallAudioJob?.cancel()
        activeCallAudioJob = null
        callTimerJob?.cancel()
        callTimerJob = null
        audioEngine.stopLiveCallAudio()
        _activeCall.value = null
    }

    fun computeSafetyNumber(peerPublicKeyBase64: String): String {
        val myPub = _identityKey.value?.publicKeyBase64.orEmpty()
        if (myPub.isBlank() || peerPublicKeyBase64.isBlank()) return "Menunggu pertukaran kunci…"
        return repository.computeSafetyNumber(myPub, peerPublicKeyBase64)
    }

    fun clearStatusBanner() {
        _statusBanner.value = null
    }

    suspend fun prepareSignOut() {
        activeMessagesJob?.cancel()
        detachFromCall()
        audioEngine.release()
        repository.setOnlineStatus(false)
    }

    override fun onCleared() {
        super.onCleared()
        audioEngine.release()
    }

    private fun unwrapFirestoreException(error: Throwable): FirebaseFirestoreException? {
        return generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
    }

    private companion object {
        const val TAG = "SandiChatVM"
        const val STOP_TIMEOUT_MS = 5000L
    }
}
