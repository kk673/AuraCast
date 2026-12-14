package com.auradevices.wire

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class MirrorPairStore(context: Context) {
    private val preferences = context.getSharedPreferences("mirror-pairings-v1", Context.MODE_PRIVATE)

    data class Receiver(val identity: String, val name: String, val senderId: String, val secret: ByteArray)

    fun receivers(): List<Receiver> = preferences.all.keys
        .filter { it.startsWith(RECEIVER_PREFIX) }
        .mapNotNull { receiver(it.removePrefix(RECEIVER_PREFIX)) }

    fun receiver(identity: String): Receiver? {
        if (identity.length != 64) return null
        val key = RECEIVER_PREFIX + identity
        val value = preferences.getString(key, null) ?: return null
        return runCatching {
            val parts = value.split('|', limit = 3)
            val secret = open(key, decode(parts[2]))
            Receiver(identity, String(decode(parts[0]), Charsets.UTF_8), parts[1], secret)
        }.getOrNull()
    }

    fun saveReceiver(receiver: Receiver) {
        val key = RECEIVER_PREFIX + receiver.identity
        val name = encode(receiver.name.toByteArray(Charsets.UTF_8))
        check(preferences.edit().putString(key, "$name|${receiver.senderId}|${encode(seal(key, receiver.secret))}").commit()) {
            "등록된 AURA를 저장할 수 없습니다."
        }
    }

    fun forgetReceiver(identity: String) {
        preferences.edit().remove(RECEIVER_PREFIX + identity).apply()
    }

    internal fun authorizeSender(id: String, secret: ByteArray) {
        check(preferences.edit().putString(SENDER_PREFIX + id, encode(digest(secret))).commit()) {
            "송신 기기 등록을 저장할 수 없습니다."
        }
    }

    internal fun authenticatesSender(id: String, secret: ByteArray): Boolean {
        val expected = preferences.getString(SENDER_PREFIX + id, null) ?: return false
        return MessageDigest.isEqual(decode(expected), digest(secret))
    }

    private fun seal(record: String, value: ByteArray): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, encryptionKey())
            updateAAD(record.toByteArray(Charsets.UTF_8))
            iv + doFinal(value)
        }

    private fun open(record: String, value: ByteArray): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").run {
            require(value.size > IV_LENGTH)
            init(Cipher.DECRYPT_MODE, encryptionKey(), GCMParameterSpec(128, value.copyOf(IV_LENGTH)))
            updateAAD(record.toByteArray(Charsets.UTF_8))
            doFinal(value, IV_LENGTH, value.size - IV_LENGTH)
        }

    private fun encryptionKey(): SecretKey = synchronized(MirrorPairStore::class.java) {
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keys.getKey(KEY_ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore",
        ).run {
            init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
            generateKey()
        }
    }

    private fun digest(value: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(value)
    private fun encode(value: ByteArray): String = Base64.encodeToString(value, Base64.NO_WRAP)
    private fun decode(value: String): ByteArray = Base64.decode(value, Base64.NO_WRAP)

    private companion object {
        const val RECEIVER_PREFIX = "receiver:"
        const val SENDER_PREFIX = "sender:"
        const val KEY_ALIAS = "aura-mirror-pairings-aes"
        const val IV_LENGTH = 12
    }
}
