package com.github.serezhka.airplay.server.discovery;

import android.content.Context;
import android.net.Network;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.Map;
import java.util.function.Consumer;

public final class MdnsAdvertiser {
    private final Context context;
    private final NsdManager manager;
    private final Network network;
    private final String name;
    private final String deviceId;
    private final String pairingPublicKey;
    private final Consumer<String> onStatus;
    private final Consumer<String> onName;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable republishTask = this::republish;
    private final Runnable retryTask = this::publish;

    private NsdManager.RegistrationListener airPlay;
    private NsdManager.RegistrationListener raop;
    private String registeredName;
    private int port;
    private int pendingUnregistrations;
    private int retryDelayMs = 1000;
    private boolean waitingToRepublish;
    private volatile boolean stopped;

    public MdnsAdvertiser(Context context, Network network, String name, String deviceId,
                          String pairingPublicKey, Consumer<String> onName, Consumer<String> onStatus) {
        this.context = context;
        this.manager = context.getSystemService(NsdManager.class);
        this.network = network;
        this.name = name;
        this.deviceId = deviceId;
        this.pairingPublicKey = pairingPublicKey;
        this.onStatus = onStatus;
        this.onName = onName;
    }

    public void start(int port) {
        context.getMainExecutor().execute(() -> {
            if (stopped) return;
            this.port = port;
            publish();
        });
    }

    public void refresh() {
        context.getMainExecutor().execute(() -> {
            if (stopped || port == 0 || pendingUnregistrations != 0 || waitingToRepublish) return;
            main.removeCallbacks(retryTask);
            var previousAirPlay = airPlay;
            var previousRaop = raop;
            pendingUnregistrations = (previousAirPlay == null ? 0 : 1) + (previousRaop == null ? 0 : 1);
            Log.i("AuraAirPlay", "Refreshing AirPlay discovery on port " + port);
            if (pendingUnregistrations == 0) publish();
            else {
                unregister(previousAirPlay);
                unregister(previousRaop);
            }
        });
    }

    private void publish() {
        if (stopped || pendingUnregistrations != 0) return;
        if (airPlay == null) {
            airPlay = register(name, "_airplay._tcp.",
                    AdvertisedReceiver.airPlayTxt(deviceId, pairingPublicKey, false), actualName -> {
                registeredName = actualName;
                publishRaop();
            });
        } else if (registeredName != null) {
            publishRaop();
        }
    }

    private void publishRaop() {
        if (raop != null) {
            showReceiverName();
            return;
        }
        raop = register(deviceId.replace(":", "") + "@" + registeredName, "_raop._tcp.",
                AdvertisedReceiver.raopTxt(pairingPublicKey, false), ignored -> showReceiverName());
    }

    private void showReceiverName() {
        main.removeCallbacks(retryTask);
        retryDelayMs = 1000;
        onName.accept(registeredName);
    }

    public void stop() {
        stopped = true;
        context.getMainExecutor().execute(() -> {
            main.removeCallbacks(republishTask);
            main.removeCallbacks(retryTask);
            if (pendingUnregistrations == 0) {
                unregister(airPlay);
                unregister(raop);
            }
            airPlay = null;
            raop = null;
            registeredName = null;
        });
    }

    private NsdManager.RegistrationListener register(String serviceName, String type,
                                                      Map<String, String> properties, Consumer<String> ready) {
        NsdServiceInfo record = new NsdServiceInfo();
        record.setServiceName(serviceName);
        record.setServiceType(type);
        record.setNetwork(network);
        record.setPort(port);
        properties.forEach(record::setAttribute);

        NsdManager.RegistrationListener listener = new NsdManager.RegistrationListener() {
            @Override public void onServiceRegistered(NsdServiceInfo info) {
                if (stopped || pendingUnregistrations != 0) return;
                Log.i("AuraAirPlay", "Advertised " + type + " as " + info.getServiceName() + " on port " + port);
                ready.accept(info.getServiceName());
            }

            @Override public void onRegistrationFailed(NsdServiceInfo info, int code) {
                forgetRegistration(this);
                if (!stopped) {
                    Log.w("AuraAirPlay", "Registration failed for " + type + ": " + code);
                    if ("_airplay._tcp.".equals(type)) {
                        onStatus.accept("AirPlay 검색을 시작하지 못했습니다. Wi-Fi 연결을 확인하세요.");
                    }
                    scheduleRetry();
                }
            }

            @Override public void onServiceUnregistered(NsdServiceInfo info) {
                forgetRegistration(this);
                finishUnregistration();
            }

            @Override public void onUnregistrationFailed(NsdServiceInfo info, int code) {
                Log.w("AuraAirPlay", "Unregistration failed for " + type + ": " + code);
                finishUnregistration();
            }
        };
        try {
            manager.registerService(record, NsdManager.PROTOCOL_DNS_SD, context.getMainExecutor(), listener);
        } catch (RuntimeException error) {
            Log.w("AuraAirPlay", "Could not register " + type, error);
            onStatus.accept("AirPlay 검색을 시작하지 못했습니다.");
            scheduleRetry();
            return null;
        }
        return listener;
    }

    private void scheduleRetry() {
        if (stopped || pendingUnregistrations != 0 || waitingToRepublish || main.hasCallbacks(retryTask)) return;
        main.postDelayed(retryTask, retryDelayMs);
        retryDelayMs = Math.min(retryDelayMs * 2, 10_000);
    }

    private void forgetRegistration(NsdManager.RegistrationListener listener) {
        if (airPlay == listener) {
            airPlay = null;
            registeredName = null;
        }
        if (raop == listener) raop = null;
    }

    private void finishUnregistration() {
        if (pendingUnregistrations == 0) return;
        pendingUnregistrations--;
        if (!stopped && pendingUnregistrations == 0) {
            // Give the previous mDNS announcements time to expire before reusing the same name.
            waitingToRepublish = true;
            main.postDelayed(republishTask, 1_100);
        }
    }

    private void republish() {
        waitingToRepublish = false;
        if (!stopped) publish();
    }

    private void unregister(NsdManager.RegistrationListener listener) {
        if (listener == null) return;
        try {
            manager.unregisterService(listener);
        } catch (IllegalArgumentException ignored) {
            // Android may already have removed a failed registration.
            forgetRegistration(listener);
            finishUnregistration();
        }
    }
}
