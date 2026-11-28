package com.example.data.model

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}

enum class MessageType {
    TEXT,
    VOICE;

    companion object {
        fun fromRaw(raw: String?): MessageType =
            entries.firstOrNull { it.name == raw } ?: TEXT
    }
}

enum class ChatPreviewType {
    NONE,
    TEXT,
    VOICE,
    CALL;

    companion object {
        fun fromRaw(raw: String?): ChatPreviewType =
            entries.firstOrNull { it.name == raw } ?: NONE
    }
}

enum class CallStatus(val raw: String) {
    RINGING("ringing"),
    ACTIVE("active"),
    ENDED("ended"),
    DECLINED("declined"),
    MISSED("missed");

    val isTerminal: Boolean
        get() = this == ENDED || this == DECLINED || this == MISSED

    companion object {
        fun fromRaw(raw: String?): CallStatus =
            entries.firstOrNull { it.raw == raw } ?: ENDED
    }
}

@Keep
@IgnoreExtraProperties
data class PublicUser(
    @DocumentId val id: String = "",
    val userId: String = "",
    val displayName: String = "",
    val bio: String = "",
    val publicKeyBase64: String = "",
    val keyFingerprint: String = "",
    val online: Boolean = false,
    val discoverable: Boolean = true,
    val createdAt: Timestamp? = null,
    val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class PrivateUser(
    @DocumentId val id: String = "",
    val userId: String = "",
    val email: String = "",
    val verifiedPeerIds: List<String> = emptyList(),
    val readReceiptsEnabled: Boolean = true,
    val createdAt: Timestamp? = null,
    val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class ChatThread(
    @DocumentId val id: String = "",
    val memberUids: List<String> = emptyList(),
    val createdBy: String = "",
    val lastMessageCiphertext: String = "",
    val lastMessageIv: String = "",
    val lastMessageSenderId: String = "",
    val lastMessageType: String = "NONE",
    val lastMessageAt: Timestamp? = null,
    val createdAt: Timestamp? = null,
    val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class EncryptedMessage(
    @DocumentId val id: String = "",
    val chatId: String = "",
    val senderId: String = "",
    val memberUids: List<String> = emptyList(),
    val messageType: String = "TEXT",
    val ciphertext: String = "",
    val iv: String = "",
    val senderKeyFingerprint: String = "",
    val durationSec: Long = 0L,
    val createdAt: Timestamp? = null,
    val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class VoiceCall(
    @DocumentId val id: String = "",
    val callerId: String = "",
    val calleeId: String = "",
    val memberUids: List<String> = emptyList(),
    val callerName: String = "",
    val calleeName: String = "",
    val status: String = "ringing",
    val sasCode: String = "",
    val callerMuted: Boolean = false,
    val calleeMuted: Boolean = false,
    val durationSeconds: Long = 0L,
    val createdAt: Timestamp? = null,
    val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CallAudioFrame(
    @DocumentId val id: String = "",
    val callId: String = "",
    val senderId: String = "",
    val memberUids: List<String> = emptyList(),
    val sequence: Long = 0L,
    val ciphertext: String = "",
    val iv: String = "",
    val createdAt: Timestamp? = null
)

data class DecryptedMessage(
    val id: String,
    val chatId: String,
    val senderId: String,
    val isFromMe: Boolean,
    val type: MessageType,
    val plaintext: String,
    val decryptedVoiceBytes: ByteArray?,
    val durationSec: Int,
    val ciphertextPreview: String,
    val ivPreview: String,
    val senderKeyFingerprint: String,
    val decryptionSucceeded: Boolean,
    val timestamp: Timestamp
)

data class ChatListEntry(
    val chatId: String,
    val peerUser: PublicUser,
    val isSelfChat: Boolean,
    val isVerified: Boolean,
    val decryptedPreview: String,
    val previewType: ChatPreviewType,
    val lastActivity: Timestamp
)
