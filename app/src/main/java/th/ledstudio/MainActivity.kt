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
import android.bluetooth.BluetoothStatusCodes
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ==========================================
// 1. Data Models & Constants
// ==========================================
data class DiscoveredDevice(val name: String, val address: String, val device: BluetoothDevice)
data class LedDimension(val cols: Int, val rows: Int, val label: String)
data class MenuItem(val label: String, val iconText: String, val screenId: String)
data class ProgramItem(val id: Long, val text: String, val color: Color, val isChecked: Boolean = true)
data class PixelArtAsset(val pattern: List<String>, val palette: Map<Char, Color>)
data class AnimationFrame(val pattern: List<String>, val palette: Map<Char, Color>)

data class AnimatedGalleryAsset(
    val id: String,
    val category: String,
    val label: String,
    val frames: List<AnimationFrame>,
    val delayMs: Long = 180L
)

data class GalleryItem(
    val id: String,
    val category: String,
    val label: String,
    val text: String,
    val color: Color,
    val language: LedLanguage = LedLanguage.ENGLISH,
    val icon: String = "",
    val flagStripes: List<Color>? = null,
    val pixelArt: PixelArtAsset? = null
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

enum class BoardScaleMode { FIT_CENTER, STRETCH_FULL }

val PresetColors = listOf(
    Color(0xFFEF4444), Color(0xFFF97316), Color(0xFFFACC15),
    Color(0xFF22C55E), Color(0xFF38BDF8), Color(0xFF8B5CF6),
    Color(0xFFEC4899), Color(0xFFFFFFFF)
)

// ==========================================
// 2. Packet Builder (Fixed 8-Byte Text + Full RGB / 1-Bit Bitmap)
// ==========================================
object LedPacketBuilder {
    private const val HEADER: Byte = 0x7E
    private const val FOOTER: Byte = 0xEF.toByte()

    fun buildPowerPacket(isOn: Boolean): ByteArray = byteArrayOf(
        HEADER, 0x04, 0x04, if (isOn) 0x01 else 0x00,
        0x00, 0xFF.toByte(), 0xFF.toByte(), 0x00, FOOTER
    )

    fun buildBrightnessPacket(levelPercent: Int): ByteArray = byteArrayOf(
        HEADER, 0x04, 0x01, levelPercent.coerceIn(0, 100).toByte(),
        0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x00, FOOTER
    )

    fun buildRainbowPacket(speed: Int): ByteArray = byteArrayOf(
        HEADER, 0x04, 0x06, 0x01, speed.coerceIn(1, 10).toByte(),
        0x00, 0x00, 0x00, FOOTER
    )

    fun buildRotationPacket(is180: Boolean): ByteArray = byteArrayOf(
        HEADER, 0x04, 0x0C, if (is180) 0x01 else 0x00,
        0x00, 0x00, 0x00, 0x00, FOOTER
    )

    // โครงสร้าง 8 ไบต์ตามต้นฉบับ (ไม่แทรกไบต์ direction เกิน)
    fun buildTextPacket(text: String, language: LedLanguage, speed: Int, color: Color): ByteArray {
        val textBytes = text.toByteArray(StandardCharsets.UTF_8)
        val length = (textBytes.size + 8).coerceAtMost(255).toByte()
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

    fun buildClockPacket(): ByteArray {
        val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
        return buildTextPacket(timeStr, LedLanguage.ENGLISH, 1, Color(0xFF38BDF8))
    }

    // ส่งภาพแบบ Full RGB (3 ไบต์ต่อพิกเซล) หรือ 1-bit (เลือกสลับได้ใน Settings)
    fun buildBitmapPacket(matrix: List<Color>, cols: Int, rows: Int, useRgb: Boolean = true): ByteArray {
        val packet = mutableListOf<Byte>()
        packet.add(HEADER)
        packet.add(if (useRgb) 0x43 else 0x42)
        packet.add((cols and 0xFF).toByte())
        packet.add((rows and 0xFF).toByte())
        if (useRgb) {
            matrix.forEach { c ->
                packet.add((c.red * 255).toInt().toByte())
                packet.add((c.green * 255).toInt().toByte())
                packet.add((c.blue * 255).toInt().toByte())
            }
        } else {
            matrix.forEach { c ->
                val isLit = (c.red + c.green + c.blue) > 0.2f
                packet.add(if (isLit) 0x01 else 0x00)
            }
        }
        packet.add(FOOTER)
        return packet.toByteArray()
    }
}

// ==========================================
// 3. Auto-Scaler (ปรับขนาดภาพตามแผงอัตโนมัติ)
// ==========================================
object PixelBoardScaler {
    fun scalePatternToBoard(
        pattern: List<String>,
        palette: Map<Char, Color>,
        boardCols: Int,
        boardRows: Int,
        mode: BoardScaleMode = BoardScaleMode.FIT_CENTER
    ): List<Color> {
        val board = MutableList(boardCols * boardRows) { Color.Black }
        val srcH = pattern.size
        val srcW = pattern.firstOrNull()?.length ?: 0
        if (srcH == 0 || srcW == 0 || boardCols <= 0 || boardRows <= 0) return board

        when (mode) {
            BoardScaleMode.STRETCH_FULL -> {
                for (y in 0 until boardRows) {
                    val srcY = ((y * srcH) / boardRows).coerceIn(0, srcH - 1)
                    val rowStr = pattern[srcY]
                    for (x in 0 until boardCols) {
                        val srcX = ((x * srcW) / boardCols).coerceIn(0, rowStr.length - 1)
                        board[y * boardCols + x] = palette[rowStr[srcX]] ?: Color.Black
                    }
                }
            }
            BoardScaleMode.FIT_CENTER -> {
                val scale = minOf(boardCols.toFloat() / srcW, boardRows.toFloat() / srcH)
                val targetW = (srcW * scale).toInt().coerceAtLeast(1)
                val targetH = (srcH * scale).toInt().coerceAtLeast(1)
                val offsetX = (boardCols - targetW) / 2
                val offsetY = (boardRows - targetH) / 2

                for (y in 0 until targetH) {
                    val srcY = ((y * srcH) / targetH).coerceIn(0, srcH - 1)
                    val rowStr = pattern[srcY]
                    for (x in 0 until targetW) {
                        val srcX = ((x * srcW) / targetW).coerceIn(0, rowStr.length - 1)
                        val bx = offsetX + x
                        val by = offsetY + y
                        if (bx in 0 until boardCols && by in 0 until boardRows) {
                            board[by * boardCols + bx] = palette[rowStr[srcX]] ?: Color.Black
                        }
                    }
                }
            }
        }
        return board
    }

    fun buildFlagMatrix(stripes: List<Color>, cols: Int, rows: Int): List<Color> {
        val result = MutableList(cols * rows) { Color.Black }
        if (stripes.isEmpty()) return result
        for (r in 0 until rows) {
            val stripeIdx = ((r.toFloat() / rows) * stripes.size).toInt().coerceIn(0, stripes.lastIndex)
            val rowColor = stripes[stripeIdx]
            for (c in 0 until cols) result[r * cols + c] = rowColor
        }
        return result
    }
}

// ==========================================
// 4. Pixel Art Library (Honda, Toyota, Yamaha, Kawasaki + Traffic Signs)
// ==========================================
object PixelArtLibrary {
    private val pal = mapOf(
        '.' to Color.Black, 'R' to Color(0xFFEF4444), 'G' to Color(0xFF22C55E),
        'B' to Color(0xFF3B82F6), 'C' to Color(0xFF38BDF8), 'Y' to Color(0xFFFACC15),
        'W' to Color(0xFFFFFFFF)
    )

    val HONDA = PixelArtAsset(listOf(
        "..RRRRRRRRRRRR..", ".R............R.", "R.RR........RR.R", "R.RR........RR.R",
        "R.RR........RR.R", "R.RR........RR.R", "R.RRR......RRR.R", "R.RRRRRRRRRRRR.R",
        "R.RRRRRRRRRRRR.R", "R.RRR......RRR.R", "R.RR........RR.R", "R.RR........RR.R",
        "R..RR......RR..R", "R..RR......RR..R", ".R............R.", "..RRRRRRRRRRRR.."
    ), pal)

    val TOYOTA = PixelArtAsset(listOf(
        "................", "....RRRRRRRR....", "..RR..RRRR..RR..", ".R...R.RR.R...R.",
        "R...R..RR..R...R", "R..RRRRRRRRRR..R", "R..R...RR...R..R", "R...RRR..RRR...R",
        "R......RR......R", "R......RR......R", "R......RR......R", "R......RR......R",
        ".R.....RR.....R.", "..RR...RR...RR..", "....RRRRRRRR....", "................"
    ), pal)

    val YAMAHA = PixelArtAsset(listOf(
        "....BBBBBBBB....", "..BB........BB..", ".B.....WW.....B.", ".B.....WW.....B.",
        "B..W...WW...W..B", "B...W..WW..W...B", "B....W.WW.W....B", "B.....WWWW.....B",
        "B....WWWWWW....B", "B...WW.WW.WW...B", "B..WW..WW..WW..B", "B.WW...WW...WW.B",
        ".B.....WW.....B.", ".B............B.", "..BB........BB..", "....BBBBBBBB...."
    ), pal)

    val KAWASAKI = PixelArtAsset(listOf(
        "................", ".GGG........GGG.", ".GGG.......GGG..", ".GGG......GGG...",
        ".GGG.....GGG....", ".GGG....GGG.....", ".GGG...GGG......", ".GGG..GGG.......",
        ".GGGGGGGG.......", ".GGG...GGG......", ".GGG....GGG.....", ".GGG.....GGG....",
        ".GGG......GGG...", ".GGG.......GGG..", ".GGG........GGG.", "................"
    ), pal)

    val SIGN_STOP = PixelArtAsset(listOf(
        "....RRRRRRRR....", "...RWWWWWWWWR...", "..RW........WR..", ".RW..........WR.",
        "RW............WR", "RW............WR", "RW.WWWWWWWWWW.WR", "RW.WWWWWWWWWW.WR",
        "RW.WWWWWWWWWW.WR", "RW.WWWWWWWWWW.WR", "RW............WR", "RW............WR",
        ".RW..........WR.", "..RW........WR..", "...RWWWWWWWWR...", "....RRRRRRRR...."
    ), pal)

    val SIGN_NO_PARKING = PixelArtAsset(listOf(
        "....RRRRRRRR....", "..RRRRRRRRRRRR..", ".RRR........RRR.", ".RRRR........RR.",
        "RR..RR........RR", "RR...RR.......RR", "RR....RR......RR", "RR.....RR.....RR",
        "RR......RR....RR", "RR.......RR...RR", "RR........RR..RR", "RR.........RR.RR",
        ".RR........RRRR.", ".RRR........RRR.", "..RRRRRRRRRRRR..", "....RRRRRRRR...."
    ), pal)

    val SIGN_LEFT = PixelArtAsset(listOf(
        "................", ".......CC.......", "......CCC.......", ".....CCCC.......",
        "....CCCCC.......", "...CCCCCC.......", "..CCCCCCCCCCCCCC", ".CCCCCCCCCCCCCCC",
        ".CCCCCCCCCCCCCCC", "..CCCCCCCCCCCCCC", "...CCCCCC.......", "....CCCCC.......",
        ".....CCCC.......", "......CCC.......", ".......CC.......", "................"
    ), pal)

    val SIGN_RIGHT = PixelArtAsset(listOf(
        "................", ".......CC.......", ".......CCC......", ".......CCCC.....",
        ".......CCCCC....", ".......CCCCCC...", "CCCCCCCCCCCCCC..", "CCCCCCCCCCCCCCC.",
        "CCCCCCCCCCCCCCC.", "CCCCCCCCCCCCCC..", ".......CCCCCC...", ".......CCCCC....",
        ".......CCCC.....", ".......CCC......", ".......CC.......", "................"
    ), pal)

    val SIGN_WARNING = PixelArtAsset(listOf(
        ".......YY.......", "......YYYY......", "......Y..Y......", ".....Y....Y.....",
        ".....Y.YY.Y.....", "....Y..YY..Y....", "....Y..YY..Y....", "...Y...YY...Y...",
        "...Y...YY...Y...", "..Y....YY....Y..", "..Y....YY....Y..", ".Y............Y.",
        ".Y.....YY.....Y.", "Y......YY......Y", "YYYYYYYYYYYYYYYY", "YYYYYYYYYYYYYYYY"
    ), pal)
}

// ==========================================
// 5. Dynamic Animation Library (120 ภาพ: หมวดละ 30 ภาพ)
// ================================

