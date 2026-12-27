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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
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
// 1. Data Models & Constants (ตามคู่มือ iPixel Color)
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
    LedDimension(16, 16, "16×16 (สี่เหลี่ยมจัตุรัส)"),
    LedDimension(32, 16, "32×16 (ป้ายมินิ)"),
    LedDimension(64, 16, "64×16 (ป้ายยาวมาตรฐาน)"),
    LedDimension(64, 20, "64×20 (บอร์ด TR2310 ของคุณ)"),
    LedDimension(64, 32, "64×32 (ป้ายหน้ากว้าง 2:1)"),
    LedDimension(96, 16, "96×16 (ป้ายยาว 1 เมตร)"),
    LedDimension(96, 20, "96×20 (ป้ายยาวพิเศษ)"),
    LedDimension(128, 16, "128×16 (ป้ายยาวขนาดใหญ่)"),
    LedDimension(128, 32, "128×32 (ป้ายบิ๊กไซต์ Ultra Wide)")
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
// 2. Packet Builder (ตัวแปลงโปรโตคอลไบต์)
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
        packet.add((cols and 0xFF).toByte())
        packet.add((rows and 0xFF).toByte())
        matrix.forEach { c ->
            val isLit = (c.red + c.green + c.blue) > 0.2f
            packet.add(if (isLit) 0x01 else 0x00)
        }
        packet.add(FOOTER)
        return packet.toByteArray()
    }

    fun buildClockPacket(): ByteArray {
        val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
        return buildTextPacket(timeStr, LedLanguage.ENGLISH, 1, Color(0xFF38BDF8))
    }
}

// ==========================================
// 3. Main Activity (Crash-Safe + Auto MTU)
// ==========================================

class MainActivity : ComponentActivity() {

    private var bluetoothAdapter: BluetoothAdapter? = null
    private var bluetoothGatt: BluetoothGatt? = null
    private var writeCharacteristic: BluetoothGattCharacteristic? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            val bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            bluetoothAdapter = bluetoothManager?.adapter
        } catch (e: Exception) {
            bluetoothAdapter = null
        }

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
        try {
            val adapter = bluetoothAdapter
            if (adapter == null || !adapter.isEnabled) {
                Toast.makeText(this, "กรุณาเปิดบลูทูธบนโทรศัพท์ก่อนสแกน", Toast.LENGTH_SHORT).show()
                onFinish()
                return
            }

            val scanner = adapter.bluetoothLeScanner
            if (scanner == null) {
                Toast.makeText(this, "ไม่พบบริการบลูทูธ LE", Toast.LENGTH_SHORT).show()
                onFinish()
                return
            }

            val callback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    try {
                        val dev = result.device
                        val name = dev.name ?: "อุปกรณ์นิรนาม"
                        onFound(DiscoveredDevice(name, dev.address, dev))
                    } catch (e: SecurityException) {
                        // ignore
                    }
                }
                override fun onScanFailed(errorCode: Int) {
                    onFinish()
                }
            }

            scanner.startScan(callback)
            window.decorView.postDelayed({
                try {
                    scanner.stopScan(callback)
                } catch (e: Exception) {
                    // ignore
                }
                onFinish()
            }, 8000)
        } catch (e: Exception) {
            Toast.makeText(this, "เกิดข้อผิดพลาดในการสแกน: ${e.localizedMessage}", Toast.LENGTH_SHORT).show()
            onFinish()
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectToGatt(device: BluetoothDevice, onStateChange: (Boolean, String) -> Unit) {
        try {
            bluetoothGatt?.close()
            bluetoothGatt = device.connectGatt(this, false, object : BluetoothGattCallback() {
                override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                    if (newState == BluetoothProfile.STATE_CONNECTED) {
                        val devName = try { device.name ?: device.addr
