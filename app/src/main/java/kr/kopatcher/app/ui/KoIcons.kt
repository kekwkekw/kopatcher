package kr.kopatcher.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun CrescentMark(
    modifier: Modifier = Modifier,
    color: Color = LocalKoColors.current.moonGold,
    outlineColor: Color? = null,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.62f, h * 0.12f)
            cubicTo(w * 0.24f, h * 0.16f, w * 0.12f, h * 0.56f, w * 0.34f, h * 0.80f)
            cubicTo(w * 0.54f, h * 0.96f, w * 0.84f, h * 0.86f, w * 0.90f, h * 0.66f)
            cubicTo(w * 0.68f, h * 0.72f, w * 0.50f, h * 0.60f, w * 0.49f, h * 0.40f)
            cubicTo(w * 0.48f, h * 0.28f, w * 0.54f, h * 0.18f, w * 0.62f, h * 0.12f)
            close()
        }
        drawPath(path, color = color)
        if (outlineColor != null) {
            drawPath(path, color = outlineColor, style = Stroke(width = size.minDimension * 0.06f, join = StrokeJoin.Round))
        }
    }
}

@Composable
fun RefreshIcon(
    modifier: Modifier = Modifier,
    tint: Color = LocalKoColors.current.onSurface,
) {
    Canvas(modifier = modifier) {
        val stroke = size.minDimension * 0.095f
        val pad = size.minDimension * 0.18f
        val arcSize = size.minDimension - pad * 2f
        drawArc(
            color = tint,
            startAngle = -55f,
            sweepAngle = 295f,
            useCenter = false,
            topLeft = Offset(pad, pad),
            size = Size(arcSize, arcSize),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        val tip = Offset(size.width * 0.78f, size.height * 0.23f)
        val arrow = Path().apply {
            moveTo(tip.x - size.width * 0.17f, tip.y + size.height * 0.03f)
            lineTo(tip.x, tip.y)
            lineTo(tip.x - size.width * 0.02f, tip.y + size.height * 0.17f)
        }
        drawPath(arrow, color = tint, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun SettingsIcon(
    modifier: Modifier = Modifier,
    tint: Color = LocalKoColors.current.onSurface,
) {
    Canvas(modifier = modifier) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val stroke = size.minDimension * 0.09f
        val outerR = size.minDimension * 0.36f
        val innerR = size.minDimension * 0.16f
        drawCircle(color = tint, radius = innerR, center = Offset(cx, cy), style = Stroke(width = stroke))
        drawCircle(color = tint, radius = outerR * 0.78f, center = Offset(cx, cy), style = Stroke(width = stroke))
        for (i in 0 until 8) {
            val angle = i * (PI / 4.0)
            val x1 = cx + (outerR * 0.78f * cos(angle)).toFloat()
            val y1 = cy + (outerR * 0.78f * sin(angle)).toFloat()
            val x2 = cx + (outerR * 1.06f * cos(angle)).toFloat()
            val y2 = cy + (outerR * 1.06f * sin(angle)).toFloat()
            drawLine(color = tint, start = Offset(x1, y1), end = Offset(x2, y2), strokeWidth = stroke * 1.15f, cap = StrokeCap.Round)
        }
    }
}

@Composable
fun DownloadIcon(
    modifier: Modifier = Modifier,
    tint: Color,
) {
    Canvas(modifier = modifier) {
        val stroke = size.minDimension * 0.11f
        val cx = size.width / 2f
        drawLine(
            color = tint,
            start = Offset(cx, size.height * 0.16f),
            end = Offset(cx, size.height * 0.64f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        val chevron = Path().apply {
            moveTo(size.width * 0.28f, size.height * 0.45f)
            lineTo(cx, size.height * 0.68f)
            lineTo(size.width * 0.72f, size.height * 0.45f)
        }
        drawPath(chevron, color = tint, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawLine(
            color = tint,
            start = Offset(size.width * 0.22f, size.height * 0.84f),
            end = Offset(size.width * 0.78f, size.height * 0.84f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}

@Composable
fun CheckCircleIcon(
    modifier: Modifier = Modifier,
    tint: Color,
) {
    Canvas(modifier = modifier) {
        val r = size.minDimension * 0.44f
        val center = Offset(size.width / 2f, size.height / 2f)
        drawCircle(color = tint, radius = r, center = center, style = Stroke(size.minDimension * 0.1f))
        val check = Path().apply {
            moveTo(size.width * 0.30f, size.height * 0.52f)
            lineTo(size.width * 0.44f, size.height * 0.66f)
            lineTo(size.width * 0.72f, size.height * 0.37f)
        }
        drawPath(
            check,
            color = tint,
            style = Stroke(width = size.minDimension * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

@Composable
fun ChevronDownIcon(
    modifier: Modifier = Modifier,
    tint: Color = LocalKoColors.current.onSurfaceVariant,
) {
    Canvas(modifier = modifier) {
        val path = Path().apply {
            moveTo(size.width * 0.24f, size.height * 0.36f)
            lineTo(size.width * 0.50f, size.height * 0.64f)
            lineTo(size.width * 0.76f, size.height * 0.36f)
        }
        drawPath(
            path,
            color = tint,
            style = Stroke(width = size.minDimension * 0.12f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

@Composable
fun GameEmblem(
    gameId: String,
    preferredPackages: List<String>,
    packageUpdates: List<Long>,
    size: Dp = 50.dp,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val ko = LocalKoColors.current
    val icon = remember(preferredPackages, packageUpdates) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(icon) {
        if (preferredPackages.isEmpty()) return@LaunchedEffect
        icon.value = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            preferredPackages.firstNotNullOfOrNull { pkg ->
                runCatching {
                    val drawable = pm.getApplicationIcon(pkg)
                    val bmp = Bitmap.createBitmap(144, 144, Bitmap.Config.ARGB_8888)
                    drawable.setBounds(0, 0, bmp.width, bmp.height)
                    drawable.draw(AndroidCanvas(bmp))
                    bmp.asImageBitmap()
                }.getOrNull()
            }
        }
    }
    val appIcon = icon.value

    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .border(1.dp, ko.outline.copy(alpha = 0.75f), shape),
        contentAlignment = Alignment.Center,
    ) {
        if (appIcon != null) {
            Image(
                bitmap = appIcon,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            FallbackGameEmblem(gameId = gameId)
        }
    }
}

@Composable
private fun FallbackGameEmblem(gameId: String) {
    when {
        gameId.contains("girlscreation", ignoreCase = true) -> {
            // Soft rose palette emblem
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xFFFFD6E0), Color(0xFFF6A8C1))
                        )
                    )
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height
                    drawOval(
                        color = Color(0xFFFFF4D8),
                        topLeft = Offset(w * 0.18f, h * 0.22f),
                        size = Size(w * 0.64f, h * 0.56f),
                    )
                    drawOval(
                        color = Color(0xFFD69F4E),
                        topLeft = Offset(w * 0.18f, h * 0.22f),
                        size = Size(w * 0.64f, h * 0.56f),
                        style = Stroke(width = w * 0.045f),
                    )
                    drawCircle(Color(0xFFE75A7C), w * 0.065f, Offset(w * 0.36f, h * 0.42f))
                    drawCircle(Color(0xFFF4B942), w * 0.065f, Offset(w * 0.52f, h * 0.35f))
                    drawCircle(Color(0xFF4BA3E3), w * 0.065f, Offset(w * 0.65f, h * 0.46f))
                    drawCircle(Color(0xFF47B881), w * 0.055f, Offset(w * 0.42f, h * 0.58f))
                    drawLine(
                        color = Color(0xFF8C5332),
                        start = Offset(w * 0.54f, h * 0.72f),
                        end = Offset(w * 0.80f, h * 0.26f),
                        strokeWidth = w * 0.07f,
                        cap = StrokeCap.Round,
                    )
                }
            }
        }

        gameId.contains("lilyange", ignoreCase = true) -> {
            // Soft violet white-lily emblem
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xFFE6D9FF), Color(0xFFC2A8F5))
                        )
                    )
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val r = size.minDimension * 0.32f
                    for (i in 0 until 6) {
                        val a = i * (PI / 3.0) - PI / 2.0
                        val px = cx + (r * 0.58f * cos(a)).toFloat()
                        val py = cy + (r * 0.58f * sin(a)).toFloat()
                        drawCircle(
                            color = Color(0xFFFFFFFF).copy(alpha = 0.94f),
                            radius = r * 0.42f,
                            center = Offset(px, py),
                        )
                    }
                    drawCircle(
                        color = Color(0xFFF6C65B),
                        radius = size.minDimension * 0.09f,
                        center = Offset(cx, cy),
                    )
                }
            }
        }

        else -> {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xFFD5E4FF), Color(0xFF9EB9F5))
                        )
                    )
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.85f),
                        topLeft = Offset(size.width * 0.24f, size.height * 0.32f),
                        size = Size(size.width * 0.52f, size.height * 0.36f),
                        cornerRadius = CornerRadius(size.width * 0.14f),
                    )
                }
            }
        }
    }
}
