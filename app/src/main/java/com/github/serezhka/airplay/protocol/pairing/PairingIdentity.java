package com.github.serezhka.airplay.protocol.pairing;

import net.i2p.crypto.eddsa.EdDSAPrivateKey;
import net.i2p.crypto.eddsa.EdDSAPublicKey;
import net.i2p.crypto.eddsa.KeyPairGenerator;
import net.i2p.crypto.eddsa.spec.EdDSANamedCurveTable;
import net.i2p.crypto.eddsa.spec.EdDSAPrivateKeySpec;
import net.i2p.crypto.eddsa.spec.EdDSAPublicKeySpec;

import java.security.KeyPair;

/**
 * Receiver Ed25519 identity for AirPlay pair-setup and pair-verify.
 * The public key is what mDNS advertises as {@code pk} and what {@code /pair-setup} returns.
 */
public final class PairingIdentity {

    private final KeyPair keyPair;

    private PairingIdentity(KeyPair keyPair) {
        this.keyPair = keyPair;
    }

    public static PairingIdentity generate() {
        return new PairingIdentity(new KeyPairGenerator().generateKeyPair());
    }

    public static PairingIdentity fromSeed(byte[] seed) {
        var curve = EdDSANamedCurveTable.getByName("Ed25519");
        var privateSpec = new EdDSAPrivateKeySpec(seed.clone(), curve);
        var publicSpec = new EdDSAPublicKeySpec(privateSpec.getA(), curve);
        return new PairingIdentity(new KeyPair(new EdDSAPublicKey(publicSpec), new EdDSAPrivateKey(privateSpec)));
    }

    public byte[] seed() {
        return ((EdDSAPrivateKey) keyPair.getPrivate()).getSeed().clone();
    }

    public byte[] publicKey() {
        return ((EdDSAPublicKey) keyPair.getPublic()).getAbyte();
    }

    public String publicKeyHex() {
        return net.i2p.crypto.eddsa.Utils.bytesToHex(publicKey());
    }

    KeyPair keyPair() {
        return keyPair;
    }
}
