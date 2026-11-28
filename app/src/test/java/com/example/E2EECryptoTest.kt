package com.example

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class E2EECryptoTest {

    @Test
    fun ecdhAndAesGcm_roundTripAndSymmetry() {
        val random = SecureRandom()
        val kpg = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"), random)
        }
        val alicePair = kpg.generateKeyPair()
        val bobPair = kpg.generateKeyPair()

        fun deriveKey(priv: java.security.PrivateKey, pub: java.security.PublicKey): SecretKeySpec {
            val ka = KeyAgreement.getInstance("ECDH")
            ka.init(priv)
            ka.doPhase(pub, true)
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update("SandiChat-E2EE-v1|CHAT_test|".toByteArray(StandardCharsets.UTF_8))
            digest.update(ka.generateSecret())
            return SecretKeySpec(digest.digest(), "AES")
        }

        val aliceAes = deriveKey(alicePair.private, bobPair.public)
        val bobAes = deriveKey(bobPair.private, alicePair.public)
        assertArrayEquals(aliceAes.encoded, bobAes.encoded)

        val iv = ByteArray(12).also { random.nextBytes(it) }
        val plaintext = "Halo Bob! Pesan ini terenkripsi ujung-ke-ujung."
        val encCipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, aliceAes, GCMParameterSpec(128, iv))
        }
        val ciphertext = encCipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
        assertNotEquals(plaintext, String(ciphertext, StandardCharsets.UTF_8))

        val decCipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, bobAes, GCMParameterSpec(128, iv))
        }
        val decrypted = String(decCipher.doFinal(ciphertext), StandardCharsets.UTF_8)
        assertEquals(plaintext, decrypted)
    }
}
