package com.example.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

private val Context.e2eeDataStore by preferencesDataStore(name = "sandichat_e2ee_keys")

data class EncryptedPayload(
    val ciphertextBase64: String,
    val ivBase64: String
)

data class IdentityKeyInfo(
    val keyPair: KeyPair,
    val publicKeyBase64: String,
    val fingerprint: String
)

class E2EECryptoManager(private val context: Context) {

    private val random = SecureRandom()

    suspend fun getOrCreateIdentityKey(userId: String): IdentityKeyInfo {
        val pubPref = stringPreferencesKey("pub_$userId")
        val privPref = stringPreferencesKey("priv_$userId")
        val prefs = context.e2eeDataStore.data.first()
        val existingPub = prefs[pubPref]
        val existingPriv = prefs[privPref]

        if (!existingPub.isNullOrBlank() && !existingPriv.isNullOrBlank()) {
            val loaded = runCatching {
                val pubBytes = Base64.decode(existingPub, Base64.NO_WRAP)
                val privBytes = unwrapPrivateKeyBytes(userId, existingPriv)
                val kf = KeyFactory.getInstance("EC")
                val pubKey = kf.generatePublic(X509EncodedKeySpec(pubBytes))
                val privKey = kf.generatePrivate(PKCS8EncodedKeySpec(privBytes))
                KeyPair(pubKey, privKey)
            }.getOrNull()
            if (loaded != null) {
                return IdentityKeyInfo(
                    keyPair = loaded,
                    publicKeyBase64 = existingPub,
                    fingerprint = computeFingerprint(loaded.public.encoded)
                )
            }
        }

        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"), random)
        val newPair = kpg.generateKeyPair()
        val pubBase64 = Base64.encodeToString(newPair.public.encoded, Base64.NO_WRAP)
        val wrappedPriv = wrapPrivateKeyBytes(userId, newPair.private.encoded)

        context.e2eeDataStore.edit { mutablePrefs ->
            mutablePrefs[pubPref] = pubBase64
            mutablePrefs[privPref] = wrappedPriv
        }

        return IdentityKeyInfo(
            keyPair = newPair,
            publicKeyBase64 = pubBase64,
            fingerprint = computeFingerprint(newPair.public.encoded)
        )
    }

    fun deriveAesKey(
        myPrivateKey: PrivateKey,
        peerPublicKeyBase64: String,
        contextInfo: String
    ): SecretKey {
        val peerPubBytes = Base64.decode(peerPublicKeyBase64, Base64.NO_WRAP)
        val peerPubKey: PublicKey = KeyFactory.getInstance("EC")
            .generatePublic(X509EncodedKeySpec(peerPubBytes))
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(myPrivateKey)
        ka.doPhase(peerPubKey, true)
        val sharedSecret = ka.generateSecret()

        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("SandiChat-E2EE-v1|$contextInfo|".toByteArray(StandardCharsets.UTF_8))
        digest.update(sharedSecret)
        val derivedKeyBytes = digest.digest()
        return SecretKeySpec(derivedKeyBytes, "AES")
    }

    fun encryptText(plaintext: String, aesKey: SecretKey): EncryptedPayload {
        return encryptBytes(plaintext.toByteArray(StandardCharsets.UTF_8), aesKey)
    }

    fun decryptText(ciphertextBase64: String, ivBase64: String, aesKey: SecretKey): String {
        val plainBytes = decryptBytes(ciphertextBase64, ivBase64, aesKey)
        return String(plainBytes, StandardCharsets.UTF_8)
    }

    fun encryptBytes(plainBytes: ByteArray, aesKey: SecretKey): EncryptedPayload {
        val iv = ByteArray(12)
        random.nextBytes(iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, aesKey, GCMParameterSpec(128, iv))
        val encrypted = cipher.doFinal(plainBytes)
        return EncryptedPayload(
            ciphertextBase64 = Base64.encodeToString(encrypted, Base64.NO_WRAP),
            ivBase64 = Base64.encodeToString(iv, Base64.NO_WRAP)
        )
    }

    fun decryptBytes(ciphertextBase64: String, ivBase64: String, aesKey: SecretKey): ByteArray {
        val cipherBytes = Base64.decode(ciphertextBase64, Base64.NO_WRAP)
        val iv = Base64.decode(ivBase64, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, aesKey, GCMParameterSpec(128, iv))
        return cipher.doFinal(cipherBytes)
    }

    fun computeFingerprint(publicKeyEncoded: ByteArray): String {
        val hash = MessageDigest.getInstance("SHA-256").digest(publicKeyEncoded)
        return hash.take(16).joinToString("") { "%02X".format(it) }
            .chunked(4)
            .joinToString(" ")
    }

    fun computeSafetyNumber(myPublicKeyBase64: String, peerPublicKeyBase64: String): String {
        val sorted = listOf(myPublicKeyBase64, peerPublicKeyBase64).sorted()
        val digest = MessageDigest.getInstance("SHA-256")
        var current = (sorted[0] + "|" + sorted[1]).toByteArray(StandardCharsets.UTF_8)
        repeat(64) {
            digest.reset()
            current = digest.digest(current)
        }
        val digits = buildString {
            for (i in 0 until 30) {
                val b = current[i % current.size].toInt() and 0xFF
                append((b % 100).toString().padStart(2, '0'))
            }
        }.take(60)
        return digits.chunked(5).chunked(4).joinToString("\n") { row -> row.joinToString("  ") }
    }

    fun computeCallSasCode(
        myPrivateKey: PrivateKey,
        peerPublicKeyBase64: String,
        callId: String
    ): String {
        val keyBytes = deriveAesKey(myPrivateKey, peerPublicKeyBase64, "CALL_SAS_$callId").encoded
        val words = listOf(
            "KILA", "EMBU", "SURA", "ZAMR", "BINT", "CAKR", "NADIR", "JADE",
            "PIJR", "LENT", "ORBI", "VERA", "TALA", "MUTI", "KANC", "SAND"
        )
        val w1 = words[(keyBytes[0].toInt() and 0xFF) % words.size]
        val w2 = words[(keyBytes[1].toInt() and 0xFF) % words.size]
        val num = (((keyBytes[2].toInt() and 0xFF) shl 8) or (keyBytes[3].toInt() and 0xFF)) % 9000 + 1000
        return "$w1-$w2-$num"
    }

    private fun wrapPrivateKeyBytes(userId: String, rawBytes: ByteArray): String {
        return runCatching {
            val masterKey = getOrCreateKeystoreAesKey("SandiChatWrap_$userId")
            val iv = ByteArray(12)
            random.nextBytes(iv)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, masterKey, GCMParameterSpec(128, iv))
            val sealed = cipher.doFinal(rawBytes)
            "KS1:" + Base64.encodeToString(iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(sealed, Base64.NO_WRAP)
        }.getOrElse {
            "RAW:" + Base64.encodeToString(rawBytes, Base64.NO_WRAP)
        }
    }

    private fun unwrapPrivateKeyBytes(userId: String, stored: String): ByteArray {
        return when {
            stored.startsWith("KS1:") -> {
                val parts = stored.split(":")
                val iv = Base64.decode(parts[1], Base64.NO_WRAP)
                val sealed = Base64.decode(parts[2], Base64.NO_WRAP)
                val masterKey = getOrCreateKeystoreAesKey("SandiChatWrap_$userId")
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(128, iv))
                cipher.doFinal(sealed)
            }
            stored.startsWith("RAW:") -> Base64.decode(stored.removePrefix("RAW:"), Base64.NO_WRAP)
            else -> Base64.decode(stored, Base64.NO_WRAP)
        }
    }

    private fun getOrCreateKeystoreAesKey(alias: String): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = keyStore.getEntry(alias, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        keyGen.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(false)
                .setKeySize(256)
                .build()
        )
        return keyGen.generateKey()
    }
}
