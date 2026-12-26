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
import androidx.core.content.ContextCompat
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
            isScanning = tru

