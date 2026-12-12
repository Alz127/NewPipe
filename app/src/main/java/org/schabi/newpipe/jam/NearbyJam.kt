// SPDX-License-Identifier: GPL-3.0-or-later
@file:Suppress("DEPRECATION")

package org.schabi.newpipe.jam

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import java.util.UUID

private val serviceId = ParcelUuid.fromString("03da5876-6539-41ff-95b7-399095a4a77d")
private val inviteId = UUID.fromString("91e23f07-c17b-4e6f-a60c-61ed566413d1")
private val main = Handler(Looper.getMainLooper())

/** The separate nearby invitation authorizes a controller without exposing the host token. */
@SuppressLint("MissingPermission")
internal class JamAdvertiser(private val context: Context) {
    private val manager get() = context.getSystemService(BluetoothManager::class.java)
    private var server: BluetoothGattServer? = null
    private var advertisement: AdvertiseCallback? = null
    private var generation = 0

    fun start(invite: JamInvite, nearbyKey: String, status: (Boolean, String) -> Unit) {
        stop()
        val owner = generation
        val data = (invite.link + "\n" + nearbyKey).toByteArray(Charsets.UTF_8)
        require(data.size <= 512) { "This server address is too long for Bluetooth. Share the link instead." }
        val adapter = manager?.adapter
        require(adapter?.isEnabled == true) { "Turn on Bluetooth to share your Jam nearby." }
        val advertiser = requireNotNull(adapter.bluetoothLeAdvertiser) { "This phone cannot advertise nearby Jams." }
        fun fail() {
            if (owner != generation) return
            stop()
            status(false, "Nearby sharing stopped. Check Bluetooth and try again.")
        }
        val callback = object : BluetoothGattServerCallback() {
            override fun onServiceAdded(result: Int, service: BluetoothGattService) {
                main.post {
                    if (owner != generation) return@post
                    if (result != BluetoothGatt.GATT_SUCCESS) {
                        fail()
                        return@post
                    }
                    val cb = object : AdvertiseCallback() {
                        override fun onStartSuccess(settings: AdvertiseSettings) {
                            if (owner == generation) status(true, "Nearby devices can find this Jam.")
                        }
                        override fun onStartFailure(errorCode: Int) = fail()
                    }
                    advertisement = cb
                    val packet = AdvertiseData.Builder().addServiceData(serviceId, byteArrayOf(1) + invite.code.toByteArray(Charsets.US_ASCII)).build()
                    val settings = AdvertiseSettings.Builder().setConnectable(true)
                        .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED).build()
                    runCatching {
                        val nameFits = (adapter.name?.toByteArray(Charsets.UTF_8)?.size ?: 0) in 1..26
                        val scanResponse = AdvertiseData.Builder().setIncludeDeviceName(nameFits).build()
                        advertiser.startAdvertising(settings, packet, scanResponse, cb)
                    }.onFailure { fail() }
                }
            }

            override fun onCharacteristicReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic) {
                main.post {
                    if (owner != generation) return@post
                    val valid = characteristic.uuid == inviteId && offset in 0..data.size
                    runCatching {
                        server?.sendResponse(
                            device,
                            requestId,
                            if (valid) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_INVALID_OFFSET,
                            offset,
                            if (valid) data.copyOfRange(offset, data.size) else null
                        )
                    }
                }
            }
        }
        server = requireNotNull(manager.openGattServer(context, callback)) { "Bluetooth sharing is unavailable." }
        val service = BluetoothGattService(serviceId.uuid, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        service.addCharacteristic(BluetoothGattCharacteristic(inviteId, BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ))
        check(server?.addService(service) == true) { "Could not start nearby sharing." }
    }

    fun stop() {
        generation++
        advertisement?.let { runCatching { manager?.adapter?.bluetoothLeAdvertiser?.stopAdvertising(it) } }
        advertisement = null
        runCatching { server?.close() }
        server = null
    }
}

@SuppressLint("MissingPermission")
internal class JamScanner(private val context: Context, private val changed: () -> Unit) {
    data class Found(val device: BluetoothDevice, val code: String, val name: String?)
    val rooms = linkedMapOf<String, Found>()
    var status = ""
        private set
    private var scan: ScanCallback? = null
    private var gatt: BluetoothGatt? = null
    private var generation = 0
    private val stopScan = Runnable {
        stop()
        status = if (rooms.isEmpty()) "No nearby Jams found." else "Choose a Jam to control."
        changed()
    }
    private val timeout = Runnable { fail("The host did not respond. Try scanning again.") }

    private fun fail(reason: String) {
        stop()
        status = reason
        changed()
    }

    fun start() {
        stop()
        rooms.clear()
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        require(adapter?.isEnabled == true) { "Turn on Bluetooth to find nearby Jams." }
        val scanner = requireNotNull(adapter.bluetoothLeScanner) { "Bluetooth scanning is unavailable." }
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (scan !== this) return
                val bytes = result.scanRecord?.getServiceData(serviceId) ?: return
                if (bytes.size != 6 || bytes[0] != 1.toByte()) return
                val code = String(bytes, 1, 5, Charsets.US_ASCII)
                if (!JamInvite.codes.matches(code)) return
                val key = result.device.address
                val found = Found(result.device, code, result.scanRecord?.deviceName ?: rooms[key]?.name)
                if (rooms[key] == found) return
                rooms[key] = found
                changed()
            }
            override fun onScanFailed(errorCode: Int) {
                if (scan === this) fail("Bluetooth scan failed ($errorCode). Try again.")
            }
        }
        scan = callback
        scanner.startScan(
            listOf(ScanFilter.Builder().setServiceData(serviceId, byteArrayOf(1)).build()),
            ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
            callback
        )
        status = "Looking for nearby Jams…"
        main.postDelayed(stopScan, 15000)
        changed()
    }

    fun read(found: Found, joined: (JamInvite, String) -> Unit) {
        stop()
        val owner = generation
        fun callback(block: () -> Unit) {
            main.post { if (generation == owner) runCatching(block).onFailure { fail(it.message ?: "Bluetooth connection failed.") } }
        }
        val events = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(connection: BluetoothGatt, result: Int, newState: Int) = callback {
                check(result == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED && connection.discoverServices()) { "Could not connect to this Jam." }
            }
            override fun onServicesDiscovered(connection: BluetoothGatt, result: Int) = callback {
                val characteristic = connection.getService(serviceId.uuid)?.getCharacteristic(inviteId)
                check(result == BluetoothGatt.GATT_SUCCESS && characteristic != null && connection.readCharacteristic(characteristic)) { "This Jam is no longer available." }
            }
            private fun received(value: ByteArray?, result: Int) = callback {
                check(result == BluetoothGatt.GATT_SUCCESS && value != null) { "Could not read the Jam invitation." }
                val parts = value.toString(Charsets.UTF_8).split('\n')
                require(parts.size == 2 && Regex("[A-Za-z0-9_-]{32}").matches(parts[1])) { "Invalid nearby invitation." }
                val invite = JamInvite.fromLink(parts[0])
                require(invite.code == found.code) { "The host changed rooms. Scan again." }
                stop()
                status = ""
                joined(invite, parts[1])
            }
            override fun onCharacteristicRead(connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic, result: Int) = received(characteristic.value, result)
            override fun onCharacteristicRead(connection: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, result: Int) = received(value, result)
        }
        gatt = requireNotNull(found.device.connectGatt(context, false, events, BluetoothDevice.TRANSPORT_LE))
        status = "Connecting to nearby Jam " + found.code
        main.postDelayed(timeout, 12000)
        changed()
    }

    fun stop() {
        generation++
        main.removeCallbacks(stopScan)
        main.removeCallbacks(timeout)
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        scan?.let { runCatching { adapter?.bluetoothLeScanner?.stopScan(it) } }
        scan = null
        runCatching { gatt?.close() }
        gatt = null
    }
}
