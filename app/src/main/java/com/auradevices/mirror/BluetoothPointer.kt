package com.auradevices.mirror

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.util.Log

@SuppressLint("MissingPermission")
internal class BluetoothPointer(
    private val context: Context,
    private val canSendPointer: () -> Boolean,
    private val acceptsConnection: (BluetoothDevice) -> Boolean = { true },
    private val onStatus: (String) -> Unit,
) {
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    private var proxy: BluetoothHidDevice? = null
    private var proxyPending = false
    private var requestedMode: PointerMode? = null
    private var registering = false
    private var registered = false
    private var unregistering = false
    private var selected: BluetoothDevice? = null
    private var latestReport: ByteArray? = null
    private var releaseReport: ByteArray? = null
    private var bootHost: BluetoothDevice? = null
    private var pressedKey: BluetoothDevice? = null
    private var ble: BleKeyboardPeripheral? = null
    private var sharedBleProfile = false
    private var bleRegistered = false
    private var leAbsoluteMouse = false
    private val developerBuild = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    val usesLeAbsoluteMouse: Boolean get() = mode?.leAbsoluteMouse == true && leAbsoluteMouse &&
        selected?.let { !canUseRelativeCompatibility(it) } != false
    private var closed = false
    var targetGeneration = 0
        private set

    val mode: PointerMode? get() = requestedMode.takeIf { registered }
    private val classicMode: PointerMode? get() = mode?.takeUnless { it.lowEnergy }
    val requestedProfile: PointerMode? get() = requestedMode
    fun localDeviceName(): String? = if (hasPermission()) adapter?.name?.takeIf { it.isNotBlank() } else null
    fun bluetoothEnabled(): Boolean? = adapter?.takeIf { hasPermission() }?.isEnabled
    val inputPointerMode: PointerMode?
        get() = if (usesLeAbsoluteMouse) PointerMode.ABSOLUTE else mode
    val hasTarget: Boolean get() = selected != null && registered
    val keyboardTargetAddress: String? get() = selected?.address
    val canPoint: Boolean
        get() {
            val currentMode = mode ?: return false
            val target = selected ?: return false
            if (!currentMode.hasPointer || (bootHost == target && !currentMode.relative)) return false
            return !currentMode.lowEnergy || hasBlePointer(target)
        }
    val canType: Boolean
        get() {
            val mode = mode ?: return false
            val target = selected ?: return false
            return mode.withKeyboard && (!mode.lowEnergy || ble?.canType(target) == true)
        }

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, service: BluetoothProfile) {
            proxyPending = false
            val hid = service as? BluetoothHidDevice ?: return
            if (closed) {
                adapter?.closeProfileProxy(profile, hid)
                return
            }
            proxy = hid
            registerIfRequested()
        }

        override fun onServiceDisconnected(profile: Int) {
            proxy = null
            proxyPending = false
            unregistering = false
            if (requestedMode?.lowEnergy == true) return
            resetRegistration()
            status("Bluetooth HID 서비스 연결이 끝났습니다.")
        }
    }

    private val hidCallback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, isRegistered: Boolean) {
            if (!isRegistered) {
                val wasUnregistering = unregistering
                unregistering = false
                if (requestedMode?.lowEnergy == true) return
                if (wasUnregistering) {
                    registerIfRequested()
                    return
                }
                if (requestedMode == null) return
                resetRegistration()
                status("HID 등록이 해제됐습니다. 다시 사용하려면 포인터를 등록하세요.")
                return
            }
            if (unregistering) return
            if (requestedMode == null || requestedMode?.lowEnergy == true || closed) {
                if (hasPermission()) unregistering = proxy?.unregisterApp() == true
                return
            }
            registering = false
            registered = true
            status("포인터 등록 완료. 원본 기기의 기본 설정에서 페어링하고 전송 대상을 선택하세요.")
        }

        override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
            if (classicMode == null) return
            if (state == BluetoothProfile.STATE_CONNECTED) {
                if (!acceptsConnection(device)) {
                    proxy?.disconnect(device)
                    return
                }
                status("포인터 기기가 연결됐습니다. 전송 대상을 선택하세요.")
            } else if (state == BluetoothProfile.STATE_DISCONNECTED && device == selected) {
                selected = null
                targetGeneration++
                latestReport = null
                releaseReport = null
                status("전송 대상이 연결 해제됐습니다.")
            }
            if (state == BluetoothProfile.STATE_DISCONNECTED && bootHost == device) bootHost = null
            if (state == BluetoothProfile.STATE_DISCONNECTED && pressedKey == device) pressedKey = null
        }

        override fun onGetReport(device: BluetoothDevice, type: Byte, id: Byte, bufferSize: Int) {
            if (!hasPermission()) return
            val registeredMode = classicMode ?: return
            val empty = PointerReports.position(registeredMode, false, ProbePoint(0.5f, 0.5f))
            val report = if (device == selected) latestReport ?: empty else empty
            val pointerId = if (bootHost == device) PointerReports.POINTER_REPORT_ID else registeredMode.pointerReportId
            when {
                type == BluetoothHidDevice.REPORT_TYPE_INPUT && registeredMode.hasPointer &&
                    id.toInt() == pointerId && (bootHost != device || registeredMode.relative) ->
                    proxy?.replyReport(device, type, id, if (bootHost == device) report.copyOf(3) else report)
                type == BluetoothHidDevice.REPORT_TYPE_INPUT && registeredMode.withKeyboard &&
                    id.toInt() == keyboardReportId(registeredMode, device) ->
                    proxy?.replyReport(device, type, id, KeyboardReports.neutral)
                type == BluetoothHidDevice.REPORT_TYPE_FEATURE && registeredMode.digitizer &&
                    id.toInt() == PointerReports.TOUCH_CAPABILITY_REPORT_ID ->
                    proxy?.replyReport(device, type, id, byteArrayOf(1))
                else -> proxy?.reportError(device, BluetoothHidDevice.ERROR_RSP_UNSUPPORTED_REQ)
            }
        }

        override fun onSetProtocol(device: BluetoothDevice, protocol: Byte) {
            val registeredMode = classicMode ?: return
            if (protocol == BluetoothHidDevice.PROTOCOL_BOOT_MODE) bootHost = device
            else if (bootHost == device) bootHost = null
            Log.i("AuraMirrorProbe", "HID protocol mode $protocol, ${registeredMode.name}")
        }

        override fun onSetReport(device: BluetoothDevice, type: Byte, id: Byte, data: ByteArray) {
            if (!hasPermission()) return
            val currentMode = classicMode ?: return
            val keyboardLeds = currentMode.withKeyboard && type == BluetoothHidDevice.REPORT_TYPE_OUTPUT &&
                id.toInt() == keyboardReportId(currentMode, device) && data.size == 1
            if (keyboardLeds) Log.i("AuraMirrorProbe", "Received keyboard LED report from host")
            proxy?.reportError(device, if (keyboardLeds) BluetoothHidDevice.ERROR_RSP_SUCCESS
                else BluetoothHidDevice.ERROR_RSP_UNSUPPORTED_REQ)
        }
    }

    fun start(
        mode: PointerMode,
        absoluteMouse: Boolean = false,
        declareKeyboardLayout: Boolean = false,
        exposeBattery: Boolean = false,
    ) {
        if (requestedMode != null || closed) return
        if (!hasPermission()) {
            status("근처 기기 권한이 필요합니다.")
            return
        }
        val bluetooth = adapter
        if (bluetooth == null || !bluetooth.isEnabled) {
            status("AURA의 Bluetooth를 켜고 다시 시도하세요.")
            return
        }
        requestedMode = mode
        leAbsoluteMouse = mode.keyboardFirst || (mode.leAbsoluteMouse && absoluteMouse)
        status("${mode.displayName} 포인터 등록 중…")
        if (mode.lowEnergy) {
            startBle(mode, declareKeyboardLayout, exposeBattery)
        } else if (proxy != null) {
            registerIfRequested()
        } else if (!proxyPending) {
            proxyPending = bluetooth.getProfileProxy(context, profileListener, BluetoothProfile.HID_DEVICE)
            if (!proxyPending) {
                resetRegistration()
                status("이 기기에서 Bluetooth HID Device 프로필을 열 수 없습니다.")
            }
        }
    }

    private fun startBle(mode: PointerMode, declareKeyboardLayout: Boolean, exposeBattery: Boolean) {
        val shared = mode == PointerMode.mirrorBleInput && !declareKeyboardLayout && exposeBattery
        if (shared && sharedBleProfile) {
            registered = bleRegistered
            if (registered) status("저전력 키보드 등록 완료. 기존 Bluetooth 연결을 확인합니다.")
            return
        }
        closeBle()
        sharedBleProfile = shared
        val peripheral = BleKeyboardPeripheral(context, mode, declareKeyboardLayout, exposeBattery, acceptsConnection, { available ->
            bleRegistered = available
            if (!available) {
                ble = null
                sharedBleProfile = false
            }
            if (requestedMode == mode) {
                registered = available
                if (!available) resetRegistration()
            }
        }, onPeerChanged@{ device, available ->
            if (requestedMode != mode) return@onPeerChanged
            if (available) status("저전력 키보드가 연결됐습니다.")
            else if (selected == device) {
                selected = null
                pressedKey = null
                latestReport = null
                releaseReport = null
                targetGeneration++
                status("저전력 키보드 전송 대상이 끊겼습니다.")
            } else if (mode.iPadComposite) {
                status("저전력 입력 연결 상태가 바뀌었습니다.")
            }
        }, { message ->
            if (requestedMode == mode || (requestedMode == null && ble == null)) status(message)
        })
        ble = peripheral
        peripheral.start()
    }

    private fun registerIfRequested() {
        val mode = requestedMode ?: return
        if (mode.lowEnergy) return
        val hid = proxy ?: return
        if (registered || registering || unregistering) return
        if (!hasPermission()) {
            resetRegistration()
            status("근처 기기 권한이 필요합니다.")
            return
        }
        val sdp = BluetoothHidDeviceAppSdpSettings(
            mode.bluetoothName,
            "AURA Mirror input probe",
            "AURA Device Mirror",
            when {
                !mode.hasPointer -> BluetoothHidDevice.SUBCLASS1_KEYBOARD
                mode.withKeyboard -> BluetoothHidDevice.SUBCLASS1_COMBO
                else -> BluetoothHidDevice.SUBCLASS1_MOUSE
            },
            PointerReports.descriptor(mode),
        )
        registering = hid.registerApp(sdp, null, null, context.mainExecutor, hidCallback)
        if (!registering) {
            resetRegistration()
            status("HID 등록 요청이 거부됐습니다. 다른 포인터 앱을 닫고 다시 시도하세요.")
        }
    }

    fun connectedDevices(): List<BluetoothDevice> = if (registered && hasPermission()) {
        if (mode?.lowEnergy == true) ble?.connectedDevices().orEmpty()
        else proxy?.connectedDevices.orEmpty().filter(acceptsConnection)
    } else {
        emptyList()
    }

    fun hasBleKeyboard(device: BluetoothDevice): Boolean = ble?.canType(device) == true

    private fun canUseRelativeCompatibility(device: BluetoothDevice) = developerBuild &&
        mode == PointerMode.mirrorBleInput && leAbsoluteMouse && ble?.canPoint(device, true) != true &&
        ble?.canPoint(device, false) == true

    val usesRelativeCompatibility: Boolean get() = selected?.let(::canUseRelativeCompatibility) == true

    fun hasBlePointer(device: BluetoothDevice): Boolean =
        ble?.canPoint(device, leAbsoluteMouse) == true || canUseRelativeCompatibility(device)

    fun hasBleKeyboardAndPointer(device: BluetoothDevice): Boolean = hasBleKeyboard(device) && hasBlePointer(device)

    fun linkedBleDevices(): List<BluetoothDevice> =
        if (mode?.lowEnergy == true && hasPermission()) ble?.linkedDevices().orEmpty() else emptyList()

    fun pairedDevices(): List<BluetoothDevice> = if (registered && hasPermission()) {
        adapter?.bondedDevices.orEmpty().toList()
    } else {
        emptyList()
    }

    fun bondedAddresses(): Set<String> = if (hasPermission()) {
        adapter?.bondedDevices.orEmpty().mapTo(mutableSetOf()) { it.address }
    } else {
        emptySet()
    }

    fun connect(device: BluetoothDevice) {
        if (registered && hasPermission() && acceptsConnection(device)) {
            if (mode?.lowEnergy == true) {
                status("원본 기기의 Bluetooth 설정에서 저전력 키보드를 연결하세요.")
            } else if (proxy?.connect(device) == true) {
                status("포인터 연결 요청. 원본 기기에 페어링 창이 뜨면 확인하세요.")
            } else {
                status("포인터를 연결할 수 없습니다. 원본 기기의 Bluetooth 목록에서 연결하세요.")
            }
        }
    }

    fun reconnect(device: BluetoothDevice, leOnly: Boolean = false) {
        if (!registered || !hasPermission() || !acceptsConnection(device) ||
            device.bondState != BluetoothDevice.BOND_BONDED) return
        if (mode?.lowEnergy == true) ble?.reconnect(device, leOnly)
        else if (leOnly) return
        else proxy?.connect(device)
    }

    fun hasEstablishedLeLink(device: BluetoothDevice): Boolean =
        mode == PointerMode.mirrorBleInput && ble?.hasEstablishedLeLink(device) == true

    fun requestBleServiceChange(device: BluetoothDevice): Boolean =
        mode == PointerMode.mirrorBleInput && ble?.requestServiceChange(device) == true

    fun refreshSelectedBleInput(): Boolean =
        selected?.let(::requestBleServiceChange) == true

    fun forgetBleInput(addresses: Set<String>) {
        disconnectPeers { it.address in addresses }
        BleKeyboardPeripheral.forgetSubscriptions(context, addresses)
    }

    fun refreshBleAdvertising(restart: Boolean = false): Boolean =
        registered && mode?.lowEnergy == true && hasPermission() && adapter?.isEnabled == true &&
            ble?.refreshAdvertising(restart) == true

    fun select(device: BluetoothDevice, label: String) {
        if (device !in connectedDevices()) {
            status("기기가 연결되어 있지 않습니다.")
            return
        }
        release()
        if (!releaseKey(discardPendingPress = true)) {
            recoverFailedRelease()
            if (device !in connectedDevices()) return
        }
        selected = device
        targetGeneration++
        latestReport = null
        status("$label 기기로 입력을 전송합니다.")
    }

    fun clearTarget() {
        release()
        if (!releaseKey(discardPendingPress = true)) {
            recoverFailedRelease()
            return
        }
        if (selected == null) return
        selected = null
        targetGeneration++
        latestReport = null
        status("Bluetooth 입력 대상을 다시 선택하세요.")
    }

    fun disconnectPeers(shouldDisconnect: (BluetoothDevice) -> Boolean) {
        if (!hasPermission() || adapter?.isEnabled != true) return
        ble?.disconnectPeers(shouldDisconnect)
        proxy?.let { hid ->
            val states = intArrayOf(BluetoothProfile.STATE_CONNECTED, BluetoothProfile.STATE_CONNECTING)
            hid.getDevicesMatchingConnectionStates(states).orEmpty().filter(shouldDisconnect).forEach(hid::disconnect)
        }
    }

    fun send(report: ByteArray, neutral: ByteArray? = null): Boolean {
        if (!canSendPointer()) return false
        val target = selected ?: return false
        if (!registered || !hasPermission()) return false
        val mode = mode ?: return false
        if (!mode.hasPointer || (bootHost == target && !mode.relative)) return false
        if (mode.lowEnergy && !hasBlePointer(target)) {
            status("이 기기가 포인터 보고서를 구독하지 않았습니다.")
            return false
        }
        val sent = sendPointerReport(target, mode, report)
        if (sent) {
            latestReport = report
            releaseReport = neutral
        } else {
            release()
            selected = null
            targetGeneration++
            status("전송에 실패했습니다. 연결과 대상을 다시 확인하세요.")
        }
        return sent
    }

    fun pressKey(
        stroke: KeyboardReports.Stroke,
        continuePress: Boolean = false,
        completed: ((Boolean) -> Unit)? = null,
    ): Boolean {
        val target = selected ?: return false
        val currentMode = mode ?: return false
        val expectedKey = if (continuePress) target else null
        if (!canType || pressedKey != expectedKey || !hasPermission()) return false
        if (stroke.globe && currentMode != PointerMode.LE_IPAD_GLOBE) return false
        if (!sendKeyReport(currentMode, target, stroke.report(), completed)) return false
        pressedKey = target
        return true
    }

    fun releaseKey(discardPendingPress: Boolean = false, completed: ((Boolean) -> Unit)? = null): Boolean {
        val target = pressedKey
        if (target == null) {
            completed?.let { context.mainExecutor.execute { it(true) } }
            return true
        }
        pressedKey = null
        val currentMode = mode ?: return false
        if (!hasPermission()) return false
        if (discardPendingPress) ble?.discardQueuedKeyPresses(target)
        return sendKeyReport(currentMode, target, KeyboardReports.neutral, completed)
    }

    private fun sendKeyReport(
        mode: PointerMode,
        target: BluetoothDevice,
        report: ByteArray,
        completed: ((Boolean) -> Unit)?,
    ): Boolean {
        if (mode.lowEnergy) return ble?.sendKey(target, report, completed) == true
        val sent = proxy?.sendReport(target, keyboardReportId(mode, target), report) == true
        if (sent) completed?.let { context.mainExecutor.execute { it(true) } }
        return sent
    }

    private fun keyboardReportId(mode: PointerMode, target: BluetoothDevice): Int {
        return if (bootHost == target) PointerReports.KEYBOARD_REPORT_ID else mode.keyboardReportId
    }

    fun release() {
        val target = selected
        val neutral = releaseReport
        releaseReport = null
        val currentMode = mode
        if (target != null && neutral != null && currentMode != null && hasPermission()) {
            sendPointerReport(target, currentMode, neutral)
            latestReport = neutral
        }
    }

    fun recoverFailedRelease() {
        val peripheral = ble
        if (mode?.lowEnergy == true && peripheral != null) {
            val target = selected ?: return
            peripheral.disconnectPeers { it == target }
        } else stop()
    }

    private fun sendPointerReport(target: BluetoothDevice, mode: PointerMode, report: ByteArray): Boolean {
        return if (mode.lowEnergy) {
            val absolute = mode.leAbsoluteMouse && report.size == PointerReports.ABSOLUTE_MOUSE_REPORT_SIZE
            ble?.sendPointer(target, report, absolute) == true
        } else if (bootHost == target) {
            mode.relative && proxy?.sendReport(target, PointerReports.POINTER_REPORT_ID, report.copyOf(3)) == true
        } else {
            proxy?.sendReport(target, mode.pointerReportId, report) == true
        }
    }

    fun toggleLeMouseCoordinates() {
        if (mode != PointerMode.LE_MOUSE_KEYBOARD) {
            status("저전력 마우스와 키보드 모드에서 좌표 방식을 바꿀 수 있습니다.")
            return
        }
        release()
        leAbsoluteMouse = !leAbsoluteMouse
        status(if (leAbsoluteMouse) "저전력 마우스 · 절대 좌표" else "저전력 마우스 · 상대 좌표")
    }

    fun stopForProfileChange(nextMode: PointerMode) {
        // Both production profiles can be registered together. Reuse the LE service on return
        // so the iPad's saved handles remain valid while the classic profile is selected.
        val keepSharedBle = sharedBleProfile && when (requestedMode) {
            PointerMode.mirrorBleInput -> nextMode == PointerMode.RELATIVE_KEYBOARD
            PointerMode.RELATIVE_KEYBOARD -> nextMode == PointerMode.mirrorBleInput
            else -> false
        }
        stop(keepSharedBle)
    }

    fun stop() = stop(keepSharedBle = false)

    private fun stop(keepSharedBle: Boolean) {
        release()
        releaseKey()
        val hadRequest = requestedMode != null
        val shouldUnregister = requestedMode?.lowEnergy != true && (registered || registering)
        if (!keepSharedBle) closeBle()
        resetRegistration()
        if (shouldUnregister && hasPermission()) unregistering = proxy?.unregisterApp() == true
        if (hadRequest || shouldUnregister) status("포인터 전송을 중지했습니다.")
    }

    private fun closeBle() {
        ble?.close()
        ble = null
        bleRegistered = false
        sharedBleProfile = false
    }

    fun close() {
        closed = true
        stop()
        proxy?.let { adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, it) }
        proxy = null
    }

    private fun resetRegistration() {
        requestedMode = null
        registering = false
        registered = false
        selected = null
        targetGeneration++
        bootHost = null
        pressedKey = null
        leAbsoluteMouse = false
        latestReport = null
        releaseReport = null
    }

    private fun hasPermission() = context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
        PackageManager.PERMISSION_GRANTED

    private fun status(text: String) {
        Log.i("AuraMirrorProbe", if (selected == null) text else "HID target selected")
        onStatus(text)
    }
}
