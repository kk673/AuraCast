package com.github.serezhka.airplay.server;

import android.content.Context;
import android.net.Network;
import android.util.AtomicFile;
import com.github.serezhka.airplay.protocol.pairing.PairingIdentity;
import com.github.serezhka.airplay.server.discovery.AirPlayBluetoothAdvertisement;
import com.github.serezhka.airplay.server.discovery.MdnsAdvertiser;
import com.github.serezhka.airplay.server.internal.ControlServer;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.function.Consumer;

public final class AirPlayServer {

    private final Context context;
    private final Network network;
    private final AirPlayConfig config;
    private final Playback playback;
    private final Consumer<String> onStatus;
    private final Consumer<String> onName;
    private final AirPlayBluetoothAdvertisement bluetoothAdvertisement;
    private MdnsAdvertiser advertiser;
    private ControlServer controlServer;

    public AirPlayServer(Context context, Network network, String receiverName, String deviceId,
                         Playback playback, Consumer<String> onName, Consumer<String> onStatus) {
        this.context = context.getApplicationContext();
        this.network = network;
        this.playback = playback;
        this.onStatus = onStatus;
        this.onName = onName;
        bluetoothAdvertisement = new AirPlayBluetoothAdvertisement(this.context, network);
        config = new AirPlayConfig();
        config.setServerName(receiverName);
        config.setDeviceId(deviceId);
        config.setWidth(1920);
        config.setHeight(1080);
        config.setFps(30);
        config.setHlsEnabled(false);
    }

    public void start() throws Exception {
        PairingIdentity identity = loadIdentity(context.getNoBackupFilesDir());
        advertiser = new MdnsAdvertiser(context, network, config.getServerName(), config.getDeviceId(),
                identity.publicKeyHex(), onName, onStatus);
        controlServer = new ControlServer(config, playback, identity);
        controlServer.start();
        advertiser.start(controlServer.getPort());
        refreshBluetoothAdvertisement();
    }

    public void stop() {
        bluetoothAdvertisement.stop();
        if (advertiser != null) advertiser.stop();
        if (controlServer != null) controlServer.stop();
    }

    public void refreshAdvertisement() {
        if (advertiser != null) advertiser.refresh();
        if (controlServer != null && controlServer.getPort() > 0) {
            bluetoothAdvertisement.refresh(controlServer.getPort());
        }
    }

    public void refreshBluetoothAdvertisement() {
        if (controlServer != null && controlServer.getPort() > 0) {
            bluetoothAdvertisement.update(controlServer.getPort());
        }
    }

    public void setWaitingForSender(boolean waiting) {
        bluetoothAdvertisement.setWaiting(waiting);
        if (waiting) refreshBluetoothAdvertisement();
    }

    public void pauseBluetoothDiscoveryForInput(boolean paused) {
        bluetoothAdvertisement.setPausedForInput(paused);
        if (!paused) refreshBluetoothAdvertisement();
    }

    private static synchronized PairingIdentity loadIdentity(File directory) throws IOException {
        AtomicFile file = new AtomicFile(new File(directory, "airplay-receiver-seed"));
        try {
            return PairingIdentity.fromSeed(file.readFully());
        } catch (FileNotFoundException missing) {
            if (file.getBaseFile().exists()) throw missing;
            PairingIdentity identity = PairingIdentity.generate();
            var output = file.startWrite();
            try {
                output.write(identity.seed());
                file.finishWrite(output);
            } catch (IOException | RuntimeException error) {
                file.failWrite(output);
                throw error;
            }
            return identity;
        }
    }
}
