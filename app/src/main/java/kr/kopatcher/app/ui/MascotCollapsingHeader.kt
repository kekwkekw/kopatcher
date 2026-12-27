package kr.kopatcher.app.ui

import android.graphics.BitmapFactory
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import kotlinx.coroutines.Job as CoroutineJob
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlinx.coroutines.launch
import kr.kopatcher.app.R

enum class MascotBadgeTone { ACCENT, SUCCESS, ERROR }

@Immutable
data class MascotBannerState(
    val speech: String,
    val detail: String,
    val badge: String? = null,
    val badgeTone: MascotBadgeTone = MascotBadgeTone.ACCENT,
    val pose: MascotPose = MascotPose.IDLE,
)

private val TopBarHeight = 56.dp
private val ExpandedHeroHeight = 204.dp
private val CollapsedHeroHeight = 92.dp

// Announce the current state once, even while the old and new poses overlap.
private fun Modifier.mascotSummary(state: MascotBannerState) = clearAndSetSemantics {
    contentDescription = listOfNotNull("패치", state.speech, state.badge, state.detail)
        .distinct().joinToString(", ")
    liveRegion = LiveRegionMode.Polite
}

/** Consume upward drag before the list and downward drag only after it reaches the top. */
@Composable
fun CollapsingMascotScaffold(
    mascotState: MascotBannerState,
    headerMode: HeaderMode,
    refreshEnabled: Boolean,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    previewActions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val ko = LocalKoColors.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val sky = headerBitmap(if (ko.isDark) R.drawable.kp_forest_night else R.drawable.kp_forest_day)
    val sprite = headerBitmap(mascotState.pose.artwork())
    val scrollState = rememberScrollState()

    val maxCollapsePx = with(density) { (ExpandedHeroHeight - CollapsedHeroHeight).toPx() }
    var fraction by rememberSaveable { mutableFloatStateOf(if (headerMode == HeaderMode.COMPACT) 1f else 0f) }
    val velocityThreshold = with(density) { 180.dp.toPx() }
    var settleJob by remember { mutableStateOf<CoroutineJob?>(null) }

    fun animateCollapseTo(target: Float, velocityY: Float = 0f) {
        settleJob?.cancel()
        if (fraction == target) return
        settleJob = scope.launch {
            animate(
                initialValue = fraction,
                targetValue = target,
                initialVelocity = (-velocityY / maxCollapsePx).coerceIn(-5f, 5f),
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            ) { value, _ ->
                fraction = value.coerceIn(0f, 1f)
            }
        }
    }

    var previousMode by remember { mutableStateOf(headerMode) }
    LaunchedEffect(headerMode) {
        val changed = previousMode != headerMode
        previousMode = headerMode
        val target = when {
            headerMode == HeaderMode.COMPACT -> 1f
            changed && scrollState.value == 0 -> 0f
            fraction >= 0.5f -> 1f
            else -> 0f
        }
        animateCollapseTo(target)
    }

    fun settleHeader(velocityY: Float = 0f) {
        if (headerMode == HeaderMode.COMPACT) return
        val collapse = if (abs(velocityY) > velocityThreshold) velocityY < 0f else fraction >= 0.5f
        animateCollapseTo(if (collapse) 1f else 0f, velocityY)
    }

    fun dragBy(delta: Float): Float {
        if (headerMode == HeaderMode.COMPACT) return 0f
        settleJob?.cancel()
        val before = fraction
        fraction = (before - delta / maxCollapsePx).coerceIn(0f, 1f)
        return (before - fraction) * maxCollapsePx
    }

    val nestedScrollConnection = remember(headerMode, maxCollapsePx) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && headerMode != HeaderMode.COMPACT) {
                    settleJob?.cancel()
                }
                return if (available.y < 0f) Offset(0f, dragBy(available.y)) else Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset, available: Offset, source: NestedScrollSource,
            ): Offset = if (available.y > 0f && scrollState.value == 0) {
                Offset(0f, dragBy(available.y))
            } else Offset.Zero

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (fraction > 0f && fraction < 1f) settleHeader(available.y)
                return Velocity.Zero
            }
        }
    }
    val headerDragState = rememberDraggableState { delta -> dragBy(delta) }
    val progress = fraction
    val currentHeroHeight = lerp(ExpandedHeroHeight, CollapsedHeroHeight, progress)

    val safe = WindowInsets.safeDrawing.asPaddingValues()
    val statusBarTop = safe.calculateTopPadding()
    val navBarBottom = safe.calculateBottomPadding()
    val direction = LocalLayoutDirection.current
    val sideScroll = rememberScrollState()
    BoxWithConstraints(Modifier.fillMaxSize().background(ko.background)) {
        val viewportHeight = maxHeight
        val startInset = safe.calculateStartPadding(direction)
        val endInset = safe.calculateEndPadding(direction)
        val usable = maxWidth - startInset - endInset
        // Keep at least 352dp for game cards, even with a cutout and side navigation.
        val split = maxWidth > maxHeight && usable >= 640.dp
        // A fixed header must leave enough room to read and operate the list.
        val inline = !split && (maxHeight - statusBarTop - navBarBottom < 440.dp ||
            usable < 286.dp * density.fontScale || density.fontScale > 1.4f)
        val compact = headerMode == HeaderMode.COMPACT
        val paneWidth = if (compact) 288.dp else (usable * 0.42f).coerceIn(288.dp, 440.dp)
        val toolbar: @Composable () -> Unit = {
            KoTopBar(
                statusBarTop = statusBarTop,
                solidBackgroundAlpha = when {
                    split -> 0f
                    inline -> 1f
                    else -> (progress * 1.25f).coerceIn(0f, 1f)
                },
                refreshEnabled = refreshEnabled,
                onRefresh = onRefresh,
                onOpenSettings = onOpenSettings,
                previewActions = previewActions,
            )
        }
        if (split) {
            LandscapeCompanion(
                mascotState, sprite, sky, compact,
                Modifier.width(startInset + paneWidth).fillMaxHeight(), toolbar,
            )
        } else if (!inline && sky != null && progress < 1f) {
            // A fixed-size sky slides behind a shrinking window.
            ForestSky(
                sky, progress, statusBarTop + TopBarHeight + ExpandedHeroHeight,
                Modifier.fillMaxWidth().height(statusBarTop + TopBarHeight + currentHeroHeight),
            )
        }

        // Keep the card subtree in one composition slot through rotation. Separate scroll
        // offsets prevent a shorter list in one orientation from clamping the other.
        Column(
            Modifier.fillMaxSize()
                .padding(start = startInset + if (split) paneWidth else 0.dp, end = endInset)
                .then(when {
                    split -> Modifier.padding(top = statusBarTop)
                    inline -> Modifier
                    else -> Modifier.nestedScroll(nestedScrollConnection)
                }),
        ) {
            if (!split) toolbar()
            if (!split && !inline) {
                // Collapsing Mascot Header (draggable + tappable to toggle cleanly)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(currentHeroHeight)
                        .draggable(
                            state = headerDragState,
                            orientation = Orientation.Vertical,
                            enabled = headerMode != HeaderMode.COMPACT,
                            onDragStopped = { velocity -> settleHeader(velocity) },
                        )
                        .then(if (compact) Modifier else Modifier.clickable(
                            role = Role.Button,
                            onClickLabel = if (progress < 0.5f) "패치 접기" else "패치 펼치기",
                            indication = null,
                            interactionSource = remember { MutableInteractionSource() },
                        ) {
                            val target = if (progress < 0.5f) 1f else 0f
                            animateCollapseTo(target)
                        }.semantics { stateDescription = if (progress < 0.5f) "펼쳐짐" else "접힘" }),
                ) {
                    PatchHeader(mascotState, sprite, sky, progress)
                }
            }

            val minBodyHeight = viewportHeight - statusBarTop - navBarBottom - when {
                split -> 0.dp
                inline -> TopBarHeight
                else -> TopBarHeight + CollapsedHeroHeight - 2.dp
            }
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth()
                    .padding(bottom = safe.calculateBottomPadding())
                    .verticalScroll(if (split) sideScroll else scrollState)
                    .wrapContentWidth().widthIn(max = 760.dp).fillMaxWidth()
                    .defaultMinSize(minHeight = minBodyHeight.coerceAtLeast(0.dp))
                    .padding(horizontal = 16.dp)
                    .padding(top = if (split) 10.dp else 6.dp, bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (inline) InlineCompanion(mascotState, sprite, sky, compact)
                content()
            }
        }
    }
}

@Composable
private fun InlineCompanion(
    state: MascotBannerState, sprite: ImageBitmap?, sky: ImageBitmap?, compact: Boolean,
) {
    val ko = LocalKoColors.current
    val shape = RoundedCornerShape(18.dp)
    Box(Modifier.fillMaxWidth().clip(shape).background(ko.surfaceVariant)
        .border(1.dp, ko.companionBorder, shape).mascotSummary(state)) {
        if (sky != null) Image(sky, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (sprite != null) Image(sprite, null, Modifier.size(if (compact) 54.dp else 88.dp))
            Column(Modifier.weight(1f).background(ko.speechBg, RoundedCornerShape(14.dp)).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (!compact) Text(state.speech, fontSize = 15.sp, lineHeight = 20.sp,
                    fontWeight = FontWeight.Bold, color = ko.onSurface)
                Text(state.detail, fontSize = 13.sp, lineHeight = 18.sp, color = ko.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun LandscapeCompanion(
    state: MascotBannerState,
    sprite: ImageBitmap?,
    sky: ImageBitmap?,
    compact: Boolean,
    modifier: Modifier,
    toolbar: @Composable () -> Unit,
) {
    val ko = LocalKoColors.current
    BoxWithConstraints(modifier) {
        if (sky != null) ForestSky(sky, 0f, maxHeight, Modifier.fillMaxSize())
        val large = LocalDensity.current.fontScale > 1.3f || maxHeight < 320.dp
        val portraitHeight = (maxHeight * 0.32f).coerceIn(84.dp, 220.dp)
        Column(
            Modifier.fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Bottom))
                .then(if (large) Modifier.verticalScroll(rememberScrollState()) else Modifier),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            toolbar()
            Box(
                Modifier.then(if (large) Modifier.height(portraitHeight) else Modifier.weight(1f))
                    .fillMaxWidth().padding(horizontal = 12.dp),
                contentAlignment = Alignment.BottomCenter,
            ) {
                if (sprite != null) {
                    val limit = if (compact) 148.dp else 320.dp
                    Crossfade(
                        targetState = sprite,
                        modifier = Modifier.sizeIn(maxWidth = limit, maxHeight = limit).fillMaxSize(),
                        animationSpec = tween(180), label = "Landscape pose",
                    ) { frame ->
                        Image(frame, null, modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit, alignment = Alignment.BottomCenter)
                    }
                }
            }
            val shape = RoundedCornerShape(20.dp)
            Column(
                Modifier.padding(start = 16.dp, end = 16.dp, top = 9.dp, bottom = 14.dp)
                    .fillMaxWidth()
                    .mascotSummary(state)
                    .drawWithCache {
                        val x = size.width / 2
                        val tail = Path().apply {
                            moveTo(x - 10.dp.toPx(), 1.dp.toPx())
                            lineTo(x, -8.dp.toPx())
                            lineTo(x + 10.dp.toPx(), 1.dp.toPx())
                            close()
                        }
                        onDrawWithContent {
                            drawContent()
                            drawPath(tail, ko.speechBg)
                        }
                    }
                    .background(ko.speechBg, shape).border(1.dp, ko.speechBorder, shape)
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (large) {
                    Text(state.speech, color = ko.onSurface, fontSize = 16.sp, lineHeight = 21.sp,
                        fontWeight = FontWeight.Bold)
                } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Crossfade(state.speech, modifier = Modifier.weight(1f),
                        animationSpec = tween(150), label = "Landscape dialogue") { line ->
                        Text(line, color = ko.onSurface, fontSize = 16.sp, lineHeight = 21.sp,
                            fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    state.badge?.let { PatchBadge(it, state.badgeTone, small = true) }
                }
                Text(state.detail, color = ko.onSurfaceVariant, fontSize = 13.sp, lineHeight = 18.sp,
                    maxLines = if (large) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Box(Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(1.dp).background(ko.outline))
    }
}

@Composable
private fun KoTopBar(
    statusBarTop: Dp,
    solidBackgroundAlpha: Float,
    refreshEnabled: Boolean,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    previewActions: (@Composable RowScope.() -> Unit)? = null,
) {
    val ko = LocalKoColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(ko.background.copy(alpha = solidBackgroundAlpha))
            .padding(top = statusBarTop)
            .drawWithCache {
                val line = ko.outline.copy(alpha = solidBackgroundAlpha * 0.65f)
                onDrawBehind { drawLine(line, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx()) }
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(TopBarHeight)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CrescentMark(
                    modifier = Modifier.size(22.dp),
                    color = ko.moonGold,
                    outlineColor = if (ko.isDark) null else ko.onSurface.copy(alpha = 0.45f),
                )
                Text(
                    text = if (previewActions != null) "미리보기" else "KoPatcher",
                    color = ko.onSurface,
                    fontSize = with(LocalDensity.current) { minOf(20f, 24.dp.toSp().value).sp },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.4).sp,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) actions@{
                if (previewActions != null) {
                    previewActions()
                    return@actions
                }
                IconButton(onClick = onRefresh, enabled = refreshEnabled,
                    modifier = Modifier.semantics { contentDescription = "업데이트 다시 확인" }) {
                    RefreshIcon(
                        modifier = Modifier.size(21.dp),
                        tint = if (refreshEnabled) ko.onSurface else ko.onSurfaceVariant.copy(alpha = 0.45f),
                    )
                }
                IconButton(onClick = onOpenSettings,
                    modifier = Modifier.semantics { contentDescription = "설정" }) {
                    SettingsIcon(
                        modifier = Modifier.size(21.dp),
                        tint = ko.onSurface,
                    )
                }
            }
        }
    }
}

private fun MascotPose.artwork(): Int = when (this) {
    MascotPose.IDLE -> R.drawable.kp_mascot_hero
    MascotPose.UPDATE -> R.drawable.kp_mascot_update
    MascotPose.DOWNLOAD -> R.drawable.kp_mascot_download
    MascotPose.WORK -> R.drawable.kp_mascot_work
    MascotPose.INSTALL -> R.drawable.kp_mascot_install
    MascotPose.DONE -> R.drawable.kp_mascot_done
    MascotPose.ERROR -> R.drawable.kp_mascot_error
}

// Decode only on resource changes. Keep the last frame until its replacement is ready.
@Composable
private fun headerBitmap(id: Int): ImageBitmap? {
    val resources = LocalContext.current.resources
    var image by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(resources, id) {
        image = withContext(Dispatchers.IO) {
            BitmapFactory.decodeResource(resources, id).asImageBitmap().also { it.prepareToDraw() }
        }
    }
    return image
}

@Composable
private fun ForestSky(sky: ImageBitmap, progress: Float, fullHeight: Dp, modifier: Modifier) {
    val ko = LocalKoColors.current
    val veil = if (ko.isDark) Color(0x70041029) else Color(0xB2EBF6FF)
    Box(modifier.clipToBounds().graphicsLayer { alpha = 1f - progress }) {
        Image(
            bitmap = sky,
            contentDescription = null,
            modifier = Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true)
                .height(fullHeight)
                .graphicsLayer { translationY = -progress * 32.dp.toPx() },
            contentScale = ContentScale.Crop,
            alignment = Alignment.TopCenter,
        )
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(
            0f to veil, 0.21f to veil.copy(alpha = veil.alpha * 0.77f),
            0.39f to veil.copy(alpha = 0f), 0.78f to ko.background.copy(alpha = 0f),
            1f to ko.background,
        )))
    }
}

private fun Float.between(start: Float, end: Float): Float =
    ((this - start) / (end - start)).coerceIn(0f, 1f)

@Composable
private fun PatchHeader(
    state: MascotBannerState,
    sprite: ImageBitmap?,
    sky: ImageBitmap?,
    progress: Float,
) {
    val ko = LocalKoColors.current
    val compact = progress.between(0.45f, 1f)
    val frameShape = RoundedCornerShape(18.dp)
    val avatarShape = RoundedCornerShape(14.dp)
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds().mascotSummary(state), contentAlignment = Alignment.Center) {
        val width = maxWidth.coerceAtMost(560.dp)
        val portraitWidth = minOf((width - 32.dp) * 0.56f, width - 80.dp - 86.dp * LocalDensity.current.fontScale)
        val heroSize = minOf(portraitWidth, ExpandedHeroHeight - 5.dp)
        val side = lerp(heroSize, 56.dp, progress)
        val left = lerp(16.dp + (portraitWidth - heroSize) / 2, 28.dp, progress)
        val bottom = lerp(0.dp, 18.dp, progress)
        if (compact > 0f) {
            Box(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 6.dp)
                .alpha(compact).clip(frameShape).background(ko.surfaceVariant)
                .border(1.dp, ko.companionBorder, frameShape)) {
                val rim = if (ko.isDark) Color(0x392DD4BF) else Color(0x337CC7FF)
                Box(Modifier.fillMaxWidth().height(20.dp)
                    .background(Brush.verticalGradient(listOf(rim, rim.copy(alpha = 0f)))))
            }
        }

        Box(Modifier.width(width).fillMaxHeight()) {
            // One moving portrait stays visible throughout the gesture, including its midpoint.
            Box(
                Modifier.align(Alignment.BottomStart).offset(x = left, y = -bottom)
                    .size(side).clip(avatarShape)
            ) {
                if (compact > 0f && sky != null) {
                    Image(sky, null, modifier = Modifier.matchParentSize().alpha(compact),
                        contentScale = ContentScale.Crop)
                }
                if (sprite != null) {
                    Crossfade(targetState = sprite, modifier = Modifier.fillMaxSize().graphicsLayer {
                        transformOrigin = TransformOrigin(0.5f, 0.12f)
                        scaleX = 1f + 0.44f * compact
                        scaleY = scaleX
                    }, animationSpec = tween(180), label = "Patch pose") { frame ->
                        Image(frame, "패치", modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit, alignment = Alignment.BottomCenter)
                    }
                }
            }
            if (progress < 0.55f) {
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(41.dp)
                    .alpha(1f - progress / 0.55f)
                    .background(Brush.verticalGradient(listOf(ko.background.copy(alpha = 0f), ko.background))))
            }

            val textStart = left + side + lerp(5.dp, 12.dp, progress)
            // Keep one line of dialogue anchored to the portrait, even on a paused drag.
            val fold = progress.between(0.48f, 0.93f)
            val roomForBadge = width - textStart - 26.dp >= 230.dp * LocalDensity.current.fontScale
            Row(
                Modifier.align(Alignment.CenterStart).fillMaxWidth()
                    .padding(start = textStart, end = lerp(14.dp, 26.dp, fold)),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(lerp(7.dp, 3.dp, fold))) {
                    Crossfade(state.speech, animationSpec = tween(150), label = "Patch dialogue") { line ->
                        SpeechBubble(line, fold)
                    }
                    Box {
                        if (fold < 0.5f) {
                            state.badge?.let {
                                PatchBadge(it, state.badgeTone, Modifier.padding(start = 14.dp).alpha(1f - 2 * fold))
                            }
                        } else {
                            Text(state.detail, color = ko.onSurfaceVariant, fontSize = 12.sp, lineHeight = 17.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.alpha(2 * fold - 1f))
                        }
                    }
                }
                if (fold >= 0.5f && roomForBadge) {
                    state.badge?.let {
                        PatchBadge(it, state.badgeTone, Modifier.padding(start = 8.dp).alpha(2 * fold - 1f), small = true)
                    }
                }
            }
        }
    }
}

@Composable
private fun SpeechBubble(line: String, fold: Float) {
    val ko = LocalKoColors.current
    Text(
        text = line, color = ko.onSurface, fontSize = (16f - fold).sp, lineHeight = (22f - fold * 2).sp,
        fontWeight = FontWeight.Bold, maxLines = if (fold < 0.5f) 2 else 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.drawWithCache {
            if (fold == 1f) return@drawWithCache onDrawBehind { }
            val x = 9.dp.toPx() * (1f - fold)
            val w = size.width
            val h = size.height
            val r = minOf(18.dp.toPx(), h / 2, (w - x) / 2)
            val outline = Path().apply {
                moveTo(x + r, 0f)
                lineTo(w - r, 0f)
                quadraticTo(w, 0f, w, r)
                lineTo(w, h - r)
                quadraticTo(w, h, w - r, h)
                lineTo(x + r, h)
                quadraticTo(x + r * 0.5f, h, x + r * 0.33f, h - r * 0.18f)
                quadraticTo(x * 0.5f, h, 1f, h - 1f)
                quadraticTo(x * 0.8f, h - r * 0.42f, x, h - r)
                lineTo(x, r)
                quadraticTo(x, 0f, x + r, 0f)
                close()
            }
            val stroke = Stroke(1.dp.toPx())
            onDrawBehind {
                drawPath(outline, ko.speechBg, alpha = 1f - fold)
                drawPath(outline, ko.speechBorder, alpha = 1f - fold, style = stroke)
            }
        }.padding(start = 23.dp * (1f - fold), end = 14.dp * (1f - fold))
            .padding(vertical = 11.dp * (1f - fold)),
    )
}

@Composable
private fun PatchBadge(
    label: String, tone: MascotBadgeTone, modifier: Modifier = Modifier, small: Boolean = false,
) {
    val ko = LocalKoColors.current
    val (bg, fg) = when (tone) {
        MascotBadgeTone.ACCENT -> ko.accentBadgeContainer to ko.accentBadge
        MascotBadgeTone.SUCCESS -> ko.successContainer to ko.success
        MascotBadgeTone.ERROR -> ko.errorContainer to ko.error
    }
    val shape = RoundedCornerShape(50)
    Text(label, color = fg, fontSize = if (small) 11.sp else 12.sp, lineHeight = 17.sp,
        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = modifier.clip(shape).background(bg)
            .border(1.dp, fg.copy(alpha = 0.24f), shape)
            .padding(horizontal = if (small) 9.dp else 12.dp, vertical = 5.dp))
}
