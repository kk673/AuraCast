package com.auradevices.wire

import java.io.DataInputStream
import java.io.DataOutputStream
import java.math.BigInteger
import org.bouncycastle.crypto.agreement.jpake.JPAKEParticipant
import org.bouncycastle.crypto.agreement.jpake.JPAKERound1Payload
import org.bouncycastle.crypto.agreement.jpake.JPAKERound2Payload
import org.bouncycastle.crypto.agreement.jpake.JPAKERound3Payload

internal object PairingPake {
    // JPAKEParticipant defaults to the NIST 3072-bit group and SHA-256.
    private const val GROUP_BYTES = 385
    private const val TAG_BYTES = 33

    fun confirm(
        input: DataInputStream,
        output: DataOutputStream,
        code: String,
        certificateFingerprint: String,
        receiver: Boolean,
    ) {
        // J-PAKE authenticates the participant IDs. The sender builds these from the
        // certificate observed by its TLS socket, and the receiver from its own key.
        val aura = "AuraCast receiver " + certificateFingerprint
        val phone = "AuraCast sender " + certificateFingerprint
        val local = if (receiver) aura else phone
        val peer = if (receiver) phone else aura
        val secret = code.toCharArray()
        val exchange = try {
            JPAKEParticipant(local, secret)
        } finally {
            secret.fill('\u0000')
        }

        val first = exchange.createRound1PayloadToSend()
        output.writeNumber(first.gx1)
        output.writeNumber(first.gx2)
        first.knowledgeProofForX1.forEach { output.writeNumber(it) }
        first.knowledgeProofForX2.forEach { output.writeNumber(it) }
        output.flush()
        exchange.validateRound1PayloadReceived(JPAKERound1Payload(peer, input.readNumber(), input.readNumber(),
            input.readProof(), input.readProof()))

        val second = exchange.createRound2PayloadToSend()
        output.writeNumber(second.a)
        second.knowledgeProofForX2s.forEach { output.writeNumber(it) }
        output.flush()
        exchange.validateRound2PayloadReceived(JPAKERound2Payload(peer, input.readNumber(), input.readProof()))

        val key = exchange.calculateKeyingMaterial()
        val third = exchange.createRound3PayloadToSend(key)
        if (receiver) {
            exchange.validateRound3PayloadReceived(JPAKERound3Payload(peer, input.readNumber(TAG_BYTES)), key)
        }
        output.writeNumber(third.macTag)
        output.flush()
        if (!receiver) {
            exchange.validateRound3PayloadReceived(JPAKERound3Payload(peer, input.readNumber(TAG_BYTES)), key)
        }
    }

    private fun DataOutputStream.writeNumber(number: BigInteger) {
        val bytes = number.toByteArray()
        writeShort(bytes.size)
        write(bytes)
    }

    private fun DataInputStream.readNumber(maxBytes: Int = GROUP_BYTES): BigInteger {
        val size = readUnsignedShort()
        require(size in 1..maxBytes) { "등록 메시지 길이가 올바르지 않습니다." }
        return BigInteger(ByteArray(size).also(::readFully))
    }

    private fun DataInputStream.readProof() = arrayOf(readNumber(), readNumber())
}
