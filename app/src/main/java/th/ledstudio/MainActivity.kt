package th.ledstudio

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.charset.Charset
import java.util.UUID

class MainActivity : ComponentActivity() {

    private var bluetoothAdapter: BluetoothAdapter? = null
    private var bluetoothGatt: BluetoothGatt? = null
    private var writeCharacteristic: BluetoothGattCharacteristic? = null

    // สถานะ UI ผ่าน Compose State
    private var connectionStatus by mutableStateOf("กำลังรอเชื่อมต่อ...")
    private var connectedDeviceName by mutableStateOf("ยังไม่ได้เชื่อมต่อ")
    private var connectedUuid by mutableStateOf("-")
    private var isConnected by mutableStateOf(false)

    // กลไกป้องกันชนกันของแพ็กเก็ตบลูทูธ
    private val bleWriteMutex = Mutex()

    // UUID มาตรฐานของชิป iPixel Color / TR2310
    private val targetServiceUuid = UUID.fromString("0000fa02-0000-1000-8000-00805f9b34fb")
    private val targetCharUuid = UUID.fromString("0000fa02-0000-1000-8000-00805f9b34fb")

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val allGranted = permissions.entries.all { it.value }
        if (allGranted) {
            startBleScan()
        } else {
            connectionStatus = "ไม่ได้รับสิทธิ์บลูทูธ/ตำแหน่ง"
            Toast.makeText(this, "กรุณาให้สิทธิ์การใช้งานบลูทูธเพื่อค้นหาแผงไฟ", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        bluetoothAdapter = bluetoothManager.adapter

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = Color(0xFF121212)
                ) {
                    MainScreen(
                        connectionStatus = connectionStatus,
                        connectedDeviceName = connectedDeviceName,
                        connectedUuid = connectedUuid,
                        isConnected = isConnected,
                        onReconnect = { checkPermissionsAndScan() },
                        onSendText = { text, colorIndex ->
                            sendTextToLedPanel(text, colorIndex)
                        }
                    )
                }
            }
        }

        checkPermissionsAndScan()
    }

    private fun checkPermissionsAndScan() {
        val permissions = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions.add(Manifest.permission.BLUETOOTH_SCAN)
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            permissions.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        val needed = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (needed.isEmpty()) {
            startBleScan()
        } else {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    @SuppressLint("MissingPermission")
    private fun startBleScan() {
        if (bluetoothAdapter == null || !bluetoothAdapter!!.isEnabled) {
            connectionStatus = "กรุณาเปิดบลูทูธบนอุปกรณ์ของคุณ"
            return
        }

        connectionStatus = "กำลังค้นหาแผงไฟ LED (LED_BLE)..."
        val scanner = bluetoothAdapter!!.bluetoothLeScanner
        if (scanner == null) {
            connectionStatus = "ไม่สามารถเริ่มต้นระบบสแกน BLE ได้"
            return
        }

        scanner.startScan(object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult?) {
                result?.device?.let { device ->
                    val name = device.name ?: ""
                    if (name.contains("LED", ignoreCase = true) || name.contains("BLE", ignoreCase = true)) {
                        scanner.stopScan(this)
                        connectToDevice(device)
                    }
                }
            }

            override fun onScanFailed(errorCode: Int) {
                connectionStatus = "สแกนล้มเหลว (Code: $errorCode)"
            }
        })
    }

    @SuppressLint("MissingPermission")
    private fun connectToDevice(device: BluetoothDevice) {
        connectionStatus = "กำลังเชื่อมต่อ: ${device.name ?: device.address}..."
        connectedDeviceName = device.name ?: device.address

        bluetoothGatt?.close()
        bluetoothGatt = device.connectGatt(this, false, object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt?, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    isConnected = true
                    connectionStatus = "เชื่อมต่อสำเร็จแล้ว กำลังจับคู่ช่องสัญญาณ..."
                    
                    // แก้ปัญหา Code: 2 ด้วยการหน่วงเวลา 500ms ก่อนเรียก discoverServices
                    CoroutineScope(Dispatchers.IO).launch {
                        delay(500)
                        gatt?.discoverServices()
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    isConnected = false
                    writeCharacteristic = null
                    connectionStatus = "ตัดการเชื่อมต่อแล้ว"
                    connectedUuid = "-"
                }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt?, status: Int) {
                if (status == BluetoothGatt.GATT_SUCCESS && gatt != null) {
                    var foundChar: BluetoothGattCharacteristic? = null

                    for (service in gatt.services) {
                        for (characteristic in service.characteristics) {
                            val props = characteristic.properties
                            val canWrite = (props and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) ||
                                           (props and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0)
                            if (canWrite) {
                                if (characteristic.uuid == targetCharUuid || service.uuid == targetServiceUuid) {
                                    foundChar = characteristic
                                    break
                                }
                                if (foundChar == null) {
                                    foundChar = characteristic
                                }
                            }
                        }
                        if (foundChar?.uuid == targetCharUuid) break
                    }

                    if (foundChar != null) {
                        writeCharacteristic = foundChar
                        connectedUuid = foundChar.uuid.toString()
                        connectionStatus = "พร้อมส่งข้อความและคำสั่ง (พร้อมใช้งาน)"
                        
                        // ขอปรับ MTU เป็น 512 เพื่อความเร็วในการส่งข้อมูล
                        gatt.requestMtu(512)
                    } else {
                        connectionStatus = "เชื่อมต่อสำเร็จ แต่ไม่พบช่องสัญญาณเขียนข้อมูล"
                    }
                } else {
                    connectionStatus = "ค้นหาล้มเหลว (Code: $status)"
                }
            }
        })
    }

    // ระบบประกอบ Packet และส่งไปยังบอร์ด TR2310
    private fun sendTextToLedPanel(text: String, colorIndex: Int) {
        val gatt = bluetoothGatt
        val ch = writeCharacteristic
        if (gatt == null || ch == null) {
            Toast.makeText(this, "ยังไม่ได้เชื่อมต่อแผงไฟ หรือช่องสัญญาณไม่พร้อม", Toast.LENGTH_SHORT).show()
            return
        }

        CoroutineScope(Dispatchers.IO).launch {
            val textBytes = text.toByteArray(Charset.forName("GBK"))
            val payloadLen = textBytes.size + 4
            val packet = ByteArray(payloadLen + 4)

            // Header ของโปรโตคอล iPixel Color / TR2310
            packet[0] = 0xAA.toByte()
            packet[1] = (payloadLen and 0xFF).toByte()
            packet[2] = 0x01.toByte() // Text Command
            packet[3] = 0x01.toByte() // Animation: Left Scroll
            packet[4] = 0x03.toByte() // Speed: Medium
            packet[5] = (colorIndex and 0xFF).toByte()

            System.arraycopy(textBytes, 0, packet, 6, textBytes.size)

            var checksum = 0
            for (i in 1 until packet.size - 2) {
                checksum += packet[i].toInt() and 0xFF
            }
            packet[packet.size - 2] = (checksum and 0xFF).toByte()
            packet[packet.size - 1] = 0x55.toByte()

            writeChunkedData(gatt, ch, packet)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun writeChunkedData(
        gatt: BluetoothGatt,
        ch: BluetoothGattCharacteristic,
        data: ByteArray
    ) {
        bleWriteMutex.withLock {
            val chunkSize = 20
            var offset = 0

            val hasNoResponse = (ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
            val writeMode = if (hasNoResponse) {
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            } else {
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            }

            while (offset < data.size) {
                val length = Math.min(chunkSize, data.size - offset)
                val chunk = ByteArray(length)
                System.arraycopy(data, offset, chunk, 0, length)

                ch.value = chunk
                ch.writeType = writeMode
                gatt.writeCharacteristic(ch)

                offset += length
                delay(25) // หน่วงเวลาเพื่อป้องกันชิปประมวลผลไม่ทัน
            }

            CoroutineScope(Dispatchers.Main).launch {
                Toast.makeText(this@MainActivity, "ส่งข้อมูลไปยังหน้าจอสำเร็จ!", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        bluetoothGatt?.close()
        bluetoothGatt = null
    }
}

// หน้าจอการทำงานหลัก (Jetpack Compose)
@Composable
fun MainScreen(
    connectionStatus: String,
    connectedDeviceName: String,
    connectedUuid: String,
    isConnected: Boolean,
    onReconnect: () -> Unit,
    onSendText: (String, Int) -> Unit
) {
    var textInput by remember { mutableStateOf("HELLO LED") }
    var selectedColorIndex by remember { mutableStateOf(1) } // 1: แดง, 2: เขียว, 3: น้ำเงิน, 4: เหลือง, 5: ฟ้า, 6: ม่วง, 7: ขาว
    var selectedCategory by remember { mutableStateOf("ต้อนรับ") }

    val colors = listOf(
        Pair("แดง", Color.Red),
        Pair("เขียว", Color.Green),
        Pair("น้ำเงิน", Color.Blue),
        Pair("เหลือง", Color.Yellow),
        Pair("ฟ้า", Color.Cyan),
        Pair("ม่วง", Color.Magenta),
        Pair("ขาว", Color.White)
    )

    val sampleMessages = mapOf(
        "ต้อนรับ" to listOf("WELCOME", "HELLO LED", "VIP GUEST", "OPEN NOW", "THANK YOU"),
        "ยานยนต์" to listOf("HONDA RACING", "TOYOTA GAZOO", "YAMAHA REV", "KAWASAKI NINJA", "TURBO BOOST"),
        "จราจร" to listOf("SLOW DOWN", "STOP HERE", "KEEP DISTANCE", "CAUTION", "PLEASE PASS"),
        "เทศกาล" to listOf("HAPPY NEW YEAR", "MERRY X MAS", "PARTY NIGHT", "BIG SALE", "COUNTDOWN")
    )

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // หัวข้อแอป
        item {
            Text(
                text = "LED Studio TR2310 (64x20)",
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
        }

        // การ์ดสถานะบลูทูธ
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "สถานะ: ",
                            color = Color.Gray,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = connectedDeviceName,
                            color = if (isConnected) Color.Green else Color.Red,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "UUID: $connectedUuid",
                        color = Color.LightGray,
                        fontSize = 12.sp
                    )

                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = connectionStatus,
                        color = Color.Cyan,
                        fontSize = 13.sp
                    )

                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = onReconnect,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1976D2))
                    ) {
                        Text("ค้นหาและเชื่อมต่อใหม่", color = Color.White)
                    }
                }
            }
        }

        // กล่องส่งข้อความ
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "ส่งข้อความขึ้นหน้าจอ LED",
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )

                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = textInput,
                        onValueChange = { textInput = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("พิมพ์ข้อความภาษาอังกฤษ...") },
                        singleLine = true
                    )

                    Spacer(modifier = Modifier.height(12.dp))
                    Text(text = "เลือกสีตัวอักษร:", color = Color.LightGray, fontSize = 14.sp)
                    Spacer(modifier = Modifier.height(6.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        colors.forEachIndexed { index, pair ->
                            val colorCode = index + 1
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .background(pair.second, CircleShape)
                                    .border(
                                        width = if (selectedColorIndex == colorCode) 3.dp else 1.dp,
                                        color = if (selectedColorIndex == colorCode) Color.White else Color.Transparent,
                                        shape = CircleShape
                                    )
                                    .clickable { selectedColorIndex = colorCode }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                    Button(
                        onClick = { onSendText(textInput, selectedColorIndex) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00C853))
                    ) {
                        Text("ส่งข้อความ (ตัวอักษรวิ่ง)", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }
            }
        }

        // คลังข้อความด่วน (Presets)
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "คลังข้อความตัวอย่างด่วน (คลิกเพื่อส่งทันที)",
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    // ปุ่มสลับหมวดหมู่
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        sampleMessages.keys.forEach { category ->
                            FilterChip(
                                selected = selectedCategory == category,
                                onClick = { selectedCategory = category },
                                label = { Text(category) }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    // ปุ่มข้อความตัวอย่างในหมวดที่เลือก
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        sampleMessages[selectedCategory]?.forEach { sampleText ->
                            OutlinedButton(
                                onClick = {
                                    textInput = sampleText
                                    onSendText(sampleText, selectedColorIndex)
                                },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text(sampleText, color = Color.White, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }
    }
}

