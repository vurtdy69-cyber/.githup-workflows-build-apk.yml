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
import androidx.compose.foundation.lazy.LazyRow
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.nio.charset.StandardCharsets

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

data class GalleryItem(
    val id: String,
    val category: String,
    val label: String,
    val text: String,
    val color: Color,
    val language: LedLanguage = LedLanguage.ENGLISH
)

data class ProgramItem(
    val id: Long,
    val text: String,
    val color: Color,
    var isChecked: Boolean = true
)

// ==========================================
// 2. Packet Builder (ตัวแปลงเฟรมข้อมูลไบต์)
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

    fun buildBrightnessPacket(levelPercent: Int): ByteArray {
        val level = levelPercent.coerceIn(0, 100).toByte()
        return byteArrayOf(
            HEADER, 0x04, 0x01, level,
            0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x00, FOOTER
        )
    }

    fun buildRainbowPacket(speed: Int): ByteArray {
        return byteArrayOf(
            HEADER, 0x04, 0x06, 0x01,
            speed.coerceIn(1, 10).toByte(),
            0x00, 0x00, 0x00, FOOTER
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

    fun buildBitmapPacket(matrix: List<Color>, cols: Int, rows: Int): ByteArray {
        val packet = mutableListOf<Byte>()
        packet.add(HEADER)
        packet.add(0x42)
        packet.add(cols.toByte())
        packet.add(rows.toByte())
        matrix.forEach { c ->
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        bluetoothAdapter = bluetoothManager?.adapter

        setContent {
            val darkColors = darkColorScheme(
                primary = Color(0xFFFACC15),
                onPrimary = Color(0xFF0F172A),
                surface = Color(0xFF141A26),
                onSurface = Color(0xFFF1F5F9),
                background = Color(0xFF0B0F17),
                onBackground = Color(0xFFF1F5F9)
            )
            MaterialTheme(colorScheme = darkColors) {
                MainAppScreen(
                    onScanClick = { onFound: (DiscoveredDevice) -> Unit, onFinish: () -> Unit ->
                        startBleScan(onFound, onFinish)
                    },
                    onConnectDevice = { device: BluetoothDevice, onStateChange: (Boolean, String) -> Unit ->
                        connectToGatt(device, onStateChange)
                    },
                    onDisconnect = { disconnectGatt() },
                    onSendPacket = { data: ByteArray -> sendBleDataChunked(data) }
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
                    var targetChar: BluetoothGattCharacteristic? = null
                    for (service in gatt.services) {
                        for (ch in service.characteristics) {
                            val props = ch.properties
                            val canWrite = (props and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
                            val canWriteNoResp = (props and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                            if (canWrite || canWriteNoResp) {
                                targetChar = ch
                                break
                            }
                        }
                        if (targetChar != null) break
                    }
                    writeCharacteristic = targetChar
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
    private fun sendBleDataChunked(data: ByteArray) {
        val gatt = bluetoothGatt
        val ch = writeCharacteristic
        if (gatt == null || ch == null) {
            Toast.makeText(this, "คำเตือน: ยังไม่ได้เชื่อมต่ออุปกรณ์ BLE (ทำงานในโหมดจำลอง)", Toast.LENGTH_SHORT).show()
            return
        }

        CoroutineScope(Dispatchers.IO).launch {
            val chunkSize = 20
            var offset = 0
            while (offset < data.size) {
                val end =
