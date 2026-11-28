package com.example.data

import android.content.Context
import android.util.Base64
import com.example.R
import com.example.crypto.E2EECryptoManager
import com.example.crypto.IdentityKeyInfo
import com.example.data.model.CallAudioFrame
import com.example.data.model.CallStatus
import com.example.data.model.ChatThread
import com.example.data.model.EncryptedMessage
import com.example.data.model.MessageType
import com.example.data.model.PrivateUser
import com.example.data.model.PublicUser
import com.example.data.model.VoiceCall
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import java.util.UUID

class ChatRepository(
    private val db: FirebaseFirestore,
    private val cryptoManager: E2EECryptoManager,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        db = FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        ),
        cryptoManager = E2EECryptoManager(context.applicationContext)
    )

    private fun requireUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("Pengguna harus masuk dengan Google terlebih dahulu.")
    }

    suspend fun getIdentityKey(userId: String): IdentityKeyInfo {
        return cryptoManager.getOrCreateIdentityKey(userId)
    }

    suspend fun ensureUserProvisioned(): Result<IdentityKeyInfo> {
        val currentUser = auth.currentUser
            ?: return Result.failure(IllegalStateException("Pengguna belum masuk."))
        val uid = currentUser.uid
        val publicPath = "users_public/$uid"
        val privatePath = "users_private/$uid"

        return try {
            val identity = cryptoManager.getOrCreateIdentityKey(uid)
            val displayName = (currentUser.displayName?.takeIf { it.isNotBlank() }
                ?: currentUser.email?.substringBefore("@")
                ?: "Pengguna SandiChat").take(60)

            val publicDocRef = db.collection("users_public").document(uid)
            val existingPublic = publicDocRef.get().await()
            if (!existingPublic.exists()) {
                val payload = mapOf(
                    "userId" to uid,
                    "displayName" to displayName,
                    "bio" to "Tersedia • Enkripsi ujung-ke-ujung",
                    "publicKeyBase64" to identity.publicKeyBase64,
                    "keyFingerprint" to identity.fingerprint,
                    "online" to true,
                    "discoverable" to true,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                publicDocRef.set(payload).await()
            } else {
                publicDocRef.update(
                    mapOf(
                        "publicKeyBase64" to identity.publicKeyBase64,
                        "keyFingerprint" to identity.fingerprint,
                        "online" to true,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }

            val privateDocRef = db.collection("users_private").document(uid)
            val existingPrivate = privateDocRef.get().await()
            if (!existingPrivate.exists()) {
                val privatePayload = mapOf(
                    "userId" to uid,
                    "email" to (currentUser.email?.take(120)),
                    "verifiedPeerIds" to emptyList<String>(),
                    "readReceiptsEnabled" to true,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                ).filterValues { it != null }
                privateDocRef.set(privatePayload).await()
            }

            // Ensure self-chat ("Catatan Tersandi") exists for immediate E2EE testing
            val selfChatId = buildChatId(uid, uid)
            val selfChatRef = db.collection("chats").document(selfChatId)
            if (!selfChatRef.get().await().exists()) {
                selfChatRef.set(
                    mapOf(
                        "memberUids" to listOf(uid),
                        "createdBy" to uid,
                        "lastMessageType" to "NONE",
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }

            Result.success(identity)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, "$publicPath | $privatePath")
            Result.failure(e)
        }
    }

    fun observeDiscoverableUsers(): Flow<List<PublicUser>> = flow {
        val uid = requireUserId()
        val path = "users_public"
        emitAll(
            db.collection("users_public")
                .whereEqualTo("discoverable", true)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        PublicUser::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedBy { it.displayName.lowercase() }
                }
                .catch { error ->
                    handleFlowError(error, OperationType.LIST, path, uid)
                    throw error
                }
        )
    }

    fun observePrivateUser(userId: String): Flow<PrivateUser?> = flow {
        val uid = requireUserId()
        val path = "users_private/$userId"
        emitAll(
            db.collection("users_private").document(userId)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObject(
                        PrivateUser::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    handleFlowError(error, OperationType.GET, path, uid)
                    throw error
                }
        )
    }

    fun observeChats(userId: String): Flow<List<ChatThread>> = flow {
        val uid = requireUserId()
        val path = "chats"
        emitAll(
            db.collection("chats")
                .whereArrayContains("memberUids", userId)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        ChatThread::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    handleFlowError(error, OperationType.LIST, path, uid)
                    throw error
                }
        )
    }

    fun observeMessages(chatId: String, userId: String): Flow<List<EncryptedMessage>> = flow {
        val uid = requireUserId()
        val path = "chats/$chatId/messages"
        emitAll(
            db.collection("chats").document(chatId).collection("messages")
                .whereArrayContains("memberUids", userId)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        EncryptedMessage::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedBy { it.createdAt?.toDate()?.time ?: Long.MAX_VALUE }
                }
                .catch { error ->
                    handleFlowError(error, OperationType.LIST, path, uid)
                    throw error
                }
        )
    }

    fun observeCalls(userId: String): Flow<List<VoiceCall>> = flow {
        val uid = requireUserId()
        val path = "calls"
        emitAll(
            db.collection("calls")
                .whereArrayContains("memberUids", userId)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        VoiceCall::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedByDescending { it.createdAt?.toDate()?.time ?: 0L }
                }
                .catch { error ->
                    handleFlowError(error, OperationType.LIST, path, uid)
                    throw error
                }
        )
    }

    fun observeCall(callId: String): Flow<VoiceCall?> = flow {
        val uid = requireUserId()
        val path = "calls/$callId"
        emitAll(
            db.collection("calls").document(callId)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObject(
                        VoiceCall::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    handleFlowError(error, OperationType.GET, path, uid)
                    throw error
                }
        )
    }

    fun observeCallAudioFrames(callId: String, userId: String): Flow<List<CallAudioFrame>> = flow {
        val uid = requireUserId()
        val path = "calls/$callId/audioFrames"
        emitAll(
            db.collection("calls").document(callId).collection("audioFrames")
                .whereArrayContains("memberUids", userId)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        CallAudioFrame::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedBy { it.sequence }
                }
                .catch { error ->
                    handleFlowError(error, OperationType.LIST, path, uid)
                    throw error
                }
        )
    }

    suspend fun getOrCreateChat(peerId: String): Result<String> {
        var path = "chats"
        return try {
            val uid = requireUserId()
            require(peerId.isNotBlank()) { "Peer ID tidak boleh kosong" }
            val chatId = buildChatId(uid, peerId)
            path = "chats/$chatId"
            val docRef = db.collection("chats").document(chatId)
            val existing = docRef.get().await()
            if (!existing.exists()) {
                val members = if (uid == peerId) listOf(uid) else listOf(uid, peerId).sorted()
                docRef.set(
                    mapOf(
                        "memberUids" to members,
                        "createdBy" to uid,
                        "lastMessageType" to "NONE",
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }
            Result.success(chatId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun sendEncryptedTextMessage(
        chatId: String,
        peer: PublicUser,
        plaintext: String
    ): Result<Unit> {
        val trimmed = plaintext.trim()
        if (trimmed.isEmpty()) return Result.failure(IllegalArgumentException("Pesan kosong"))
        return sendEncryptedPayload(
            chatId = chatId,
            peer = peer,
            plainBytes = trimmed.toByteArray(Charsets.UTF_8),
            previewPlaintext = trimmed.take(120),
            messageType = MessageType.TEXT,
            durationSec = 0
        )
    }

    suspend fun sendEncryptedVoiceMessage(
        chatId: String,
        peer: PublicUser,
        audioBytes: ByteArray,
        durationSec: Int
    ): Result<Unit> {
        if (audioBytes.isEmpty()) return Result.failure(IllegalArgumentException("Rekaman suara kosong"))
        val safeDuration = durationSec.coerceIn(1, 300)
        return sendEncryptedPayload(
            chatId = chatId,
            peer = peer,
            plainBytes = audioBytes,
            previewPlaintext = "Pesan suara (${safeDuration}d)",
            messageType = MessageType.VOICE,
            durationSec = safeDuration
        )
    }

    private suspend fun sendEncryptedPayload(
        chatId: String,
        peer: PublicUser,
        plainBytes: ByteArray,
        previewPlaintext: String,
        messageType: MessageType,
        durationSec: Int
    ): Result<Unit> {
        var path = "chats/$chatId/messages"
        return try {
            val uid = requireUserId()
            val identity = cryptoManager.getOrCreateIdentityKey(uid)
            val aesKey = cryptoManager.deriveAesKey(
                myPrivateKey = identity.keyPair.private,
                peerPublicKeyBase64 = peer.publicKeyBase64,
                contextInfo = "CHAT_$chatId"
            )
            val encrypted = cryptoManager.encryptBytes(plainBytes, aesKey)
            val previewEncrypted = cryptoManager.encryptText(previewPlaintext, aesKey)

            val members = if (uid == peer.userId) listOf(uid) else listOf(uid, peer.userId).sorted()
            val msgId = UUID.randomUUID().toString().replace("-", "")
            path = "chats/$chatId/messages/$msgId"

            val chatRef = db.collection("chats").document(chatId)
            val msgRef = chatRef.collection("messages").document(msgId)

            val msgPayload = mapOf(
                "chatId" to chatId,
                "senderId" to uid,
                "memberUids" to members,
                "messageType" to messageType.name,
                "ciphertext" to encrypted.ciphertextBase64,
                "iv" to encrypted.ivBase64,
                "senderKeyFingerprint" to identity.fingerprint,
                "durationSec" to if (messageType == MessageType.VOICE) durationSec else null,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            ).filterValues { it != null }

            msgRef.set(msgPayload).await()

            chatRef.update(
                mapOf(
                    "lastMessageCiphertext" to previewEncrypted.ciphertextBase64.take(4096),
                    "lastMessageIv" to previewEncrypted.ivBase64,
                    "lastMessageSenderId" to uid,
                    "lastMessageType" to messageType.name,
                    "lastMessageAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()

            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun togglePeerVerification(peerId: String, currentlyVerified: Boolean): Result<Unit> {
        var path = "users_private"
        return try {
            val uid = requireUserId()
            path = "users_private/$uid"
            val docRef = db.collection("users_private").document(uid)
            val current = docRef.get().await()
                .toObject(PrivateUser::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            val updatedList = (current?.verifiedPeerIds ?: emptyList()).toMutableSet()
            if (currentlyVerified) {
                updatedList.remove(peerId)
            } else {
                updatedList.add(peerId)
            }
            docRef.update(
                mapOf(
                    "verifiedPeerIds" to updatedList.toList().take(200),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateProfile(displayName: String, bio: String): Result<Unit> {
        var path = "users_public"
        return try {
            val uid = requireUserId()
            val cleanName = displayName.trim().take(60)
            require(cleanName.isNotEmpty()) { "Nama tampilan tidak boleh kosong" }
            val cleanBio = bio.trim().take(160)
            path = "users_public/$uid"
            db.collection("users_public").document(uid).update(
                mapOf(
                    "displayName" to cleanName,
                    "bio" to cleanBio,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun setOnlineStatus(online: Boolean) {
        val uid = auth.currentUser?.uid ?: return
        runCatching {
            db.collection("users_public").document(uid).update(
                mapOf(
                    "online" to online,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
        }
    }

    suspend fun startVoiceCall(callerName: String, peer: PublicUser): Result<String> {
        var path = "calls"
        return try {
            val uid = requireUserId()
            val callId = "call_" + UUID.randomUUID().toString().replace("-", "").take(20)
            path = "calls/$callId"
            val identity = cryptoManager.getOrCreateIdentityKey(uid)
            val sasCode = cryptoManager.computeCallSasCode(
                myPrivateKey = identity.keyPair.private,
                peerPublicKeyBase64 = peer.publicKeyBase64,
                callId = callId
            )
            val members = if (uid == peer.userId) listOf(uid) else listOf(uid, peer.userId).sorted()

            val callPayload = mapOf(
                "callerId" to uid,
                "calleeId" to peer.userId,
                "memberUids" to members,
                "callerName" to callerName.trim().ifEmpty { "Pengguna" }.take(60),
                "calleeName" to peer.displayName.trim().ifEmpty { "Kontak" }.take(60),
                "status" to CallStatus.RINGING.raw,
                "sasCode" to sasCode,
                "callerMuted" to false,
                "calleeMuted" to false,
                "durationSeconds" to 0,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            db.collection("calls").document(callId).set(callPayload).await()
            Result.success(callId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun answerCall(callId: String): Result<Unit> = updateCallStatus(callId, CallStatus.ACTIVE)

    suspend fun declineCall(callId: String): Result<Unit> = updateCallStatus(callId, CallStatus.DECLINED)

    suspend fun endCall(callId: String, currentStatus: CallStatus, durationSeconds: Int): Result<Unit> {
        val path = "calls/$callId"
        return try {
            requireUserId()
            if (currentStatus.isTerminal) return Result.success(Unit)
            val nextStatus = if (currentStatus == CallStatus.RINGING) CallStatus.MISSED else CallStatus.ENDED
            db.collection("calls").document(callId).update(
                mapOf(
                    "status" to nextStatus.raw,
                    "durationSeconds" to durationSeconds.coerceIn(0, 86400),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun toggleCallMute(callId: String, isCaller: Boolean, muted: Boolean): Result<Unit> {
        val path = "calls/$callId"
        return try {
            requireUserId()
            val field = if (isCaller) "callerMuted" else "calleeMuted"
            db.collection("calls").document(callId).update(
                mapOf(
                    field to muted,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    private suspend fun updateCallStatus(callId: String, status: CallStatus): Result<Unit> {
        val path = "calls/$callId"
        return try {
            requireUserId()
            db.collection("calls").document(callId).update(
                mapOf(
                    "status" to status.raw,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun sendEncryptedCallAudioFrame(
        callId: String,
        peerPublicKeyBase64: String,
        memberUids: List<String>,
        sequence: Long,
        pcmBytes: ByteArray
    ): Result<Unit> {
        val frameId = "f_${sequence}_${UUID.randomUUID().toString().take(8)}"
        val path = "calls/$callId/audioFrames/$frameId"
        return try {
            val uid = requireUserId()
            val identity = cryptoManager.getOrCreateIdentityKey(uid)
            val aesKey = cryptoManager.deriveAesKey(
                myPrivateKey = identity.keyPair.private,
                peerPublicKeyBase64 = peerPublicKeyBase64,
                contextInfo = "CALL_AUDIO_$callId"
            )
            val encrypted = cryptoManager.encryptBytes(pcmBytes, aesKey)
            if (encrypted.ciphertextBase64.length > 65536) {
                return Result.failure(IllegalArgumentException("Frame audio terlalu besar"))
            }
            db.collection("calls").document(callId)
                .collection("audioFrames").document(frameId)
                .set(
                    mapOf(
                        "callId" to callId,
                        "senderId" to uid,
                        "memberUids" to memberUids,
                        "sequence" to sequence.coerceIn(0L, 1_000_000L),
                        "ciphertext" to encrypted.ciphertextBase64,
                        "iv" to encrypted.ivBase64,
                        "createdAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun decryptMessageText(
        userId: String,
        chatId: String,
        peerPublicKeyBase64: String,
        ciphertext: String,
        iv: String
    ): String? {
        return runCatching {
            val identity = cryptoManager.getOrCreateIdentityKey(userId)
            val aesKey = cryptoManager.deriveAesKey(
                myPrivateKey = identity.keyPair.private,
                peerPublicKeyBase64 = peerPublicKeyBase64,
                contextInfo = "CHAT_$chatId"
            )
            cryptoManager.decryptText(ciphertext, iv, aesKey)
        }.getOrNull()
    }

    suspend fun decryptMessageBytes(
        userId: String,
        chatId: String,
        peerPublicKeyBase64: String,
        ciphertext: String,
        iv: String
    ): ByteArray? {
        return runCatching {
            val identity = cryptoManager.getOrCreateIdentityKey(userId)
            val aesKey = cryptoManager.deriveAesKey(
                myPrivateKey = identity.keyPair.private,
                peerPublicKeyBase64 = peerPublicKeyBase64,
                contextInfo = "CHAT_$chatId"
            )
            cryptoManager.decryptBytes(ciphertext, iv, aesKey)
        }.getOrNull()
    }

    suspend fun decryptCallAudioFrame(
        userId: String,
        callId: String,
        peerPublicKeyBase64: String,
        ciphertext: String,
        iv: String
    ): ByteArray? {
        return runCatching {
            val identity = cryptoManager.getOrCreateIdentityKey(userId)
            val aesKey = cryptoManager.deriveAesKey(
                myPrivateKey = identity.keyPair.private,
                peerPublicKeyBase64 = peerPublicKeyBase64,
                contextInfo = "CALL_AUDIO_$callId"
            )
            cryptoManager.decryptBytes(ciphertext, iv, aesKey)
        }.getOrNull()
    }

    fun computeSafetyNumber(myPubBase64: String, peerPubBase64: String): String {
        return cryptoManager.computeSafetyNumber(myPubBase64, peerPubBase64)
    }

    private fun handleFlowError(
        error: Throwable,
        operationType: OperationType,
        path: String,
        uid: String
    ) {
        val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) throw error
        val exceptionToLog = firestoreError ?: (error as? Exception)
        if (exceptionToLog != null && auth.currentUser?.uid == uid) {
            handleFirestoreError(exceptionToLog, operationType, path)
        }
    }

    companion object {
        fun buildChatId(uidA: String, uidB: String): String {
            return if (uidA == uidB) {
                "${uidA}_self"
            } else {
                listOf(uidA, uidB).sorted().joinToString("_")
            }
        }
    }
}
