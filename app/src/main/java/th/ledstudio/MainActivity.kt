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
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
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
import java.util.UUID

class MainActivity : ComponentActivity() {

    private var bluetoothAdapter: BluetoothAdapter? = null
    private var bluetoothGatt: BluetoothGatt? = null
    private var writeCharacteristic: BluetoothGattCharacteristic? = null

    // สถานะ UI ผ่าน Jetpack Compose State
    private var connectionStatus by mutableStateOf("กำลังรอเชื่อมต่อ...")
    private var connectedDeviceName by mutableStateOf("ยังไม่ได้เชื่อมต่อ")
    private var connectedUuid by mutableStateOf("-")
    private var isConnected by mutableStateOf(false)

    // มิวเท็กซ์ป้องกันแพ็กเก็ตชนกันในการส่งผ่าน BLE
    private val bleWriteMutex = Mutex()

    // UUID มาตรฐานของชิปบอร์ด iPixel Color (Shenzhen Heaton / TR2310)
    private val targetServiceUuid = UUID.fromString("0000fa02-0000-1000-8000-00805f9b34fb")
    private val targetCharUuid = UUID.fromString("0000fa02-0000-1000-8000-00805f9b34fb")

    // ขนาดของแผงไฟ LED
    private val panelWidth = 64
    private val panelHeight = 20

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
                        onSendText = { text, colorArgb ->
                            sendTextAsPixelData(text, colorArgb)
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

        connectionStatus = "กำลังค้นหาแผงไฟ iPixel Color (LED_BLE)..."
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

                    // หน่วงเวลา 500ms เพื่อป้องกัน GATT Code: 2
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
                        connectionStatus = "พร้อมส่งข้อมูล (iPixel Color Active)"

                        // ขอขยาย MTU เพื่อเพิ่มความเร็วส่งพิกเซล
                        gatt.requestMtu(512)

                        // ส่งแพ็กเก็ต Handshake/Sync Time ปลุกบอร์ดตามสเปก iPixel
                        sendHandshakePacket(gatt, foundChar)
                    } else {
                        connectionStatus = "เชื่อมต่อสำเร็จ แต่ไม่พบช่องสัญญาณเขียนข้อมูล"
                    }
                } else {
                    connectionStatus = "ค้นหาล้มเหลว (Code: $status)"
                }
            }
        })
    }

    // แพ็กเก็ตปลุกหน้าจอของ iPixel Color (Opcode 0x0180 / Set Active)
    private fun sendHandshakePacket(gatt: BluetoothGatt, ch: BluetoothGattCharacteristic) {
        CoroutineScope(Dispatchers.IO).launch {
            val initPacket = byteArrayOf(
                0x05, 0x00,             // Length: 5 bytes
                0x01, 0x80.toByte(),    // Command: Handshake / Keepalive
                0x01                    // Active Screen flag
            )
            writeChunkedData(gatt, ch, initPacket)
        }
    }

    // แปลงข้อความตัวอักษรเป็นพิกเซล Bitmap ขนาด 64x20 และสร้างแพ็กเก็ต iPixel Color
    private fun sendTextAsPixelData(text: String, colorArgb: Int) {
        val gatt = bluetoothGatt
        val ch = writeCharacteristic
        if (gatt == null || ch == null) {
            Toast.makeText(this, "ยังไม่ได้เชื่อมต่อแผงไฟ หรือช่องสัญญาณไม่พร้อม", Toast.LENGTH_SHORT).show()
            return
        }

        CoroutineScope(Dispatchers.IO).launch {
            // 1. วาดข้อความลงบน Bitmap จำลองขนาด 64x20 พิกเซล
            val bitmap = Bitmap.createBitmap(panelWidth, panelHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(android.graphics.Color.BLACK)

            val paint = Paint().apply {
                color = colorArgb
                textSize = 16f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                isAntiAlias = false // Pixel art คมชัด
                textAlign = Paint.Align.CENTER
            }

            // คำนวณตำแหน่งกึ่งกลางแผงไฟ
            val xPos = panelWidth / 2f
            val yPos = (panelHeight / 2f) - ((paint.descent() + paint.ascent()) / 2f)
            canvas.drawText(text, xPos, yPos, paint)

            // 2. แปลง Bitmap เป็นข้อมูลพิกเซล RGB565 (2 ไบต์ต่อ 1 จุด LED)
            val pixelData = ByteArray(panelWidth * panelHeight * 2)
            var idx = 0
            for (y in 0 until panelHeight) {
                for (x in 0 until panelWidth) {
                    val p = bitmap.getPixel(x, y)
                    val r = (p shr 16) and 0xFF
                    val g = (p shr 8) and 0xFF
                    val b = p and 0xFF

                    // เข้ารหัสแบบ RGB565 Little-Endian
                    val rgb565 = ((r and 0xF8) shl 8) or ((g and 0xFC) shl 3) or (b shr 3)
                    pixelData[idx++] = (rgb565 and 0xFF).toByte()
                    pixelData[idx++] = ((rgb565 shr 8) and 0xFF).toByte()
                }
            }

            // 3. ประกอบแพ็กเก็ตโครงสร้าง iPixel Color DIY Frame (Opcode 0x02, 0x00)
            val totalPayloadLen = pixelData.size + 4
            val fullPacket = ByteArray(totalPayloadLen + 4)

            // Header: ความยาว 2 ไบต์ (Little Endian)
            fullPacket[0] = (totalPayloadLen and 0xFF).toByte()
            fullPacket[1] = ((totalPayloadLen shr 8) and 0xFF).toByte()

            // Opcode สำหรับส่ง DIY Pixel Frame ไปยังจอ
            fullPacket[2] = 0x02.toByte()
            fullPacket[3] = 0x00.toByte()

            // แอตทริบิวต์หน้าจอ: กว้าง 64, สูง 20
            fullPacket[4] = panelWidth.toByte()
            fullPacket[5] = panelHeight.toByte()
            fullPacket[6] = 0x01.toByte() // Animation mode: Static / Display
            fullPacket[7] = 0x00.toByte()

            // บรรจุข้อมูลพิกเซลลงในแพ็กเก็ต (เริ่มที่ index 8)
            System.arraycopy(pixelData, 0, fullPacket, 8, pixelData.size)

            // ส่งข้อมูลผ่านระบบ Chunk
            writeChunkedData(gatt, ch, fullPacket)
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
                delay(15) // จังหวะการส่งที่เสถียรสำหรับชิป iPixel Color
            }

            CoroutineScope(Dispatchers.Main).launch {
                Toast.makeText(this@MainActivity, "ส่งข้อมูลขึ้นจอ iPixel สำเร็จ!", Toast.LENGTH_SHORT).show()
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
    var selectedColorArgb by remember { mutableStateOf(android.graphics.Color.RED) }
    var selectedCategory by remember { mutableStateOf("ต้อนรับ") }

    val colors = listOf(
        Pair("แดง", android.graphics.Color.RED),
        Pair("เขียว", android.graphics.Color.GREEN),
        Pair("น้ำเงิน", android.graphics.Color.BLUE),
        Pair("เหลือง", android.graphics.Color.YELLOW),
        Pair("ฟ้า", android.graphics.Color.CYAN),
        Pair("ม่วง", android.graphics.Color.MAGENTA),
        Pair("ขาว", android.graphics.Color.WHITE)
    )

    val sampleMessages = mapOf(
        "ต้อนรับ" to listOf("WELCOME", "HELLO LED", "VIP GUEST", "OPEN NOW", "ยินดีต้อนรับ"),
        "ยานยนต์" to listOf("HONDA", "TOYOTA", "YAMAHA", "KAWASAKI", "TURBO"),
        "จราจร" to listOf("SLOW DOWN", "STOP", "CAUTION", "ระวังทางแยก", "ลดความเร็ว"),
        "เทศกาล" to listOf("HAPPY NEW YEAR", "MERRY XMAS", "PARTY", "BIG SALE", "สวัสดีปีใหม่")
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
                text = "LED Studio TR2310 (iPixel Color)",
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
                        text = "ส่งข้อความขึ้นหน้าจอ LED (รองรับไทยและอังกฤษ)",
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )

                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = textInput,
                        onValueChange = { textInput = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("พิมพ์ข้อความที่ต้องการ...") },
                        singleLine = true
                    )

                    Spacer(modifier = Modifier.height(12.dp))
                    Text(text = "เลือกสีตัวอักษร:", color = Color.LightGray, fontSize = 14.sp)
                    Spacer(modifier = Modifier.height(6.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        colors.forEach { pair ->
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .background(Color(pair.second), CircleShape)
                                    .border(
                                        width = if (selectedColorArgb == pair.second) 3.dp else 1.dp,
                                        color = if (selectedColorArgb == pair.second) Color.White else Color.Transparent,
                                        shape = CircleShape
                                    )
                                    .clickable { selectedColorArgb = pair.second }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                    Button(
                        onClick = { onSendText(textInput, selectedColorArgb) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00C853))
                    ) {
                        Text("ส่งข้อความขึ้นหน้าจอ (iPixel Mode)", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White)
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
                                    onSendText(sampleText, selectedColorArgb)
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

