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
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ==========================================
// 1. Data Models & Constants
// ==========================================
data class DiscoveredDevice(
    val name: String,
    val address: String,
    val device: BluetoothDevice
)

data class LedDimension(
    val cols: Int,
    val rows: Int,
    val label: String
)

val SupportedDimensions = listOf(
    LedDimension(16, 16, "16×16 (สี่เหลี่ยม)"),
    LedDimension(32, 16, "32×16 (ป้ายมินิ)"),
    LedDimension(64, 16, "64×16 (ป้ายยาวมาตรฐาน)"),
    LedDimension(64, 20, "64×20 (บอร์ด TR2310 ของคุณ)"),
    LedDimension(64, 32, "64×32 (ป้าย 2:1)"),
    LedDimension(96, 20, "96×20 (ป้ายยาวพิเศษ)"),
    LedDimension(128, 32, "128×32 (ป้ายบิ๊กไซส์)")
)

enum class LedLanguage(val displayName: String, val code: Byte) {
    THAI("ภาษาไทย", 0x01),
    ENGLISH("English", 0x02),
    CHINESE("中文", 0x03),
    JAPANESE("日本語", 0x04)
}

data class MenuItem(val label: String, val iconText: String, val color: Color, val screenId: String)
data class GalleryItem(val id: String, val category: String, val label: String, val text: String, val color: Color)
data class ProgramItem(val id: Long, val text: String, val color: Color, var isChecked: Boolean = true)

val PresetColors = listOf(
    Color(0xFFEF4444), Color(0xFFF97316), Color(0xFFFACC15),
    Color(0xFF22C55E), Color(0xFF38BDF8), Color(0xFF8B5CF6),
    Color(0xFFEC4899), Color(0xFFFFFFFF)
)

val DefaultGalleryItems = listOf(
    GalleryItem("1", "การแสดงออก", "ทักทาย", "HEY BRO!", Color(0xFFFACC15)),
    GalleryItem("2", "การแสดงออก", "ยินดี", "COOL", Color(0xFF38BDF8)),
    GalleryItem("3", "ขับขี่", "ระวัง", "TAXI", Color(0xFFF97316)),
    GalleryItem("4", "ขับขี่", "บอกลา", "BYE BYE!", Color(0xFFEF4444)),
    GalleryItem("5", "ฤดูกาล", "ฮาโลวีน", "PUMPKIN", Color(0xFF8B5CF6)),
    GalleryItem("6", "ความคิดสร้างสรรค์", "ข้อความเท่ๆ", "NONSENSE", Color(0xFFEC4899))
)

// ==========================================
// 2. Packet Builder
// ==========================================
object LedPacketBuilder {
    private const val HEADER: Byte = 0x7E
    private const val FOOTER: Byte = 0xEF.toByte()

    fun buildPowerPacket(isOn: Boolean): ByteArray {
        return byteArrayOf(HEADER, 0x04, 0x04, if (isOn) 0x01 else 0x00, 0x00, 0xFF.toByte(), 0xFF.toByte(), 0x00, FOOTER)
    }

    fun buildBrightnessPacket(levelPercent: Int): ByteArray {
        val level = levelPercent.coerceIn(0, 100).toByte()
        return byteArrayOf(HEADER, 0x04, 0x01, level, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x00, FOOTER)
    }

    fun buildRotationPacket(is180: Boolean): ByteArray {
        return byteArrayOf(HEADER, 0x04, 0x0C, if (is180) 0x01 else 0x00, 0x00, 0x00, 0x00, 0x00, FOOTER)
    }

    fun buildTextPacket(text: String, language: LedLanguage, speed: Int, color: Color, direction: Byte = 0x00): ByteArray {
        val textBytes = text.toByteArray(StandardCharsets.UTF_8)
        val length = (textBytes.size + 9).coerceAtMost(255).toByte()
        val r = (color.red * 255).toInt().toByte()
        val g = (color.green * 255).toInt().toByte()
        val b = (color.blue * 255).toInt().toByte()

        val packet = mutableListOf<Byte>()
        packet.add(HEADER)
        packet.add(length)
        packet.add(0x11) // Command ID สำหรับ Text
        packet.add(language.code)
        packet.add(speed.coerceIn(1, 10).toByte())
        packet.add(direction) // 0x00 = ซ้าย, 0x01 = ขวา, 0x02 = หยุดนิ่ง
        packet.add(r)
        packet.add(g)
        packet.add(b)
        textBytes.forEach { packet.add(it) }
        packet.add(FOOTER)
        return packet.toByteArray()
    }

    fun buildBitmapPacket(matrix: List<Color>, cols: Int, rows: Int): ByteArray {
        val packet = mutableListOf<Byte>()
        packet.add(HEADER)
        packet.add(0x42)
        packet.add((cols and 0xFF).toByte())
        packet.add((rows and 0xFF).toByte())
        matrix.forEach { c ->
            val isLit = (c.red + c.green + c.blue) > 0.2f
            packet.add(if (isLit) 0x01 else 0x00)
        }
        packet.add(FOOTER)
        return packet.toByteArray()
    }
}

// ==========================================
// 3. MainActivity (Gatt Connection & Auto MTU)
// ==========================================
class MainActivity : ComponentActivity() {
    private var bluetoothAdapter: BluetoothAdapter? = null
    private var bluetoothGatt: BluetoothGatt? = null
    private var writeCharacteristic: BluetoothGattCharacteristic? = null
    private var negotiatedChunkSize: Int = 20

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        initBluetoothSafely()

        setContent {
            val darkColors = darkColorScheme(
                primary = Color(0xFFFACC15),
                onPrimary = Color(0xFF0F172A),
                surface = Color(0xFF1E293B),
                onSurface = Color(0xFFF8FAFC),
                background = Color(0xFF0F172A),
                onBackground = Color(0xFFF8FAFC)
            )
            MaterialTheme(colorScheme = darkColors) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    MainAppNavigation(
                        onScanClick = { onFound, onFinish -> startBleScan(onFound, onFinish) },
                        onConnectDevice = { device, onStateChange -> connectToGatt(device, onStateChange) },
                        onDisconnect = { disconnectGatt() },
                        onSendPacket = { data -> sendBleDataChunked(data) }
                    )
                }
            }
        }
    }

    private fun initBluetoothSafely() {
        try {
            val bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            bluetoothAdapter = bluetoothManager?.adapter
        } catch (e: Throwable) {
            bluetoothAdapter = null
        }
    }

    @SuppressLint("MissingPermission")
    private fun startBleScan(onFound: (DiscoveredDevice) -> Unit, onFinish: () -> Unit) {
        try {
            val adapter = bluetoothAdapter
            if (adapter == null || !adapter.isEnabled) {
                Toast.makeText(this, "กรุณาเปิดบลูทูธก่อนสแกน", Toast.LENGTH_SHORT).show()
                onFinish()
                return
            }
            val scanner = adapter.bluetoothLeScanner
            val callback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    val dev = result.device
                    val name = dev.name ?: "อุปกรณ์นิรนาม"
                    runOnUiThread { onFound(DiscoveredDevice(name, dev.address, dev)) }
                }
                override fun onScanFailed(errorCode: Int) { runOnUiThread { onFinish() } }
            }
            scanner.startScan(callback)
            window.decorView.postDelayed({
                try { scanner.stopScan(callback) } catch (_: Throwable) {}
                runOnUiThread { onFinish() }
            }, 6000)
        } catch (e: Throwable) {
            onFinish()
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectToGatt(device: BluetoothDevice, onStateChange: (Boolean, String) -> Unit) {
        try {
            disconnectGatt()
            runOnUiThread { onStateChange(false, "กำลังเชื่อมต่อกับ ${device.name ?: "อุปกรณ์"}...") }

            val gattCallback = object : BluetoothGattCallback() {
                override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        disconnectGatt()
                        runOnUiThread { onStateChange(false, "การเชื่อมต่อล้มเหลว") }
                        return
                    }
                    if (newState == BluetoothProfile.STATE_CONNECTED) {
                        runOnUiThread { onStateChange(false, "เชื่อมต่อสำเร็จ กำลังตั้งค่า MTU...") }
                        gatt.requestMtu(512)
                    } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                        writeCharacteristic = null
                        negotiatedChunkSize = 20
                        runOnUiThread { onStateChange(false, "ตัดการเชื่อมต่อแล้ว") }
                    }
                }

                override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
                    negotiatedChunkSize = if (status == BluetoothGatt.GATT_SUCCESS && mtu > 23) mtu - 3 else 20
                    gatt.discoverServices()
                }

                override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        runOnUiThread { onStateChange(false, "ไม่พบบริการของบอร์ดไฟ") }
                        return
                    }
                    val preferredUuids = listOf("fa02", "ae01", "ffe1", "fff1")
                    var targetChar: BluetoothGattCharacteristic? = null

                    for (service in gatt.services) {
                        for (char in service.characteristics) {
                            val props = char.properties
                            val isWritable = (props and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0 ||
                                    (props and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                            if (isWritable) {
                                val uuidLower = char.uuid.toString().lowercase(Locale.ROOT)
                                if (preferredUuids.any { uuidLower.contains(it) }) {
                                    targetChar = char
                                    break
                                }
                                if (targetChar == null) targetChar = char
                            }
                        }
                    }

                    writeCharacteristic = targetChar
                    if (targetChar != null) {
                        runOnUiThread { onStateChange(true, "เชื่อมต่อสำเร็จ (พร้อมใช้งาน)") }
                    } else {
                        runOnUiThread { onStateChange(false, "บอร์ดไม่รองรับช่องทางการเขียนข้อมูล") }
                    }
                }
            }
            bluetoothGatt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                device.connectGatt(this, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            } else {
                device.connectGatt(this, false, gattCallback)
            }
        } catch (e: Throwable) {
            runOnUiThread { onStateChange(false, "เกิดข้อผิดพลาด: ${e.localizedMessage}") }
        }
    }

    @SuppressLint("MissingPermission")
    private fun disconnectGatt() {
        try {
            bluetoothGatt?.disconnect()
            bluetoothGatt?.close()
        } catch (_: Throwable) {} finally {
            bluetoothGatt = null
            writeCharacteristic = null
            negotiatedChunkSize = 20
        }
    }

    @SuppressLint("MissingPermission")
    private fun sendBleDataChunked(data: ByteArray) {
        val gatt = bluetoothGatt
        val char = writeCharacteristic
        if (gatt == null || char == null) {
            runOnUiThread { Toast.makeText(this, "กรุณาเชื่อมต่อป้ายไฟ LED ก่อนใช้งาน", Toast.LENGTH_SHORT).show() }
            return
        }
        val writeType = if ((char.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }

        CoroutineScope(Dispatchers.IO).launch {
            try {
                var offset = 0
                val chunkSize = negotiatedChunkSize.coerceAtLeast(20)
                while (offset < data.size) {
                    val end = (offset + chunkSize).coerceAtMost(data.size)
                    val chunk = data.copyOfRange(offset, end)

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        gatt.writeCharacteristic(char, chunk, writeType)
                    } else {
                        @Suppress("DEPRECATION")
                        char.writeType = writeType
                        @Suppress("DEPRECATION")
                        char.value = chunk
                        @Suppress("DEPRECATION")
                        gatt.writeCharacteristic(char)
                    }
                    offset = end
                    if (offset < data.size) delay(25)
                }
            } catch (_: Throwable) {}
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        disconnectGatt()
    }
}

// ==========================================
// 4. Main App Screen & Navigation (UX ปรับปรุงใหม่)
// ==========================================
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainAppNavigation(
    onScanClick: ((DiscoveredDevice) -> Unit, () -> Unit) -> Unit,
    onConnectDevice: (BluetoothDevice, (Boolean, String) -> Unit) -> Unit,
    onDisconnect: () -> Unit,
    onSendPacket: (ByteArray) -> Unit
) {
    var isScanning by remember { mutableStateOf(false) }
    var isConnected by remember { mutableStateOf(false) }
    var connectionStatus by remember { mutableStateOf("ยังไม่เชื่อมต่อป้ายไฟ") }
    var showDeviceList by remember { mutableStateOf(false) }
    val discoveredDevices = remember { mutableStateListOf<DiscoveredDevice>() }

    var selectedDimension by remember { mutableStateOf(SupportedDimensions[3]) } // 64×20 TR2310
    var currentScreen by remember { mutableStateOf("main") }

    val programList = remember { mutableStateListOf<ProgramItem>() }

    val menuItems = listOf(
        MenuItem("คำ", "✍️", Color(0xFF38BDF8), "text"),
        MenuItem("แกลเลอรี่", "🖼️", Color(0xFFEC4899), "gallery"),
        MenuItem("รายการโปรแกรม", "📺", Color(0xFFFACC15), "program"),
        MenuItem("รูปภาพทำเอง", "🎨", Color(0xFF22C55E), "draw"),
        MenuItem("แอนิเมชั่นทำเอง", "🏃", Color(0xFF10B981), "main"),
        MenuItem("รีโมท", "🎮", Color(0xFF6366F1), "main"),
        MenuItem("จังหวะ", "🎵", Color(0xFFF59E0B), "main"),
        MenuItem("นาฬิกา", "🕒", Color(0xFF3B82F6), "main"),
        MenuItem("ข้อความรูปภาพ", "🏞️", Color(0xFFEF4444), "main"),
        MenuItem("ติดตั้ง", "⚙️", Color(0xFF94A3B8), "settings")
    )

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val granted = results.values.all { it }
        if (granted) {
            discoveredDevices.clear()
            isScanning = true
            showDeviceList = true
            onScanClick(
                { device -> if (discoveredDevices.none { it.address == device.address }) discoveredDevices.add(device) },
                { isScanning = false }
            )
        } else {
            connectionStatus = "กรุณาเปิดสิทธิ์เชื่อมต่อบลูทูธ"
        }
    }

    fun triggerScan() {
        val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        permissionLauncher.launch(perms)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("ALL-COLOR LED Panel", fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = { currentScreen = "settings" }) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp)
        ) {
            // การ์ดแสดงผลเชื่อมต่อ
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = "สถานะการเชื่อมต่อ", fontSize = 12.sp, color = Color.Gray)
                        Text(
                            text = connectionStatus,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isConnected) Color(0xFF4ADE80) else Color(0xFFEF4444)
                        )
                    }
                    if (isConnected) {
                        OutlinedButton(onClick = {
                            onDisconnect()
                            isConnected = false
                            connectionStatus = "ตัดการเชื่อมต่อแล้ว"
                        }) {
                            Text("ตัดการเชื่อมต่อ", fontSize = 11.sp)
                        }
                    } else {
                        Button(onClick = { triggerScan() }, enabled = !isScanning) {
                            Text(if (isScanning) "กำลังค้นหา..." else "ค้นหาบอร์ด", fontSize = 11.sp)
                        }
                    }
                }
            }

            // แสดงอุปกรณ์ที่พบ
            AnimatedVisibility(visible = showDeviceList && discoveredDevices.isNotEmpty()) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .heightIn(max = 160.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    LazyColumn(modifier = Modifier.padding(8.dp)) {
                        items(discoveredDevices) { dev ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        showDeviceList = false
                                        onConnectDevice(dev.device) { success, msg ->
                                            isConnected = success
                                            connectionStatus = msg
                                        }
                                    }
                                    .padding(8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(dev.name, fontWeight = FontWeight.Bold)
                                Text("เชื่อมต่อ >", color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // จัดการเปลี่ยน Screen (Navigation Flow)
            when (currentScreen) {
                "main" -> {
                    Text("เมนูควบคุมป้ายไฟ", fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 8.dp))
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        items(menuItems) { item ->
                            Card(
                                modifier = Modifier
                                    .aspectRatio(1f)
                                    .clickable { if (item.screenId != "main") currentScreen = item.screenId },
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxSize().padding(8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Text(item.iconText, fontSize = 28.sp)
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(item.label, fontSize = 12.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
                                }
                            }
                        }
                    }
                }
                "text" -> TextCustomizerScreen(
                    onBack = { currentScreen = "main" },
                    onSend = { text, lang, speed, color, dir -> onSendPacket(LedPacketBuilder.buildTextPacket(text, lang, speed, color, dir)) },
                    onAddToProgram = { text, color -> programList.add(ProgramItem(System.currentTimeMillis(), text, color)) }
                )
                "gallery" -> GalleryScreen(
                    onBack = { currentScreen = "main" },
                    onSelectItem = { item -> onSendPacket(LedPacketBuilder.buildTextPacket(item.text, LedLanguage.ENGLISH, 5, item.color)) }
                )
                "draw" -> DragAndDrawPixelScreen(
                    dimension = selectedDimension,
                    onBack = { currentScreen = "main" },
                    onSend = { matrix -> onSendPacket(LedPacketBuilder.buildBitmapPacket(matrix, selectedDimension.cols, selectedDimension.rows)) }
                )
                "program" -> ProgramScreen(
                    items = programList,
                    onBack = { currentScreen = "main" },
                    onDelete = { programList.removeAt(it) },
                    onPlay = {
                        CoroutineScope(Dispatchers.Main).launch {
                            programList.filter { it.isChecked }.forEach { item ->
                                onSendPacket(LedPacketBuilder.buildTextPacket(item.text, LedLanguage.THAI, 5, item.color))
                                delay(4000)
                            }
                        }
                    }
                )
                "settings" -> SettingsScreen(
                    dimension = selectedDimension,
                    onDimensionChange = { selectedDimension = it },
                    onBack = { currentScreen = "main" },
                    onRotate = { is180 -> onSendPacket(LedPacketBuilder.buildRotationPacket(is180)) },
                    onClear = { onSendPacket(LedPacketBuilder.buildPowerPacket(false)) }
                )
            }
        }
    }
}

// ==========================================
// 5. Screen Components
// ==========================================

@Composable
fun TextCustomizerScreen(
    onBack: () -> Unit,
    onSend: (String, LedLanguage, Int, Color, Byte) -> Unit,
    onAddToProgram: (String, Color) -> Unit
) {
    var text by remember { mutableStateOf("สวัสดี TR2310") }
    var selectedLang by remember { mutableStateOf(LedLanguage.THAI) }
    var speed by remember { mutableFloatStateOf(5f) }
    var selectedColor by remember { mutableStateOf(PresetColors[2]) }
    var direction by remember { mutableStateOf<Byte>(0x00) } // 0 = ซ้าย, 1 = ขวา, 2 = นิ่ง

    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, contentDescription = "Back") }
            Text("แต่งข้อความขึ้นป้าย", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text("กรุณากรอกข้อความ") },
            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)
        )
        Text("เลือกสีอักษร", fontWeight = FontWeight.Bold, fontSize = 14.sp)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
            items(PresetColors) { color ->
                Box(
                    modifier = Modifier.size(36.dp).clip(CircleShape).background(color)
                        .border(width = if (selectedColor == color) 3.dp else 1.dp, color = Color.White, shape = CircleShape)
                        .clickable { selectedColor = color }
                )
            }
        }
        Text("ทิศทางการวิ่ง", fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
            FilterChip(selected = direction == 0x00.toByte(), onClick = { direction = 0x00 }, label = { Text("วิ่งซ้าย") })
            FilterChip(selected = direction == 0x01.toByte(), onClick = { direction = 0x01 }, label = { Text("วิ่งขวา") })
            FilterChip(selected = direction == 0x02.toByte(), onClick = { direction = 0x02 }, label = { Text("หยุดนิ่ง") })
        }
        Button(onClick = { onSend(text, selectedLang, speed.toInt(), selectedColor, direction) }, modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) {
            Text("ส่งขึ้นป้ายไฟ 🚀")
        }
        OutlinedButton(onClick = { onAddToProgram(text, selectedColor) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
            Text("+ เพิ่มเข้าโปรแกรมเล่นวน")
        }
    }
}

@Composable
fun GalleryScreen(onBack: () -> Unit, onSelectItem: (GalleryItem) -> Unit) {
    val categories = listOf("ยอดฮิต", "การแสดงออก", "ขับขี่", "ฤดูกาล", "ความคิดสร้างสรรค์")
    var selectedCat by remember { mutableStateOf("การแสดงออก") }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, contentDescription = "Back") }
            Text("แกลเลอรี่พิกเซลสไตล์", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
            items(categories) { cat ->
                FilterChip(selected = selectedCat == cat, onClick = { selectedCat = cat }, label = { Text(cat) })
            }
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f)
        ) {
            items(DefaultGalleryItems.filter { it.category == selectedCat }) { item ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.clickable { onSelectItem(item) }
                ) {
                    Column(modifier = Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(item.text, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = item.color)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(item.label, fontSize = 12.sp, color = Color.LightGray)
                    }
                }
            }
        }
    }
}

@Composable
fun DragAndDrawPixelScreen(dimension: LedDimension, onBack: () -> Unit, onSend: (List<Color>) -> Unit) {
    val totalPixels = dimension.cols * dimension.rows
    val pixels = remember(dimension) { mutableStateListOf<Color>().apply { repeat(totalPixels) { add(Color.Black) } } }
    var brushColor by remember { mutableStateOf(PresetColors[0]) }
    var isEraser by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, contentDescription = "Back") }
                Text("วาดพิกเซลเอง", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
            Row {
                FilterChip(selected = isEraser, onClick = { isEraser = true }, label = { Text("ยางลบ") })
                Spacer(modifier = Modifier.width(4.dp))
                OutlinedButton(onClick = { for (i in pixels.indices) pixels[i] = Color.Black }) { Text("ล้างจอ") }
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
            items(PresetColors) { color ->
                Box(
                    modifier = Modifier.size(30.dp).clip(CircleShape).background(color)
                        .border(width = if (!isEraser && brushColor == color) 2.5.dp else 1.dp, color = Color.White, shape = CircleShape)
                        .clickable { isEraser = false; brushColor = color }
                )
            }
        }

        // กระดานวาดแบบลากนิ้วต่อเนื่อง (Drag to Draw)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF090D16))
                .pointerInput(dimension) {
                    detectDragGestures { change, _ ->
                        val touchX = change.position.x
                        val touchY = change.position.y
                        val cellWidth = size.width / dimension.cols
                        val cellHeight = size.height / dimension.rows
                        val col = (touchX / cellWidth).toInt().coerceIn(0, dimension.cols - 1)
                        val row = (touchY / cellHeight).toInt().coerceIn(0, dimension.rows - 1)
                        val idx = row * dimension.cols + col
                        if (idx in pixels.indices) {
                            pixels[idx] = if (isEraser) Color.Black else brushColor
                        }
                    }
                }
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                for (r in 0 until dimension.rows) {
                    Row(modifier = Modifier.weight(1f)) {
                        for (c in 0 until dimension.cols) {
                            val idx = r * dimension.cols + c
                            val cellColor = pixels.getOrElse(idx) { Color.Black }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .border(0.5.dp, Color(0xFF1E293B))
                                    .background(if (cellColor == Color.Black) Color.Transparent else cellColor)
                                    .clickable { pixels[idx] = if (isEraser) Color.Black else brushColor }
                            )
                        }
                    }
                }
            }
        }
        Button(onClick = { onSend(pixels.toList()) }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
            Text("ส่งภาพศิลปะขึ้นป้ายไฟ")
        }
    }
}

@Composable
fun ProgramScreen(items: List<ProgramItem>, onBack: () -> Unit, onDelete: (Int) -> Unit, onPlay: () -> Unit) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, contentDescription = "Back") }
            Text("รายการโปรแกรมเล่นวน", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
        if (items.isEmpty()) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("ยังไม่มีโปรแกรมในเครื่อง\nให้ไปสร้างที่เมนู 'แต่งข้อความ' ก่อนนะ", textAlign = TextAlign.Center, color = Color.Gray)
            }
        } else {
            LazyColumn(modifier = Modifier.weight(1f).padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(items.size) { idx ->
                    val item = items[idx]
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Row(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = item.isChecked, onCheckedChange = { item.isChecked = it })
                            Text(item.text, color = item.color, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            IconButton(onClick = { onDelete(idx) }) { Text("ลบ", color = Color.Red) }
                        }
                    }
                }
            }
            Button(onClick = onPlay, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                Text("เริ่มเล่นโปรแกรมวนซ้ำทั้งหมด")
            }
        }
    }
}

@Composable
fun SettingsScreen(dimension: LedDimension, onDimensionChange: (LedDimension) -> Unit, onBack: () -> Unit, onRotate: (Boolean) -> Unit, onClear: () -> Unit) {
    var is180 by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, contentDescription = "Back") }
            Text("ตั้งค่าระบบ", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("ขนาดพิกเซลหน้าจอ LED", fontWeight = FontWeight.Bold)
                SupportedDimensions.forEach { dim ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { onDimensionChange(dim) }.padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(dim.label, color = if (dimension == dim) MaterialTheme.colorScheme.primary else Color.White)
                        if (dimension == dim) Text("✓", color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("หมุนหน้าจอ 180 องศา")
                    Switch(checked = is180, onCheckedChange = { is180 = it; onRotate(it) })
                }
                Spacer(modifier = Modifier.height(12.dp))
                Button(onClick = onClear, colors = ButtonDefaults.buttonColors(containerColor = Color.Red), modifier = Modifier.fillMaxWidth()) {
                    Text("เคลียร์ค่าหน้าจอทั้งหมด")
                }
            }
        }
    }
}

