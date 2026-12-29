package th.ledstudio

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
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

    // UI States
    private var connectionStatus by mutableStateOf("กำลังรอเชื่อมต่อ...")
    private var connectedDeviceName by mutableStateOf("ยังไม่ได้เชื่อมต่อ")
    private var connectedUuid by mutableStateOf("-")
    private var isConnected by mutableStateOf(false)

    private val bleWriteMutex = Mutex()

    // UUIDs สำหรับ iPixel Color (Shenzhen Heaton TR2310)
    private val targetServiceUuid = UUID.fromString("0000fa02-0000-1000-8000-00805f9b34fb")
    private val targetCharUuid = UUID.fromString("0000fa02-0000-1000-8000-00805f9b34fb")
    private val cccdUuid = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    private val panelWidth = 64
    private val panelHeight = 20

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        if (permissions.entries.all { it.value }) {
            startBleScan()
        } else {
            connectionStatus = "ไม่ได้รับสิทธิ์บลูทูธ"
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
                        onSendTextDirect = { text, colorArgb ->
                            sendTextDualMode(text, colorArgb)
                        },
                        onClearScreen = {
                            sendClearAndStopCommand()
                        },
                        onSetPower = { isOn ->
                            sendPowerCommand(isOn)
                        },
                        onTestPattern = {
                            sendDiagnosticPattern()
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
                    connectionStatus = "เชื่อมต่อสำเร็จ กำลังจับคู่ช่องสัญญาณ..."

                    CoroutineScope(Dispatchers.IO).launch {
                        delay(600)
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

                        gatt.requestMtu(512)

                        // เปิด Notification บน characteristic หากรองรับ
                        enableNotificationIfSupported(gatt, foundChar)

                        // ส่งลำดับคำสั่งปลุกหน้าจอและ Handshake
                        sendInitializationSequence(gatt, foundChar)
                    } else {
                        connectionStatus = "เชื่อมต่อสำเร็จ แต่ไม่พบช่องสัญญาณเขียนข้อมูล"
                    }
                } else {
                    connectionStatus = "ค้นหาล้มเหลว (Code: $status)"
                }
            }
        })
    }

    @SuppressLint("MissingPermission")
    private fun enableNotificationIfSupported(gatt: BluetoothGatt, ch: BluetoothGattCharacteristic) {
        val props = ch.properties
        if ((props and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) {
            gatt.setCharacteristicNotification(ch, true)
            val descriptor = ch.getDescriptor(cccdUuid)
            if (descriptor != null) {
                descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                gatt.writeDescriptor(descriptor)
            }
        }
    }

    // คำสั่ง Handshake และเปิดจอ
    private fun sendInitializationSequence(gatt: BluetoothGatt, ch: BluetoothGattCharacteristic) {
        CoroutineScope(Dispatchers.IO).launch {
            // 1. Handshake & Set Time (0x0180)
            val handshakePacket = byteArrayOf(0x05, 0x00, 0x01, 0x80.toByte(), 0x01)
            writeChunkedData(gatt, ch, handshakePacket)
            delay(60)

            // 2. Power ON Display (0x0107, 0x01)
            val powerOnPacket = byteArrayOf(0x05, 0x00, 0x01, 0x07, 0x01)
            writeChunkedData(gatt, ch, powerOnPacket)
            delay(60)

            // 3. Set Brightness 100% (0x8004, 0x64)
            val brightnessPacket = byteArrayOf(0x05, 0x00, 0x80.toByte(), 0x04, 0x64)
            writeChunkedData(gatt, ch, brightnessPacket)
            delay(60)

            // 4. Force Switch to DIY Mode (0x0201)
            val diyModePacket = byteArrayOf(0x05, 0x00, 0x02, 0x01, 0x01)
            writeChunkedData(gatt, ch, diyModePacket)
        }
    }

    // สั่งเปิด/ปิดหน้าจอ
    private fun sendPowerCommand(turnOn: Boolean) {
        val gatt = bluetoothGatt ?: return
        val ch = writeCharacteristic ?: return
        CoroutineScope(Dispatchers.IO).launch {
            val stateByte = if (turnOn) 0x01.toByte() else 0x00.toByte()
            val powerPacket = byteArrayOf(0x05, 0x00, 0x01, 0x07, stateByte)
            writeChunkedData(gatt, ch, powerPacket, showToast = true, successMessage = if (turnOn) "สั่งเปิดหน้าจอแล้ว" else "สั่งปิดหน้าจอแล้ว")
        }
    }

    // ล้างหน้าจอและตัดการวนซ้ำของแอปเดิม
    private fun sendClearAndStopCommand() {
        val gatt = bluetoothGatt ?: return
        val ch = writeCharacteristic ?: return

        CoroutineScope(Dispatchers.IO).launch {
            // คำสั่งตัด Loop เดิม (Opcode: 0x02, 0x01, 0x00)
            val stopLoopPacket = byteArrayOf(0x05, 0x00, 0x02, 0x01, 0x00)
            writeChunkedData(gatt, ch, stopLoopPacket)
            delay(40)

            // คำสั่งล้างข้อความ Text Buffer (Native Clear)
            val clearTextPacket = byteArrayOf(0x06, 0x00, 0x02, 0x02, 0x00, 0x00)
            writeChunkedData(gatt, ch, clearTextPacket)
            delay(40)

            // ส่ง Frame พิกเซลสีดำล้วน 64x20
            val blackPixelData = ByteArray(panelWidth * panelHeight * 2)
            val clearFrame = buildPixelPacket(blackPixelData)
            writeChunkedData(gatt, ch, clearFrame, showToast = true, successMessage = "ล้างหน้าจอและระงับโปรแกรมเดิมสำเร็จ")
        }
    }

    // ส่งลวดลายทดสอบพิกเซล (Diagnostic Pattern)
    private fun sendDiagnosticPattern() {
        val gatt = bluetoothGatt ?: return
        val ch = writeCharacteristic ?: return

        CoroutineScope(Dispatchers.IO).launch {
            val powerOn = byteArrayOf(0x05, 0x00, 0x01, 0x07, 0x01)
            writeChunkedData(gatt, ch, powerOn)
            delay(40)

            val testBitmap = Bitmap.createBitmap(panelWidth, panelHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(testBitmap)
            canvas.drawColor(android.graphics.Color.BLACK)

            val paint = Paint().apply { strokeWidth = 1f }

            for (x in 0 until panelWidth) {
                for (y in 0 until panelHeight) {
                    val color = when {
                        x == 0 || x == panelWidth - 1 || y == 0 || y == panelHeight - 1 -> android.graphics.Color.RED
                        x in 10..20 -> android.graphics.Color.GREEN
                        x in 30..40 -> android.graphics.Color.BLUE
                        x in 45..55 -> android.graphics.Color.YELLOW
                        else -> android.graphics.Color.WHITE
                    }
                    paint.color = color
                    canvas.drawPoint(x.toFloat(), y.toFloat(), paint)
                }
            }

            val pixelData = convertBitmapToRgb565(testBitmap)
            val fullPacket = buildPixelPacket(pixelData)
            writeChunkedData(gatt, ch, fullPacket, showToast = true, successMessage = "ส่งลายทดสอบพิกเซลขึ้นจอแล้ว")
        }
    }

    // ระบบส่งข้อมูลแบบ Dual-Mode (ส่งทั้ง Native Text Protocol และ Matrix Frame)
    private fun sendTextDualMode(text: String, colorArgb: Int) {
        val gatt = bluetoothGatt
        val ch = writeCharacteristic
        if (gatt == null || ch == null) {
            Toast.makeText(this, "ยังไม่ได้เชื่อมต่อแผงไฟ หรือช่องสัญญาณไม่พร้อม", Toast.LENGTH_SHORT).show()
            return
        }

        CoroutineScope(Dispatchers.IO).launch {
            // 1. รับประกันเปิดจอและตั้งความสว่าง 100%
            val powerOn = byteArrayOf(0x05, 0x00, 0x01, 0x07, 0x01)
            writeChunkedData(gatt, ch, powerOn)
            delay(40)

            val r = ((colorArgb shr 16) and 0xFF).toByte()
            val g = ((colorArgb shr 8) and 0xFF).toByte()
            val b = (colorArgb and 0xFF).toByte()

            // 2. ส่ง Native Text Command ของ iPixel Color (เพื่อปลุก Text Display Engine)
            val textBytes = text.toByteArray(Charsets.UTF_8)
            val nativePayloadLen = textBytes.size + 8
            val nativeTextPacket = ByteArray(nativePayloadLen + 4)

            nativeTextPacket[0] = (nativePayloadLen and 0xFF).toByte()
            nativeTextPacket[1] = ((nativePayloadLen shr 8) and 0xFF).toByte()
            nativeTextPacket[2] = 0x02.toByte() // Opcode Type Text
            nativeTextPacket[3] = 0x02.toByte()
            nativeTextPacket[4] = 0x01.toByte() // Display Mode: Scroll Left
            nativeTextPacket[5] = 0x32.toByte() // Speed (50ms)
            nativeTextPacket[6] = r
            nativeTextPacket[7] = g
            nativeTextPacket[8] = b
            nativeTextPacket[9] = 0x00.toByte()
            nativeTextPacket[10] = 0x00.toByte()
            nativeTextPacket[11] = textBytes.size.toByte()
            System.arraycopy(textBytes, 0, nativeTextPacket, 12, textBytes.size)

            writeChunkedData(gatt, ch, nativeTextPacket)
            delay(80)

            // 3. เรนเดอร์ลง Canvas ขนาด 64x20 และส่งแบบ Matrix Frame เผื่อกรณีภาษาไทย
            val bitmap = Bitmap.createBitmap(panelWidth, panelHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(android.graphics.Color.BLACK)

            val paint = Paint().apply {
                color = colorArgb
                textSize = 14f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                isAntiAlias = false
                textAlign = Paint.Align.CENTER
            }

            val xPos = panelWidth / 2f
            val yPos = (panelHeight / 2f) - ((paint.descent() + paint.ascent()) / 2f)
            canvas.drawText(text, xPos, yPos, paint)

            val pixelData = convertBitmapToRgb565(bitmap)
            val matrixPacket = buildPixelPacket(pixelData)

            writeChunkedData(gatt, ch, matrixPacket, showToast = true, successMessage = "ส่งข้อมูล \"$text\" ขึ้นหน้าจอแล้ว")
        }
    }

    private fun convertBitmapToRgb565(bitmap: Bitmap): ByteArray {
        val pixelData = ByteArray(panelWidth * panelHeight * 2)
        var idx = 0
        for (y in 0 until panelHeight) {
            for (x in 0 until panelWidth) {
                val p = bitmap.getPixel(x, y)
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF

                val rgb565 = ((r and 0xF8) shl 8) or ((g and 0xFC) shl 3) or (b shr 3)
                pixelData[idx++] = (rgb565 and 0xFF).toByte()
                pixelData[idx++] = ((rgb565 shr 8) and 0xFF).toByte()
            }
        }
        return pixelData
    }

    private fun buildPixelPacket(pixelData: ByteArray): ByteArray {
        val totalPayloadLen = pixelData.size + 4
        val fullPacket = ByteArray(totalPayloadLen + 4)

        fullPacket[0] = (totalPayloadLen and 0xFF).toByte()
        fullPacket[1] = ((totalPayloadLen shr 8) and 0xFF).toByte()
        fullPacket[2] = 0x02.toByte()
        fullPacket[3] = 0x00.toByte()
        fullPacket[4] = panelWidth.toByte()
        fullPacket[5] = panelHeight.toByte()
        fullPacket[6] = 0x01.toByte()
        fullPacket[7] = 0x00.toByte()

        System.arraycopy(pixelData, 0, fullPacket, 8, pixelData.size)
        return fullPacket
    }

    @SuppressLint("MissingPermission")
    private suspend fun writeChunkedData(
        gatt: BluetoothGatt,
        ch: BluetoothGattCharacteristic,
        data: ByteArray,
        showToast: Boolean = false,
        successMessage: String = "ส่งข้อมูลสำเร็จ"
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
                delay(20) // ปรับเวลาเป็น 20ms เพื่อป้องกันบัฟเฟอร์ BLE ของชิปจีนล้น
            }

            if (showToast) {
                CoroutineScope(Dispatchers.Main).launch {
                    Toast.makeText(this@MainActivity, successMessage, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        bluetoothGatt?.close()
        bluetoothGatt = null
    }
}

@Composable
fun MainScreen(
    connectionStatus: String,
    connectedDeviceName: String,
    connectedUuid: String,
    isConnected: Boolean,
    onReconnect: () -> Unit,
    onSendTextDirect: (String, Int) -> Unit,
    onClearScreen: () -> Unit,
    onSetPower: (Boolean) -> Unit,
    onTestPattern: () -> Unit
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
        item {
            Text(
                text = "LED Studio TR2310 (iPixel Color)",
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(text = "สถานะ: ", color = Color.Gray, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = connectedDeviceName,
                            color = if (isConnected) Color.Green else Color.Red,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Spacer(modifier = Modifier.height(4.dp))
                    Text(text = "UUID: $connectedUuid", color = Color.LightGray, fontSize = 12.sp)

                    Spacer(modifier = Modifier.height(4.dp))
                    Text(text = connectionStatus, color = Color.Cyan, fontSize = 13.sp)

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

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF262626)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "แผงควบคุมระบบ (การจัดการข้อมูลค้างในหน่วยความจำ)",
                        fontWeight = FontWeight.Bold,
                        color = Color.Yellow,
                        fontSize = 15.sp
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onClearScreen,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F))
                        ) {
                            Text("ล้างหน้าจอ / ระงับโปรแกรมเดิม", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        }

                        Button(
                            onClick = onTestPattern,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7B1FA2))
                        ) {
                            Text("ส่งรูปแบบทดสอบพิกเซล", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { onSetPower(true) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("เปิดจอแสดงผล (ON)", color = Color.Green, fontWeight = FontWeight.Bold)
                        }

                        OutlinedButton(
                            onClick = { onSetPower(false) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("ปิดจอแสดงผล (OFF)", color = Color.Red, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "ส่งข้อความแสดงผล (รองรับภาษาไทยและภาษาอังกฤษ)",
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )

                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = textInput,
                        onValueChange = { textInput = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("ระบุข้อความที่ต้องการ...") },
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
                        onClick = { onSendTextDirect(textInput, selectedColorArgb) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00C853))
                    ) {
                        Text("ส่งข้อมูลไปยังหน้าจอ (iPixel Mode)", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E1E1E)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "ชุดข้อความมาตรฐานสำหรับการทดสอบ",
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )

                    Spacer(modifier = Modifier.height(10.dp))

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

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        sampleMessages[selectedCategory]?.forEach { sampleText ->
                            OutlinedButton(
                                onClick = {
                                    textInput = sampleText
                                    onSendTextDirect(sampleText, selectedColorArgb)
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

