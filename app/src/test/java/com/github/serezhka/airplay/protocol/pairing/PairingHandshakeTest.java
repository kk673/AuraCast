package com.github.serezhka.airplay.protocol.pairing;

import org.junit.Test;

import javax.crypto.KeyAgreement;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

public final class PairingHandshakeTest {
    @Test
    public void restoredReceiverIdentityMatchesTheAdvertisedKeyAndPairSetup() throws Exception {
        PairingIdentity original = PairingIdentity.generate();
        PairingIdentity restored = PairingIdentity.fromSeed(original.seed());
        ByteArrayOutputStream response = new ByteArrayOutputStream();
        new PairingHandshake(restored).pairSetup(response);

        assertEquals(original.publicKeyHex(), restored.publicKeyHex());
        assertArrayEquals(original.publicKey(), response.toByteArray());
        assertArrayEquals(original.keyPair().getPrivate().getEncoded(), restored.keyPair().getPrivate().getEncoded());
    }

    @Test
    public void exportsRawX25519KeyAndDerivesSameSecretAsPeer() throws Exception {
        KeyPair client = KeyPairGenerator.getInstance("XDH").generateKeyPair();
        byte[] encodedClientKey = client.getPublic().getEncoded();
        int rawKeyOffset = encodedClientKey.length - 32;
        byte[] request = new byte[4 + 32 + 32];
        request[0] = 1;
        System.arraycopy(encodedClientKey, rawKeyOffset, request, 4, 32);

        PairingHandshake handshake = new PairingHandshake(PairingIdentity.generate());
        ByteArrayOutputStream response = new ByteArrayOutputStream();
        handshake.pairVerify(new ByteArrayInputStream(request), response);

        byte[] reply = response.toByteArray();
        assertEquals(32 + 64, reply.length);
        byte[] encodedReceiverKey = Arrays.copyOf(encodedClientKey, encodedClientKey.length);
        System.arraycopy(reply, 0, encodedReceiverKey, rawKeyOffset, 32);
        KeyAgreement peerAgreement = KeyAgreement.getInstance("XDH");
        peerAgreement.init(client.getPrivate());
        peerAgreement.doPhase(KeyFactory.getInstance("XDH")
                .generatePublic(new X509EncodedKeySpec(encodedReceiverKey)), true);
        assertArrayEquals(peerAgreement.generateSecret(), handshake.getSharedSecret());
    }
}
