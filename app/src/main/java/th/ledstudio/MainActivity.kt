package th.ledstudio

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import java.util.UUID

class MainActivity : ComponentActivity() {
    private val found = mutableStateListOf<BluetoothDevice>()
    private val characteristics = mutableStateListOf<CharacteristicRow>()
    private var status by mutableStateOf("ยังไม่ได้ค้นหาอุปกรณ์")
    private var connectedName by mutableStateOf("")
    private var scanning = false
    private var gatt: BluetoothGatt? = null
    private val adapter: BluetoothAdapter? by lazy { (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter }
    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r.values.all { it }) startScan() else status = "กรุณาอนุญาต Bluetooth เพื่อใช้งานแอป"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { Surface(Modifier.fillMaxSize()) {
            LedHome(status, connectedName, found.map { DeviceRow(safeName(it), safeAddress(it), it) }, characteristics.toList(),
                onScan = { requestPermissionsAndScan() }, onSelect = { connect(it) }, onDisconnect = { disconnect() })
        } } }
    }

    private fun requestPermissionsAndScan() {
        val needed = if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT) else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        val missing = needed.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) permissionLauncher.launch(missing.toTypedArray()) else startScan()
    }

    @SuppressLint("MissingPermission") private fun startScan() {
        val a = adapter
        if (a == null || !a.isEnabled) { status = "กรุณาเปิด Bluetooth ของโทรศัพท์"; return }
        found.clear(); status = "กำลังค้นหาอุปกรณ์ BLE…"; scanning = true
        a.bluetoothLeScanner?.startScan(scanCallback)
        window.decorView.postDelayed({ if (scanning) { a.bluetoothLeScanner?.stopScan(scanCallback); scanning = false; status = "ค้นหาเสร็จ พบ ${found.size} อุปกรณ์" } }, 12000)
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(type: Int, result: ScanResult) { if (found.none { it.address == result.device.address }) found.add(result.device) }
        override fun onScanFailed(code: Int) { status = "ค้นหาไม่สำเร็จ รหัส $code" }
    }

    @SuppressLint("MissingPermission") private fun connect(device: BluetoothDevice) {
        disconnect(); characteristics.clear(); connectedName = safeName(device); status = "กำลังเชื่อมต่อ ${safeName(device)}…"
        gatt = if (Build.VERSION.SDK_INT >= 23) device.connectGatt(this, false, gattCallback, BluetoothDevice.TRANSPORT_LE) else device.connectGatt(this, false, gattCallback)
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, statusCode: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) { status = "เชื่อมต่อแล้ว กำลังอ่านบริการ BLE…"; g.discoverServices() }
            else if (newState == BluetoothProfile.STATE_DISCONNECTED) { status = "ตัดการเชื่อมต่อ (รหัส $statusCode)"; connectedName = ""; characteristics.clear(); g.close(); if (gatt === g) gatt = null }
        }
        override fun onServicesDiscovered(g: BluetoothGatt, statusCode: Int) {
            characteristics.clear()
            if (statusCode == BluetoothGatt.GATT_SUCCESS) {
                g.services.forEach { service -> service.characteristics.forEach { c ->
                    val p = mutableListOf<String>(); val x = c.properties
                    if ((x and BluetoothGattCharacteristic.PROPERTY_READ) != 0) p.add("อ่าน")
                    if ((x and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) p.add("เขียน")
                    if ((x and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) p.add("เขียนไม่รอ")
                    if ((x and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) p.add("แจ้งเตือน")
                    if ((x and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) p.add("บ่งชี้")
                    characteristics.add(CharacteristicRow(service.uuid.toString(), c.uuid.toString(), p.joinToString(", ").ifBlank { "ไม่มีคุณสมบัติที่รู้จัก" }))
                } }
                status = "เชื่อมต่อแล้ว • พบ ${characteristics.size} ช่องข้อมูล • ยังไม่ส่งคำสั่งใด ๆ"
            } else status = "อ่านบริการไม่สำเร็จ รหัส $statusCode"
        }
    }

    @SuppressLint("MissingPermission") private fun disconnect() { scanning = false; try { gatt?.disconnect(); gatt?.close() } catch (_: Exception) {}; gatt = null; connectedName = ""; characteristics.clear() }
    @SuppressLint("MissingPermission") private fun safeName(d: BluetoothDevice) = try { d.name ?: "อุปกรณ์ไม่ระบุชื่อ" } catch (_: SecurityException) { "อุปกรณ์ BLE" }
    @SuppressLint("MissingPermission") private fun safeAddress(d: BluetoothDevice) = try { d.address } catch (_: SecurityException) { "" }
    override fun onDestroy() { try { adapter?.bluetoothLeScanner?.stopScan(scanCallback) } catch (_: Exception) {}; disconnect(); super.onDestroy() }
}

data class DeviceRow(val name: String, val address: String, val device: BluetoothDevice)
data class CharacteristicRow(val service: String, val uuid: String, val properties: String)

@Composable fun LedHome(status: String, connected: String, devices: List<DeviceRow>, chars: List<CharacteristicRow>, onScan: () -> Unit, onSelect: (BluetoothDevice) -> Unit, onDisconnect: () -> Unit) {
    var message by remember { mutableStateOf("สวัสดีครับ ❤️") }
    var speed by remember { mutableFloatStateOf(50f) }
    var tab by remember { mutableStateOf("ข้อความ") }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("LED Studio TH", style = MaterialTheme.typography.headlineMedium)
        Text("เป้าหมาย: LED 96×16 • Bluetooth LE")
        Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
            Text("ตัวอย่างข้อความ", style = MaterialTheme.typography.titleMedium); Text(message, style = MaterialTheme.typography.headlineSmall)
            Text("ตัวอย่างบนโทรศัพท์ ยังไม่ได้ส่งไปยังป้าย")
        } }
     Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    listOf("ข้อความ", "วาดภาพ", "รูปภาพ").forEach { tabName ->
        FilterChip(
            selected = tab == tabName,
            onClick = { tab = tabName },
            label = { Text(tabName) }
        )
    }
}

when (tab) {
    "ข้อความ" -> {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = message,
                onValueChange = { message = it },
                label = { Text("ข้อความภาษาไทย / English") },
                modifier = Modifier.fillMaxWidth()
            )
            Text("ความเร็ว ${speed.toInt()}%")
            Slider(
                value = speed,
                onValueChange = { speed = it },
                valueRange = 0f..100f
            )
        }
    }
    "วาดภาพ" -> Text("พื้นที่วาดภาพ 96x16 จะพัฒนาในขั้นถัดไป")
    else -> Text("นำเข้ารูปถ่ายและแปลงเป็นพิกเซล 96x16 จะพัฒนาในขั้นถัดไป")
}
        
        }
        Button(onScan, Modifier.fillMaxWidth()) { Text("ค้นหาอุปกรณ์ Bluetooth") }
        Text(status, style = MaterialTheme.typography.bodyMedium)
        if (connected.isNotBlank()) { Text("เชื่อมต่อ: $connected"); OutlinedButton(onDisconnect) { Text("ยกเลิกการเชื่อมต่อ") } }
        Text("อุปกรณ์ที่พบ", style = MaterialTheme.typography.titleMedium)
    LazyColumn(Modifier.weight(1f)) {
    items(devices, key = { it.address }) { d ->
     Card(
    modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
    onClick = { onSelect(d.device) }
) {
    Column(Modifier.padding(10.dp)) {
        Text(d.name)
        Text(d.address, style = MaterialTheme.typography.bodySmall)
    }
}  
        
    }
    if (chars.isNotEmpty()) {
        item(key = "ble_header") {
            Text("บริการและช่องข้อมูล BLE", style = MaterialTheme.typography.titleMedium)
            Text(
                "ส่งข้อมูลยังปิดไว้จนกว่าจะยืนยันรูปแบบคำสั่งของป้าย",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
    items(chars, key = { it.service + it.uuid }) { c ->
        Card(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
            Column(Modifier.padding(9.dp)) {
                Text("Service: ${c.service}", style = MaterialTheme.typography.labelSmall)
            }
                                                                                                                             
        Text("รุ่นพัฒนา 0.2.0 • สำรวจ BLE ได้ • ยังไม่ส่งคำสั่งควบคุม", style = MaterialTheme.typography.labelSmall)
    }
}
