package th.ledstudio

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

private val SERVICE_TARGET = UUID.fromString(
    "0000fa02-0000-1000-8000-00805f9b34fb"
)

private const val PANEL_WIDTH = 64
private const val PANEL_HEIGHT = 20

class MainActivity : ComponentActivity() {

    private var adapter: BluetoothAdapter? = null
    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var scanCallback: ScanCallback? = null

    private val scope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val writeMutex = Mutex()

    private var connectionStatus by
        mutableStateOf("ยังไม่ได้เชื่อมต่อ")

    private var deviceName by
        mutableStateOf("ไม่มีอุปกรณ์")

    private var connected by mutableStateOf(false)

    private val permissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) { result ->
            if (result.values.all { it }) {
                startScan()
            } else {
                connectionStatus = "กรุณาอนุญาต Bluetooth"
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val manager =
            getSystemService(Context.BLUETOOTH_SERVICE)
                    as BluetoothManager

        adapter = manager.adapter

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme()
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = Color(0xFF141416)
                ) {
                    LEDStudioApp(
                        status = connectionStatus,
                        device = deviceName,
                        connected = connected,
                        onConnect = { checkPermissions() },
                        onSendText = { text, color, direction, speed ->
                            sendText(text, color, direction, speed)
                        },
                        onSendPreset = { text, color ->
                            sendGraphic(text, color)
                        },
                        onPower = { sendPower(it) },
                        onClear = { sendClear() }
                    )
                }
            }
        }

        checkPermissions()
    }

    private fun checkPermissions() {

        val permissions =
            if (Build.VERSION.SDK_INT >= 31) {
                arrayOf(
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_CONNECT
                )
            } else {
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION
                )
            }

        val missing = permissions.filter {
            ContextCompat.checkSelfPermission(
                this, it
            ) != PackageManager.PERMISSION_GRANTED
        }

        if (missing.isEmpty()) {
            startScan()
        } else {
            permissionLauncher.launch(
                missing.toTypedArray()
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun startScan() {

        val bt = adapter

        if (bt == null || !bt.isEnabled) {
            connectionStatus = "กรุณาเปิด Bluetooth"
            return
        }

        if (connected) {
            connectionStatus = "เชื่อมต่ออยู่แล้ว"
            return
        }

        val scanner = bt.bluetoothLeScanner ?: run {
            connectionStatus = "ไม่พบ BLE Scanner"
            return
        }

        scanCallback?.let {
            scanner.stopScan(it)
        }

        connectionStatus = "กำลังค้นหาแผงไฟ..."

        scanCallback = object : ScanCallback() {

            override fun onScanResult(
                callbackType: Int,
                result: ScanResult
            ) {
                val device = result.device

                val name =
                    result.scanRecord?.deviceName
                        ?: device.name
                        ?: ""

                if (
                    name.contains("LED", true) ||
                    name.contains("BLE", true) ||
                    name.contains("iPixel", true)
                ) {
                    scanner.stopScan(this)
                    connectDevice(device, name)
                }
            }

            override fun onScanFailed(errorCode: Int) {
                connectionStatus =
                    "สแกนไม่สำเร็จ: $errorCode"
            }
        }

        scanner.startScan(scanCallback)

        scope.launch {
            delay(15000)

            withContext(Dispatchers.Main) {
                if (
                    !connected &&
                    connectionStatus == "กำลังค้นหาแผงไฟ..."
                ) {
                    stopScan()
                    connectionStatus =
                        "ไม่พบแผงไฟ กรุณาลองใหม่"
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        val callback = scanCallback ?: return

        adapter?.bluetoothLeScanner?.stopScan(callback)

        scanCallback = null
    }

    @SuppressLint("MissingPermission")
    private fun connectDevice(
        device: BluetoothDevice,
        name: String
    ) {
        scope.launch(Dispatchers.Main) {

            connectionStatus = "กำลังเชื่อมต่อ..."

            deviceName = name.ifBlank {
                device.address
            }

            connected = false

            gatt?.close()
            gatt = null
            writeChar = null

            gatt = device.connectGatt(
                this@MainActivity,
                false,
                object : BluetoothGattCallback() {

                    override fun onConnectionStateChange(
                        g: BluetoothGatt,
                        status: Int,
                        newState: Int
                    ) {
                        if (
                            status == BluetoothGatt.GATT_SUCCESS &&
                            newState ==
                            BluetoothProfile.STATE_CONNECTED
                        ) {
                            connected = true

                            connectionStatus =
                                "เชื่อมต่อแล้ว กำลังค้นหาบริการ"

                            g.discoverServices()

                        } else if (
                            newState ==
                            BluetoothProfile.STATE_DISCONNECTED
                        ) {
                            connected = false
                            writeChar = null

                            connectionStatus =
                                "ตัดการเชื่อมต่อ"

                            deviceName = "ไม่มีอุปกรณ์"

                            g.close()

                        } else if (
                            status != BluetoothGatt.GATT_SUCCESS
                        ) {
                            connected = false

                            connectionStatus =
                                "เชื่อมต่อล้มเหลว: $status"

                            g.close()
                        }
                    }

                    override fun onServicesDiscovered(
                        g: BluetoothGatt,
                        status: Int
                    ) {
                        if (
                            status != BluetoothGatt.GATT_SUCCESS
                        ) {
                            connectionStatus =
                                "ค้นหาบริการไม่สำเร็จ"
                            return
                        }

                        var found:
                            BluetoothGattCharacteristic? = null

                        for (service in g.services) {

                            val ch =
                                service.getCharacteristic(
                                    SERVICE_TARGET
                                )

                            if (ch != null) {

                                val p = ch.properties

                                if (
                                    (p and
                                    BluetoothGattCharacteristic
                                        .PROPERTY_WRITE) != 0 ||
                                    (p and
                                    BluetoothGattCharacteristic
                                        .PROPERTY_WRITE_NO_RESPONSE) != 0
                                ) {
                                    found = ch
                                    break
                                }
                            }
                        }

                        if (found == null) {
                            writeChar = null

                            connectionStatus =
                                "ไม่พบช่องเขียน UUID FA02"

                            return
                        }

                        writeChar = found

                        connectionStatus =
                            "พร้อมใช้งาน iPixel Color"

                        g.requestMtu(512)

                        sendPower(true)
                    }

                    override fun onMtuChanged(
                        g: BluetoothGatt,
                        mtu: Int,
                        status: Int
                    ) {
                        if (
                            status == BluetoothGatt.GATT_SUCCESS
                        ) {
                            connectionStatus =
                                "เชื่อมต่อแล้ว MTU $mtu"
                        }
                    }
                },
                BluetoothDevice.TRANSPORT_LE
            )
        }
    }

    private fun sendPower(on: Boolean) {

        val packet = byteArrayOf(
            0x05, 0x00, 0x01, 0x07,
            if (on) 0x01 else 0x00
        )

        sendPacket(
            packet,
            if (on) "เปิดหน้าจอแล้ว"
            else "ปิดหน้าจอแล้ว"
        )
    }

    private fun sendClear() {

        val g = gatt ?: return
        val ch = writeChar ?: return

        scope.launch {
            writeData(
                g,
                ch,
                byteArrayOf(
                    0x06, 0x00, 0x02,
                    0x01, 0x00, 0x00
                )
            )

            delay(50)

            val black = ByteArray(
                PANEL_WIDTH * PANEL_HEIGHT * 2
            )

            writeData(
                g,
                ch,
                buildPixelPacket(black)
            )

            showToast("ส่งคำสั่งล้างหน้าจอแล้ว")
        }
    }

    private fun sendPacket(
        packet: ByteArray,
        message: String
    ) {
        val g = gatt
        val ch = writeChar

        if (
            g == null ||
            ch == null ||
            !connected
        ) {
            showToast("กรุณาเชื่อมต่อแผงไฟก่อน")
            return
        }

        scope.launch {
            writeData(g, ch, packet)
            showToast(message)
        }
    }

    private fun sendText(
        text: String,
        color: Int,
        direction: Int,
        speed: Int
    ) {
        val g = gatt
        val ch = writeChar

        if (
            g == null ||
            ch == null ||
            !connected
        ) {
            showToast("กรุณาเชื่อมต่อแผงไฟก่อน")
            return
        }

        if (text.isBlank()) {
            showToast("กรุณากรอกข้อความ")
            return
        }

        scope.launch {
            try {
                val bytes = text.toByteArray(Charsets.UTF_8)

                if (bytes.size > 255) {
                    showToast("ข้อความยาวเกินขนาดที่รองรับ")
                    return@launch
                }

                val r =
                    ((color shr 16) and 255).toByte()

                val green =
                    ((color shr 8) and 255).toByte()

                val b =
                    (color and 255).toByte()

                val payloadLen = bytes.size + 8

                val packet =
                    ByteArray(payloadLen + 4)

                packet[0] =
                    (payloadLen and 255).toByte()

                packet[1] =
                    ((payloadLen shr 8) and 255).toByte()

                packet[2] = 0
                packet[3] = 1
                packet[4] = direction.toByte()
                packet[5] = speed.toByte()
                packet[6] = r
                packet[7] = green
                packet[8] = b
                packet[9] = 0
                packet[10] = 0
                packet[11] = bytes.size.toByte()

                System.arraycopy(
                    bytes, 0,
                    packet, 12,
                    bytes.size
                )

                writeData(g, ch, packet)

                val bitmap = Bitmap.createBitmap(
                    PANEL_WIDTH,
                    PANEL_HEIGHT,
                    Bitmap.Config.ARGB_8888
                )

                val canvas = Canvas(bitmap)

                canvas.drawColor(
                    android.graphics.Color.BLACK
                )

                val paint = Paint().apply {
                    this.color = color
                    textSize = 14f
                    isAntiAlias = false

                    typeface =
                        android.graphics.Typeface.DEFAULT_BOLD

                    textAlign = Paint.Align.CENTER
                }

                val y =
                    PANEL_HEIGHT / 2f -
                    (paint.ascent() + paint.descent()) / 2f

                canvas.drawText(
                    text,
                    PANEL_WIDTH / 2f,
                    y,
                    paint
                )

                writeData(
                    g,
                    ch,
                    buildPixelPacket(
                        convertBitmap(bitmap)
                    )
                )

                showToast("ส่งข้อความแล้ว")

            } catch (e: Exception) {
                showToast(
                    "ส่งข้อมูลผิดพลาด: ${e.message}"
                )
            }
        }
    }

    private fun sendGraphic(
        text: String,
        color: Int
    ) {
        val bitmap = Bitmap.createBitmap(
            PANEL_WIDTH,
            PANEL_HEIGHT,
            Bitmap.Config.ARGB_8888
        )

        val canvas = Canvas(bitmap)

        canvas.drawColor(
            android.graphics.Color.BLACK
        )

        val paint = Paint().apply {
            this.color = color
            textSize = 13f
            isAntiAlias = false

            typeface =
                android.graphics.Typeface.DEFAULT_BOLD

            textAlign = Paint.Align.CENTER
        }

        canvas.drawText(
            text,
            PANEL_WIDTH / 2f,
            PANEL_HEIGHT / 2f -
                (paint.ascent() + paint.descent()) / 2f,
            paint
        )

        sendPacket(
            buildPixelPacket(convertBitmap(bitmap)),
            "ส่งภาพ $text แล้ว"
        )
    }

    private fun convertBitmap(
        bitmap: Bitmap
    ): ByteArray {

        val data = ByteArray(
            PANEL_WIDTH * PANEL_HEIGHT * 2
        )

        var index = 0

        for (y in 0 until PANEL_HEIGHT) {
            for (x in 0 until PANEL_WIDTH) {

                val p = bitmap.getPixel(x, y)

                val r = (p shr 16) and 255
                val g = (p shr 8) and 255
                val b = p and 255

                val rgb565 =
                    ((r and 0xF8) shl 8) or
                    ((g and 0xFC) shl 3) or
                    (b shr 3)

                data[index++] =
                    (rgb565 and 255).toByte()

                data[index++] =
                    ((rgb565 shr 8) and 255).toByte()
            }
        }

        bitmap.recycle()

        return data
    }

    private fun buildPixelPacket(
        data: ByteArray
    ): ByteArray {

        require(
            data.size ==
            PANEL_WIDTH * PANEL_HEIGHT * 2
        )

        val length = data.size + 4

        val packet = ByteArray(data.size + 8)

        packet[0] = (length and 255).toByte()

        packet[1] =
            ((length shr 8) and 255).toByte()

        packet[2] = 0x02
        packet[3] = 0x00

        packet[4] = PANEL_WIDTH.toByte()
        packet[5] = PANEL_HEIGHT.toByte()

        packet[6] = 0x01
        packet[7] = 0x00

        System.arraycopy(
            data, 0,
            packet, 8,
            data.size
        )

        return packet
    }

    @SuppressLint("MissingPermission")
    private suspend fun writeData(
        g: BluetoothGatt,
        ch: BluetoothGattCharacteristic,
        data: ByteArray
    ) {
        writeMutex.withLock {

            val mtu = 20

            val noResponse =
                (ch.properties and
                BluetoothGattCharacteristic
                    .PROPERTY_WRITE_NO_RESPONSE) != 0

            val mode =
                if (noResponse) {
                    BluetoothGattCharacteristic
                        .WRITE_TYPE_NO_RESPONSE
                } else {
                    BluetoothGattCharacteristic
                        .WRITE_TYPE_DEFAULT
                }

            var offset = 0

            while (offset < data.size) {

                if (!connected || gatt !== g) {
                    throw IllegalStateException(
                        "Bluetooth disconnected"
                    )
                }

                val size = minOf(
                    mtu,
                    data.size - offset
                )

                val chunk = data.copyOfRange(
                    offset,
                    offset + size
                )

                val result =
                    if (Build.VERSION.SDK_INT >= 33) {

                        g.writeCharacteristic(
                            ch,
                            chunk,
                            mode
                        )

                    } else {

                        @Suppress("DEPRECATION")
                        ch.value = chunk

                        @Suppress("DEPRECATION")
                        ch.writeType = mode

                        @Suppress("DEPRECATION")
                        if (g.writeCharacteristic(ch)) {
                            BluetoothStatusCodes.SUCCESS
                        } else {
                            BluetoothStatusCodes.ERROR_UNKNOWN
                        }
                    }

                if (
                    result != BluetoothStatusCodes.SUCCESS
                ) {
                    throw IllegalStateException(
                        "BLE write error: $result"
                    )
                }

                offset += size

                delay(
                    if (noResponse) 25 else 50
                )
            }
        }
    }

    private fun showToast(message: String) {
        runOnUiThread {
            Toast.makeText(
                this,
                message,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    @SuppressLint("MissingPermission")
    override fun onDestroy() {

        stopScan()

        scope.cancel()

        gatt?.disconnect()
        gatt?.close()

        gatt = null
        writeChar = null

        super.onDestroy()
    }
}

// ========================================
// APP UI
// ========================================

private enum class Screen {
    HOME,
    TEXT,
    GALLERY,
    REMOTE
}

@Composable
fun LEDStudioApp(
    status: String,
    device: String,
    connected: Boolean,
    onConnect: () -> Unit,
    onSendText: (String, Int, Int, Int) -> Unit,
    onSendPreset: (String, Int) -> Unit,
    onPower: (Boolean) -> Unit,
    onClear: () -> Unit
) {
    var screen by remember {
        mutableStateOf(Screen.HOME)
    }

    when (screen) {

        Screen.HOME -> {

            Column(
                Modifier
                    .fillMaxSize()
                    .padding(16.dp)
            ) {

                Text(
                    "LED STUDIO TH",
                    color = Color(0xFFFFD700),
                    fontSize = 27.sp,
                    fontWeight = FontWeight.Black
                )

                Text(
                    "64 x 20 LED MATRIX",
                    color = Color.Gray
                )

                Spacer(Modifier.height(15.dp))

                Button(
                    onClick = onConnect,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("🔵 ")

                    Text(
                        if (connected) device
                        else "ค้นหาแผงไฟ Bluetooth"
                    )
                }

                Text(
                    status,
                    color = Color(0xFF4FC3F7),
                    fontSize = 12.sp
                )

                Spacer(Modifier.height(24.dp))

                val menu = listOf(
                    Triple(
                        "ข้อความ",
                        "✏️",
                        Screen.TEXT
                    ),
                    Triple(
                        "แกลเลอรี่",
                        "🖼️",
                        Screen.GALLERY
                    ),
                    Triple(
                        "รีโมท",
                        "🎮",
                        Screen.REMOTE
                    )
                )

                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    horizontalArrangement =
                        Arrangement.spacedBy(12.dp),
                    verticalArrangement =
                        Arrangement.spacedBy(12.dp)
                ) {

                    items(menu.size) { index ->

                        val item = menu[index]

                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(120.dp)
                                .clickable {
                                    screen = item.third
                                },
                            colors = CardDefaults.cardColors(
                                containerColor =
                                    Color(0xFF25252B)
                            )
                        ) {

                            Column(
                                Modifier.fillMaxSize(),
                                horizontalAlignment =
                                    Alignment.CenterHorizontally,
                                verticalArrangement =
                                    Arrangement.Center
                            ) {

                                Text(
                                    item.second,
                                    fontSize = 35.sp
                                )

                                Spacer(Modifier.height(8.dp))

                                Text(
                                    item.first,
                                    color = Color.White
                                )
                            }
                        }
                    }
                }
            }
        }

        Screen.TEXT -> TextScreen(
            onBack = {
                screen = Screen.HOME
            },
            onSend = onSendText
        )

        Screen.GALLERY -> GalleryScreenNew(
            onBack = {
                screen = Screen.HOME
            },
            onSend = onSendPreset
        )

        Screen.REMOTE -> RemoteScreenNew(
            onBack = {
                screen = Screen.HOME
            },
            onPower = onPower,
            onClear = onClear,
            onSend = { text, color ->
                onSendText(
                    text,
                    color,
                    1,
                    50
                )
            }
        )
    }
}

// ========================================
// TEXT SCREEN
// ========================================

@Composable
private fun TextScreen(
    onBack: () -> Unit,
    onSend: (String, Int, Int, Int) -> Unit
) {
    var text by remember {
        mutableStateOf("HELLO THAILAND")
    }

    var color by remember {
        mutableIntStateOf(
            android.graphics.Color.YELLOW
        )
    }

    var direction by remember {
        mutableIntStateOf(1)
    }

    var speed by remember {
        mutableFloatStateOf(50f)
    }

    val colors = listOf(
        android.graphics.Color.RED,
        android.graphics.Color.YELLOW,
        android.graphics.Color.GREEN,
        android.graphics.Color.CYAN,
        android.graphics.Color.BLUE,
        android.graphics.Color.MAGENTA,
        android.graphics.Color.WHITE
    )

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {

        Row(
            verticalAlignment = Alignment.CenterVertically
        ) {

            TextButton(onClick = onBack) {
                Text(
                    "← กลับ",
                    color = Color.Yellow
                )
            }

            Text(
                "แก้ไขข้อความ",
                color = Color.Yellow,
                fontSize = 20.sp
            )
        }

        OutlinedTextField(
            value = text,
            onValueChange = {
                text = it
            },
            label = {
                Text("ข้อความ LED")
            },
            modifier = Modifier.fillMaxWidth()
        )

        Text(
            "${text.length} ตัวอักษร",
            color = Color.Gray
        )

        Spacer(Modifier.height(16.dp))

        Text(
            "เลือกสี",
            color = Color.White
        )

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement =
                Arrangement.SpaceBetween
        ) {

            colors.forEach { c ->

                Box(
                    Modifier
                        .size(34.dp)
                        .background(
                            Color(c),
                            CircleShape
                        )
                        .border(
                            2.dp,
                            if (color == c)
                                Color.White
                            else Color.Transparent,
                            CircleShape
                        )
                        .clickable {
                            color = c
                        }
                )
            }
        }

        Spacer(Modifier.height(18.dp))

        Text(
            "ทิศทาง",
            color = Color.White
        )

        Row(
            horizontalArrangement =
                Arrangement.spacedBy(5.dp)
        ) {

            listOf(
                "ซ้าย",
                "นิ่ง",
                "ขวา"
            ).forEachIndexed { i, label ->

                Button(
                    onClick = {
                        direction =
                            if (i == 0) 1
                            else if (i == 1) 0
                            else 2
                    },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor =
                            if (
                                direction ==
                                listOf(1, 0, 2)[i]
                            ) {
                                Color(0xFF795500)
                            } else {
                                Color.DarkGray
                            }
                    )
                ) {
                    Text(label)
                }
            }
        }

        Spacer(Modifier.height(18.dp))

        Text(
            "ความเร็ว ${speed.toInt()}%",
            color = Color.White
        )

        Slider(
            value = speed,
            onValueChange = {
                speed = it
            },
            valueRange = 10f..100f
        )

        Button(
            onClick = {
                onSend(
                    text,
                    color,
                    direction,
                    speed.toInt()
                )
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("ส่งข้อความไปยัง LED")
        }
    }
}

// ========================================
// GALLERY SCREEN
// ========================================

@Composable
private fun GalleryScreenNew(
    onBack: () -> Unit,
    onSend: (String, Int) -> Unit
) {

    val presets = listOf(
        "WELCOME" to android.graphics.Color.YELLOW,
        "HELLO" to android.graphics.Color.CYAN,
        "STOP" to android.graphics.Color.RED,
        "SLOW DOWN" to android.graphics.Color.YELLOW,
        "THANK YOU" to android.graphics.Color.GREEN,
        "HAPPY" to android.graphics.Color.MAGENTA,
        "OPEN" to android.graphics.Color.WHITE,
        "SALE" to android.graphics.Color.RED
    )

    Column(
        Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {

        Row(
            verticalAlignment = Alignment.CenterVertically
        ) {

            TextButton(onClick = onBack) {
                Text(
                    "← กลับ",
                    color = Color.Yellow
                )
            }

            Text(
                "แกลเลอรี่",
                color = Color.Yellow,
                fontSize = 20.sp
            )
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            horizontalArrangement =
                Arrangement.spacedBy(10.dp),
            verticalArrangement =
                Arrangement.spacedBy(10.dp)
        ) {

            items(presets.size) { index ->

                val preset = presets[index]

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(90.dp)
                        .clickable {
                            onSend(
                                preset.first,
                                preset.second
                            )
                        },
                    colors = CardDefaults.cardColors(
                        containerColor =
                            Color(0xFF25252B)
                    )
                ) {

                    Box(
                        Modifier.fillMaxSize(),
                        contentAlignment =
                            Alignment.Center
                    ) {

                        Text(
                            preset.first,
                            color = Color(preset.second),
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

// ========================================
// REMOTE SCREEN
// ========================================

@Composable
private fun RemoteScreenNew(
    onBack: () -> Unit,
    onPower: (Boolean) -> Unit,
    onClear: () -> Unit,
    onSend: (String, Int) -> Unit
) {

    Column(
        Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {

        Row(
            verticalAlignment = Alignment.CenterVertically
        ) {

            TextButton(onClick = onBack) {
                Text(
                    "← กลับ",
                    color = Color.Yellow
                )
            }

            Text(
                "รีโมทควบคุม",
                color = Color.Yellow,
                fontSize = 20.sp
            )
        }

        Button(
            onClick = {
                onPower(true)
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("เปิดหน้าจอ")
        }

        Button(
            onClick = {
                onPower(false)
            },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = Color(0xFFB71C1C)
            )
        ) {
            Text("ปิดหน้าจอ")
        }

        Button(
            onClick = onClear,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = Color(0xFF455A64)
            )
        ) {
            Text("ล้างหน้าจอ")
        }

        Spacer(Modifier.height(20.dp))

        Text(
            "ข้อความด่วน",
            color = Color.White
        )

        listOf(
            "STOP" to android.graphics.Color.RED,
            "SLOW DOWN" to android.graphics.Color.YELLOW,
            "THANK YOU" to android.graphics.Color.GREEN,
            "WELCOME" to android.graphics.Color.CYAN
        ).forEach { item ->

            OutlinedButton(
                onClick = {
                    onSend(
                        item.first,
                        item.second
                    )
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    item.first,
                    color = Color(item.second)
                )
            }
        }
    }
}
