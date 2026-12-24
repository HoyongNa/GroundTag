package ai.groundstudio.tag

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class TagItem(
    val slot: Int,
    val mac: String,
    var name: String,
    var emoji: String,
    var lastLat: Double = 0.0,
    var lastLon: Double = 0.0,
    var lastSeenAt: Long = 0L,
    var zone: Int = TagNative.ZONE_LOST,
    var distM: Float = 0f,
    var proxPct: Int = 0,
    var rssiHat: Float = -90f,
    var alertEnabled: Boolean = true
)

data class DiscoveredBle(
    val mac: String,
    val name: String,
    val rssi: Int,
    val lastSeenMs: Long
)

/**
 * GroundTag BLE + Last-Known GPS + 0x1802 Buzzer Ringer Engine
 * - Feeds raw BLE RSSI packets into 0-GC C11 Kalman Filter (TagNative)
 * - Records phone's GPS coordinates whenever a tag is nearby so departure freezes exact lost location
 * - Rings standard BLE Immediate Alert Service (0x1802 / 0x2A06) buzzers on cheap iTag/Keyfinder hardware
 */
class TagBleEngine(
    private val context: Context,
    private val onItemsUpdated: (List<TagItem>) -> Unit,
    private val onDepartureAlert: (TagItem) -> Unit,
    private val onRingStatus: (String) -> Unit
) {
    companion object {
        private const val PREFS_NAME = "gt_tag_store_v1"
        private const val KEY_ITEMS = "items_json"
        private const val DEPART_TIMEOUT_MS = 12_000L
        private val UUID_IAS = UUID.fromString("00001802-0000-1000-8000-00805f9b34fb")
        private val UUID_ALERT_LEVEL = UUID.fromString("00002a06-0000-1000-8000-00805f9b34fb")
        private val UUID_ITAG_SVC = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb")
        private val UUID_ITAG_CHR = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb")
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val btAdapter: BluetoothAdapter? get() = btManager?.adapter
    private val locManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager

    private val items = ArrayList<TagItem>()
    private val discovered = ConcurrentHashMap<String, DiscoveredBle>()
    private val evalBuf = FloatArray(5)

    @Volatile private var scanning = false
    @Volatile private var highPowerMode = false
    @Volatile private var lastMyLat = 0.0
    @Volatile private var lastMyLon = 0.0

    private var scanner: BluetoothLeScanner? = null
    private var activeGatt: BluetoothGatt? = null

    private val tickRunnable = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            var changed = false
            synchronized(items) {
                for (it in items) {
                    val prevZone = it.zone
                    if (TagNative.loaded) {
                        TagNative.tick(it.slot, now, DEPART_TIMEOUT_MS, evalBuf)
                        it.rssiHat = evalBuf[0]
                        it.distM = evalBuf[1]
                        it.zone = evalBuf[2].toInt()
                        val fireAlert = evalBuf[3] >= 0.5f
                        it.proxPct = evalBuf[4].toInt()
                        if (it.zone != prevZone) changed = true
                        if (fireAlert && it.alertEnabled) {
                            refreshMyLocation()
                            if (lastMyLat != 0.0 && it.lastLat == 0.0) {
                                it.lastLat = lastMyLat
                                it.lastLon = lastMyLon
                            }
                            persistItemsLocked()
                            val snap = it.copy()
                            mainHandler.post { onDepartureAlert(snap) }
                        }
                    }
                }
            }
            if (changed) emitItems()
            mainHandler.postDelayed(this, 1000L)
        }
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult?) {
            if (result == null) return
            val dev = result.device ?: return
            val mac = dev.address ?: return
            val rssi = result.rssi
            val now = System.currentTimeMillis()
            val rawName = try {
                result.scanRecord?.deviceName ?: dev.name
            } catch (_: Throwable) {
                null
            }?.trim().orEmpty()
            val cleanName = rawName.ifEmpty { "BLE 태그 (${mac.takeLast(5)})" }
            discovered[mac] = DiscoveredBle(mac, cleanName, rssi, now)

            var matched = false
            synchronized(items) {
                val item = items.firstOrNull { it.mac.equals(mac, ignoreCase = true) }
                if (item != null) {
                    matched = true
                    if (TagNative.loaded) {
                        TagNative.onRssi(item.slot, rssi.toFloat(), now, evalBuf)
                        item.rssiHat = evalBuf[0]
                        item.distM = evalBuf[1]
                        item.zone = evalBuf[2].toInt()
                        item.proxPct = evalBuf[4].toInt()
                    } else {
                        item.rssiHat = rssi.toFloat()
                        item.zone = if (rssi > -68) TagNative.ZONE_IMMEDIATE else TagNative.ZONE_NEAR
                        item.proxPct = ((rssi + 95) * 2).coerceIn(0, 100)
                    }
                    item.lastSeenAt = now
                    refreshMyLocation()
                    if (lastMyLat != 0.0) {
                        item.lastLat = lastMyLat
                        item.lastLon = lastMyLon
                    }
                }
            }
            if (matched) emitItems()
        }
    }

    init {
        if (TagNative.loaded) TagNative.resetAll()
        loadItems()
    }

    fun getItemsSnapshot(): List<TagItem> = synchronized(items) { items.map { it.copy() } }

    fun getMyLocation(): Pair<Double, Double> {
        refreshMyLocation()
        return Pair(lastMyLat, lastMyLon)
    }

    fun getDiscoveredDevices(): List<DiscoveredBle> {
        val now = System.currentTimeMillis()
        return discovered.values
            .filter { now - it.lastSeenMs <= 15_000L }
            .sortedByDescending { it.rssi }
            .take(12)
    }

    fun hasBlePermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
                context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun requiredPermissions(): Array<String> {
        val list = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            list.add(Manifest.permission.BLUETOOTH_SCAN)
            list.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        list.add(Manifest.permission.ACCESS_FINE_LOCATION)
        list.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        return list.toTypedArray()
    }

    @SuppressLint("MissingPermission")
    fun startScan(highPower: Boolean = false) {
        highPowerMode = highPower
        mainHandler.removeCallbacks(tickRunnable)
        mainHandler.postDelayed(tickRunnable, 1000L)
        if (!hasBlePermissions()) return
        val adapter = btAdapter ?: return
        if (!adapter.isEnabled) return
        val sc = adapter.bluetoothLeScanner ?: return
        stopScanOnly()
        try {
            val settings = ScanSettings.Builder()
                .setScanMode(if (highPower) ScanSettings.SCAN_MODE_LOW_LATENCY else ScanSettings.SCAN_MODE_BALANCED)
                .build()
            sc.startScan(null, settings, scanCallback)
            scanner = sc
            scanning = true
        } catch (_: Throwable) {}
    }

    @SuppressLint("MissingPermission")
    private fun stopScanOnly() {
        if (!scanning) return
        scanning = false
        try { scanner?.stopScan(scanCallback) } catch (_: Throwable) {}
    }

    fun stopAll() {
        mainHandler.removeCallbacks(tickRunnable)
        stopScanOnly()
        try { activeGatt?.close() } catch (_: Throwable) {}
        activeGatt = null
        synchronized(items) { persistItemsLocked() }
    }

    fun upsertItem(mac: String, name: String, emoji: String): TagItem {
        val cleanMac = mac.trim().uppercase()
        val cleanName = name.trim().ifEmpty { "내 물건" }.take(20)
        val cleanEmoji = emoji.trim().ifEmpty { "☂" }
        refreshMyLocation()
        val result: TagItem
        synchronized(items) {
            val existing = items.firstOrNull { it.mac.equals(cleanMac, ignoreCase = true) }
            if (existing != null) {
                existing.name = cleanName
                existing.emoji = cleanEmoji
                result = existing.copy()
            } else {
                val used = items.map { it.slot }.toSet()
                val freeSlot = (0 until 16).firstOrNull { it !in used } ?: 0
                if (TagNative.loaded) TagNative.resetSlot(freeSlot, -59f)
                val created = TagItem(
                    slot = freeSlot,
                    mac = cleanMac,
                    name = cleanName,
                    emoji = cleanEmoji,
                    lastLat = lastMyLat,
                    lastLon = lastMyLon,
                    lastSeenAt = System.currentTimeMillis(),
                    zone = TagNative.ZONE_NEAR,
                    distM = 1.5f,
                    proxPct = 65
                )
                items.add(0, created)
                result = created.copy()
            }
            persistItemsLocked()
        }
        emitItems()
        return result
    }

    fun removeItem(mac: String) {
        synchronized(items) {
            val removed = items.firstOrNull { it.mac.equals(mac, ignoreCase = true) }
            if (removed != null) {
                if (TagNative.loaded) TagNative.resetSlot(removed.slot, -59f)
                items.remove(removed)
                persistItemsLocked()
            }
        }
        emitItems()
    }

    @SuppressLint("MissingPermission")
    fun ringTagBuzzer(mac: String) {
        if (!hasBlePermissions()) {
            onRingStatus("블루투스 권한을 허용해 주세요")
            return
        }
        val adapter = btAdapter
        if (adapter == null || !adapter.isEnabled) {
            onRingStatus("휴대폰 블루투스를 켜주세요")
            return
        }
        try { activeGatt?.close() } catch (_: Throwable) {}
        activeGatt = null
        try {
            val dev = adapter.getRemoteDevice(mac.uppercase())
            onRingStatus("태그에 소리 신호 보내는 중...")
            val cb = object : BluetoothGattCallback() {
                override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                    if (newState == BluetoothProfile.STATE_CONNECTED) {
                        try { gatt.discoverServices() } catch (_: Throwable) {}
                    } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                        try { gatt.close() } catch (_: Throwable) {}
                        if (activeGatt === gatt) activeGatt = null
                    }
                }

                override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                    val iasChar = gatt.getService(UUID_IAS)?.getCharacteristic(UUID_ALERT_LEVEL)
                    val itagChar = gatt.getService(UUID_ITAG_SVC)?.getCharacteristic(UUID_ITAG_CHR)
                    val target: BluetoothGattCharacteristic? = iasChar ?: itagChar
                    if (target != null) {
                        try {
                            val payload = byteArrayOf(0x02) // High Alert Buzzer!
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                gatt.writeCharacteristic(target, payload, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
                            } else {
                                @Suppress("DEPRECATION")
                                target.value = payload
                                @Suppress("DEPRECATION")
                                gatt.writeCharacteristic(target)
                            }
                            onRingStatus("🔊 태그에서 소리가 울리고 있어요!")
                            mainHandler.postDelayed({
                                try {
                                    val stop = byteArrayOf(0x00)
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        gatt.writeCharacteristic(target, stop, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
                                    } else {
                                        @Suppress("DEPRECATION")
                                        target.value = stop
                                        @Suppress("DEPRECATION")
                                        gatt.writeCharacteristic(target)
                                    }
                                    gatt.disconnect()
                                } catch (_: Throwable) {}
                            }, 3500L)
                        } catch (_: Throwable) {
                            onRingStatus("거리 레이더로 가까이 다가가 보세요")
                        }
                    } else {
                        onRingStatus("스피커 없는 기기예요 · 초록 레이더로 찾아보세요")
                        try { gatt.disconnect() } catch (_: Throwable) {}
                    }
                }
            }
            activeGatt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                dev.connectGatt(context, false, cb, android.bluetooth.BluetoothDevice.TRANSPORT_LE)
            } else {
                dev.connectGatt(context, false, cb)
            }
        } catch (_: Throwable) {
            onRingStatus("신호 거리 레이더로 찾아보세요")
        }
    }

    @SuppressLint("MissingPermission")
    private fun refreshMyLocation() {
        val lm = locManager ?: return
        val hasLoc = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasLoc) return
        try {
            var best: Location? = null
            for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
                val loc = try { lm.getLastKnownLocation(p) } catch (_: Throwable) { null } ?: continue
                if (best == null || loc.time > best.time) best = loc
            }
            if (best != null) {
                lastMyLat = best.latitude
                lastMyLon = best.longitude
            }
        } catch (_: Throwable) {}
    }

    private fun emitItems() {
        val snap = getItemsSnapshot()
        mainHandler.post { onItemsUpdated(snap) }
    }

    private fun loadItems() {
        try {
            val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_ITEMS, "[]") ?: "[]"
            val arr = JSONArray(raw)
            synchronized(items) {
                items.clear()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val slot = o.optInt("slot", i).coerceIn(0, 15)
                    val mac = o.optString("mac", "")
                    if (mac.isEmpty()) continue
                    if (TagNative.loaded) TagNative.resetSlot(slot, -59f)
                    items.add(
                        TagItem(
                            slot = slot,
                            mac = mac,
                            name = o.optString("name", "내 물건"),
                            emoji = o.optString("emoji", "☂"),
                            lastLat = o.optDouble("lat", 0.0),
                            lastLon = o.optDouble("lon", 0.0),
                            lastSeenAt = o.optLong("seen", 0L),
                            zone = TagNative.ZONE_LOST,
                            alertEnabled = o.optBoolean("alert", true)
                        )
                    )
                }
            }
        } catch (_: Throwable) {}
    }

    private fun persistItemsLocked() {
        try {
            val arr = JSONArray()
            for (it in items) {
                arr.put(
                    JSONObject()
                        .put("slot", it.slot)
                        .put("mac", it.mac)
                        .put("name", it.name)
                        .put("emoji", it.emoji)
                        .put("lat", it.lastLat)
                        .put("lon", it.lastLon)
                        .put("seen", it.lastSeenAt)
                        .put("alert", it.alertEnabled)
                )
            }
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ITEMS, arr.toString())
                .apply()
        } catch (_: Throwable) {}
    }
}
