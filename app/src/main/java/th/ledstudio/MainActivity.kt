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

enum class LedLanguage(val displayName: String, val code: Byte) {
    THAI("ภาษาไทย", 0x01),
    ENGLISH("English", 0x02),
    CHINESE("中文", 0x03),
    JAPANESE("日本語", 0x04)
}

enum class BoardScaleMode { 
    FIT_CENTER, 
    STRETCH_FULL 
}

data class MenuItem(
    val label: String, 
    val iconText: String, 
    val screenId: String
)

data class ProgramItem(
    val id: Long, 
    val text: String, 
    val color: Color, 
    val isChecked: Boolean = true
)

data class PixelArtAsset(
    val pattern: List<String>, 
    val palette: Map<Char, Color>
)

data class AnimationFrame(
    val pattern: List<String>, 
    val palette: Map<Char, Color>
)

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

val PresetColors = listOf(
    Color(0xFFEF4444), Color(0xFFF97316), Color(0xFFFACC15),
    Color(0xFF22C55E), Color(0xFF38BDF8), Color(0xFF8B5CF6),
    Color(0xFFEC4899), Color(0xFFFFFFFF)
)

// ==========================================
// 2. Packet Builder (Fixed 8-Byte Text Protocol)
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
// 3. Auto-Scaler (Nearest-Neighbor Engine)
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
// 4. Pixel Art Library (Car Brands & Traffic Signs)
// ==========================================
object PixelArtLibrary {
    private val pal = mapOf(
        '.' to Color.Black, 
        'R' to Color(0xFFEF4444), 
        'G' to Color(0xFF22C55E),
        'B' to Color(0xFF3B82F6), 
        'C' to Color(0xFF38BDF8), 
        'Y' to Color(0xFFFACC15),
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

    fun renderToBoard(
        asset: PixelArtAsset,
        cols: Int,
        rows: Int,
        mode: BoardScaleMode = BoardScaleMode.FIT_CENTER
    ): List<Color> {
        return PixelBoardScaler.scalePatternToBoard(
            pattern = asset.pattern,
            palette = asset.palette,
            boardCols = cols,
            boardRows = rows,
            mode = mode
        )
    }
}

// ==========================================
// 5. Dynamic Animation Library (120 Animations)
// ==========================================
private data class AnimSpec(val label: String, val style: MotionStyle, val c1: Char, val c2: Char, val delayMs: Long = 180L)

object DynamicAnimationLibrary {
    private val palette = mapOf(
        '.' to Color.Black, 'R' to Color(0xFFEF4444), 'G' to Color(0xFF22C55E),
        'B' to Color(0xFF3B82F6), 'C' to Color(0xFF38BDF8), 'Y' to Color(0xFFFACC15),
        'W' to Color(0xFFFFFFFF), 'P' to Color(0xFFEC4899), 'O' to Color(0xFFF97316),
        'V' to Color(0xFF8B5CF6)
    )

    private fun generateFrames(style: MotionStyle, c1: Char, c2: Char): List<AnimationFrame> {
        val w = 16; val h = 8
        return List(4) { step ->
            val grid = Array(h) { CharArray(w) { '.' } }
            when (style) {
                MotionStyle.CHASE_RIGHT -> for (r in 0 until h) {
                    val shift = kotlin.math.abs(r - h / 2)
                    for (c in 0 until w) {
                        val pos = (c - step * 2 + shift + w * 2) % 8
                        if (pos == 0 || pos == 1) grid[r][c] = c1 else if (pos == 2) grid[r][c] = c2
                    }
                }
                MotionStyle.CHASE_LEFT -> for (r in 0 until h) {
                    val shift = kotlin.math.abs(r - h / 2)
                    for (c in 0 until w) {
                        val pos = (c + step * 2 - shift + w * 2) % 8
                        if (pos == 0 || pos == 1) grid[r][c] = c1 else if (pos == 2) grid[r][c] = c2
                    }
                }
                MotionStyle.PULSE_CENTER -> {
                    val radius = (step % 3) + 1
                    for (r in 0 until h) for (c in 0 until w) {
                        val dist = kotlin.math.abs(r - 3.5) + kotlin.math.abs(c - 7.5) * 0.6
                        if (dist <= radius * 1.6) grid[r][c] = if (dist <= radius) c1 else c2
                    }
                }
                MotionStyle.WAVE -> for (c in 0 until w) {
                    val y = (3.5 + kotlin.math.sin((c + step * 2) * 0.6) * 2.5).toInt().coerceIn(0, h - 1)
                    grid[y][c] = c1; if (y + 1 < h) grid[y + 1][c] = c2
                }
                MotionStyle.EQUALIZER -> for (c in 0 until w step 2) {
                    val barH = ((c * 3 + step * 5) % 6) + 2
                    for (r in (h - barH) until h) grid[r][c] = if (r < 3) c2 else c1
                }
                MotionStyle.SPARKLE -> for (r in 0 until h) for (c in 0 until w) {
                    val v = (r * 7 + c * 11 + step * 5) % 13
                    if (v == 0) grid[r][c] = c1 else if (v == 4) grid[r][c] = c2
                }
                MotionStyle.BLINK_ALT -> {
                    val active = if (step % 2 == 0) c1 else c2
                    for (r in 1 until h - 1) for (c in 2 until w - 2) {
                        if (r == 1 || r == h - 2 || c == 2 || c == w - 3 || (step % 2 == 0 && r in 3..4 && c in 6..9)) {
                            grid[r][c] = active
                        }
                    }
                }
                MotionStyle.SIREN_SPLIT -> {
                    val leftOn = step % 2 == 0
                    for (r in 1 until h - 1) for (c in 1 until w - 1) {
                        if (c < w / 2 && leftOn) grid[r][c] = c1
                        if (c >= w / 2 && !leftOn) grid[r][c] = c2
                    }
                }
                MotionStyle.SCANNER -> {
                    val head = when (step) { 0 -> 2; 1 -> 6; 2 -> 10; else -> 13 }
                    for (r in 2 until h - 2) for (c in (head - 2).coerceAtLeast(0)..(head + 1).coerceAtMost(w - 1)) {
                        grid[r][c] = if (c == head) c1 else c2
                    }
                }
                MotionStyle.EXPAND_RING -> {
                    val pad = step % 3
                    for (r in pad until h - pad) for (c in pad * 2 until w - pad * 2) {
                        if (r == pad || r == h - 1 - pad || c == pad * 2 || c == w - 1 - pad * 2) {
                            grid[r][c] = if (step % 2 == 0) c1 else c2
                        }
                    }
                }
            }
            AnimationFrame(grid.map { String(it) }, palette)
        }
    }

    private fun buildCat(prefix: String, cat: String, specs: List<AnimSpec>) = specs.mapIndexed { i, s ->
        AnimatedGalleryAsset("\${prefix}_\${i + 1}", cat, s.label, generateFrames(s.style, s.c1, s.c2), s.delayMs)
    }

    val allAnimatedItems: List<AnimatedGalleryAsset> = buildList {
        // --- 1. ความคิดสร้างสรรค์ (30 ภาพ) ---
        addAll(buildCat("cr", "ความคิดสร้างสรรค์", listOf(
            AnimSpec("ดาวตกนีออน", MotionStyle.CHASE_RIGHT, 'C', 'V'),
            AnimSpec("ยานอวกาศบิน", MotionStyle.CHASE_LEFT, 'W', 'G'),
            AnimSpec("ผีเสื้อขยับปีก", MotionStyle.PULSE_CENTER, 'P', 'V'),
            AnimSpec("หัวใจสายรุ้ง", MotionStyle.EXPAND_RING, 'R', 'P'),
            AnimSpec("ตาเลเซอร์", MotionStyle.SCANNER, 'R', 'Y'),
            AnimSpec("มังกรพ่นไฟ", MotionStyle.WAVE, 'R', 'O'),
            AnimSpec("คลื่นไซเบอร์", MotionStyle.WAVE, 'C', 'B'),
            AnimSpec("แมวกวักนีออน", MotionStyle.PULSE_CENTER, 'Y', 'W'),
            AnimSpec("จรวดพุ่งทะยาน", MotionStyle.CHASE_LEFT, 'W', 'O'),
            AnimSpec("อีควอไลเซอร์คู่", MotionStyle.EQUALIZER, 'G', 'Y'),
            AnimSpec("ลูกบอลกระดอน", MotionStyle.WAVE, 'P', 'W'),
            AnimSpec("เมทริกซ์ฝนตก", MotionStyle.CHASE_LEFT, 'G', 'B'),
            AnimSpec("ผีสไลด์คลื่น", MotionStyle.WAVE, 'W', 'P'),
            AnimSpec("สายฟ้าฟาด", MotionStyle.SPARKLE, 'Y', 'W'),
            AnimSpec("เพชรหมุนวน", MotionStyle.EXPAND_RING, 'C', 'W'),
            AnimSpec("นาฬิกาทราย", MotionStyle.PULSE_CENTER, 'O', 'Y'),
            AnimSpec("กะโหลกนีออน", MotionStyle.BLINK_ALT, 'R', 'V'),
            AnimSpec("ฟองสบู่นีออน", MotionStyle.SPARKLE, 'C', 'P'),
            AnimSpec("คลื่นชีพจรเต้น", MotionStyle.WAVE, 'R', 'W'),
            AnimSpec("ปลาโลมาขยับ", MotionStyle.WAVE, 'B', 'C'),
            AnimSpec("ดอกไม้พิกเซลบาน", MotionStyle.EXPAND_RING, 'P', 'Y'),
            AnimSpec("เมฆฝนสายรุ้ง", MotionStyle.SPARKLE, 'C', 'W'),
            AnimSpec("แมงกะพรุนน้ำลึก", MotionStyle.WAVE, 'V', 'P'),
            AnimSpec("ดาวหมุนรอบตัวเอง", MotionStyle.EXPAND_RING, 'Y', 'O'),
            AnimSpec("คลื่นเสียงคลับ", MotionStyle.EQUALIZER, 'P', 'V'),
            AnimSpec("สายฟ้าแชนแนล", MotionStyle.SCANNER, 'Y', 'W'),
            AnimSpec("ดวงไฟคริสตัล", MotionStyle.SPARKLE, 'C', 'V'),
            AnimSpec("หลุมดำบิดเบี้ยว", MotionStyle.EXPAND_RING, 'V', 'B'),
            AnimSpec("กล้องไฟนีออน", MotionStyle.BLINK_ALT, 'G', 'C'),
            AnimSpec("เครื่องหมายคำถาม", MotionStyle.PULSE_CENTER, 'Y', 'O')
        )))

        // --- 2. เทศกาล & ฤดูกาล (30 ภาพ) ---
        addAll(buildCat("se", "เทศกาล (30)", listOf(
            AnimSpec("พุปีใหม่ 3 สี", MotionStyle.SPARKLE, 'R', 'G'),
            AnimSpec("หิมะตกโปรยปราย", MotionStyle.CHASE_LEFT, 'W', 'C'),
            AnimSpec("ต้นคริสต์มาสไฟวิ่ง", MotionStyle.EXPAND_RING, 'G', 'R'),
            AnimSpec("กระทงลอยน้ำ", MotionStyle.WAVE, 'Y', 'P'),
            AnimSpec("ปืนฉีดน้ำสงกรานต์", MotionStyle.CHASE_RIGHT, 'C', 'B'),
            AnimSpec("มังกรตรุษจีน", MotionStyle.CHASE_RIGHT, 'R', 'Y'),
            AnimSpec("ดอกกุหลาบผลิบาน", MotionStyle.EXPAND_RING, 'R', 'G'),
            AnimSpec("ผีน้อยฮาโลวีน", MotionStyle.BLINK_ALT, 'W', 'O'),
            AnimSpec("เทียนวันเกิดระยิบ", MotionStyle.SPARKLE, 'Y', 'O'),
            AnimSpec("กามเทพยิงศร", MotionStyle.CHASE_RIGHT, 'P', 'R'),
            AnimSpec("เค้กไฟกะพริบ", MotionStyle.BLINK_ALT, 'P', 'W'),
            AnimSpec("โคมไฟสีแดงแกว่ง", MotionStyle.WAVE, 'R', 'Y'),
            AnimSpec("รุ้งกินน้ำเลื่อน", MotionStyle.WAVE, 'R', 'G'),
            AnimSpec("ซากุระร่วงหล่น", MotionStyle.CHASE_LEFT, 'P', 'W'),
            AnimSpec("อาทิตย์ส่องแสง", MotionStyle.EXPAND_RING, 'O', 'Y'),
            AnimSpec("สายฝนฉ่ำเย็น", MotionStyle.CHASE_LEFT, 'B', 'C'),
            AnimSpec("กระต่ายวันเพ็ญ", MotionStyle.PULSE_CENTER, 'W', 'Y'),
            AnimSpec("ระฆังคริสต์มาส", MotionStyle.WAVE, 'Y', 'W'),
            AnimSpec("พลุหัวใจรัก", MotionStyle.SPARKLE, 'R', 'P'),
            AnimSpec("อั่งเปารับโชค", MotionStyle.BLINK_ALT, 'R', 'Y'),
            AnimSpec("แก้วแชมเปญชนกัน", MotionStyle.SPARKLE, 'Y', 'W'),
            AnimSpec("ไข่อีสเตอร์พาสเทล", MotionStyle.EXPAND_RING, 'P', 'C'),
            AnimSpec("ฟักทองยิ้มสยอง", MotionStyle.BLINK_ALT, 'O', 'R'),
            AnimSpec("ธงทิวโบกสะบัด", MotionStyle.WAVE, 'R', 'W'),
            AnimSpec("ขบวนพาเหรดขยับ", MotionStyle.CHASE_RIGHT, 'P', 'Y'),
            AnimSpec("ของขวัญกะพริบ", MotionStyle.BLINK_ALT, 'G', 'R'),
            AnimSpec("พระจันทร์เสี้ยว", MotionStyle.PULSE_CENTER, 'Y', 'V'),
            AnimSpec("ต้นสนหิมะเกาะ", MotionStyle.SPARKLE, 'W', 'G'),
            AnimSpec("ถุงขนมหวาน", MotionStyle.EXPAND_RING, 'O', 'P'),
            AnimSpec("ปาร์ตี้หลากสี", MotionStyle.SPARKLE, 'R', 'B')
        )))

        // --- 3. ขับขี่ & ยานพาหนะ (30 ภาพ) ---
        addAll(buildCat("bk", "โลโก้รถ", listOf(
            AnimSpec("ไฟเลี้ยวซ้ายไหล", MotionStyle.CHASE_LEFT, 'Y', '.'),
            AnimSpec("ไฟเลี้ยวขวาไหล", MotionStyle.CHASE_RIGHT, 'Y', '.'),
            AnimSpec("ไฟฉุกเฉินกะพริบ", MotionStyle.BLINK_ALT, 'O', '.'),
            AnimSpec("มาตรวัดรอบเครื่อง", MotionStyle.EQUALIZER, 'R', 'G'),
            AnimSpec("เกจบูสต์เทอร์โบ", MotionStyle.WAVE, 'C', 'R'),
            AnimSpec("ไฟเบรกกะพริบฉุกเฉิน", MotionStyle.BLINK_ALT, 'R', '.'),
            AnimSpec("ไซเรนตำรวจสลับสี", MotionStyle.SIREN_SPLIT, 'R', 'B'),
            AnimSpec("ไนตรัสพ่นเปลวไฟ", MotionStyle.CHASE_RIGHT, 'B', 'C'),
            AnimSpec("ล้อรถหมุนระยิบ", MotionStyle.EXPAND_RING, 'W', 'G'),
            AnimSpec("เกจแบตเตอรี่ EV", MotionStyle.EQUALIZER, 'G', 'C'),
            AnimSpec("สัญญาณแตรกะพริบ", MotionStyle.PULSE_CENTER, 'Y', '.'),
            AnimSpec("ลูกศรคู่แซงขวา", MotionStyle.CHASE_RIGHT, 'W', 'B'),
            AnimSpec("พวงมาลัยหมุนเลื่อน", MotionStyle.WAVE, 'O', 'W'),
            AnimSpec("ไฟสแกนเนอร์ KITT", MotionStyle.SCANNER, 'R', '.'),
            AnimSpec("ล้อไฟลุกซิ่ง", MotionStyle.CHASE_RIGHT, 'R', 'O'),
            AnimSpec("ธงตาหมากรุกโบก", MotionStyle.WAVE, 'W', '.'),
            AnimSpec("เกจน้ำมันเตือน", MotionStyle.BLINK_ALT, 'R', 'Y'),
            AnimSpec("ลูกศรเบี่ยงเลน", MotionStyle.CHASE_LEFT, 'O', '.'),
            AnimSpec("ไฟตัดหมอกสว่าง", MotionStyle.SPARKLE, 'W', 'Y'),
            AnimSpec("เตือนเปลี่ยนเกียร์", MotionStyle.BLINK_ALT, 'R', 'G'),
            AnimSpec("พัดลมระบายความร้อน", MotionStyle.EXPAND_RING, 'C', 'B'),
            AnimSpec("สายพานหมุนวน", MotionStyle.WAVE, 'O', 'W'),
            AnimSpec("สัญญาณเบรกมือ", MotionStyle.BLINK_ALT, 'R', '.'),
            AnimSpec("โช๊คอัพเด้งดึ๋ง", MotionStyle.WAVE, 'C', 'W'),
            AnimSpec("เทอร์โบชาร์จเจอร์", MotionStyle.EXPAND_RING, 'C', 'Y'),
            AnimSpec("หัวเทียนสปาร์ค", MotionStyle.SPARKLE, 'W', 'C'),
            AnimSpec("ป้ายทะเบียนเรืองแสง", MotionStyle.BLINK_ALT, 'Y', 'W'),
            AnimSpec("ขับขี่อัตโนมัติ", MotionStyle.SCANNER, 'G', 'B'),
            AnimSpec("สัญญาณเปลี่ยนเลน", MotionStyle.CHASE_LEFT, 'Y', 'W'),
            AnimSpec("เกียร์ทริปโทนิก", MotionStyle.EQUALIZER, 'C', 'O')
        )))

        // --- 4. ป้ายจราจรขยับได้ (30 ภาพ) ---
        addAll(buildCat("tr", "ป้ายจราจร", listOf(
            AnimSpec("หยุด STOP กะพริบ", MotionStyle.BLINK_ALT, 'R', 'W'),
            AnimSpec("สัญญาณไฟจราจร", MotionStyle.SIREN_SPLIT, 'R', 'G'),
            AnimSpec("ทางข้ามม้าลายไฟ", MotionStyle.CHASE_RIGHT, 'W', '.'),
            AnimSpec("เขตก่อสร้างแอนิเม", MotionStyle.WAVE, 'O', 'Y'),
            AnimSpec("เตือนโค้งซ้าย", MotionStyle.CHASE_LEFT, 'Y', '.'),
            AnimSpec("เตือนโค้งขวา", MotionStyle.CHASE_RIGHT, 'Y', '.'),
            AnimSpec("สี่แยกอันตราย", MotionStyle.BLINK_ALT, 'R', 'Y'),
            AnimSpec("เขตโรงเรียนระวัง", MotionStyle.PULSE_CENTER, 'Y', 'O'),
            AnimSpec("เตือนทางลื่น", MotionStyle.WAVE, 'Y', 'B'),
            AnimSpec("ทางรถไฟข้างหน้า", MotionStyle.SIREN_SPLIT, 'R', 'W'),
            AnimSpec("ให้ทาง Yield สลับ", MotionStyle.BLINK_ALT, 'R', '.'),
            AnimSpec("ลูกศรชิดซ้ายวิ่ง", MotionStyle.CHASE_LEFT, 'C', '.'),
            AnimSpec("ลูกศรชิดขวาวิ่ง", MotionStyle.CHASE_RIGHT, 'C', '.'),
            AnimSpec("ทางเบี่ยงเลนวิ่ง", MotionStyle.WAVE, 'O', '.'),
            AnimSpec("ลดความเร็วเตือน", MotionStyle.BLINK_ALT, 'Y', '.'),
            AnimSpec("ด่านตรวจข้างหน้า", MotionStyle.SCANNER, 'R', 'B'),
            AnimSpec("ที่จอดรถ P เรืองแสง", MotionStyle.PULSE_CENTER, 'B', 'W'),
            AnimSpec("ทางออกฉุกเฉินวิ่ง", MotionStyle.CHASE_RIGHT, 'G', 'W'),
            AnimSpec("ห้ามบีบแตรกะพริบ", MotionStyle.BLINK_ALT, 'R', '.'),
            AnimSpec("วงเวียนเลี้ยววน", MotionStyle.EXPAND_RING, 'C', '.'),
            AnimSpec("ทางคู่ขนานเบี่ยง", MotionStyle.CHASE_RIGHT, 'Y', 'W'),
            AnimSpec("ห้ามจอดกะพริบเตือน", MotionStyle.BLINK_ALT, 'R', 'B'),
            AnimSpec("ห้ามแซงสัญลักษณ์", MotionStyle.SIREN_SPLIT, 'R', '.'),
            AnimSpec("สะพานแคบข้างหน้า", MotionStyle.EXPAND_RING, 'Y', '.'),
            AnimSpec("ทางตันแจ้งเตือน", MotionStyle.BLINK_ALT, 'R', 'W'),
            AnimSpec("เขตชุมชนแออัด", MotionStyle.PULSE_CENTER, 'O', 'Y'),
            AnimSpec("ห้ามรถจักรยาน", MotionStyle.BLINK_ALT, 'R', 'W'),
            AnimSpec("ทางออกซ้ายเลื่อน", MotionStyle.CHASE_LEFT, 'G', '.'),
            AnimSpec("ทางออกขวาเลื่อน", MotionStyle.CHASE_RIGHT, 'G', '.'),
            AnimSpec("จำกัดความสูง", MotionStyle.EQUALIZER, 'Y', 'R')
        )))
    }
}

// ==========================================
// 6. Static Gallery Items (ต้อนรับ 20 + โลโก้รถ + ป้ายจราจร + ธงชาติ + เทศกาล)
// ==========================================
val DefaultStaticGalleryItems = listOf(
    // ต้อนรับลูกค้า (20 แบบ)
    GalleryItem("wc1", "ต้อนรับลูกค้า", "ยินดีต้อนรับ (TH)", "ยินดีต้อนรับครับ", Color(0xFF22C55E), LedLanguage.THAI, "🙏"),
    GalleryItem("wc2", "ต้อนรับลูกค้า", "ยินดีต้อนรับ (EN)", "WELCOME!", Color(0xFF22C55E), LedLanguage.ENGLISH, "✨"),
    GalleryItem("wc3", "ต้อนรับลูกค้า", "เปิดให้บริการแล้ว", "OPEN NOW", Color(0xFF4ADE80), LedLanguage.ENGLISH, "🟢"),
    GalleryItem("wc4", "ต้อนรับลูกค้า", "เปิดร้านแล้วครับ", "ร้านเปิดแล้วครับ", Color(0xFF22C55E), LedLanguage.THAI, "🏪"),
    GalleryItem("wc5", "ต้อนรับลูกค้า", "เชิญด้านในครับ", "เชิญด้านในได้เลยครับ", Color(0xFFFACC15), LedLanguage.THAI, "👉"),
    GalleryItem("wc6", "ต้อนรับลูกค้า", "เชิญเข้ามาชม", "PLEASE COME IN", Color(0xFF38BDF8), LedLanguage.ENGLISH, "🚪"),
    GalleryItem("wc7", "ต้อนรับลูกค้า", "ยินดีให้บริการ", "ยินดีให้บริการครับ", Color(0xFF38BDF8), LedLanguage.THAI, "😊"),
    GalleryItem("wc8", "ต้อนรับลูกค้า", "สวัสดีครับ", "สวัสดีครับ เชิญครับ", Color(0xFFFACC15), LedLanguage.THAI, "👋"),
    GalleryItem("wc9", "ต้อนรับลูกค้า", "ต้อนรับ VIP", "WELCOME VIP GUEST", Color(0xFFFACC15), LedLanguage.ENGLISH, "👑"),
    GalleryItem("wc10", "ต้อนรับลูกค้า", "ขอบคุณที่มาอุดหนุน", "ขอบคุณที่มาอุดหนุนครับ", Color(0xFFEC4899), LedLanguage.THAI, "❤️"),
    GalleryItem("wc11", "ต้อนรับลูกค้า", "โอกาสหน้าเชิญใหม่", "THANK YOU SEE YOU AGAIN", Color(0xFF38BDF8), LedLanguage.ENGLISH, "💐"),
    GalleryItem("wc12", "ต้อนรับลูกค้า", "บริการ 24 ชม.", "OPEN 24 HOURS", Color(0xFF22C55E), LedLanguage.ENGLISH, "🕒"),
    GalleryItem("wc13", "ต้อนรับลูกค้า", "มีที่จอดรถฟรี", "FREE PARKING INSIDE", Color(0xFF38BDF8), LedLanguage.ENGLISH, "🅿️"),
    GalleryItem("wc14", "ต้อนรับลูกค้า", "มี Wi-Fi ฟรี", "FREE WI-FI AVAILABLE", Color(0xFF8B5CF6), LedLanguage.ENGLISH, "📶"),
    GalleryItem("wc15", "ต้อนรับลูกค้า", "รับสแกนจ่าย", "รับโอน / สแกนจ่ายครับ", Color(0xFF38BDF8), LedLanguage.THAI, "📱"),
    GalleryItem("wc16", "ต้อนรับลูกค้า", "รับบัตรเครดิต", "CREDIT CARD ACCEPTED", Color(0xFFFACC15), LedLanguage.ENGLISH, "💳"),
    GalleryItem("wc17", "ต้อนรับลูกค้า", "สั่งอาหารที่นี่", "ORDER HERE PLEASE", Color(0xFFF97316), LedLanguage.ENGLISH, "🍽️"),
    GalleryItem("wc18", "ต้อนรับลูกค้า", "กาแฟสดพร้อมเสิร์ฟ", "FRESH COFFEE READY", Color(0xFFF97316), LedLanguage.ENGLISH, "☕"),
    GalleryItem("wc19", "ต้อนรับลูกค้า", "พักสักครู่", "BE RIGHT BACK", Color(0xFFFACC15), LedLanguage.ENGLISH, "⏳"),
    GalleryItem("wc20", "ต้อนรับลูกค้า", "ปิดร้านแล้ว", "SORRY WE ARE CLOSED", Color(0xFFEF4444), LedLanguage.ENGLISH, "🔴"),

    // โลโก้รถ Pixel Art แท้
    GalleryItem("px_honda", "โลโก้รถ", "Honda (Pixel Logo)", "HONDA", Color(0xFFEF4444), pixelArt = PixelArtLibrary.HONDA),
    GalleryItem("px_toyota", "โลโก้รถ", "Toyota (Pixel Logo)", "TOYOTA", Color(0xFFEF4444), pixelArt = PixelArtLibrary.TOYOTA),
    GalleryItem("px_yamaha", "โลโก้รถ", "Yamaha (Pixel Logo)", "YAMAHA", Color(0xFF3B82F6), pixelArt = PixelArtLibrary.YAMAHA),
    GalleryItem("px_kawa", "โลโก้รถ", "Kawasaki (Pixel Logo)", "KAWASAKI", Color(0xFF22C55E), pixelArt = PixelArtLibrary.KAWASAKI),

    // ป้ายจราจร Pixel Art แท้
    GalleryItem("px_stop", "ป้ายจราจร", "หยุด (Pixel Sign)", "STOP", Color(0xFFEF4444), pixelArt = PixelArtLibrary.SIGN_STOP),
    GalleryItem("px_nopark", "ป้ายจราจร", "ห้ามจอด (Pixel Sign)", "NO PARK", Color(0xFFEF4444), pixelArt = PixelArtLibrary.SIGN_NO_PARKING),
    GalleryItem("px_left", "ป้ายจราจร", "เลี้ยวซ้าย (Pixel Sign)", "LEFT", Color(0xFF38BDF8), pixelArt = PixelArtLibrary.SIGN_LEFT),
    GalleryItem("px_right", "ป้ายจราจร", "เลี้ยวขวา (Pixel Sign)", "RIGHT", Color(0xFF38BDF8), pixelArt = PixelArtLibrary.SIGN_RIGHT),
    GalleryItem("px_warn", "ป้ายจราจร", "ระวังอันตราย (Pixel Sign)", "WARNING", Color(0xFFFACC15), pixelArt = PixelArtLibrary.SIGN_WARNING),

    // ธงชาติยอดนิยม
    GalleryItem("fl_th", "ธงชาติ", "ไทย (Thailand)", "THAILAND", Color(0xFF38BDF8), icon = "🇹🇭",
        flagStripes = listOf(Color(0xFFEF4444), Color.White, Color(0xFF1D4ED8), Color(0xFF1D4ED8), Color.White, Color(0xFFEF4444))),
    GalleryItem("fl_jp", "ธงชาติ", "ญี่ปุ่น (Japan)", "JAPAN", Color(0xFFEF4444), icon = "🇯🇵",
        flagStripes = listOf(Color.White, Color(0xFFEF4444), Color.White)),
    GalleryItem("fl_de", "ธงชาติ", "เยอรมนี (Germany)", "GERMANY", Color(0xFFFACC15), icon = "🇩🇪",
        flagStripes = listOf(Color(0xFF111827), Color(0xFFEF4444), Color(0xFFFACC15))),
    GalleryItem("fl_it", "ธงชาติ", "อิตาลี (Italy)", "ITALY", Color(0xFF22C55E), icon = "🇮🇹",
        flagStripes = listOf(Color(0xFF22C55E), Color.White, Color(0xFFEF4444))),
    GalleryItem("fl_fr", "ธงชาติ", "ฝรั่งเศส (France)", "FRANCE", Color(0xFF3B82F6), icon = "🇫🇷",
        flagStripes = listOf(Color(0xFF1D4ED8), Color.White, Color(0xFFEF4444))),
    GalleryItem("fl_es", "ธงชาติ", "สเปน (Spain)", "SPAIN", Color(0xFFFACC15), icon = "🇪🇸",
        flagStripes = listOf(Color(0xFFEF4444), Color(0xFFFACC15), Color(0xFFEF4444))),

    // ข้อความเทศกาลยอดนิยม
    GalleryItem("fe1", "เทศกาล (30)", "ปีใหม่", "HAPPY NEW YEAR", Color(0xFFFACC15), LedLanguage.ENGLISH, "🎆"),
    GalleryItem("fe2", "เทศกาล (30)", "สวัสดีปีใหม่", "สวัสดีปีใหม่", Color(0xFFFACC15), LedLanguage.THAI, "🎊"),
    GalleryItem("fe3", "เทศกาล (30)", "สงกรานต์", "HAPPY SONGKRAN", Color(0xFF38BDF8), LedLanguage.ENGLISH, "💦"),
    GalleryItem("fe4", "เทศกาล (30)", "ลอยกระทง", "สุขสันต์วันลอยกระทง", Color(0xFFF97316), LedLanguage.THAI, "🏮"),
    GalleryItem("fe5", "เทศกาล (30)", "ตรุษจีน", "ซินเจียยู่อี่ ซินนี้ฮวดไช้", Color(0xFFEF4444), LedLanguage.THAI, "🧧"),
    GalleryItem("fe6", "เทศกาล (30)", "คริสต์มาส", "MERRY CHRISTMAS", Color(0xFF22C55E), LedLanguage.ENGLISH, "🎄")
)

// ==========================================
// 7. MainActivity (Fixed BLE + Auto Write Type + MTU Fallback + Mutex)
// ==========================================
class MainActivity : ComponentActivity() {
    private var bluetoothAdapter: BluetoothAdapter? = null
    private var bluetoothGatt: BluetoothGatt? = null
    private var writeCharacteristic: BluetoothGattCharacteristic? = null
    private var negotiatedChunkSize: Int = 20

    private val bleWriteMutex = Mutex()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        initBluetoothSafely()

        setContent {
            val darkColors = darkColorScheme(
                primary = Color(0xFFFACC15), onPrimary = Color(0xFF0F172A),
                surface = Color(0xFF1E293B), onSurface = Color(0xFFF8FAFC),
                background = Color(0xFF0F172A), onBackground = Color(0xFFF8FAFC)
            )
            MaterialTheme(colorScheme = darkColors) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    MainAppNavigation(
                        onScanClick = { onFound, onFinish -> startBleScan(onFound, onFinish) },
                        onConnectDevice = { device, onStateChange -> connectToGatt(device, onStateChange) },
                        onDisconnect = { disconnectGatt() },
                        onSendPacket = { data, showToast -> sendBleDataChunked(data, showToast) }
                    )
                }
            }
        }
    }

    private fun initBluetoothSafely() {
        try {
            val bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            bluetoothAdapter = bluetoothManager?.adapter
        } catch (_: Throwable) {
            bluetoothAdapter = null
        }
    }

    @SuppressLint("MissingPermission")
    private fun startBleScan(onFound: (DiscoveredDevice) -> Unit, onFinish: () -> Unit) {
        try {
            if (bluetoothAdapter == null) initBluetoothSafely()
            val adapter = bluetoothAdapter
            if (adapter == null || !adapter.isEnabled) {
                Toast.makeText(this, "กรุณาเปิดบลูทูธก่อนสแกน", Toast.LENGTH_SHORT).show()
                onFinish()
                return
            }
            val scanner = adapter.bluetoothLeScanner ?: run { onFinish(); return }
            val callback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    try {
                        val dev = result.device
                        val name = dev.name ?: "อุปกรณ์นิรนาม"
                        runOnUiThread { onFound(DiscoveredDevice(name, dev.address, dev)) }
                    } catch (_: Throwable) {}
                }
                override fun onScanFailed(errorCode: Int) { runOnUiThread { onFinish() } }
            }
            scanner.startScan(callback)
            window.decorView.postDelayed({
                try { scanner.stopScan(callback) } catch (_: Throwable) {}
                runOnUiThread { onFinish() }
            }, 6000)
        } catch (_: Throwable) {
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
                        runOnUiThread { onStateChange(false, "เชื่อมต่อล้มเหลว (Status: $status)") }
                        return
                    }
                    if (newState == BluetoothProfile.STATE_CONNECTED) {
                        runOnUiThread { onStateChange(false, "เชื่อมต่อแล้ว กำลังค้นหาช่องส่งข้อมูล...") }
                        val mtuOk = try { gatt.requestMtu(512) } catch (_: Throwable) { false }
                        if (!mtuOk) gatt.discoverServices()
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
                        runOnUiThread { onStateChange(false, "ค้นหาบริการไม่สำเร็จ") }
                        return
                    }
                    val preferredUuids = listOf("fa02", "ae01", "ffe1", "ffe9", "fff1")
                    var targetChar: BluetoothGattCharacteristic? = null

                    for (service in gatt.services) {
                        for (char in service.characteristics) {
                            val props = char.properties
                            val canWrite = (props and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0 ||
                                    (props and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                            if (!canWrite) continue

                            val uuidLower = char.uuid.toString().lowercase(Locale.ROOT)
                            if (preferredUuids.any { uuidLower.contains(it) }) {
                                targetChar = char
                                break
                            }
                            if (targetChar == null) targetChar = char
                        }
                        if (targetChar != null && preferredUuids.any {
                                targetChar.uuid.toString().lowercase(Locale.ROOT).contains(it)
                            }) break
                    }

                    writeCharacteristic = targetChar
                    if (targetChar != null) {
                        val shortUuid = targetChar.uuid.toString().substring(4, 8).uppercase(Locale.ROOT)
                        runOnUiThread { onStateChange(true, "เชื่อมต่อสำเร็จ (UUID: \$shortUuid, MTU: \${negotiatedChunkSize + 3})") }
                    } else {
                        runOnUiThread { onStateChange(false, "ไม่พบช่องเขียนข้อมูลบนบอร์ด") }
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
    private fun sendBleDataChunked(data: ByteArray, showToast: Boolean = true) {
        val gatt = bluetoothGatt
        val char = writeCharacteristic
        if (gatt == null || char == null) {
            if (showToast) runOnUiThread { Toast.makeText(this, "กรุณาเชื่อมต่อป้ายไฟก่อนส่ง", Toast.LENGTH_SHORT).show() }
            return
        }

        val writeType = if ((char.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }

        CoroutineScope(Dispatchers.IO).launch {
            bleWriteMutex.withLock {
                try {
                    var offset = 0
                    val chunkSize = negotiatedChunkSize.coerceAtLeast(20)
                    var allSent = true

                    while (offset < data.size) {
                        val end = (offset + chunkSize).coerceAtMost(data.size)
                        val chunk = data.copyOfRange(offset, end)

                        val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            gatt.writeCharacteristic(char, chunk, writeType) == BluetoothStatusCodes.SUCCESS
                        } else {
                            @Suppress("DEPRECATION")
                            char.writeType = writeType
                            @Suppress("DEPRECATION")
                            char.value = chunk
                            @Suppress("DEPRECATION")
                            gatt.writeCharacteristic(char)
                        }

                        if (!ok) allSent = false
                        offset = end
                        if (offset < data.size) delay(25)
                    }

                    if (showToast) {
                        runOnUiThread {
                            val msg = if (allSent) "ส่งคำสั่งแล้ว (${data.size} ไบต์)" else "ส่งข้อมูลไม่ครบ ลองเชื่อมต่อใหม่"
                            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                } catch (e: Throwable) {
                    if (showToast) {
                        runOnUiThread { Toast.makeText(this@MainActivity, "ส่งล้มเหลว: ${e.localizedMessage}", Toast.LENGTH_SHORT).show() }
                    }
                }
            }
        }
    }
}

// ==========================================
// 8. Main Navigation & Quick Controls
// ==========================================
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainAppNavigation(
    onScanClick: ((DiscoveredDevice) -> Unit, () -> Unit) -> Unit,
    onConnectDevice: (BluetoothDevice, (Boolean, String) -> Unit) -> Unit,
    onDisconnect: () -> Unit,
    onSendPacket: (ByteArray, Boolean) -> Unit
) {
    var isScanning by remember { mutableStateOf(false) }
    var isConnected by remember { mutableStateOf(false) }
    var connectionStatus by remember { mutableStateOf("ยังไม่เชื่อมต่อป้ายไฟ") }
    var showDeviceList by remember { mutableStateOf(false) }
    val discoveredDevices = remember { mutableStateListOf<DiscoveredDevice>() }

    var selectedDimension by remember { mutableStateOf(SupportedDimensions[3]) } // 64×20 TR2310
    var useRgbBitmap by remember { mutableStateOf(true) }
    var isPowerOn by remember { mutableStateOf(true) }
    var brightness by remember { mutableFloatStateOf(80f) }
    var currentScreen by remember { mutableStateOf("main") }

    val programList = remember { mutableStateListOf<ProgramItem>() }
    val mainScope = rememberCoroutineScope()

    val menuItems = listOf(
        MenuItem("แต่งข้อความ", "✍️", "text"),
        MenuItem("คลังภาพ & แอนิเมชัน", "🖼️", "gallery"),
        MenuItem("โปรแกรมเล่นวน", "📺", "program"),
        MenuItem("วาดพิกเซลเอง", "🎨", "draw"),
        MenuItem("นาฬิกา", "🕒", "clock"),
        MenuItem("สายรุ้ง", "🌈", "rainbow"),
        MenuItem("ตั้งค่าบอร์ด", "⚙️", "settings")
    )

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results.values.all { it }) {
            discoveredDevices.clear()
            isScanning = true
            showDeviceList = true
            onScanClick(
                { dev -> if (discoveredDevices.none { it.address == dev.address }) discoveredDevices.add(dev) },
                { isScanning = false }
            )
        } else {
            connectionStatus = "กรุณาอนุญาตสิทธิ์บลูทูธก่อนใช้งาน"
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
                title = { Text("LED Studio (\${selectedDimension.cols}×\${selectedDimension.rows})", fontWeight = FontWeight.Bold, fontSize = 18.sp) },
                actions = {
                    IconButton(onClick = { currentScreen = "settings" }) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
            )
        }
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding).padding(12.dp)) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("สถานะการเชื่อมต่อ", fontSize = 11.sp, color = Color.Gray)
                            Text(connectionStatus, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = if (isConnected) Color(0xFF4ADE80) else Color(0xFFEF4444))
                        }
                        if (isConnected) {
                            OutlinedButton(onClick = { onDisconnect(); isConnected = false; connectionStatus = "ตัดการเชื่อมต่อแล้ว" }) {
                                Text("ตัดการเชื่อมต่อ", fontSize = 11.sp)
                            }
                        } else {
                            Button(onClick = { triggerScan() }, enabled = !isScanning) {
                                Text(if (isScanning) "กำลังค้นหา..." else "ค้นหาบอร์ด", fontSize = 11.sp)
                            }
                        }
                    }

                    AnimatedVisibility(visible = showDeviceList && discoveredDevices.isNotEmpty()) {
                        LazyColumn(modifier = Modifier.padding(top = 8.dp).heightIn(max = 150.dp)) {
                            items(discoveredDevices, key = { it.address }) { dev ->
                                Row(
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        showDeviceList = false
                                        onConnectDevice(dev.device) { ok, msg -> isConnected = ok; connectionStatus = msg }
                                    }.padding(vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("\${dev.name} (\${dev.address})", fontSize = 12.sp)
                                    Text("เชื่อมต่อ >", color = MaterialTheme.colorScheme.primary, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            when (currentScreen) {
                "main" -> {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                        Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("เปิดจอ", fontSize = 12.sp)
                            Spacer(modifier = Modifier.width(6.dp))
                            Switch(checked = isPowerOn, onCheckedChange = { isPowerOn = it; onSendPacket(LedPacketBuilder.buildPowerPacket(it), true) })
                            Spacer(modifier = Modifier.width(10.dp))
                            Text("แสง ${brightness.toInt()}%", fontSize = 12.sp)
                            Slider(
                                value = brightness, onValueChange = { brightness = it },
                                onValueChangeFinished = { onSendPacket(LedPacketBuilder.buildBrightnessPacket(brightness.toInt()), false) },
                                valueRange = 0f..100f, modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        items(menuItems) { item ->
                            Card(
                                modifier = Modifier.aspectRatio(1f).clickable {
                                    when (item.screenId) {
                                        "clock" -> onSendPacket(LedPacketBuilder.buildClockPacket(), true)
                                        "rainbow" -> onSendPacket(LedPacketBuilder.buildRainbowPacket(5), true)
                                        else -> currentScreen = item.screenId
                                    }
                                },
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                Column(modifier = Modifier.fillMaxSize().padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                                    Text(item.iconText, fontSize = 28.sp)
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(item.label, fontSize = 12.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
                                }
                            }
                        }
                    }
                }
                "text" -> TextCustomizerScreen(
                    onBack = { currentScreen = "main" },
                    onSend = { text, lang, speed, color -> onSendPacket(LedPacketBuilder.buildTextPacket(text, lang, speed, color), true) },
                    onAddToProgram = { text, color -> programList.add(ProgramItem(System.currentTimeMillis(), text, color)) }
                )
                "gallery" -> GalleryScreen(
                    dimension = selectedDimension,
                    onBack = { currentScreen = "main" },
                    onSelectTextItem = { item -> onSendPacket(LedPacketBuilder.buildTextPacket(item.text, item.language, 5, item.color), true) },
                    onSendBitmap = { matrix, toast -> onSendPacket(LedPacketBuilder.buildBitmapPacket(matrix, selectedDimension.cols, selectedDimension.rows, useRgbBitmap), toast) }
                )
                "draw" -> DragAndDrawPixelScreen(
                    dimension = selectedDimension,
                    onBack = { currentScreen = "main" },
                    onSend = { matrix -> onSendPacket(LedPacketBuilder.buildBitmapPacket(matrix, selectedDimension.cols, selectedDimension.rows, useRgbBitmap), true) }
                )
                "program" -> ProgramScreen(
                    items = programList,
                    onBack = { currentScreen = "main" },
                    onToggle = { idx, checked -> programList[idx] = programList[idx].copy(isChecked = checked) },
                    onDelete = { programList.removeAt(it) },
                    onPlay = {
                        mainScope.launch {
                            programList.filter { it.isChecked }.forEach { item ->
                                onSendPacket(LedPacketBuilder.buildTextPacket(item.text, LedLanguage.THAI, 5, item.color), false)
                                delay(4000)
                            }
                        }
                    }
                )
                "settings" -> SettingsScreen(
                    dimension = selectedDimension,
                    useRgbBitmap = useRgbBitmap,
                    onDimensionChange = { selectedDimension = it },
                    onUseRgbChange = { useRgbBitmap = it },
                    onBack = { currentScreen = "main" },
                    onRotate = { is180 -> onSendPacket(LedPacketBuilder.buildRotationPacket(is180), true) },
                    onClear = { onSendPacket(LedPacketBuilder.buildPowerPacket(false), true) }
                )
            }
        }
    }
}

// ==========================================
// 9. Sub-Screens (Gallery, Text, Draw, Program, Settings)
// ==========================================
@Composable
fun GalleryScreen(
    dimension: LedDimension,
    onBack: () -> Unit,
    onSelectTextItem: (GalleryItem) -> Unit,
    onSendBitmap: (List<Color>, Boolean) -> Unit
) {
    val categories = listOf("ต้อนรับลูกค้า", "โลโก้รถ", "ป้ายจราจร", "ธงชาติ", "เทศกาล (30)", "ความคิดสร้างสรรค์")
    var selectedCat by remember { mutableStateOf("โลโก้รถ") }
    var searchQuery by remember { mutableStateOf("") }
    var autoStretchFull by remember { mutableStateOf(true) }

    val animScope = rememberCoroutineScope()
    var activeAnimJob by remember { mutableStateOf<Job?>(null) }
    var playingAnimName by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) { onDispose { activeAnimJob?.cancel() } }

    val filteredStatic = remember(selectedCat, searchQuery) {
        DefaultStaticGalleryItems.filter {
            it.category == selectedCat && (searchQuery.isBlank() ||
                    it.label.contains(searchQuery, true) || it.text.contains(searchQuery, true))
        }
    }
    val filteredAnim = remember(selectedCat, searchQuery) {
        DynamicAnimationLibrary.allAnimatedItems.filter {
            it.category == selectedCat && (searchQuery.isBlank() || it.label.contains(searchQuery, true))
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, contentDescription = "Back") }
            Text("คลังป้ายไฟ & 120 แอนิเมชัน", fontSize = 17.sp, fontWeight = FontWeight.Bold)
        }

        OutlinedTextField(
            value = searchQuery, onValueChange = { searchQuery = it },
   

