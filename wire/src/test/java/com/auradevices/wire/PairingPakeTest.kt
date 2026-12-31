package com.auradevices.wire

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingPakeTest {
    @Test
    fun confirmsTheSameCodeAndCertificate() {
        val (sender, receiver) = confirmPair("1A2B3C4D", "1A2B3C4D", certificateA, certificateA)
        assertTrue(sender)
        assertTrue(receiver)
    }

    @Test
    fun rejectsAnIncorrectCode() {
        val (sender, receiver) = confirmPair("1A2B3C4D", "1A2B3C4E", certificateA, certificateA)
        assertFalse(sender)
        assertFalse(receiver)
    }

    @Test
    fun rejectsWhenTheSenderSeesADifferentCertificate() {
        val (sender, receiver) = confirmPair("1A2B3C4D", "1A2B3C4D", certificateA, certificateB)
        assertFalse(sender)
        assertFalse(receiver)
    }

    private fun confirmPair(
        senderCode: String,
        receiverCode: String,
        observedCertificate: String,
        ownCertificate: String,
    ): Pair<Boolean, Boolean> {
        val toSender = PipedInputStream(8192)
        val toReceiver = PipedInputStream(8192)
        val senderOutput = PipedOutputStream(toReceiver)
        val receiverOutput = PipedOutputStream(toSender)
        val workers = Executors.newFixedThreadPool(2)
        try {
            val sender = workers.submit(Callable {
                confirm(toSender, senderOutput, senderCode, observedCertificate, receiver = false)
            })
            val receiver = workers.submit(Callable {
                confirm(toReceiver, receiverOutput, receiverCode, ownCertificate, receiver = true)
            })
            return sender.get(10, TimeUnit.SECONDS) to receiver.get(10, TimeUnit.SECONDS)
        } finally {
            senderOutput.close()
            receiverOutput.close()
            toSender.close()
            toReceiver.close()
            workers.shutdownNow()
        }
    }

    private fun confirm(input: PipedInputStream, output: PipedOutputStream, code: String,
                        certificate: String, receiver: Boolean): Boolean = runCatching {
        DataOutputStream(output).use { stream ->
            PairingPake.confirm(DataInputStream(input), stream, code, certificate, receiver)
        }
    }.isSuccess

    private val certificateA = "A".repeat(64)
    private val certificateB = "B".repeat(64)
}
