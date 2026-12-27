package kr.kopatcher.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kr.kopatcher.app.BuildConfig
import kr.kopatcher.app.engine.Job
import kr.kopatcher.app.model.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class BadgeStyle { SUCCESS, ACCENT, ERROR, MUTED }

@Composable
fun StatusPill(
    text: String,
    style: BadgeStyle,
    modifier: Modifier = Modifier,
    showCheck: Boolean = false,
) {
    val ko = LocalKoColors.current
    val (bg, fg) = when (style) {
        BadgeStyle.SUCCESS -> ko.successContainer to ko.success
        BadgeStyle.ACCENT -> ko.accentBadgeContainer to ko.accentBadge
        BadgeStyle.ERROR -> ko.errorContainer to ko.error
        BadgeStyle.MUTED -> ko.chipBg to ko.onSurfaceVariant
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (showCheck) {
            CheckCircleIcon(modifier = Modifier.size(13.dp), tint = fg)
        }
        Text(
            text = text,
            color = fg,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            lineHeight = 17.sp,
        )
    }
}

@Composable
fun NoticeBanner(
    text: String,
    isError: Boolean = true,
    actionLabel: String? = null,
    actionEnabled: Boolean = true,
    onAction: (() -> Unit)? = null,
) {
    val ko = LocalKoColors.current
    val shape = RoundedCornerShape(14.dp)
    val bg = if (isError) ko.errorContainer else ko.accentBadgeContainer
    val fg = if (isError) ko.error else ko.accentBadge

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bg)
            .border(1.dp, fg.copy(alpha = 0.24f), shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = text,
            color = fg,
            fontSize = 13.sp,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            lineHeight = 18.sp,
        )
        if (actionLabel != null && onAction != null) {
            OutlinedButton(
                onClick = onAction,
                enabled = actionEnabled,
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(actionLabel, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
fun ProgressBanner(message: String) {
    val ko = LocalKoColors.current
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(ko.surface)
            .border(1.dp, ko.outline, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LinearProgressIndicator(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(999.dp)),
            color = ko.primary,
            trackColor = ko.chipBg,
        )
        Text(
            text = message,
            color = ko.primary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
fun PatcherUpdateSection(
    foreground: Boolean,
    feed: FeedState,
    due: Boolean,
    dl: PatcherDownloadState,
    canChange: Boolean,
    busy: Boolean,
    installAllowed: Boolean,
    onRetryFeed: () -> Unit,
    onUpgrade: (PatcherRelease) -> Unit,
    onOpenApk: (PatcherDownloadState.Ready, FeedState, PatcherRelease?) -> Unit,
    onAutoOpenHandled: (PatcherDownloadState.Ready, FeedState, PatcherRelease?) -> Unit,
) {
    val published = feed.app
    val warning = !feed.checking && (feed.error.isNotBlank() || due)

    if (warning) {
        val msg = if (feed.error.isNotBlank()) feed.error else "패치기 배포 정보가 만료됐습니다."
        NoticeBanner(
            text = msg,
            isError = true,
            actionLabel = "다시 시도",
            actionEnabled = !busy,
            onAction = onRetryFeed,
        )
    }

    val offer = published?.takeIf { it.newer && !due && feed.confirmed }
    val display = dl.forOffer(feed, due)
    val next = when (display) {
        is PatcherDownloadState.Running -> display.target
        else -> offer ?: return
    }

    if (dl is PatcherDownloadState.Ready && dl.target == next) {
        LaunchedEffect(dl, foreground, canChange) {
            if (foreground && canChange) onAutoOpenHandled(dl, feed, published)
        }
    }
    PatcherOfferCard(next, display, canChange, installAllowed, feed.checking,
        retryAllowed = next == published && next.newer,
        onUpgrade = { onUpgrade(next) },
        onOpenApk = { if (dl is PatcherDownloadState.Ready) onOpenApk(dl, feed, published) },
    )
}

@Composable
fun PatcherOfferCard(
    next: PatcherRelease,
    dl: PatcherDownloadState,
    canChange: Boolean,
    installAllowed: Boolean,
    checking: Boolean,
    retryAllowed: Boolean,
    onUpgrade: () -> Unit,
    onOpenApk: () -> Unit,
) {
    val ko = LocalKoColors.current
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(ko.surface)
            .border(1.dp, ko.primary.copy(alpha = 0.45f), shape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        TitleAndStatus("패치기 ${next.version} 업데이트", "새 버전", BadgeStyle.ACCENT)

        if (next.summary.isNotBlank()) {
            Text(
                text = next.summary,
                color = ko.onSurfaceVariant,
                fontSize = 13.sp,
                lineHeight = 18.sp,
            )
        }

        when {
            dl is PatcherDownloadState.Running -> {
                val received = dl.received
                val total = dl.total
                LinearProgressIndicator(
                    progress = { if (total > 0L) (received.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    color = ko.primary,
                    trackColor = ko.chipBg,
                )
                Text(
                    text = "패치기 다운로드 중 (${received / (1024 * 1024)} / ${(total / (1024 * 1024)).coerceAtLeast(1)} MB)",
                    color = ko.onSurfaceVariant,
                    fontSize = 12.5.sp,
                )
            }

            dl is PatcherDownloadState.Ready && dl.target == next -> {
                PrimaryActionButton(
                    label = "다운로드 완료 · 설치 열기",
                    enabled = canChange,
                    showDownloadIcon = false,
                    onClick = onOpenApk,
                )
            }

            dl is PatcherDownloadState.Failed -> {
                Text(
                    text = dl.message,
                    color = ko.error,
                    fontSize = 12.5.sp,
                )
                PrimaryActionButton(
                    label = "다시 시도",
                    enabled = canChange && !checking && retryAllowed,
                    showDownloadIcon = true,
                    onClick = onUpgrade,
                )
            }

            else -> {
                if (!installAllowed) {
                    Text(
                        text = "패치기에서 직접 업데이트하려면 이 앱의 설치 권한이 필요합니다. 설정 후 돌아와 ‘패치기 업데이트’를 누르세요.",
                        color = ko.onSurfaceVariant,
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp,
                    )
                }
                PrimaryActionButton(
                    label = if (installAllowed) "패치기 업데이트" else "앱 설치 권한 설정",
                    enabled = canChange,
                    showDownloadIcon = installAllowed,
                    onClick = onUpgrade,
                )
            }
        }
    }
}

@Composable
fun CleanGameCard(
    card: GameCardState,
    receipt: String?,
    gameCanChange: Boolean,
    installAllowed: Boolean,
    previewProgress: Float? = null,
    onLaunch: () -> Unit,
    onRetryFeed: () -> Unit,
    onContinueInstall: (Job) -> Unit,
    onStartAction: () -> Unit,
    onRecovery: () -> Unit,
    onToggleChannel: () -> Unit,
    onRepairRecord: (() -> Unit)? = null,
    onDiscardPending: ((Job) -> Unit)? = null,
    launchEnabled: Boolean = gameCanChange,
) {
    val ko = LocalKoColors.current
    val g = card.game
    val e = g.entry
    val channel = card.channel
    val feed = card.feed
    val due = card.due
    val record = card.record
    val installed = card.installed
    val candidate = card.candidate
    val valid = card.valid
    val canContinue = card.canContinue
    val gameError = card.gameError
    val ready = card.ready
    val active = card.active
    var expanded by rememberSaveable(e.id) { mutableStateOf(false) }
    val chevronRotation by animateFloatAsState(if (expanded) 180f else 0f, label = "chevron")

    val available = e.release?.version ?: "—"
    val releaseLabel = if (e.release == null || feed.confirmed) "최신" else "이전 확인"
    val installedMod = when {
        g.installed?.legacyGCMod == true -> "GCMod ${g.installed.version}"
        g.modded == null -> "—"
        else -> g.installed?.version ?: "확인 불가"
    }

    val isRunning = card.running
    val isJobError = card.jobFailed
    val hasFeedWarning = card.feedWarning
    val status = card.status
    val versionSummary = when {
        !active -> "원본 미설치"
        g.modded == null -> "원본 ${g.source?.versionName ?: "—"} · $releaseLabel $available"
        installedMod == available || g.current -> "설치 $installedMod · $releaseLabel $available"
        else -> "설치 $installedMod → $releaseLabel $available"
    }

    val cardShape = RoundedCornerShape(18.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(ko.surface)
            .border(1.dp, ko.outline, cardShape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val packages = listOfNotNull(g.modded, g.source)
        val emblem: @Composable (Dp) -> Unit = { size ->
            GameEmblem(
                gameId = e.id,
                preferredPackages = if (previewProgress != null) emptyList() else packages.map { it.packageName },
                packageUpdates = packages.map { it.updated },
                size = size,
            )
        }
        val version: @Composable () -> Unit = {
            Text(versionSummary, color = ko.onSurfaceVariant, fontSize = 12.5.sp, lineHeight = 18.sp)
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth < 62.dp + 128.dp * LocalDensity.current.fontScale) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    CardTitle(e.name)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        emblem(36.dp)
                        StatusPill(status.label, status.style, showCheck = status == GameStatus.CURRENT)
                    }
                    version()
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    emblem(50.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        TitleAndStatus(e.name, status.label, status.style)
                        version()
                    }
                }
            }
        }
        val channelLabel = when {
            !active -> ""
            channel == "stable" -> "안정 채널"
            else -> "시험 채널"
        }
        Row(
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                .clickable(role = Role.Button, onClickLabel = if (expanded) "${e.name} 상세 접기" else "${e.name} 상세 펼치기") {
                    expanded = !expanded
                }
                .semantics { stateDescription = if (expanded) "펼쳐짐" else "접힘" }
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(channelLabel, Modifier.weight(1f), color = ko.onSurfaceVariant, fontSize = 12.sp)
            Text(if (expanded) "접기" else "상세", color = ko.primary, fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold)
            ChevronDownIcon(Modifier.size(14.dp).rotate(chevronRotation), ko.primary)
        }

        // Always-visible Operational Notices / Progress / Warnings
        gameError?.let {
            Text(text = it, color = ko.error, fontSize = 12.5.sp, lineHeight = 17.sp)
            OutlinedButton(enabled = onRepairRecord != null, onClick = { onRepairRecord?.invoke() }) {
                Text("작업 기록 복구")
            }
        }

        if (hasFeedWarning) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(ko.errorContainer)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (feed.error.isNotBlank()) feed.error else "배포 정보 만료",
                    color = ko.error,
                    fontSize = 12.5.sp,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                )
                TextButton(
                    enabled = gameCanChange,
                    onClick = onRetryFeed,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("다시 시도", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        if (active && !canContinue && !isRunning) {
            g.sourceAdvisory?.let {
                Text(text = it, color = ko.accentBadge, fontSize = 12.5.sp, lineHeight = 17.sp)
            }
            if (expanded && e.release != null && !g.current && feed.confirmed && e.release.enabled && e.release.summary.isNotBlank()) {
                Text(text = e.release.summary, color = ko.onSurfaceVariant, fontSize = 12.5.sp, lineHeight = 17.sp)
            }
        }

        if (!active || (!feed.checking && g.blocked != null)) {
            val blockMsg = if (channel == "beta" && feed.error == "공개 목록 없음" && e.release == null) {
                "공개된 시험판이 없습니다. 상세에서 안정판으로 전환하세요."
            } else {
                g.blocked.orEmpty()
            }
            if (blockMsg.isNotBlank()) {
                Text(
                    text = blockMsg,
                    color = if (active) ko.error else ko.onSurfaceVariant,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                )
            }
        }

        when {
            isRunning -> {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val bar = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(999.dp))
                    if (previewProgress == null) {
                        LinearProgressIndicator(modifier = bar, color = ko.primary, trackColor = ko.chipBg)
                    } else {
                        LinearProgressIndicator(progress = { previewProgress }, modifier = bar,
                            color = ko.primary, trackColor = ko.chipBg)
                    }
                    Text(
                        text = record?.message.orEmpty(),
                        color = ko.primary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            isJobError -> {
                Text(text = record?.message.orEmpty(), color = ko.error, fontSize = 12.5.sp, lineHeight = 17.sp)
            }

            canContinue && candidate != null -> {
                Text(
                    text = if (candidate.message == "설치 준비 완료") {
                        "설치 파일 준비 완료 · 설치 대기"
                    } else {
                        "${candidate.message} · 이전 설치 파일 보존"
                    },
                    color = ko.accentBadge,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                )
            }

            candidate != null -> {
                Text(
                    text = if (valid == null) "설치 파일 확인 중" else "설치 파일이 없거나 손상됐습니다. 다시 만들어 주세요.",
                    color = ko.onSurfaceVariant,
                    fontSize = 12.5.sp,
                )
            }

            installed && !g.current && ready -> {
                Text(
                    text = "설치 후 원본 또는 모드가 변경됐습니다.",
                    color = ko.onSurfaceVariant,
                    fontSize = 12.5.sp,
                )
            }

            record?.state == "READY" && !installed && ready && !g.current -> {
                Text(
                    text = "현재 원본과 모드로 다시 만들어 주세요.",
                    color = ko.onSurfaceVariant,
                    fontSize = 12.5.sp,
                )
            }
        }

        if (canContinue && due) {
            Text(
                text = "배포 정보가 만료됐습니다. 갱신이 어려우면 이전 승인본으로 만든 설치 파일을 사용할 수 있습니다.",
                color = ko.error,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
            )
        }

        if (canContinue && !installAllowed) {
            Text(
                text = "설치 파일이 준비됐습니다. 이 앱의 설치 권한을 허용한 뒤 돌아와 ‘설치 계속’을 누르세요.",
                color = ko.onSurfaceVariant,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
            )
        }

        // Primary & Secondary Action Buttons
        val showPrimaryInstall = canContinue && candidate != null
        val showPrimaryBuild = card.showBuild
        val showLaunch = g.modded != null

        if (showPrimaryInstall || showPrimaryBuild || showLaunch) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (canContinue && candidate != null) {
                    PrimaryActionButton(
                        label = when {
                            !installAllowed -> "앱 설치 권한 설정"
                            due -> "이전 승인본으로 설치 계속"
                            else -> "설치 계속"
                        },
                        enabled = gameCanChange && !feed.checking,
                        showDownloadIcon = installAllowed,
                        onClick = { onContinueInstall(candidate) },
                    )
                } else if (showPrimaryBuild) {
                    PrimaryActionButton(
                        label = if (candidate != null && valid == false) "다시 만들기" else g.action,
                        enabled = gameCanChange,
                        showDownloadIcon = true,
                        onClick = onStartAction,
                    )
                }

                if (showLaunch) {
                    TonalActionButton(
                        label = "한글판 실행",
                        enabled = launchEnabled,
                        onClick = onLaunch,
                    )
                }
            }
        }

        // Expandable Details Panel (Metadata, Receipts, Channel Switch, Recovery, VPN Hint)
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HorizontalDivider(color = ko.outline.copy(alpha = 0.7f))

                DetailRow(label = "원본 버전", value = g.source?.versionName ?: "미설치")
                DetailRow(label = "한글판 버전", value = g.modded?.versionName ?: "미설치")
                if (active) {
                    DetailRow(label = "설치 모드", value = installedMod)
                    DetailRow(label = "$releaseLabel 모드", value = available)
                    receipt?.let {
                        DetailRow(label = "실행 기록", value = it)
                    }
                    val stamp = remember(feed.checked) {
                        if (feed.checked <= 0L) "확인 기록 없음"
                        else SimpleDateFormat("yyyy.MM.dd HH:mm:ss", Locale.KOREA).format(Date(feed.checked))
                    }
                    val feedMsg = when {
                        feed.checking -> "확인 중"
                        feed.error.isNotBlank() -> feed.error
                        due -> "배포 정보 만료"
                        feed.confirmed -> if (g.current) "제공 버전과 일치" else "목록 확인 완료"
                        else -> "확인 대기"
                    }
                    DetailRow(label = "확인 상태", value = "$feedMsg · $stamp")
                }

                if (active && e.release == null && e.modAsset.isNotEmpty() && channel == "stable") {
                    Text(
                        text = "기존 내장판 · 신규 지원 검토 중",
                        color = ko.onSurfaceVariant,
                        fontSize = 12.sp,
                    )
                }

                if (e.vpnHint.isNotBlank() && g.source != null) {
                    Text(
                        text = e.vpnHint,
                        color = ko.onSurfaceVariant,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                }

                val pending = card.discardable
                if (pending != null && onDiscardPending != null) {
                    if (candidate == null && !feed.checking) {
                        Text("이전 설치 대기가 남아 있습니다. 현재 구성에서는 설치를 이어갈 수 없습니다.",
                            color = ko.onSurfaceVariant, fontSize = 12.5.sp, lineHeight = 17.sp)
                    }
                    var confirmDiscard by remember(pending) { mutableStateOf(false) }
                    TextButton(
                        enabled = gameCanChange && !feed.checking,
                        onClick = { confirmDiscard = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("설치 대기 취소") }
                    if (confirmDiscard) AlertDialog(
                        onDismissRequest = { confirmDiscard = false },
                        title = { Text("설치 대기를 취소할까요?") },
                        text = { Text(
                            "${e.name}의 대기 중인 설치 파일만 삭제합니다. 설치된 게임과 데이터, 설정, 서명 키는 유지됩니다.",
                            Modifier.verticalScroll(rememberScrollState()),
                        ) },
                        confirmButton = {
                            TextButton(enabled = gameCanChange && !feed.checking, onClick = {
                                confirmDiscard = false
                                onDiscardPending(pending)
                            }) { Text("대기 파일 삭제") }
                        },
                        dismissButton = {
                            TextButton(onClick = { confirmDiscard = false }) { Text("유지") }
                        },
                    )
                }

                // Utility Action Row inside Details
                val canRecover = card.showRecovery
                if (active || canRecover) {
                    val actions = buildList {
                        if (active) add((if (channel == "stable") "시험판 전환" else "안정판 전환") to onToggleChannel)
                        if (canRecover) add((if (canContinue) "다시 만들기" else "한글판 복구") to onRecovery)
                    }
                    EqualChoices(actions, 106.dp) { (label, action), modifier ->
                        OutlinedButton(
                            enabled = gameCanChange, onClick = action,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                            modifier = modifier.heightIn(min = 48.dp),
                        ) { Text(label, fontSize = 13.sp, textAlign = TextAlign.Center) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    val ko = LocalKoColors.current
    BoxWithConstraints(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        if (maxWidth < 212.dp * LocalDensity.current.fontScale) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, color = ko.onSurfaceVariant, fontSize = 12.sp)
                Text(value, color = ko.onSurface, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(label, Modifier.padding(end = 12.dp), color = ko.onSurfaceVariant, fontSize = 12.sp)
                Text(value, Modifier.weight(1f, fill = false), color = ko.onSurface,
                    fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun CardTitle(title: String, modifier: Modifier = Modifier) {
    Text(title, modifier.semantics { heading() }, color = LocalKoColors.current.onSurface,
        fontSize = 16.5.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TitleAndStatus(title: String, status: String, style: BadgeStyle) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.Start),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        CardTitle(title, Modifier.align(Alignment.CenterVertically))
        StatusPill(status, style, Modifier.align(Alignment.CenterVertically), showCheck = style == BadgeStyle.SUCCESS)
    }
}

// Keep related options equal in width, then stack them before labels get squeezed.
@Composable
private fun <T> EqualChoices(
    items: List<T>, minWidth: Dp, modifier: Modifier = Modifier,
    item: @Composable (T, Modifier) -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val gap = 8.dp
        if (maxWidth < minWidth * LocalDensity.current.fontScale * items.size + gap * (items.size - 1)) {
            Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                items.forEach { item(it, Modifier.fillMaxWidth()) }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                items.forEach { item(it, Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun <T> SettingsOptions(
    items: List<T>, selected: T, minWidth: Dp, onSelect: (T) -> Unit, label: (T) -> String,
) {
    val ko = LocalKoColors.current
    EqualChoices(items, minWidth, Modifier.selectableGroup()) { option, modifier ->
        val chosen = option == selected
        Row(
            modifier.clip(RoundedCornerShape(12.dp))
                .background(if (chosen) ko.primary else ko.chipBg)
                .selectable(selected = chosen, role = Role.RadioButton) { onSelect(option) }
                .heightIn(min = 48.dp).padding(vertical = 10.dp, horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
        ) {
            if (chosen) CheckCircleIcon(Modifier.size(15.dp), ko.onPrimary)
            Text(label(option), color = if (chosen) ko.onPrimary else ko.onSurface, fontSize = 13.sp,
                textAlign = TextAlign.Center, fontWeight = if (chosen) FontWeight.Bold else FontWeight.Medium)
        }
    }
}

@Composable
fun PrimaryActionButton(
    label: String,
    enabled: Boolean,
    showDownloadIcon: Boolean,
    onClick: () -> Unit,
) {
    val ko = LocalKoColors.current
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(13.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = ko.primary,
            contentColor = ko.onPrimary,
            disabledContainerColor = ko.primary.copy(alpha = 0.35f),
            disabledContentColor = ko.onPrimary.copy(alpha = 0.7f),
        ),
        contentPadding = PaddingValues(vertical = 12.dp, horizontal = 16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (showDownloadIcon) {
                DownloadIcon(
                    modifier = Modifier.size(17.dp),
                    tint = if (enabled) ko.onPrimary else ko.onPrimary.copy(alpha = 0.7f),
                )
            }
            Text(
                text = label,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                lineHeight = 20.sp,
            )
        }
    }
}

@Composable
fun TonalActionButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val ko = LocalKoColors.current
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(13.dp),
        elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = ko.secondaryContainer,
            contentColor = ko.onSecondaryContainer,
            disabledContainerColor = ko.chipBg,
            disabledContentColor = ko.onSurfaceVariant.copy(alpha = 0.5f),
        ),
        contentPadding = PaddingValues(vertical = 12.dp, horizontal = 16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
    ) {
        Text(
            text = label,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            lineHeight = 20.sp,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CleanFooter(
    hasDiagLog: Boolean,
    onShareDiagLog: () -> Unit,
) {
    val ko = LocalKoColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "업데이트 후 게임을 한 번 실행하세요. 실행 기록은 기기에만 저장됩니다. 패치기를 삭제하면 한글판 업데이트에 필요한 서명 키가 사라질 수 있습니다.",
            color = ko.onSurfaceVariant,
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
        )
        HorizontalDivider(color = ko.outline.copy(alpha = 0.6f))
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("v${BuildConfig.VERSION_NAME}", Modifier.align(Alignment.CenterVertically),
                color = ko.onSurfaceVariant, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
            if (hasDiagLog) {
                TextButton(onClick = onShareDiagLog, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("진단 로그 공유", fontSize = 13.sp)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsBottomSheet(
    themePref: ThemePreference,
    headerMode: HeaderMode,
    patcherFeed: FeedState,
    patcherDue: Boolean,
    hasDiagLog: Boolean,
    refreshEnabled: Boolean,
    onPreview: (() -> Unit)?,
    onSelectTheme: (ThemePreference) -> Unit,
    onSelectHeaderMode: (HeaderMode) -> Unit,
    onRefreshAll: () -> Unit,
    onNotificationSettings: () -> Unit,
    onShareDiagLog: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ko = LocalKoColors.current
    val published = patcherFeed.app
    val patcherStatus = when {
        patcherFeed.checking -> "확인 중"
        patcherFeed.error.isNotBlank() -> patcherFeed.error
        patcherDue -> "배포 정보 만료"
        published == null -> "목록 확인 대기"
        !published.enabled -> "패치기 배포 일시 중지"
        published.newer -> "패치기 업데이트 가능"
        published.code == BuildConfig.VERSION_CODE.toLong() -> "최신 버전"
        else -> "공개판보다 높은 버전 사용 중"
    }
    val stamp = remember(patcherFeed.checked) {
        if (patcherFeed.checked <= 0L) "확인 기록 없음"
        else SimpleDateFormat("yyyy.MM.dd HH:mm", Locale.KOREA).format(Date(patcherFeed.checked))
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = ko.surface,
        contentColor = ko.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding().padding(bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Text(
                text = "설정",
                modifier = Modifier.semantics { heading() },
                color = ko.onSurface,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
            )

            if (onPreview != null) {
                TonalActionButton("디버그 미리보기", enabled = true, onClick = onPreview)
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("화면 테마", Modifier.semantics { heading() }, color = ko.onSurfaceVariant,
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                SettingsOptions(ThemePreference.entries, themePref, 76.dp, onSelectTheme) {
                    when (it) {
                        ThemePreference.SYSTEM -> "시스템"
                        ThemePreference.LIGHT -> "라이트"
                        ThemePreference.DARK -> "다크"
                    }
                }
                Text("라이트 모드에서는 맑은 겨울 하늘이, 다크 모드에서는 오로라가 보여요.",
                    color = ko.onSurfaceVariant, fontSize = 12.sp)
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("마스코트 표시", Modifier.semantics { heading() }, color = ko.onSurfaceVariant,
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                SettingsOptions(HeaderMode.entries, headerMode, 122.dp, onSelectHeaderMode) { it.label }
                Text("넓은 가로 화면에서는 패치가 왼쪽에 고정돼요. 간결하게 표시하면 게임 목록이 더 넓어져요.",
                    color = ko.onSurfaceVariant, fontSize = 12.sp)
            }

            HorizontalDivider(color = ko.outline.copy(alpha = 0.7f))

            // Patcher Info & Utilities
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                DetailRow(
                    label = "패치기 버전",
                    value = "v${BuildConfig.VERSION_NAME} (공개 ${published?.version ?: "—"})",
                )
                DetailRow(
                    label = "목록 상태",
                    value = if (BuildConfig.DEBUG) "디버그 앱은 자체 업데이트를 확인하지 않습니다." else "$patcherStatus · $stamp",
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TonalActionButton(
                    label = "업데이트 다시 확인",
                    enabled = refreshEnabled,
                    onClick = {
                        onRefreshAll()
                        onDismiss()
                    },
                )
            }

            OutlinedButton(
                onClick = onNotificationSettings,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("패치 진행·완료 알림 설정", fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
            }

            if (hasDiagLog) {
                OutlinedButton(
                    onClick = {
                        onDismiss()
                        onShareDiagLog()
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("진단 로그 공유", fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}
