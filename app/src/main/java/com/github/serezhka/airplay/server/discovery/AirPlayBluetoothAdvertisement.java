package com.github.serezhka.airplay.server.discovery;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertisingSet;
import android.bluetooth.le.AdvertisingSetCallback;
import android.bluetooth.le.AdvertisingSetParameters;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.Network;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.net.Inet4Address;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;

/** Publishes the AirPlay socket to nearby iOS devices over Bluetooth LE. */
@SuppressLint("MissingPermission")
public final class AirPlayBluetoothAdvertisement {
    private static final String TAG = "AuraAirPlay";
    private static final int APPLE_COMPANY_ID = 0x004C;

    private final Context context;
    private final Network network;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable renew = this::renewOnMain;
    private BluetoothLeAdvertiser advertiser;
    private AdvertisingSetCallback callback;
    private AdvertisingSet advertisingSet;
    private InetSocketAddress endpoint;
    private boolean waiting = true;
    private boolean pausedForInput;
    private int seed = 0x30;

    public AirPlayBluetoothAdvertisement(Context context, Network network) {
        this.context = context;
        this.network = network;
    }

    public void update(int port) {
        context.getMainExecutor().execute(() -> updateOnMain(port, false));
    }

    public void refresh(int port) {
        context.getMainExecutor().execute(() -> updateOnMain(port, true));
    }

    public void stop() {
        context.getMainExecutor().execute(this::stopOnMain);
    }

    public void setWaiting(boolean waiting) {
        context.getMainExecutor().execute(() -> {
            if (this.waiting == waiting) return;
            this.waiting = waiting;
            if (!waiting) stopOnMain();
        });
    }

    public void setPausedForInput(boolean paused) {
        context.getMainExecutor().execute(() -> {
            if (pausedForInput == paused) return;
            pausedForInput = paused;
            if (paused) {
                stopOnMain();
                Log.i(TAG, "AirPlay Bluetooth discovery paused for input pairing");
            }
        });
    }

    private void updateOnMain(int port, boolean refresh) {
        if (!waiting || pausedForInput) return;
        if (!hasPermission(Manifest.permission.BLUETOOTH_ADVERTISE) ||
                !hasPermission(Manifest.permission.BLUETOOTH_CONNECT)) {
            stopOnMain();
            return;
        }
        var connections = context.getSystemService(ConnectivityManager.class);
        var link = connections.getLinkProperties(network);
        if (link == null) {
            stopOnMain();
            return;
        }
        var address = link.getLinkAddresses().stream().map(LinkAddress::getAddress)
                .filter(Inet4Address.class::isInstance).map(Inet4Address.class::cast)
                .filter(ip -> !ip.isLinkLocalAddress()).findFirst().orElse(null);
        var manager = context.getSystemService(BluetoothManager.class);
        var adapter = manager == null ? null : manager.getAdapter();
        if (address == null || adapter == null || !adapter.isEnabled()) {
            stopOnMain();
            return;
        }
        var next = new InetSocketAddress(address, port);
        if (next.equals(endpoint)) {
            if (refresh) renewOnMain();
            return;
        }
        stopOnMain();
        advertiser = adapter.getBluetoothLeAdvertiser();
        if (advertiser == null) return;

        callback = new AdvertisingSetCallback() {
            @Override public void onAdvertisingSetStarted(AdvertisingSet set, int txPower, int status) {
                if (callback != this) return;
                if (status == ADVERTISE_SUCCESS && set != null) {
                    advertisingSet = set;
                    Log.i(TAG, "AirPlay Bluetooth discovery advertising on port " + port);
                    if (waiting) main.postDelayed(renew, 15_000);
                } else {
                    Log.w(TAG, "AirPlay Bluetooth discovery could not start: " + status);
                    stopOnMain();
                }
            }
        };
        endpoint = next;
        try {
            advertiser.startAdvertisingSet(new AdvertisingSetParameters.Builder()
                            .setLegacyMode(true)
                            .setInterval(AdvertisingSetParameters.INTERVAL_MEDIUM)
                            .setConnectable(false)
                            .build(),
                    advertisingData(), null, null, null, callback);
        } catch (IllegalStateException | SecurityException error) {
            Log.w(TAG, "AirPlay Bluetooth discovery unavailable", error);
            stopOnMain();
        }
    }

    private void renewOnMain() {
        main.removeCallbacks(renew);
        if (advertisingSet == null || !waiting || !hasPermission(Manifest.permission.BLUETOOTH_ADVERTISE)) return;
        seed = (seed + 1) & 0xFF;
        try {
            advertisingSet.setAdvertisingData(advertisingData());
            main.postDelayed(renew, 15_000);
        } catch (IllegalStateException | SecurityException error) {
            Log.w(TAG, "AirPlay Bluetooth discovery refresh unavailable", error);
        }
    }

    private AdvertiseData advertisingData() {
        return new AdvertiseData.Builder().addManufacturerData(APPLE_COMPANY_ID,
                airPlayTarget((Inet4Address) endpoint.getAddress(), endpoint.getPort(), seed)).build();
    }

    private void stopOnMain() {
        main.removeCallbacks(renew);
        try {
            if (advertiser != null && callback != null && hasPermission(Manifest.permission.BLUETOOTH_ADVERTISE)) {
                advertiser.stopAdvertisingSet(callback);
            }
        } catch (IllegalStateException | SecurityException error) {
            Log.w(TAG, "AirPlay Bluetooth discovery already unavailable", error);
        } finally {
            advertiser = null;
            callback = null;
            advertisingSet = null;
            endpoint = null;
        }
    }

    private boolean hasPermission(String permission) {
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    // AirPlay target type, payload length, flags with an explicit port, seed, IPv4 address, TCP port.
    static byte[] airPlayTarget(Inet4Address address, int port, int seed) {
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Invalid AirPlay port");
        return ByteBuffer.allocate(10).put((byte) 0x09).put((byte) 8)
                .put((byte) 0x13).put((byte) seed).put(address.getAddress()).putShort((short) port).array();
    }
}
