package com.auradevices.wire

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.UUID
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

object MirrorTls {
    private const val KEY_ALIAS = "aura-material-ecdsa"
    private const val PIN_LENGTH = 16
    private const val TOKEN_LENGTH = 8
    private const val REGISTERED_VERSION = 3
    private const val AUDIO_VERSION = 4
    private const val QUALITY_VERSION = 5
    private const val SOURCE_NAME_VERSION = 6
    private const val NAVIGATION_VERSION = 7
    private const val PCM_AUDIO_VERSION = 8
    private const val QUALITY_70_VERSION = 9
    private const val DIRECT_TEXT_VERSION = 10
    private const val SCREEN_DIMMING_VERSION = 11
    private const val SHORT_ENROLL_VERSION = 12
    private const val ENROLL = 1
    private const val CHECK = 2
    private const val SHARE = 3
    private const val SECRET_LENGTH = 32
    const val TIMEOUT_MS = 10000
    const val SHORT_PAIRING_LIFETIME_MS = ShortPairing.LIFETIME_MS

    data class Session(
        val senderId: String?, val streaming: Boolean, val audio: Boolean = false, val quality: Boolean = false,
        val senderName: String? = null,
        val navigation: Boolean = false,
        val pcmAudio: Boolean = false,
        val supports70Percent: Boolean = false,
        val directText: Boolean = false,
        val screenDimming: Boolean = false,
    )
    class LegacyReceiver : EOFException("Receiver closed the streaming negotiation")

    class Host internal constructor(val socket: SSLServerSocket, val identity: String, private val token: String) {
        val code: String get() = (identity.take(PIN_LENGTH) + token).chunked(4).joinToString("-")
        private val shortPairing = ShortPairing()

        fun openShortPairing() = shortPairing.open()
        fun shortCode() = shortPairing.currentCode()
        fun closeShortPairing() = shortPairing.close()

        fun acceptHello(input: DataInputStream, output: DataOutputStream, pairings: MirrorPairStore): Session {
            require(input.readInt() == VideoWire.MAGIC) { "지원하는 송신 앱이 아닙니다." }
            return when (input.readUnsignedByte()) {
                VideoWire.VERSION -> {
                    checkCode(input, output)
                    Session(null, streaming = true)
                }
                REGISTERED_VERSION -> acceptRegistered(input, output, pairings)
                AUDIO_VERSION -> acceptRegistered(input, output, pairings, audio = true)
                QUALITY_VERSION -> acceptRegistered(input, output, pairings, audio = true, quality = true)
                SOURCE_NAME_VERSION -> acceptRegistered(input, output, pairings, audio = true, quality = true, named = true)
                NAVIGATION_VERSION -> acceptRegistered(input, output, pairings, audio = true, quality = true,
                    named = true, navigation = true)
                PCM_AUDIO_VERSION -> acceptRegistered(input, output, pairings, audio = true, quality = true,
                    named = true, navigation = true, pcmAudio = true)
                QUALITY_70_VERSION -> acceptRegistered(input, output, pairings, audio = true, quality = true,
                    named = true, navigation = true, pcmAudio = true, supports70Percent = true)
                DIRECT_TEXT_VERSION -> acceptRegistered(input, output, pairings, audio = true, quality = true,
                    named = true, navigation = true, pcmAudio = true, supports70Percent = true, directText = true)
                SCREEN_DIMMING_VERSION -> acceptRegistered(input, output, pairings, audio = true, quality = true,
                    named = true, navigation = true, pcmAudio = true, supports70Percent = true, screenDimming = true)
                SHORT_ENROLL_VERSION -> acceptShortEnrollment(input, output, pairings)
                else -> throw IllegalArgumentException("송신 앱과 수신 앱의 버전이 다릅니다.")
            }
        }

        private fun checkCode(input: DataInputStream, output: DataOutputStream) {
            val supplied = ByteArray(TOKEN_LENGTH)
            input.readFully(supplied)
            val accepted = MessageDigest.isEqual(supplied, token.toByteArray(Charsets.US_ASCII))
            output.writeBoolean(accepted)
            output.flush()
            require(accepted) { "연결 코드가 다릅니다." }
        }

        private fun acceptShortEnrollment(
            input: DataInputStream,
            output: DataOutputStream,
            pairings: MirrorPairStore,
        ): Session {
            val attempt = shortPairing.begin()
            output.writeBoolean(attempt != null)
            output.flush()
            requireNotNull(attempt) { "AURA에서 새 연결 코드를 여세요." }
            PairingPake.confirm(input, output, attempt.code, identity, receiver = true)
            val accepted = shortPairing.complete(attempt)
            output.writeBoolean(accepted)
            output.flush()
            require(accepted) { "연결 코드가 만료됐습니다." }
            return saveEnrollment(output, pairings)
        }

        private fun saveEnrollment(output: DataOutputStream, pairings: MirrorPairStore): Session {
            val id = UUID.randomUUID().toString()
            val secret = ByteArray(SECRET_LENGTH).also(SecureRandom()::nextBytes)
            pairings.authorizeSender(id, secret)
            output.writeUTF(id)
            output.write(secret)
            output.flush()
            return Session(id, streaming = false)
        }

        private fun acceptRegistered(
            input: DataInputStream,
            output: DataOutputStream,
            pairings: MirrorPairStore,
            audio: Boolean = false,
            quality: Boolean = false,
            named: Boolean = false,
            navigation: Boolean = false,
            pcmAudio: Boolean = false,
            supports70Percent: Boolean = false,
            directText: Boolean = false,
            screenDimming: Boolean = false,
        ): Session {
            val request = input.readUnsignedByte()
            if (audio) require(request == SHARE)
            if (request == ENROLL) {
                checkCode(input, output)
                return saveEnrollment(output, pairings)
            }
            require(request == CHECK || request == SHARE) { "지원하지 않는 연결 요청입니다." }
            val id = input.readUTF()
            val secret = ByteArray(SECRET_LENGTH).also(input::readFully)
            val name = if (named) input.readUTF().trim().takeIf {
                it.isNotEmpty() && it.length <= 128 && it.none(Char::isISOControl)
            } else null
            val supportsDirectText = if (screenDimming) input.readBoolean() else directText
            val accepted = id.length == 36 && pairings.authenticatesSender(id, secret)
            output.writeBoolean(accepted)
            output.flush()
            require(accepted) { "저장한 연결을 다시 등록하세요." }
            return Session(id, streaming = request == SHARE, audio = audio, quality = quality,
                senderName = name, navigation = navigation, pcmAudio = pcmAudio, supports70Percent = supports70Percent,
                directText = supportsDirectText, screenDimming = screenDimming)
        }
    }

    fun host(address: Inet4Address): Host {
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!keys.containsAlias(KEY_ALIAS)) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
                initialize(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                    .build())
                generateKeyPair()
            }
        }
        val factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, null) }
        val context = SSLContext.getInstance("TLS").apply { init(factory.keyManagers, null, null) }
        val cert = keys.getCertificate(KEY_ALIAS) as X509Certificate
        val token = hex(ByteArray(TOKEN_LENGTH / 2).also(SecureRandom()::nextBytes))
        val socket = context.serverSocketFactory.createServerSocket() as SSLServerSocket
        try {
            socket.reuseAddress = true
            socket.enabledProtocols = arrayOf("TLSv1.2", "TLSv1.3")
            socket.bind(InetSocketAddress(address, VideoWire.PORT), 1)
            return Host(socket, fingerprint(cert), token)
        } catch (error: Exception) {
            socket.close()
            throw error
        }
    }

    fun registeredClient(receiver: MirrorPairStore.Receiver): SSLSocket = pinnedClient(receiver.identity)

    private fun pinnedClient(expectedPin: String): SSLSocket {
        val pin = expectedPin.toByteArray(Charsets.US_ASCII)
        return clientSocket { cert ->
            if (!MessageDigest.isEqual(pin, fingerprint(cert).take(pin.size).toByteArray(Charsets.US_ASCII))) {
                throw CertificateException("AURA 연결 코드가 다릅니다.")
            }
        }
    }

    private fun clientSocket(checkServer: (X509Certificate) -> Unit): SSLSocket {
        val verifier = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {
                throw CertificateException("Unexpected client certificate")
            }
            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
                val cert = chain.firstOrNull() ?: throw CertificateException("Missing AURA certificate")
                cert.checkValidity()
                checkServer(cert)
            }
        }
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(verifier), null) }
        return (context.socketFactory.createSocket() as SSLSocket).apply {
            enabledProtocols = arrayOf("TLSv1.2", "TLSv1.3")
        }
    }

    fun sendHello(code: String, input: DataInputStream, output: DataOutputStream) {
        output.writeInt(VideoWire.MAGIC)
        output.writeByte(VideoWire.VERSION)
        output.write(normalizeCode(code).takeLast(TOKEN_LENGTH).toByteArray(Charsets.US_ASCII))
        output.flush()
        require(input.readBoolean()) { "연결 코드가 다릅니다." }
    }

    fun enrollAt(endpoint: InetSocketAddress, code: String, name: String): MirrorPairStore.Receiver {
        val normalized = normalizeEnrollmentCode(code)
        val short = normalized.length == ShortPairing.CODE_LENGTH
        // Only short enrollment can open a provisional TLS socket. The peer certificate
        // is authenticated by J-PAKE before any registration information is accepted.
        val connection = if (short) clientSocket {} else pinnedClient(normalized.take(PIN_LENGTH))
        return connection.use { client ->
            client.soTimeout = TIMEOUT_MS
            client.connect(endpoint, TIMEOUT_MS)
            client.startHandshake()
            val identity = fingerprint(client.session.peerCertificates.first() as X509Certificate)
            val output = DataOutputStream(client.outputStream)
            val input = DataInputStream(client.inputStream)
            output.writeInt(VideoWire.MAGIC)
            if (short) {
                output.writeByte(SHORT_ENROLL_VERSION)
                output.flush()
                require(input.readBoolean()) { "AURA에서 새 연결 코드를 여세요." }
                PairingPake.confirm(input, output, normalized, identity, receiver = false)
                require(input.readBoolean()) { "연결 코드가 만료됐습니다." }
            } else {
                output.writeByte(REGISTERED_VERSION)
                output.writeByte(ENROLL)
                output.write(normalized.takeLast(TOKEN_LENGTH).toByteArray(Charsets.US_ASCII))
                output.flush()
                require(input.readBoolean()) { "연결 코드가 다릅니다." }
            }
            val senderId = input.readUTF()
            require(UUID.fromString(senderId).toString() == senderId)
            val secret = ByteArray(SECRET_LENGTH).also(input::readFully)
            MirrorPairStore.Receiver(identity, name, senderId, secret)
        }
    }

    fun sendRegisteredHello(
        receiver: MirrorPairStore.Receiver,
        input: DataInputStream,
        output: DataOutputStream,
        streaming: Boolean,
        audio: Boolean = false,
        quality: Boolean = false,
        senderName: String? = null,
        navigation: Boolean = false,
        pcmAudio: Boolean = false,
        supports70Percent: Boolean = false,
        directText: Boolean = false,
        screenDimming: Boolean = false,
    ) {
        require(!audio || streaming)
        require(!quality || audio)
        require((senderName == null && !navigation) || quality)
        require(!pcmAudio || navigation)
        require(!supports70Percent || pcmAudio)
        require(!directText || supports70Percent)
        require(!screenDimming || supports70Percent)
        output.writeInt(VideoWire.MAGIC)
        output.writeByte(when {
            screenDimming -> SCREEN_DIMMING_VERSION
            directText -> DIRECT_TEXT_VERSION
            supports70Percent -> QUALITY_70_VERSION
            pcmAudio -> PCM_AUDIO_VERSION
            navigation -> NAVIGATION_VERSION
            senderName != null -> SOURCE_NAME_VERSION
            quality -> QUALITY_VERSION
            audio -> AUDIO_VERSION
            else -> REGISTERED_VERSION
        })
        output.writeByte(if (streaming) SHARE else CHECK)
        output.writeUTF(receiver.senderId)
        output.write(receiver.secret)
        if (senderName != null || navigation) output.writeUTF(senderName.orEmpty())
        if (screenDimming) output.writeBoolean(directText)
        output.flush()
        val accepted = try { input.readBoolean() } catch (error: EOFException) {
            if (audio) throw LegacyReceiver()
            throw error
        } catch (error: SocketException) {
            if (audio) throw LegacyReceiver()
            throw error
        }
        require(accepted) { "저장한 연결을 다시 등록하세요." }
    }

    fun normalizeEnrollmentCode(code: String): String = cleanCode(code).also {
        require((it.length == ShortPairing.CODE_LENGTH || it.length == PIN_LENGTH + TOKEN_LENGTH) &&
            it.all { c -> c in '0'..'9' || c in 'A'..'F' }) {
            "AURA에 표시된 8자리 연결 코드를 입력하세요."
        }
    }

    private fun normalizeCode(code: String): String = cleanCode(code).also {
        require(it.length == PIN_LENGTH + TOKEN_LENGTH && it.all { c -> c in '0'..'9' || c in 'A'..'F' }) {
            "AURA 화면에 표시된 연결 코드 24자를 입력하세요."
        }
    }

    private fun cleanCode(code: String): String = code.filterNot { it == '-' || it.isWhitespace() }.uppercase()

    fun address(input: String): Inet4Address {
        val parts = input.trim().split('.')
        require(parts.size == 4) { "AURA 화면에 표시된 IPv4 주소를 입력하세요." }
        val bytes = parts.map { part ->
            require(part.length in 1..3 && part.all { it in '0'..'9' }) { "IPv4 주소가 올바르지 않습니다." }
            val number = part.toInt()
            require(number in 0..255) { "IPv4 주소가 올바르지 않습니다." }
            number.toByte()
        }.toByteArray()
        return InetAddress.getByAddress(bytes) as Inet4Address
    }

    private fun fingerprint(cert: X509Certificate) = hex(MessageDigest.getInstance("SHA-256").digest(cert.encoded))

    private fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (byte in bytes) {
            val value = byte.toInt() and 0xff
            append("0123456789ABCDEF"[value ushr 4])
            append("0123456789ABCDEF"[value and 15])
        }
    }
}
