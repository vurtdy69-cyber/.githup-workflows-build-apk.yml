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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.nio.charset.StandardCharsets
import java.util.UUID

// ==========================================
// 1. Data Models & Constants
// ==========================================

data class DiscoveredDevice(
    val name: String,
    val address: String,
    val device: BluetoothDevice
)

enum class LedLanguage(val displayName: String, val code: Byte) {
    THAI("ภาษาไทย", 0x01),
    ENGLISH("English", 0x02),
    CHINESE("中文 (จีน)", 0x03),
    JAPANESE("日本語 (ญี่ปุ่น)", 0x04)
}

data class PresetItem(
    val id: String,
    val title: String,
    val category: String,
    val text: String,
    val color: Color,
    val language: LedLanguage
)

// ==========================================
// 2. Packet Builder (ระบบแปลงเฟรมแพ็กเกจ)
// ==========================================

object LedPacketBuilder {
    private const val HEADER: Byte = 0x7E
    private const val FOOTER: Byte = 0xEF.toByte()

    fun buildPowerPacket(isOn: Boolean): ByteArray {
        return byteArrayOf(
            HEADER, 0x04, 0x04,
            if (isOn) 0x01 else 0x00,
            0x00, 0xFF.toByte(), 0xFF.toByte(), 0x00, FOOTER
        )
    }

    fun buildColorPacket(red: Int, green: Int, blue: Int): ByteArray {
        return byteArrayOf(
            HEADER, 0x07, 0x05, 0x03,
            red.toByte(), green.toByte(), blue.toByte(),
            0x10, FOOTER
        )
    }

    fun buildBrightnessPacket(levelPercent: Int): ByteArray {
        val level = levelPercent.coerceIn(0, 100).toByte()
        return byteArrayOf(
            HEADER, 0x04, 0x01, level,
            0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x00, FOOTER
        )
    }

    fun buildTextPacket(text: String, language: LedLanguage, speed: Int, color: Color): ByteArray {
        val textBytes = text.toByteArray(StandardCharsets.UTF_8)
        val length = (textBytes.size + 8).toByte()
        val r = (color.red * 255).toInt().toByte()
        val g = (color.green * 255).toInt().toByte()
        val b = (color.blue * 255).toInt().toByte()

        val packet = mutableListOf<Byte>()
        packet.add(HEADER)
        packet.add(length)
        packet.add(0x11)
        packet.add(language.code)
        packet.add(speed.coerceIn(1, 10).toByte())
        packet.add(r)
        packet.add(g)
        packet.add(b)
        textBytes.forEach { packet.add(it) }
        packet.add(FOOTER)
        return packet.toByteArray()
    }

    fun buildBitmapPacket(matrix: List<Color>): ByteArray {
        val packet = mutableListOf<Byte>()
        packet.add(HEADER)
        packet.add(0x42)
        matrix.take(64).forEach { c ->
            val isLit = (c.red + c.green + c.blue) > 0.2f
            packet.add(if (isLit) 0x01 else 0x00)
        }
        packet.add(FOOTER)
        return packet.toByteArray()
    }
}

// ==========================================
// 3. Main Activity
// ==========================================

class MainActivity : ComponentActivity() {

    private var bluetoothAdapter: BluetoothAdapter? = null
    private var bluetoothGatt: BluetoothGatt? = null
    private var writeCharacteristic: BluetoothGattCharacteristic? = null

    private val serviceUuid = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
    private val charUuid = UUID.fromString("0000fff3-0000-1000-8000-00805f9b34fb")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        bluetoothAdapter = bluetoothManager?.adapter

        setContent {
            MaterialTheme {
                MainAppScreen(
                    onScanClick = { onFound, onFinish -> startBleScan(onFound, onFinish) },
                    onConnectDevice = { device, onStateChange -> connectToGatt(device, onStateChange) },
                    onDisconnect = { disconnectGatt() },
                    onSendPacket = { data -> sendBleData(data) }
                )
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startBleScan(onFound: (DiscoveredDevice) -> Unit, onFinish: () -> Unit) {
        val scanner = bluetoothAdapter?.bluetoothLeScanner
        if (scanner == null) {
            Toast.makeText(this, "กรุณาเปิดบลูทูธก่อนสแกน", Toast.LENGTH_SHORT).show()
            onFinish()
            return
        }

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val dev = result.device
                val name = dev.name ?: "อุปกรณ์นิรนาม"
                onFound(DiscoveredDevice(name, dev.address, dev))
            }
            override fun onScanFailed(errorCode: Int) {
                onFinish()
            }
        }

        scanner.startScan(callback)
        window.decorView.postDelayed({
            try { scanner.stopScan(callback) } catch (_: Exception) {}
            onFinish()
        }, 8000)
    }

    @SuppressLint("MissingPermission")
    private fun connectToGatt(device: BluetoothDevice, onStateChange: (Boolean, String) -> Unit) {
        bluetoothGatt?.close()
        bluetoothGatt = device.connectGatt(this, false, object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    runOnUiThread { onStateChange(true, device.name ?: device.address) }
                    gatt.discoverServices()
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    runOnUiThread { onStateChange(false, "") }
                    writeCharacteristic = null
                }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    val service = gatt.getService(serviceUuid) ?: gatt.services.firstOrNull()
                    writeCharacteristic = service?.getCharacteristic(charUuid)
                        ?: service?.characteristics?.firstOrNull()
                }
            }
        })
    }

    @SuppressLint("MissingPermission")
    private fun disconnectGatt() {
        bluetoothGatt?.disconnect()
        bluetoothGatt?.close()
        bluetoothGatt = null
        writeCharacteristic = null
    }

    @SuppressLint("MissingPermission")
    private fun sendBleData(data: ByteArray) {
        val gatt = bluetoothGatt
        val ch = writeCharacteristic
        if (gatt == null || ch == null) {
            Toast.makeText(this, "ยังไม่ได้เชื่อมต่ออุปกรณ์ BLE (ส่งในโหมดจำลอง)", Toast.LENGTH_SHORT).show()
            return
        }
        ch.value = data
        ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        gatt.writeCharacteristic(ch)
    }
}

// ==========================================
// 4. Main App UI Screen (Jetpack Compose)
// ==========================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainAppScreen(
    onScanClick: ((DiscoveredDevice) -> Unit, () -> Unit) -> Unit,
    onConnectDevice: (BluetoothDevice, (Boolean, String) -> Unit) -> Unit,
    onDisconnect: () -> Unit,
    onSendPacket: (ByteArray) -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var isConnected by remember { mutableStateOf(false) }
    var connectedName by remember { mutableStateOf("") }
    var isScanning by remember { mutableStateOf(false) }
    val discoveredList = remember { mutableStateListOf<DiscoveredDevice>() }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val granted = permissions.values.all { it }
        if (granted) {
            isScanning = true
            discoveredList.clear()
            onScanClick({ dev ->
                if (discoveredList.none { it.address == dev.address }) {
                    discoveredList.add(dev)
                }
            }, { isScanning = false })
        }
    }

    fun checkAndScan() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_CONNECT
                )
            )
        } else {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.BLUETOOTH,
                    Manifest.permission.BLUETOOTH_ADMIN
                )
            )
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("LED Studio TH", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text(
                            if (isConnected) "เชื่อมต่อแล้ว: $connectedName" else "ยังไม่ได้เชื่อมต่อ",
                            fontSize = 12.sp,
                            color = if (isConnected) Color(0xFF4CAF50) else Color.Gray
                        )
                    }
                },
                actions = {
                    if (isConnected) {
                        OutlinedButton(onClick = {
                            onDisconnect()
                            isConnected = false
                            connectedName = ""
                        }) {
                            Text("ตัดการเชื่อมต่อ")
                        }
                    } else {
                        Button(
                            onClick = { checkAndScan() },
                            enabled = !isScanning
                        ) {
                            Text(if (isScanning) "กำลังค้นหา..." else "สแกน BLE")
                        }
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Text("💡", fontSize = 20.sp) },
                    label = { Text("ควบคุมไฟ") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Text("💬", fontSize = 20.sp) },
                    label = { Text("ข้อความ") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Text("🏷️", fontSize = 20.sp) },
                    label = { Text("พรีเซ็ต") }
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    icon = { Text("🎨", fontSize = 20.sp) },
                    label = { Text("DIY วาด") }
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp)
        ) {
            AnimatedVisibility(visible = !isConnected && discoveredList.isNotEmpty()) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text("อุปกรณ์ BLE ที่พบรอบข้าง:", fontWeight = FontWeight.Bold)
                        LazyColumn(modifier = Modifier.heightIn(max = 160.dp)) {
                            items(discoveredList) { dev ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            onConnectDevice(dev.device) { ok, name ->
                                                isConnected = ok
                                                connectedName = name
                                            }
                                        }
                                        .padding(vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Text(dev.name, fontWeight = FontWeight.Medium)
                                        Text(dev.address, fontSize = 11.sp, color = Color.Gray)
                                    }
                                    Button(onClick = {
                                        onConnectDevice(dev.device) { ok, name ->
                                            isConnected = ok
                                            connectedName = name
                                        }
                                    }) {
                                        Text("เชื่อมต่อ")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            when (selectedTab) {
                0 -> LightControlTab(onSendPacket)
                1 -> MarqueeTextTab(onSendPacket)
                2 -> PresetLibraryTab(onSendPacket)
                3 -> DiyMatrixTab(onSendPacket)
            }
        }
    }
}

// ==========================================
// 5. Tab 1: Light Control (ควบคุมไฟ)
// ==========================================

@Composable
fun LightControlTab(onSendPacket: (ByteArray) -> Unit) {
    var isPowerOn by remember { mutableStateOf(true) }
    var brightness by remember { mutableFloatStateOf(80f) }
    var selectedColor by remember { mutableStateOf(Color(0xFF2196F3)) }
    var isRainbowMode by remember { mutableStateOf(false) }

    val presetColors = listOf(
        Color.Red, Color(0xFFFF9800), Color.Yellow,
        Color.Green, Color.Cyan, Color.Blue, Color(0xFF9C27B0), Color.White
    )

    LazyColumn(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("สวิตช์ไฟหลัก", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Text(if (isPowerOn) "สถานะ: เปิดไฟอยู่" else "สถานะ: ปิดไฟ", fontSize = 12.sp, color = Color.Gray)
                    }
                    Switch(
                        checked = isPowerOn,
                        onCheckedChange = {
                            isPowerOn = it
                            onSendPacket(LedPacketBuilder.buildPowerPacket(it))
                        }
                    )
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("ความสว่าง: ${brightness.toInt()}%", fontWeight = FontWeight.Bold)
                    Slider(
                        value = brightness,
                        onValueChange = { brightness = it },
                        onValueChangeFinished = {
                            onSendPacket(LedPacketBuilder.buildBrightnessPacket(brightness.toInt()))
                        },
                        valueRange = 0f..100f
                    )
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("จานสีด่วน", fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        presetColors.forEach { color ->
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(color)
                                    .border(
                                        width = if (selectedColor == color) 3.dp else 1.dp,
                                        color = if (selectedColor == color) Color.Black else Color.LightGray,
                                        shape = CircleShape
                                    )
                                    .clickable {
                                        selectedColor = color
                                        isRainbowMode = false
                                        val r = (color.red * 255).toInt()
                                        val g = (color.green * 255).toInt()
                                        val b = (color.blue * 255).toInt()
                                        onSendPacket(LedPacketBuilder.buildColorPacket(r, g, b))
                                    }
                            )
                        }
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (isRainbowMode) Color(0xFFE8EAF6) else MaterialTheme.colorScheme.surface
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("โหมดสีรุ้งหมุนวน (Rainbow Effect)", fontWeight = FontWeight.Bold)
                        Text("ไฟจะวิ่งสลับสีสันอัตโนมัติ", fontSize = 12.sp, color = Color.Gray)
                    }
                    Button(
                        onClick = {
                            isRainbowMode = !isRainbowMode
                            if (isRainbowMode) {
                                onSendPacket(byteArrayOf(0x7E, 0x04, 0x06, 0x01, 0x05, 0x00, 0x00, 0x00, 0xEF.toByte()))
                            }
                        }
                    ) {
                        Text(if (isRainbowMode) "เปิดอยู่" else "เปิดโหมดรุ้ง")
                    }
                }
            }
        }
    }
}

// ==========================================
// 6. Tab 2: Marquee Text (ข้อความวิ่งหลายภาษา)
// ==========================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MarqueeTextTab(onSendPacket: (ByteArray) -> Unit) {
    var textInput by remember { mutableStateOf("ยินดีต้อนรับ สู่ LED Studio TH") }
    var selectedLang by remember { mutableStateOf(LedLanguage.THAI) }
    var speed by remember { mutableFloatStateOf(5f) }
    var selectedColor by remember { mutableStateOf(Color.Red) }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            OutlinedTextField(
                value = textInput,
                onValueChange = { textInput = it },
                label = { Text("ข้อความที่ต้องการส่งขึ้นจอ LED") },
                modifier = Modifier.fillMaxWidth()
            )
        }

        item {
            Text("เลือกภาษาการเข้ารหัส:", fontWeight = FontWeight.Bold)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LedLanguage.values().forEach { lang ->
                    FilterChip(
                        selected = selectedLang == lang,
                        onClick = { selectedLang = lang },
                        label = { Text(lang.displayName) }
                    )
                }
            }
        }

        item {
            Text("ความเร็วตัวอักษรวิ่ง: ${speed.toInt()}", fontWeight = FontWeight.Bold)
            Slider(
                value = speed,
                onValueChange = { speed = it },
                valueRange = 1f..10f,
                steps = 8
            )
        }

        item {
            Button(
                onClick = {
                    val packet = LedPacketBuilder.buildTextPacket(
                        text = textInput,
                        language = selectedLang,
                        speed = speed.toInt(),
                        color = selectedColor
                    )
                    onSendPacket(packet)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
            ) {
                Text("🚀 ส่งข้อความขึ้นจอ LED ทันที", fontSize = 16.sp)
            }
        }
    }
}

// ==========================================
// 7. Tab 3: Preset Library (พรีเซ็ตเทศกาล & ป้ายเตือน)
// ==========================================

@Composable
fun PresetLibraryTab(onSendPacket: (ByteArray) -> Unit) {
    val presets = remember {
        listOf(
            PresetItem("1", "สุขสันต์วันสงกรานต์", "เทศกาล", "💦 สุขสันต์วันสงกรานต์ 💦", Color(0xFF00BCD4), LedLanguage.THAI),
            PresetItem("2", "ซินเจียยู่อี่ ซินนี้ฮวดใช้", "เทศกาล", "🧧 新年快乐 ซินเจียยู่อี่ 🧧", Color.Red, LedLanguage.CHINESE),
            PresetItem("3", "สวัสดีปีใหม่ Happy New Year", "เทศกาล", "🎉 Happy New Year 2025 🎉", Color(0xFFFFEB3B), LedLanguage.ENGLISH),
            PresetItem("4", "ธงชาติไทย (ไตรรงค์)", "ธงชาติ", "🇹🇭 THAILAND 🇹🇭", Color(0xFF1A237E), LedLanguage.THAI),
            PresetItem("5", "ป้ายหยุด (STOP)", "จราจร", "🛑 STOP - หยุดตรวจ 🛑", Color.Red, LedLanguage.ENGLISH),
            PresetItem("6", "ป้ายเตือนระวังเขตก่อสร้าง", "ป้ายเตือน", "⚠️ ระวังเขตก่อสร้างข้างหน้า ⚠️", Color(0xFFFF9800), LedLanguage.THAI)
        )
    }

    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(presets) { item ->
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        val packet = LedPacketBuilder.buildTextPacket(
                            text = item.text,
                            language = item.language,
                            speed = 6,
                            color = item.color
                        )
                        onSendPacket(packet)
                    }
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    AssistChip(
                        onClick = {},
                        label = { Text(item.category, fontSize = 10.sp) }
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(item.title, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        item.text,
                        fontSize = 11.sp,
                        color = item.color,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

// ==========================================
// 8. Tab 4: DIY Matrix (กระดานวาดจุดพิกเซล)
// ==========================================

@Composable
fun DiyMatrixTab(onSendPacket: (ByteArray) -> Unit) {
    val matrixSize = 8
    val grid = remember { mutableStateListOf<Color>().apply { repeat(64) { add(Color.Black) } } }
    var activeBrushColor by remember { mutableStateOf(Color.Red) }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text("กระดานวาดรูปพิกเซล (8x8 Matrix)", fontWeight = FontWeight.Bold)
        Text("แตะเพื่อวาดจุดสี และส่งขึ้นหน้าจอ LED", fontSize = 12.sp, color = Color.Gray)

        Spacer(modifier = Modifier.height(12.dp))

        Box(
            modifier = Modifier
                .size(260.dp)
                .background(Color(0xFF1E1E1E), RoundedCornerShape(8.dp))
                .padding(8.dp)
        ) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(matrixSize),
                modifier = Modifier.fillMaxSize()
            ) {
                items(64) { index ->
                    Box(
                        modifier = Modifier
                            .padding(2.dp)
                            .aspectRatio(1f)
                            .clip(CircleShape)
                            .background(grid[index])
                            .border(0.5.dp, Color.DarkGray, CircleShape)
                            .clickable {
                                grid[index] = if (grid[index] == activeBrushColor) Color.Black else activeBrushColor
                            }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(Color.Red, Color.Green, Color.Blue, Color.Yellow, Color.White).forEach { color ->
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(color)
                        .border(
                            if (activeBrushColor == color) 3.dp else 1.dp,
                            if (activeBrushColor == color) Color.Black else Color.LightGray,
                            CircleShape
                        )
                        .clickable { activeBrushColor = color }
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = { repeat(64) { grid[it] = Color.Black } },
                modifier = Modifier.weight(1f)
            ) {
                Text("ล้างกระดาน")
            }

            Button(
                onClick = {
                    val packet = LedPacketBuilder.buildBitmapPacket(grid)
                    onSendPacket(packet)
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("ส่งรูปขึ้นจอ")
            }
        }
    }
}

