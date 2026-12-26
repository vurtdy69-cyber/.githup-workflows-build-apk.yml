package th.ledstudio

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

data class DiscoveredDevice(val device: BluetoothDevice, val name: String, val address: String)
data class DiscoveredChar(val service: String, val uuid: String)

class MainActivity : ComponentActivity() {
    private var bluetoothAdapter: BluetoothAdapter? = null
    private var bluetoothGatt: BluetoothGatt? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bm = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        bluetoothAdapter = bm?.adapter

        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    LedStudioApp(
                        onStartScan = { bluetoothAdapter?.bluetoothLeScanner?.startScan(it) },
                        onStopScan = { bluetoothAdapter?.bluetoothLeScanner?.stopScan(it) },
                        onConnect = { device, onFound -> connectGatt(device, onFound) },
                        onDisconnect = { disconnectGatt() }
                    )
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectGatt(device: BluetoothDevice, onFound: (List<DiscoveredChar>) -> Unit) {
        disconnectGatt()
        bluetoothGatt = device.connectGatt(this, false, object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED) gatt.discoverServices()
            }
            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    val list = gatt.services.flatMap { s ->
                        s.characteristics.map { c ->
                            DiscoveredChar(s.uuid.toString().take(8), c.uuid.toString().take(8))
                        }
                    }
                    onFound(list)
                }
            }
        })
    }

    @SuppressLint("MissingPermission")
    private fun disconnectGatt() {
        bluetoothGatt?.disconnect()
        bluetoothGatt?.close()
        bluetoothGatt = null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LedStudioApp(
    onStartScan: (ScanCallback) -> Unit,
    onStopScan: (ScanCallback) -> Unit,
    onConnect: (BluetoothDevice, (List<DiscoveredChar>) -> Unit) -> Unit,
    onDisconnect: () -> Unit
) {
    var connected by remember { mutableStateOf("") }
    val devices = remember { mutableStateListOf<DiscoveredDevice>() }
    val chars = remember { mutableStateListOf<DiscoveredChar>() }
    var isScanning by remember { mutableStateOf(false) }

    val scanCallback = remember {
        object : ScanCallback() {
            @SuppressLint("MissingPermission")
            override fun onScanResult(type: Int, result: ScanResult) {
                val dev = result.device
                val addr = dev.address
                if (devices.none { it.address == addr }) {
                    devices.add(DiscoveredDevice(dev, dev.name ?: "อุปกรณ์นิรนาม", addr))
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("LED Studio TH") },
                actions = {
                    Button(onClick = {
                        if (isScanning) onStopScan(scanCallback) else { devices.clear(); onStartScan(scanCallback) }
                        isScanning = !isScanning
                    }) {
                        Text(if (isScanning) "หยุดสแกน" else "สแกน BLE")
                    }
                }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp)) {
            if (connected.isNotBlank()) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("เชื่อมต่อ: $connected")
                    OutlinedButton(onClick = { onDisconnect(); connected = ""; chars.clear() }) {
                        Text("ตัดการเชื่อมต่อ")
                    }
                }
            }

            Text("อุปกรณ์ที่พบ (${devices.size})", style = MaterialTheme.typography.titleMedium)

            LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
                items(devices, key = { it.address }) { d ->
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).clickable {
                            onStopScan(scanCallback)
                            isScanning = false
                            connected = d.name
                            onConnect(d.device) { chars.clear(); chars.addAll(it) }
                        }
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(d.name, style = MaterialTheme.typography.bodyLarge)
                            Text(d.address, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }

                if (chars.isNotEmpty()) {
                    item(key = "header") {
                        Text("บริการและช่องข้อมูล BLE", modifier = Modifier.padding(top = 12.dp))
                    }
                    items(chars, key = { "${it.service}_${it.uuid}" }) { c ->
                        Card(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                            Text("Service: ${c.service} | Char: ${c.uuid}", modifier = Modifier.padding(8.dp))
                        }
                    }
                }

                // แก้ไข: ครอบด้วย item { ... } เพื่อป้องกัน Syntax Error
                item(key = "footer") {
                    Text(
                        "รุ่นพัฒนา 0.2.0 - สำรวจ BLE และอ่าน GATT สำเร็จ",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(top = 12.dp)
                    )
                }
            }
        }
    }
}
