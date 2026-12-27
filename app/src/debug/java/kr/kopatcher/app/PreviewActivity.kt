package kr.kopatcher.app

import android.app.NotificationManager
import android.content.Intent
import android.graphics.Color
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import kr.kopatcher.app.engine.PatchNotice
import kr.kopatcher.app.engine.PatchNotifications
import kr.kopatcher.app.engine.PatchStep
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kr.kopatcher.app.engine.Job
import kr.kopatcher.app.model.*
import kr.kopatcher.app.ui.*
import kotlin.math.roundToInt

// This separate, non-exported activity exists only in the debug source set.
// No FeedSession, package scans, installer, game files or worker callbacks.
class PreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val original = UiPrefs.loadTheme(this)
        setContent {
            val initialDark = resolveDarkTheme(original)
            var dark by rememberSaveable { mutableStateOf(initialDark) }
            LaunchedEffect(dark) {
                val bars = if (dark) SystemBarStyle.dark(Color.TRANSPARENT)
                    else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
            }
            KoPatcherTheme(darkTheme = dark) {
                PreviewScreen(dark, { dark = it }, { finish() }) {
                    Toast.makeText(this, "미리보기에서는 실제 작업을 실행하지 않아요.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}

private enum class Scene(val title: String) {
    IDLE("최신"), UPDATE("업데이트"), DOWNLOAD("다운로드"), WORK("조립 중"),
    INSTALL("설치 대기"), DONE("설치 완료"), ERROR("오류"),
    CREATE("설치 가능"), MISSING("미설치"), PERMISSION("권한 필요"),
    CHECK("확인 중"), EXPIRED("만료")
}

private val demoNames = listOf("걸즈 크리에이션 R", "리리안제", "겨울 정원", "별빛 도서관", "달의 아틀리에")
private val demoOffer = PatcherRelease(1, 33, "2.3.1", "", 0, Long.MAX_VALUE, true, "예시 배포본 · 화면과 사용성을 개선했어요.")

private fun sampleCard(index: Int, scene: Scene, percent: Int, now: Long): GameCardState {
    val name = demoNames[index]
    val id = when (index) {
        0 -> "preview-girlscreation"
        1 -> "preview-lilyange"
        else -> "preview-$index"
    }
    val version = if (index == 0) "1.0.13" else "0.7.5"
    val release = Release(1, version, 1, "", emptyMap(),
        if (scene == Scene.EXPIRED) 1L else Long.MAX_VALUE, setOf(1L), "2021.3.43f1",
        1, true, "예시 변경 사항 · 번역과 화면 표시를 개선했어요.", "stable")
    val entry = GameEntry(id, name, "", version, "$id.source", "$id.target", name,
        "", "", false, "", "", "demo", "demo", "demo", mapOf("demo" to version),
        "", emptySet(), "demo", release)
    val source = InstalledPkgInfo(entry.sourcePackage, "1.2.0", 1L, "", false, 1L,
        setOf("demo"), name, release.unity).takeUnless { scene == Scene.MISSING }
    val mod = source?.copy(packageName = entry.targetPackage)?.takeUnless { scene == Scene.CREATE }
    val current = scene in setOf(Scene.IDLE, Scene.DONE, Scene.CHECK, Scene.EXPIRED)
    val stamp = mod?.let {
        BuildStamp("demo", if (current) version else if (index == 0) "1.0.12" else "0.7.4",
            if (scene == Scene.DONE) "demo" else "old", "demo", "demo", 1L)
    }
    val game = GameUiState(entry, source, mod, "demo", stamp)
    fun job(state: String, stage: String, message: String) =
        Job("demo", id, state, stage, message, now, 1L, "demo", appName = name,
            plan = entry.identity, channel = "stable", targetUpdated = 1L)
    val record = when (scene) {
        Scene.DOWNLOAD -> job("RUNNING", "Download", "모드 다운로드 중 · $percent%")
        Scene.WORK -> job("RUNNING", "PatchApk", "한글판 조립 중 · $percent%")
        Scene.INSTALL, Scene.PERMISSION, Scene.DONE -> job("READY", "Ready", "설치 준비 완료")
        Scene.ERROR -> job("ERROR", "Failed", "다운로드가 중단됐습니다. 연결을 확인하고 다시 시도하세요.")
        else -> null
    }
    return GameCardState(game, "stable", FeedState(entry, checked = now, checking = scene == Scene.CHECK),
        scene == Scene.EXPIRED, record, valid = true)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun PreviewScreen(dark: Boolean, setDark: (Boolean) -> Unit, close: () -> Unit, simulate: () -> Unit) {
    var scene by rememberSaveable { mutableStateOf(Scene.UPDATE) }
    var count by rememberSaveable { mutableIntStateOf(2) }
    var percent by rememberSaveable { mutableIntStateOf(45) }
    var offer by rememberSaveable { mutableStateOf(false) }
    var compact by rememberSaveable { mutableStateOf(false) }
    var controls by rememberSaveable { mutableStateOf(false) }
    val now = remember { System.currentTimeMillis() }
    val cards = remember(count, scene, percent) {
        List(count) { sampleCard(it, if (it == 0 || scene == Scene.MISSING) scene else Scene.IDLE, percent, now) }
    }
    val allowed = scene != Scene.PERMISSION
    val mascot = mascotFor(cards, installAllowed = allowed, justInstalled = scene == Scene.DONE)
    val colors = LocalKoColors.current
    CollapsingMascotScaffold(
        mascotState = mascot,
        headerMode = if (compact) HeaderMode.COMPACT else HeaderMode.COLLAPSING,
        refreshEnabled = false, onRefresh = {}, onOpenSettings = {},
        previewActions = {
            TextButton(onClick = { controls = true }) { Text("조건", color = colors.onSurface, fontWeight = FontWeight.SemiBold) }
            TextButton(onClick = close) { Text("닫기", color = colors.onSurface, fontWeight = FontWeight.SemiBold) }
        },
    ) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("가상 데이터 · ${scene.title}", Modifier.align(Alignment.CenterVertically),
                color = colors.onSurfaceVariant, fontSize = 13.sp)
            NotificationPreview()
            TextButton(onClick = { scene = Scene.entries[(scene.ordinal + 1) % Scene.entries.size] }) {
                Text("다음 상태 ›")
            }
        }
        if (offer) PatcherOfferCard(demoOffer, PatcherDownloadState.Idle, true, true,
            checking = false, retryAllowed = false, onUpgrade = simulate, onOpenApk = simulate)
        cards.forEachIndexed { index, card ->
            key(card.game.entry.id) {
                CleanGameCard(
                    card = card, receipt = null, gameCanChange = !card.running, installAllowed = allowed,
                    previewProgress = percent / 100f,
                    onLaunch = simulate, onRetryFeed = { if (index == 0) scene = Scene.CHECK },
                    onContinueInstall = {
                        if (index == 0) scene = if (allowed) Scene.DONE else Scene.INSTALL
                    },
                    onStartAction = { if (index == 0) scene = Scene.DOWNLOAD else simulate() },
                    onRecovery = simulate, onToggleChannel = simulate,
                )
            }
        }
        Text("미리보기 전용 · 실제 게임이나 앱 설정은 바뀌지 않아요.", color = colors.onSurfaceVariant, fontSize = 12.sp)
    }

    if (controls) ModalBottomSheet(
        onDismissRequest = { controls = false },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface,
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Text("미리보기 조건", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 19.sp)
                TextButton(onClick = { controls = false }) { Text("화면 보기") }
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("첫 게임과 패치의 상태", fontWeight = FontWeight.SemiBold)
                val columns = if (LocalDensity.current.fontScale > 1.25f) 2 else 3
                Scene.entries.chunked(columns).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { option ->
                            FilterChip(selected = scene == option, onClick = { scene = option },
                                label = { Text(option.title, fontSize = 12.sp) }, modifier = Modifier.weight(1f))
                        }
                    }
                }
                Text("진행률  $percent%   ·   다운로드와 조립 중에 표시", fontSize = 13.sp)
                Slider(value = percent.toFloat(), onValueChange = { percent = it.roundToInt() }, valueRange = 0f..100f)
                Text("게임 수", fontSize = 14.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (1..5).forEach { n ->
                        FilterChip(selected = count == n, onClick = { count = n }, label = { Text("$n") },
                            modifier = Modifier.widthIn(min = 48.dp))
                    }
                }
                PreviewSwitch("다크 테마", dark, setDark)
                PreviewSwitch("항상 간결하게", compact) { compact = it }
                PreviewSwitch("패치기 업데이트 카드", offer) { offer = it }
                Text("미설치는 모든 게임에 적용돼요. 첫 7개 상태는 패치의 표정 7종에 대응해요.",
                    color = colors.onSurfaceVariant, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun PreviewSwitch(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = change)
        .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, Modifier.weight(1f), fontSize = 14.sp)
        Switch(checked = checked, onCheckedChange = null)
    }
}

// Distinct notification ID and tap target. Preview never starts a patch or an installer.
private const val SAMPLE_ID = 6001

@Composable
private fun NotificationPreview() {
    val context = LocalContext.current
    val manager = context.getSystemService(NotificationManager::class.java)
    var show by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) show = true
        else Toast.makeText(context, "알림 권한이 필요해요.", Toast.LENGTH_SHORT).show()
    }
    TextButton(onClick = {
        if (Build.VERSION.SDK_INT >= 33 && !manager.areNotificationsEnabled()) {
            permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        } else show = true
    }) { Text("알림") }
    if (!show) return
    val notifications = remember { PatchNotifications(context) }
    val game = "리리안제"
    val samples = listOf(
        "다운로드 · 2/7" to PatchNotice.progress(game, PatchStep.UNITY),
        "작업 중 · 5/7" to PatchNotice.progress(game, PatchStep.MOD),
        "서명 · 7/7" to PatchNotice.progress(game, PatchStep.SIGN),
        "설치 준비 완료" to PatchNotice.ready(game),
        "만들기 실패" to PatchNotice.failed(game, "저장 공간 부족 · 여유 공간을 확보한 후 다시 시도하세요."),
    )
    AlertDialog(
        onDismissRequest = { show = false },
        title = { Text("시스템 알림 미리보기") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("선택한 알림이 실제 알림창에 2분간 표시돼요. 게임 파일은 바뀌지 않아요.")
                samples.forEach { (label, notice) ->
                    TextButton(modifier = Modifier.fillMaxWidth(), onClick = {
                        val target = Intent(context, PreviewActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        val enabled = try {
                            val sample = notifications.build(notice, target)
                            if (manager.areNotificationsEnabled() &&
                                manager.getNotificationChannel(sample.channelId)?.importance != NotificationManager.IMPORTANCE_NONE) {
                                manager.notify(SAMPLE_ID, sample)
                                true
                            } else false
                        } catch (_: SecurityException) { false }
                        if (!enabled) Toast.makeText(context, "설정에서 알림을 허용해 주세요.", Toast.LENGTH_SHORT).show()
                    }) { Text(label) }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = { manager.cancel(SAMPLE_ID) }) { Text("알림 지우기") }
        },
        confirmButton = { TextButton(onClick = { show = false }) { Text("닫기") } },
    )
}
