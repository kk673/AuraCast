package com.auradevices.mirror

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic as Characteristic
import android.bluetooth.BluetoothGattDescriptor as Descriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.auradevices.wire.MirrorLog
import java.util.UUID

/** Local HOGP development peripheral. The probe chooses which bonded subscriber receives input. */
@SuppressLint("MissingPermission")
internal class BleKeyboardPeripheral(
    private val context: Context,
    private val mode: PointerMode,
    declareKeyboardLayout: Boolean,
    private val exposeBattery: Boolean,
    private val acceptsConnection: (BluetoothDevice) -> Boolean,
    private val onRegistration: (Boolean) -> Unit,
    private val onPeerChanged: (BluetoothDevice, Boolean) -> Unit,
    private val status: (String) -> Unit,
) {
    private var lastNotificationWarning = -5_000L

    private enum class Subscription {
        KEYBOARD, BOOT_KEYBOARD, POINTER, BOOT_POINTER, ABSOLUTE_POINTER;

        val bit: Int get() = 1 shl ordinal
    }

    private data class Peer(
        var reportMode: Boolean = true,
        var subscriptions: Int = 0,
        var suspended: Boolean = false,
        var report: ByteArray = KeyboardReports.neutral,
        var keyboardLeds: Byte = 0,
        var pointerReport: ByteArray,
        var absoluteMouseReport: ByteArray = ByteArray(6),
        var acknowledgedPresses: Int = 0,
    ) {
        fun subscribedTo(input: Subscription) = subscriptions and input.bit != 0

        fun setSubscription(input: Subscription, enabled: Boolean) {
            subscriptions = if (enabled) subscriptions or input.bit else subscriptions and input.bit.inv()
        }

        fun keyboardReady() = !suspended && subscribedTo(
            if (reportMode) Subscription.KEYBOARD else Subscription.BOOT_KEYBOARD,
        )

        fun pointerReady(absolute: Boolean = false) = !suspended && if (absolute) {
            reportMode && subscribedTo(Subscription.ABSOLUTE_POINTER)
        } else {
            subscribedTo(if (reportMode) Subscription.POINTER else Subscription.BOOT_POINTER)
        }
        fun ready() = keyboardReady() || pointerReady() || pointerReady(absolute = true)
    }

    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val savedSubscriptions = context.getSharedPreferences(SUBSCRIPTIONS, Context.MODE_PRIVATE)
    private val bootCount = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    private val radioGeneration = savedSubscriptions.getInt(RADIO_GENERATION, 0)
    private val advertiser = manager.adapter?.bluetoothLeAdvertiser
    private val main = Handler(Looper.getMainLooper())
    private val peers = mutableMapOf<BluetoothDevice, Peer>()
    private val connecting = mutableSetOf<BluetoothDevice>()
    private val leReconnects = mutableMapOf<BluetoothDevice, BluetoothGatt>()
    private val establishedLeLinks = mutableSetOf<BluetoothDevice>()
    private val disconnecting = mutableSetOf<BluetoothDevice>()
    private val authenticationFailed = mutableSetOf<BluetoothDevice>()
    private val notificationFences = mutableMapOf<BluetoothDevice, Long>()
    private data class Notification(
        val device: BluetoothDevice,
        val peer: Peer,
        val channel: Characteristic,
        val report: ByteArray,
        val completed: ((Boolean) -> Unit)?,
    )
    private val notifications = ArrayDeque<Notification>()
    private var inFlight: Notification? = null
    private val notificationTimeout = Runnable {
        val timedOut = inFlight ?: return@Runnable
        notificationFailure("timeout", -1)
        disconnect(timedOut.device)
    }
    private var server: BluetoothGattServer? = null
    private var advertisingSet: AdvertisingSet? = null
    private var advertisingEnabled = false
    private var refreshingAdvertising = false
    private var disablingRefreshedAdvertising = false
    private var enablingRefreshedAdvertising = false
    private val advertisingRefreshTimeout = Runnable { finishAdvertisingRefresh(false) }
    private var subscriptionLayout: String? = null
    private var serviceChangePending = false
    private var bondReceiverRegistered = false
    private var closed = false

    private val secureRead = Characteristic.PERMISSION_READ_ENCRYPTED
    private val secureWrite = Characteristic.PERMISSION_WRITE_ENCRYPTED
    private val reportsKeyboardLayout = declareKeyboardLayout || mode.keyboardFirst
    private val reportMap = PointerReports.descriptor(mode, declareKeyboardLayout)
    private val reportId: Byte = if (mode.hasPointer || reportsKeyboardLayout) PointerReports.KEYBOARD_REPORT_ID.toByte() else 0
    private val pointerReportSize = if (mode.digitizer) PointerReports.TOUCH_REPORT_SIZE else 4
    private val inputReport = input(REPORT, reportId)
    private val pointerInput = if (mode.hasPointer && mode != PointerMode.LE_IPAD_KEYBOARD_MOUSE)
        input(REPORT, PointerReports.POINTER_REPORT_ID.toByte()) else null
    private val absoluteMouse = if (mode.leAbsoluteMouse)
        input(REPORT, PointerReports.LE_ABSOLUTE_MOUSE_REPORT_ID.toByte()) else null
    private val bootMouse = if (mode.relative) input(BOOT_MOUSE) else null
    private val bootInput = input(BOOT_INPUT)
    private val outputReport = output(REPORT).apply { addDescriptor(reference(REPORT_OUTPUT)) }
    private val bootOutput = output(BOOT_OUTPUT)
    private val hid = service(HID).apply {
        addCharacteristic(Characteristic(INFO, Characteristic.PROPERTY_READ, Characteristic.PERMISSION_READ))
        addCharacteristic(Characteristic(MAP, Characteristic.PROPERTY_READ, secureRead))
        addCharacteristic(Characteristic(CONTROL, Characteristic.PROPERTY_WRITE_NO_RESPONSE, secureWrite))
        addCharacteristic(Characteristic(PROTOCOL, Characteristic.PROPERTY_READ or
            Characteristic.PROPERTY_WRITE_NO_RESPONSE, secureRead or secureWrite))
        addCharacteristic(inputReport)
        addCharacteristic(outputReport)
        if (!mode.keyboardFirst) addPointerCharacteristics(this)
        if (mode.digitizer) {
            addCharacteristic(Characteristic(REPORT, Characteristic.PROPERTY_READ, secureRead).apply {
                addDescriptor(reference(REPORT_FEATURE, PointerReports.TOUCH_CAPABILITY_REPORT_ID.toByte()))
            })
        }
        addCharacteristic(bootInput)
        addCharacteristic(bootOutput)
        if (reportsKeyboardLayout) {
            addCharacteristic(Characteristic(REPORT, LAYOUT_FEATURE_PROPERTIES, secureRead or secureWrite).apply {
                addDescriptor(reference(REPORT_FEATURE))
            })
        }
        if (mode.keyboardFirst) addPointerCharacteristics(this)
    }
    private val deviceInfo = service(DEVICE_INFO).apply {
        addCharacteristic(Characteristic(PNP, Characteristic.PROPERTY_READ, Characteristic.PERMISSION_READ))
    }
    private val battery = if (exposeBattery) service(BATTERY_SERVICE).apply {
        addCharacteristic(Characteristic(BATTERY_LEVEL, Characteristic.PROPERTY_READ, secureRead))
    } else null

    private fun addPointerCharacteristics(service: BluetoothGattService) {
        pointerInput?.let { service.addCharacteristic(it) }
        absoluteMouse?.let { service.addCharacteristic(it) }
        bootMouse?.let { service.addCharacteristic(it) }
    }

    private val bondReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (closed) return
            if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF) {
                    fail("AURA의 Bluetooth를 켜고 다시 시도하세요.")
                }
                return
            }
            val device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
            if (intent.action == BluetoothDevice.ACTION_NAME_CHANGED) {
                if (device in peers || device.bondState == BluetoothDevice.BOND_BONDED) {
                    status("Bluetooth 기기 정보가 갱신됐습니다.")
                }
                return
            }
            if (intent.action != BluetoothDevice.ACTION_BOND_STATE_CHANGED) return
            val bondState = device.bondState
            if (bondState != intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)) return
            when (bondState) {
                BluetoothDevice.BOND_NONE -> {
                    forgetSubscriptions(context, setOf(device.address))
                    if (device in peers || device in connecting || device in leReconnects) disconnect(device)
                }
                BluetoothDevice.BOND_BONDED -> {
                    authenticationFailed.remove(device)
                    val peer = peers[device]
                    if (peer != null) {
                        saveSubscriptions(device, peer)
                        onPeerChanged(device, ready(device, peer))
                    } else status("Bluetooth 기기 정보가 갱신됐습니다.")
                }
            }
        }
    }

    private val advertisingCallback = object : AdvertisingSetCallback() {
        override fun onAdvertisingSetStarted(set: AdvertisingSet?, txPower: Int, result: Int) {
            if (closed) return
            if (result != ADVERTISE_SUCCESS || set == null) {
                fail("저전력 키보드 검색을 열 수 없습니다. ($result)")
                return
            }
            advertisingSet = set
            advertisingEnabled = true
            Log.i(TAG, "BLE HID advertising started")
            onRegistration(true)
            status("저전력 키보드 검색이 시작됐습니다. 원본 기기의 Bluetooth 설정에서 AURA를 선택하세요.")
        }

        override fun onAdvertisingEnabled(set: AdvertisingSet?, enabled: Boolean, result: Int) {
            if (closed || set == null || set !== advertisingSet) return
            if (result == ADVERTISE_SUCCESS) advertisingEnabled = enabled
            if (disablingRefreshedAdvertising) {
                disablingRefreshedAdvertising = false
                if (!enabled && result == ADVERTISE_SUCCESS) set.setAdvertisingData(advertisingData().first)
                else finishAdvertisingRefresh(false)
            } else if (enablingRefreshedAdvertising) {
                if (enabled && result == ADVERTISE_SUCCESS) Log.i(TAG, "BLE HID advertising restarted")
                finishAdvertisingRefresh(enabled && result == ADVERTISE_SUCCESS)
            }
        }

        override fun onAdvertisingDataSet(set: AdvertisingSet?, result: Int) {
            if (closed || set == null || set !== advertisingSet || !refreshingAdvertising) return
            if (result == ADVERTISE_SUCCESS) set.setScanResponseData(advertisingData().second)
            else finishAdvertisingRefresh(false)
        }

        override fun onScanResponseDataSet(set: AdvertisingSet?, result: Int) {
            if (closed || set == null || set !== advertisingSet || !refreshingAdvertising) return
            if (result != ADVERTISE_SUCCESS || advertisingEnabled) {
                finishAdvertisingRefresh(result == ADVERTISE_SUCCESS)
            } else {
                enablingRefreshedAdvertising = true
                set.enableAdvertising(true, 0, 0)
            }
        }
    }

    private val callback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(result: Int, service: BluetoothGattService) {
            main.post {
                if (closed) return@post
                MirrorLog.detail(TAG) { "BLE service ${service.uuid} registration $result" }
                if (service.uuid == SERVICE_CHANGE_PROBE) {
                    serviceChangePending = false
                    Log.i(TAG, "BLE HID service update registration result=$result")
                } else if (result != BluetoothGatt.GATT_SUCCESS) {
                    fail("이 AURA에서 저전력 키보드 서비스를 등록할 수 없습니다. ($result)")
                } else if (service.uuid == DEVICE_INFO) {
                    if (server?.addService(hid) != true) fail("저전력 키보드 서비스 등록 요청이 거절됐습니다.")
                } else if (service.uuid == HID) {
                    val attributes = listOfNotNull(inputReport, bootInput, pointerInput, bootMouse, absoluteMouse)
                    subscriptionLayout = (listOf(hid.instanceId, reportMap.contentHashCode()) +
                        attributes.map { it.instanceId }).joinToString("/")
                    Log.i(TAG, "BLE HID registered input handles keyboard=${inputReport.instanceId} absolute=${absoluteMouse?.instanceId}")
                    peers.forEach { (device, peer) ->
                        restoreSubscriptions(device, peer)
                        onPeerChanged(device, ready(device, peer))
                    }
                    if (battery == null) advertise()
                    else if (server?.addService(battery) != true) fail("Bluetooth 배터리 서비스 등록 요청이 거절됐습니다.")
                } else if (service.uuid == BATTERY_SERVICE) {
                    advertise()
                }
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, result: Int, newState: Int) {
            main.post {
                if (closed) return@post
                connecting.remove(device)
                if (result == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                    if (device in disconnecting || !acceptsConnection(device)) {
                        disconnect(device)
                        return@post
                    }
                    if (device in peers) return@post
                    authenticationFailed.remove(device)
                    if (device.bondState == BluetoothDevice.BOND_NONE) forgetSubscriptions(context, setOf(device.address))
                    val peer = Peer(pointerReport = ByteArray(pointerReportSize))
                    peers[device] = peer
                    Log.i(TAG, "BLE HID host connected")
                    restoreSubscriptions(device, peer)
                    onPeerChanged(device, ready(device, peer))
                } else {
                    if (result == BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION ||
                        result == BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION) {
                        authenticationFailed.add(device)
                        Log.w(TAG, "BLE HID authentication failed ($result); awaiting host reconnect")
                    }
                    disconnecting.remove(device)
                    if (peers.remove(device) != null) {
                        closeLeReconnect(device)
                        clearNotifications(device)
                        if (!advertisingEnabled && !refreshingAdvertising) advertisingSet?.enableAdvertising(true, 0, 0)
                        onPeerChanged(device, false)
                    }
                }
            }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            main.post {
                if (closed) return@post
                if (notificationFences.remove(device) != null) {
                    peers[device]?.let { onPeerChanged(device, ready(device, it)) }
                    return@post
                }
                val sent = inFlight?.takeIf { it.device == device } ?: return@post
                inFlight = null
                main.removeCallbacks(notificationTimeout)
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    logFirstAcknowledgedPress(sent)
                    MirrorLog.detail(TAG) { "BLE HID notification completed for peer ${System.identityHashCode(sent.peer)}" }
                } else {
                    notificationFailure("completion", status)
                }
                sent.completed?.invoke(status == BluetoothGatt.GATT_SUCCESS && peers[device] === sent.peer)
                drainNotifications()
            }
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice, requestId: Int, offset: Int, characteristic: Characteristic,
        ) {
            main.post {
                val peer = peers[device] ?: return@post
                val value = when (characteristic.uuid) {
                    INFO -> {
                        val countryCode = if (reportsKeyboardLayout) KeyboardReports.US_COUNTRY_CODE else 0.toByte()
                        MirrorLog.detail(TAG) { "BLE HID information read for peer ${System.identityHashCode(peer)} (country $countryCode)" }
                        byteArrayOf(0x11, 0x01, countryCode, 0x02)
                    }
                    MAP -> reportMap.also {
                        if (offset == 0) {
                            Log.i(TAG, "BLE HID report map read (${it.size} bytes)")
                        }
                    }
                    PROTOCOL -> byteArrayOf(if (peer.reportMode) 1 else 0)
                    REPORT -> when {
                        isSameInput(characteristic, absoluteMouse) -> peer.absoluteMouseReport
                        isPointer(characteristic) -> peer.pointerReport
                        isInput(characteristic) -> peer.report
                        isKeyboardLayout(characteristic) -> byteArrayOf(KeyboardReports.ANSI_LAYOUT).also {
                            MirrorLog.detail(TAG) { "BLE HID physical keyboard layout read for peer ${System.identityHashCode(peer)}" }
                        }
                        isCapability(characteristic) -> byteArrayOf(1)
                        else -> byteArrayOf(peer.keyboardLeds)
                    }
                    BOOT_INPUT -> peer.report
                    BOOT_MOUSE -> peer.pointerReport.copyOf(3)
                    BOOT_OUTPUT -> byteArrayOf(peer.keyboardLeds)
                    BATTERY_LEVEL -> batteryLevel()?.also {
                        MirrorLog.detail(TAG) { "BLE HID battery level read for peer ${System.identityHashCode(peer)}" }
                    }
                    SERVICE_CHANGE_MARKER -> byteArrayOf(1)
                    // 0xFFFF is reserved by Bluetooth SIG for internal and interoperability tests.
                    PNP -> byteArrayOf(1, -1, -1, 1, 0, 1, 0)
                    else -> null
                }
                reply(device, requestId, offset, value)
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice, requestId: Int, characteristic: Characteristic,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray,
        ) {
            main.post {
                val peer = peers[device] ?: return@post
                val accepted = !preparedWrite && offset == 0 && value.size == 1 &&
                    when (characteristic.uuid) {
                        PROTOCOL -> if (value[0].toInt() in 0..1) {
                            peer.reportMode = value[0].toInt() == 1
                            onPeerChanged(device, ready(device, peer))
                            true
                        } else false
                        CONTROL -> if (value[0].toInt() in 0..1) {
                            peer.suspended = value[0].toInt() == 0
                            if (peer.suspended) {
                                peer.report = KeyboardReports.neutral
                                peer.pointerReport = ByteArray(pointerReportSize)
                                peer.absoluteMouseReport = ByteArray(6)
                            }
                            onPeerChanged(device, ready(device, peer))
                            true
                        } else false
                        REPORT, BOOT_OUTPUT -> when {
                            isKeyboardOutput(characteristic) -> {
                                val leds = value[0]
                                if (leds != peer.keyboardLeds) {
                                    val capsLock = leds.toInt() and 0x02 != 0
                                    MirrorLog.detail(TAG) { "BLE HID Caps Lock indicator for peer ${System.identityHashCode(peer)} ($capsLock)" }
                                }
                                peer.keyboardLeds = leds
                                true
                            }
                            else -> isKeyboardLayout(characteristic)
                        }
                        else -> false
                    }
                if (responseNeeded) writeResult(device, requestId, accepted)
            }
        }

        override fun onDescriptorReadRequest(
            device: BluetoothDevice, requestId: Int, offset: Int, descriptor: Descriptor,
        ) {
            main.post {
                val peer = peers[device] ?: return@post
                val value = when (descriptor.uuid) {
                    CCC -> if (peer.subscribedTo(subscriptionFor(descriptor.characteristic))) Descriptor.ENABLE_NOTIFICATION_VALUE
                        else Descriptor.DISABLE_NOTIFICATION_VALUE
                    REPORT_REF -> reportReference(descriptor.characteristic)
                    else -> null
                }
                reply(device, requestId, offset, value)
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice, requestId: Int, descriptor: Descriptor, preparedWrite: Boolean,
            responseNeeded: Boolean, offset: Int, value: ByteArray,
        ) {
            main.post {
                val peer = peers[device] ?: return@post
                val enable = value.contentEquals(Descriptor.ENABLE_NOTIFICATION_VALUE)
                val accepted = descriptor.uuid == CCC && !preparedWrite && offset == 0 &&
                    (enable || value.contentEquals(Descriptor.DISABLE_NOTIFICATION_VALUE))
                if (responseNeeded) writeResult(device, requestId, accepted)
                if (accepted) {
                    val input = subscriptionFor(descriptor.characteristic)
                    peer.setSubscription(input, enable)
                    if (device.bondState == BluetoothDevice.BOND_BONDED) {
                        saveSubscriptions(device, peer)
                    }
                    Log.i(TAG, "BLE HID ${input.name.lowercase()} subscription ${if (enable) "enabled" else "disabled"}")
                    onPeerChanged(device, ready(device, peer))
                }
            }
        }
    }

    fun start() {
        if (advertiser == null) {
            fail("이 AURA에서 저전력 Bluetooth 광고를 시작할 수 없습니다.")
            return
        }
        context.registerReceiver(
            bondReceiver,
            IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED).apply {
                addAction(BluetoothDevice.ACTION_NAME_CHANGED)
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            },
            Context.RECEIVER_EXPORTED,
        )
        bondReceiverRegistered = true
        server = manager.openGattServer(context, callback)
        if (server?.addService(deviceInfo) != true) fail("저전력 Bluetooth 서버를 열 수 없습니다.")
    }

    fun connectedDevices() = peers.filter { (device, peer) -> ready(device, peer) }.keys.toList()

    fun linkedDevices() = peers.keys.filter { it !in disconnecting && acceptsConnection(it) }

    fun reconnect(device: BluetoothDevice, leOnly: Boolean) {
        if (!closed && device !in peers && device !in connecting && device !in disconnecting &&
            device !in authenticationFailed && device !in leReconnects && acceptsConnection(device) &&
            (if (leOnly) beginLeReconnect(device) else server?.connect(device, true) == true)) {
            connecting.add(device)
            Log.i(TAG, "BLE HID bonded reconnect requested")
        }
    }

    private fun beginLeReconnect(device: BluetoothDevice): Boolean {
        // Only bring up the LE link here. iOS discovers and subscribes to HID on the existing server.
        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, result: Int, state: Int) {
                main.post {
                    if (leReconnects[device] !== gatt) return@post
                    if (result == BluetoothGatt.GATT_SUCCESS && state == BluetoothProfile.STATE_CONNECTED) {
                        if (establishedLeLinks.add(device)) {
                            Log.i(TAG, "BLE HID reconnect established LE link")
                            if (device !in peers) onPeerChanged(device, false)
                        }
                        return@post
                    }
                    if (result == BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION ||
                        result == BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION) {
                        authenticationFailed.add(device)
                        Log.w(TAG, "BLE HID authentication failed ($result); awaiting host reconnect")
                    }
                    connecting.remove(device)
                    closeLeReconnect(device)
                    Log.i(TAG, "BLE HID reconnect LE link ended ($result)")
                }
            }
        }
        val gatt = device.connectGatt(context, true, callback, BluetoothDevice.TRANSPORT_LE) ?: return false
        leReconnects[device] = gatt
        return true
    }

    private fun closeLeReconnect(device: BluetoothDevice) {
        establishedLeLinks.remove(device)
        leReconnects.remove(device)?.let {
            it.disconnect()
            it.close()
        }
    }

    fun hasEstablishedLeLink(device: BluetoothDevice): Boolean = device in establishedLeLinks

    fun requestServiceChange(device: BluetoothDevice): Boolean {
        val peer = peers[device]
        if (serviceChangePending || advertisingSet == null || device in disconnecting || !acceptsConnection(device) ||
            device.bondState != BluetoothDevice.BOND_BONDED || device in authenticationFailed ||
            (peer == null && !hasEstablishedLeLink(device))) return false
        val gatt = server ?: return false
        // Let Android signal the database change without replacing the HID attributes.
        gatt.getService(SERVICE_CHANGE_PROBE)?.let {
            val removed = gatt.removeService(it)
            Log.i(TAG, "BLE HID service update removal requested=$removed, hostConnected=${peer != null}")
            return removed
        }
        val probe = service(SERVICE_CHANGE_PROBE).apply {
            addCharacteristic(Characteristic(SERVICE_CHANGE_MARKER, Characteristic.PROPERTY_READ, secureRead))
        }
        val requested = gatt.addService(probe)
        serviceChangePending = requested
        Log.i(TAG, "BLE HID service update requested=$requested, hostConnected=${peer != null}")
        return requested
    }

    fun disconnectPeers(shouldDisconnect: (BluetoothDevice) -> Boolean) {
        (peers.keys + connecting + leReconnects.keys).filter(shouldDisconnect).forEach(::disconnect)
    }

    private fun disconnect(device: BluetoothDevice) {
        val linked = device in peers
        connecting.remove(device)
        closeLeReconnect(device)
        if (linked && !disconnecting.add(device)) return
        server?.cancelConnection(device)
        clearNotifications(device)
        if (linked) onPeerChanged(device, false)
        if (!advertisingEnabled && !refreshingAdvertising) advertisingSet?.enableAdvertising(true, 0, 0)
        Log.i(TAG, "BLE HID host disconnect requested")
    }

    private fun clearNotifications(device: BluetoothDevice) {
        val failed = notifications.filter { it.device == device }.toMutableList()
        notifications.removeAll { it.device == device }
        inFlight?.takeIf { it.device == device }?.let {
            failed.add(it)
            inFlight = null
            main.removeCallbacks(notificationTimeout)
            val expires = SystemClock.uptimeMillis() + NOTIFICATION_DRAIN_MS
            notificationFences[device] = expires
            main.postAtTime({
                if (notificationFences[device] == expires) {
                    notificationFences.remove(device)
                    peers[device]?.let { onPeerChanged(device, ready(device, it)) }
                }
            }, expires)
        }
        failed.forEach { request -> request.completed?.let { main.post { it(false) } } }
        drainNotifications()
    }

    fun refreshAdvertising(restart: Boolean = false): Boolean {
        if (closed) return false
        val set = advertisingSet ?: return false
        if (refreshingAdvertising) return true
        refreshingAdvertising = true
        main.postDelayed(advertisingRefreshTimeout, 4_000)
        if (restart && advertisingEnabled && peers.isEmpty()) {
            disablingRefreshedAdvertising = true
            set.enableAdvertising(false, 0, 0)
        } else {
            set.setAdvertisingData(advertisingData().first)
        }
        return true
    }

    private fun finishAdvertisingRefresh(success: Boolean) {
        if (!refreshingAdvertising) return
        refreshingAdvertising = false
        disablingRefreshedAdvertising = false
        enablingRefreshedAdvertising = false
        main.removeCallbacks(advertisingRefreshTimeout)
        if (success) {
            Log.i(TAG, "BLE HID advertising data refreshed on existing set")
            status("저전력 키보드 검색이 시작됐습니다. 원본 기기의 Bluetooth 설정에서 AURA를 선택하세요.")
        } else {
            if (!advertisingEnabled) advertisingSet?.enableAdvertising(true, 0, 0)
            status("Bluetooth 검색을 갱신할 수 없습니다. 잠시 후 다시 시도하세요.")
        }
    }

    fun canType(device: BluetoothDevice) =
        device !in disconnecting && device !in notificationFences && device.bondState == BluetoothDevice.BOND_BONDED &&
            peers[device]?.keyboardReady() == true

    fun canPoint(device: BluetoothDevice, absolute: Boolean) =
        device !in disconnecting && device !in notificationFences && device.bondState == BluetoothDevice.BOND_BONDED &&
            peers[device]?.pointerReady(absolute) == true

    fun sendKey(device: BluetoothDevice, report: ByteArray, completed: ((Boolean) -> Unit)?): Boolean {
        val peer = peers[device] ?: return false
        if (!peer.keyboardReady()) return false
        if (report[1] != 0.toByte() && !peer.reportMode) return false
        val channel = if (peer.reportMode) inputReport else bootInput
        if (!notify(device, channel, report, completed)) return false
        peer.report = report
        return true
    }

    fun sendPointer(device: BluetoothDevice, report: ByteArray, absolute: Boolean): Boolean {
        val peer = peers[device] ?: return false
        val channel = when {
            absolute -> absoluteMouse
            peer.reportMode -> pointerInput
            else -> bootMouse
        } ?: return false
        val payload = if (peer.reportMode) report else report.copyOf(3)
        if (!peer.pointerReady(absolute) || !notify(device, channel, payload)) return false
        if (absolute) peer.absoluteMouseReport = report else peer.pointerReport = report
        return true
    }

    fun discardQueuedKeyPresses(device: BluetoothDevice) {
        notifications.removeAll { it.device == device && isKeyboardInput(it.channel) &&
            !it.report.contentEquals(KeyboardReports.neutral) }
    }

    private fun isKeyboardInput(channel: Characteristic): Boolean = when (subscriptionFor(channel)) {
        Subscription.KEYBOARD, Subscription.BOOT_KEYBOARD -> true
        else -> false
    }

    private fun notify(
        device: BluetoothDevice,
        channel: Characteristic,
        report: ByteArray,
        completed: ((Boolean) -> Unit)? = null,
    ): Boolean {
        val peer = peers[device] ?: return false
        if (closed || device.bondState != BluetoothDevice.BOND_BONDED) return false
        val notification = Notification(device, peer, channel, report, completed)
        if (inFlight == null && notifications.isEmpty()) return startNotification(notification)
        if (notifications.size >= 64) return false
        notifications.addLast(notification)
        return true
    }

    private fun drainNotifications() {
        while (!closed && inFlight == null && notifications.isNotEmpty()) {
            val next = notifications.removeFirst()
            if (!startNotification(next)) next.completed?.invoke(false)
        }
    }

    private fun startNotification(notification: Notification): Boolean {
        val (device, peer, channel, report) = notification
        val gatt = server ?: return false
        if (device in disconnecting || peers[device] !== peer || peer.suspended || device.bondState != BluetoothDevice.BOND_BONDED ||
            !peer.subscribedTo(subscriptionFor(channel))) return false
        if (device in notificationFences) return false
        val result = gatt.notifyCharacteristicChanged(device, channel, false, report)
        if (result != BluetoothStatusCodes.SUCCESS) {
            notificationFailure("submission", result)
            return false
        }
        MirrorLog.detail(TAG) {
            "BLE HID ${subscriptionFor(channel).name.lowercase()} submission for peer ${System.identityHashCode(peer)}"
        }
        inFlight = notification
        main.postDelayed(notificationTimeout, 2_000)
        return true
    }

    private fun notificationFailure(stage: String, code: Int) {
        val now = SystemClock.elapsedRealtime()
        if (!MirrorLog.verbose && now - lastNotificationWarning < 5_000) return
        lastNotificationWarning = now
        Log.w(TAG, "BLE HID notification $stage failed ($code)")
    }

    private fun logFirstAcknowledgedPress(notification: Notification) {
        val (device, peer, channel, report) = notification
        val subscription = subscriptionFor(channel)
        if (peers[device] !== peer || peer.acknowledgedPresses and subscription.bit != 0) return
        val pressed = when (subscription) {
            Subscription.KEYBOARD, Subscription.BOOT_KEYBOARD -> report.any { it != 0.toByte() }
            else -> report.firstOrNull()?.toInt()?.and(1) == 1
        }
        if (!pressed) return
        peer.acknowledgedPresses = peer.acknowledgedPresses or subscription.bit
        Log.i(TAG, "Android Bluetooth stack completed first HID ${subscription.name.lowercase()} press")
    }

    fun close() {
        if (closed) return
        closed = true
        if (manager.adapter?.state != BluetoothAdapter.STATE_ON) {
            savedSubscriptions.edit().putInt(RADIO_GENERATION, radioGeneration + 1).apply()
        }
        main.removeCallbacks(notificationTimeout)
        main.removeCallbacks(advertisingRefreshTimeout)
        val failed = listOfNotNull(inFlight) + notifications
        inFlight = null
        notifications.clear()
        failed.forEach { request -> request.completed?.let { main.post { it(false) } } }
        if (bondReceiverRegistered) {
            context.unregisterReceiver(bondReceiver)
            bondReceiverRegistered = false
        }
        runCatching { advertiser?.stopAdvertisingSet(advertisingCallback) }
        advertisingSet = null
        advertisingEnabled = false
        runCatching { server?.clearServices() }
        runCatching { server?.close() }
        server = null
        peers.clear()
        connecting.clear()
        leReconnects.keys.toList().forEach(::closeLeReconnect)
        disconnecting.clear()
        authenticationFailed.clear()
        notificationFences.clear()
    }

    private fun batteryLevel(): ByteArray? {
        if (!exposeBattery) return null
        val capacity = context.getSystemService(BatteryManager::class.java)
            ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if (capacity != null && capacity in 0..100) return byteArrayOf(capacity.toByte())
        val status = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val level = status.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = status.getIntExtra(BatteryManager.EXTRA_SCALE, 0)
        if (scale <= 0 || level !in 0..scale) return null
        return byteArrayOf((level * 100L / scale).toByte())
    }

    private fun advertise() {
        val settings = AdvertisingSetParameters.Builder().setLegacyMode(true)
            .setConnectable(true).setScannable(true)
            .setInterval(AdvertisingSetParameters.INTERVAL_LOW)
            .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_MEDIUM)
            .build()
        val (data, scan) = advertisingData()
        advertiser?.startAdvertisingSet(settings, data, scan, null, null, advertisingCallback, main)
    }

    private fun advertisingData(): Pair<AdvertiseData, AdvertiseData> {
        val nameBytes = manager.adapter?.name?.toByteArray(Charsets.UTF_8)?.size ?: 0
        // The 31-byte packet also carries 3 bytes of flags, 4 for HID and 2 for the name field header.
        val nameInPrimary = nameBytes in 1..22
        val data = AdvertiseData.Builder().addServiceUuid(ParcelUuid(HID))
            .setIncludeDeviceName(nameInPrimary).build()
        val scan = AdvertiseData.Builder().setIncludeDeviceName(!nameInPrimary && nameBytes in 1..29).build()
        return data to scan
    }

    private fun fail(message: String) {
        if (closed) return
        close()
        onRegistration(false)
        status(message)
    }

    private fun input(id: UUID, referenceId: Byte? = null) = Characteristic(
        id, Characteristic.PROPERTY_READ or Characteristic.PROPERTY_NOTIFY, secureRead,
    ).apply {
        addDescriptor(Descriptor(CCC, Descriptor.PERMISSION_READ_ENCRYPTED or Descriptor.PERMISSION_WRITE_ENCRYPTED))
        if (referenceId != null) addDescriptor(reference(REPORT_INPUT, referenceId))
    }

    private fun output(id: UUID) = Characteristic(
        id, Characteristic.PROPERTY_READ or Characteristic.PROPERTY_WRITE or
            Characteristic.PROPERTY_WRITE_NO_RESPONSE, secureRead or secureWrite,
    )

    private fun reference(type: Byte, id: Byte = reportId) = Descriptor(REPORT_REF, Descriptor.PERMISSION_READ_ENCRYPTED).apply {
        value = byteArrayOf(id, type)
    }

    private fun isInput(ch: Characteristic) = ch.properties and Characteristic.PROPERTY_NOTIFY != 0
    private fun isCapability(ch: Characteristic) =
        mode.digitizer && ch.uuid == REPORT && ch.properties == Characteristic.PROPERTY_READ
    private fun isKeyboardLayout(ch: Characteristic) =
        reportsKeyboardLayout && ch.uuid == REPORT && ch.properties == LAYOUT_FEATURE_PROPERTIES
    private fun isKeyboardOutput(ch: Characteristic) =
        ch.uuid == BOOT_OUTPUT || (ch.uuid == REPORT && ch.properties == outputReport.properties)

    private fun reportReference(ch: Characteristic): ByteArray = when {
        isCapability(ch) -> byteArrayOf(PointerReports.TOUCH_CAPABILITY_REPORT_ID.toByte(), REPORT_FEATURE)
        isKeyboardLayout(ch) -> byteArrayOf(reportId, REPORT_FEATURE)
        isSameInput(ch, absoluteMouse) -> byteArrayOf(PointerReports.LE_ABSOLUTE_MOUSE_REPORT_ID.toByte(), REPORT_INPUT)
        isPointer(ch) -> byteArrayOf(PointerReports.POINTER_REPORT_ID.toByte(), REPORT_INPUT)
        isInput(ch) -> byteArrayOf(reportId, REPORT_INPUT)
        else -> byteArrayOf(reportId, REPORT_OUTPUT)
    }

    private fun isPointer(ch: Characteristic) = isSameInput(ch, pointerInput)

    private fun isSameInput(ch: Characteristic, expected: Characteristic?) =
        expected != null && (ch === expected || (ch.uuid == expected.uuid &&
            ch.instanceId == expected.instanceId && isInput(ch)))

    private fun subscriptionFor(ch: Characteristic) = when {
        ch.uuid == BOOT_INPUT -> Subscription.BOOT_KEYBOARD
        ch.uuid == BOOT_MOUSE -> Subscription.BOOT_POINTER
        isPointer(ch) -> Subscription.POINTER
        isSameInput(ch, absoluteMouse) -> Subscription.ABSOLUTE_POINTER
        else -> Subscription.KEYBOARD
    }

    private fun ready(device: BluetoothDevice, peer: Peer) =
        device !in disconnecting && device !in notificationFences && acceptsConnection(device) &&
            device.bondState == BluetoothDevice.BOND_BONDED && peer.ready()

    private fun restoreSubscriptions(device: BluetoothDevice, peer: Peer) {
        val layout = subscriptionLayout ?: return
        if (device.bondState != BluetoothDevice.BOND_BONDED) return
        val key = subscriptionKey(device)
        if (savedSubscriptions.getString("$key/layout", null) != layout ||
            savedSubscriptions.getInt("$key/boot", bootCount) != bootCount ||
            savedSubscriptions.getInt("$key/radio", 0) != radioGeneration) {
            if (savedSubscriptions.contains(key)) Log.i(TAG, "BLE HID awaiting fresh subscriptions after GATT registration changed")
            return
        }
        peer.subscriptions = savedSubscriptions.getInt(key, 0)
        if (peer.ready()) {
            saveSubscriptions(device, peer)
            Log.i(TAG, "BLE HID subscriptions restored for unchanged GATT registration")
        }
    }

    private fun saveSubscriptions(device: BluetoothDevice, peer: Peer) {
        val layout = subscriptionLayout ?: return
        val key = subscriptionKey(device)
        savedSubscriptions.edit().putString("$key/layout", layout).putInt(key, peer.subscriptions)
            .putInt("$key/boot", bootCount).putInt("$key/radio", radioGeneration).apply()
    }

    private fun subscriptionKey(device: BluetoothDevice) = "${mode.name}/${device.address}"

    private fun reply(device: BluetoothDevice, requestId: Int, offset: Int, value: ByteArray?) {
        val result = when {
            value == null -> BluetoothGatt.GATT_FAILURE
            offset !in 0..value.size -> BluetoothGatt.GATT_INVALID_OFFSET
            else -> BluetoothGatt.GATT_SUCCESS
        }
        val part = if (result == BluetoothGatt.GATT_SUCCESS) value?.copyOfRange(offset, value.size) else null
        server?.sendResponse(device, requestId, result, offset, part)
    }

    private fun writeResult(device: BluetoothDevice, requestId: Int, accepted: Boolean) {
        server?.sendResponse(device, requestId, if (accepted) BluetoothGatt.GATT_SUCCESS
            else BluetoothGatt.GATT_FAILURE, 0, null)
    }

    private fun service(id: UUID) = BluetoothGattService(id, BluetoothGattService.SERVICE_TYPE_PRIMARY)

    companion object {
        private const val SUBSCRIPTIONS = "hid-subscriptions-v1"
        private const val RADIO_GENERATION = "radio-generation"
        private const val NOTIFICATION_DRAIN_MS = 750L
        private val SERVICE_CHANGE_PROBE = UUID.fromString("56ddfe86-3766-465c-94dc-4ab526983731")
        private val SERVICE_CHANGE_MARKER = UUID.fromString("a96f78e3-8121-4919-8d95-1d751cf567b5")

        fun forgetSubscriptions(context: Context, addresses: Set<String>) {
            val editor = context.getSharedPreferences(SUBSCRIPTIONS, Context.MODE_PRIVATE).edit()
            for (profile in PointerMode.entries.filter { it.lowEnergy }) {
                for (address in addresses) {
                    val key = "${profile.name}/$address"
                    editor.remove(key).remove("$key/layout").remove("$key/boot").remove("$key/radio")
                }
            }
            editor.apply()
        }

        const val TAG = "AuraBleKeyboard"
        const val REPORT_INPUT: Byte = 1
        const val REPORT_OUTPUT: Byte = 2
        const val REPORT_FEATURE: Byte = 3
        const val LAYOUT_FEATURE_PROPERTIES = Characteristic.PROPERTY_READ or Characteristic.PROPERTY_WRITE
        fun uuid(id: String): UUID = UUID.fromString("0000$id-0000-1000-8000-00805f9b34fb")
        val HID = uuid("1812")
        val DEVICE_INFO = uuid("180a")
        val BATTERY_SERVICE = uuid("180f")
        val BATTERY_LEVEL = uuid("2a19")
        val PNP = uuid("2a50")
        val INFO = uuid("2a4a")
        val MAP = uuid("2a4b")
        val CONTROL = uuid("2a4c")
        val REPORT = uuid("2a4d")
        val PROTOCOL = uuid("2a4e")
        val BOOT_INPUT = uuid("2a22")
        val BOOT_OUTPUT = uuid("2a32")
        val BOOT_MOUSE = uuid("2a33")
        val CCC = uuid("2902")
        val REPORT_REF = uuid("2908")
    }
}
