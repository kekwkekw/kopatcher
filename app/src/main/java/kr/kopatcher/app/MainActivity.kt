package kr.kopatcher.app

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import kr.kopatcher.app.engine.DiagnosticLog
import kr.kopatcher.app.engine.Job
import kr.kopatcher.app.engine.PatchNotifications
import kr.kopatcher.app.engine.PatchWorkerService
import kr.kopatcher.app.model.*
import kr.kopatcher.app.ui.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

class MainActivity : ComponentActivity() {
    private var games by mutableStateOf(emptyList<GameUiState>())
    private var jobs by mutableStateOf(emptyMap<String, Job>())
    private val feeds: FeedSession by viewModels()
    private val channels = mutableStateMapOf<String, String>()
    private var receipts by mutableStateOf(emptyMap<String, String>())
    private var scan by mutableIntStateOf(0)
    private var busy by mutableStateOf(false)
    private var jobError by mutableStateOf<String?>(null)
    private var gameErrors by mutableStateOf(emptyMap<String, String>())
    private var launchWarning by mutableStateOf<GameUiState?>(null)
    private val canChange get() = !busy && jobError == null &&
        feeds.patcherDownload !is PatcherDownloadState.Running
    private var note by mutableStateOf("")
    private var progress by mutableStateOf("")
    private var legacy by mutableStateOf(false)
    private data class Action(val request: PatchRequest, val install: Job? = null, val rebuild: Boolean = false)
    private var confirmation by mutableStateOf<Action?>(null)
    private var repairGame by mutableStateOf<String?>(null)
    private var auto: String? = null
    private var requestedGame: String? = null
    private var foreground = false
    private var foregroundState by mutableStateOf(false)
    private var hasDiagLog by mutableStateOf(false)
    private var autoOpenedPatcherApk by mutableStateOf<String?>(null)
    private var installerJob: String? = null
    private var completedJob by mutableStateOf<String?>(null)
    private var installAllowed by mutableStateOf(false)
    private var observer: kotlinx.coroutines.Job? = null
    private var verify: kotlinx.coroutines.Job? = null
    private var themePref by mutableStateOf(ThemePreference.SYSTEM)
    private var headerMode by mutableStateOf(HeaderMode.COLLAPSING)
    private var showSettings by mutableStateOf(false)

    private val notifPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        feeds.permissionReturned()
        if (feeds.returnedRequest == null) note = "설치 정보를 다시 확인한 뒤 작업을 선택해 주세요."
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        autoOpenedPatcherApk = state?.getString("autoOpenedPatcherApk")
        installerJob = state?.getString("installerJob")
        themePref = UiPrefs.loadTheme(this)
        headerMode = UiPrefs.loadHeaderMode(this)
        enableEdgeToEdge()

        setContent {
            val isDark = resolveDarkTheme(themePref)
            SideEffect {
                val barStyle = if (isDark) {
                    SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                } else {
                    SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
            }

            KoPatcherTheme(darkTheme = isDark) {
                val ko = LocalKoColors.current
                Surface(Modifier.fillMaxSize(), color = ko.background) {
                    // Confirmation Dialogs
                    launchWarning?.let { g ->
                        AlertDialog(
                            onDismissRequest = { launchWarning = null },
                            title = { Text("설치 출처 확인") },
                            text = { Text("이 기기에서 만든 한글판인지 확인할 수 없습니다. 직접 설치하고 신뢰하는 앱만 실행하세요.", Modifier.verticalScroll(rememberScrollState())) },
                            confirmButton = {
                                TextButton(onClick = {
                                    launchWarning = null
                                    if (games.any { it.modded == g.modded }) {
                                        launchIntent(packageManager.getLaunchIntentForPackage(g.entry.targetPackage))
                                    }
                                }) { Text("실행") }
                            },
                            dismissButton = {
                                TextButton(onClick = { launchWarning = null }) { Text("취소") }
                            },
                        )
                    }
                    confirmation?.let { action ->
                        val request = action.request
                        val warnings = request.warnings
                        AlertDialog(
                            onDismissRequest = { confirmation = null },
                            title = { Text(if (action.rebuild) "한글판 복구" else warnings.first().title) },
                            text = {
                                Text(buildString {
                                    if (action.rebuild) {
                                        append("현재 원본과 검증된 모드 ${request.game.entry.version}로 한글판을 다시 만듭니다. 손상된 모드 캐시는 다시 받습니다. 원본 게임, 설정과 서명 키는 삭제하지 않습니다. 설치 후 게임을 완전히 종료하고 재실행하세요.")
                                    }
                                    for (warning in warnings) {
                                        if (isNotEmpty()) append("\n\n")
                                        append(warning.message)
                                    }
                                }, modifier = Modifier.verticalScroll(rememberScrollState()))
                            },
                            confirmButton = {
                                TextButton(enabled = canChange, onClick = {
                                    confirmation = null
                                    proceed(action)
                                }) { Text(if (action.rebuild) "복구 시작" else "계속") }
                            },
                            dismissButton = {
                                TextButton(onClick = { confirmation = null }) { Text("취소") }
                            },
                        )
                    }
                    repairGame?.let { id ->
                        AlertDialog(
                            onDismissRequest = { repairGame = null },
                            title = { Text("작업 기록 복구") },
                            text = { Text("기록을 다시 읽고 손상된 경우에만 따로 보관합니다. 설치한 게임과 서명 키는 그대로 유지됩니다. 복구 후 게임 카드에서 설치 파일을 다시 만들 수 있습니다.", Modifier.verticalScroll(rememberScrollState())) },
                            confirmButton = {
                                TextButton(enabled = canChange, onClick = {
                                    repairGame = null
                                    repairRecord(id)
                                }) { Text("기록 복구") }
                            },
                            dismissButton = {
                                TextButton(onClick = { repairGame = null }) { Text("취소") }
                            },
                        )
                    }

                    // The permission callback can arrive before resume. Wait for both
                    // the local scan and any pending feed refresh, including on rotation.
                    feeds.returnedRequest?.let { request ->
                        val checking = feeds[key(request.game.entry.id)].checking
                        LaunchedEffect(request, foregroundState, busy, checking) {
                            if (foreground && !busy && !checking && feeds.consumeRequest(request)) {
                                proceed(Action(request))
                            }
                        }
                    }

                    val patcherFeed = feeds[FeedKey.APP]
                    val patcherDue = expired(patcherFeed)
                    val cards = games.map { base ->
                        androidx.compose.runtime.key(base.entry.id) { gameCardState(base) }
                    }
                    val completion = completedJob
                    val mascotState = mascotFor(
                        cards, patcherFeed, patcherDue, feeds.patcherDownload, progress,
                        hasError = jobError != null || note.isNotEmpty() || gameErrors.isNotEmpty(),
                        installAllowed = installAllowed,
                        justInstalled = completion != null && cards.any {
                            it.installed && it.record?.id == completion && it.status == GameStatus.CURRENT
                        },
                    )

                    LaunchedEffect(completion, mascotState.pose) {
                        if (completion != null) {
                            // Let a refresh finish before starting the visible success interval.
                            delay(if (mascotState.pose == MascotPose.DONE) 4500L else 30000L)
                            if (completedJob == completion) completedJob = null
                        }
                    }

                    CollapsingMascotScaffold(
                        mascotState = mascotState,
                        headerMode = headerMode,
                        refreshEnabled = !busy && games.isNotEmpty(),
                        onRefresh = {
                            note = ""
                            refreshInstalled(true, "manual")
                        },
                        onOpenSettings = { showSettings = true },
                    ) {
                        // Patcher self-update card (only shown when update/download/error active)
                        if (!BuildConfig.DEBUG) PatcherUpdateSection(
                            foreground = foregroundState,
                            feed = patcherFeed,
                            due = patcherDue,
                            dl = feeds.patcherDownload,
                            canChange = canChange,
                            busy = busy,
                            installAllowed = installAllowed,
                            onRetryFeed = {
                                note = ""
                                feeds.refresh(this@MainActivity, null, FeedKey.APP, true, "retry")
                            },
                            onUpgrade = { upgrade(it) },
                            onOpenApk = { dl, feed, pub -> openPatcherApk(dl, feed, pub) },
                            onAutoOpenHandled = { dl, feed, pub ->
                                if (canChange && foregroundState && foreground && autoOpenedPatcherApk != dl.apk.path) {
                                    autoOpenedPatcherApk = dl.apk.path
                                    openPatcherApk(dl, feed, pub)
                                }
                            },
                        )

                        // Global error / progress / note banners
                        jobError?.let { err ->
                            NoticeBanner(
                                text = err,
                                isError = true,
                                actionLabel = "설치 상태 다시 확인",
                                actionEnabled = !busy,
                                onAction = { observe(resume = true) },
                            )
                        }

                        if (progress.isNotEmpty()) {
                            ProgressBanner(progress)
                        } else if (note.isNotEmpty()) {
                            NoticeBanner(text = note, isError = true, actionLabel = "닫기", onAction = { note = "" })
                        }

                        // Section header row
                        if (games.isNotEmpty()) {
                            val latestCheck = games.maxOfOrNull { feeds[key(it.entry.id)].checked } ?: 0L
                            val checkedLabel = remember(latestCheck) {
                                if (latestCheck <= 0L) ""
                                else SimpleDateFormat("HH:mm 확인", Locale.KOREA).format(Date(latestCheck))
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 2.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "게임 목록",
                                    modifier = Modifier.weight(1f).semantics { heading() },
                                    color = ko.onSurfaceVariant,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                if (checkedLabel.isNotEmpty()) {
                                    Text(
                                        text = checkedLabel,
                                        color = ko.onSurfaceVariant,
                                        fontSize = 12.sp,
                                    )
                                }
                            }
                        } else if (note.isEmpty() && jobError == null) {
                            Text(
                                text = "설치 정보를 확인하고 있습니다.",
                                color = ko.onSurfaceVariant,
                                fontSize = 13.5.sp,
                                modifier = Modifier.padding(vertical = 8.dp),
                            )
                        }

                        // Game Cards
                        cards.forEachIndexed { index, card ->
                            androidx.compose.runtime.key(card.game.entry.id) { GameCardItem(games[index], card) }
                        }

                        if (legacy) {
                            Text(
                                text = "이전 설치기의 작업 기록을 보관했습니다. 새 설치에는 사용하지 않습니다.",
                                color = ko.onSurfaceVariant,
                                fontSize = 12.sp,
                            )
                        }

                        Spacer(modifier = Modifier.weight(1f, fill = true))

                        CleanFooter(
                            hasDiagLog = hasDiagLog,
                            onShareDiagLog = { shareDiagnosticLog() },
                        )
                    }

                    if (showSettings) {
                        SettingsBottomSheet(
                            themePref = themePref,
                            headerMode = headerMode,
                            patcherFeed = patcherFeed,
                            patcherDue = patcherDue,
                            hasDiagLog = hasDiagLog,
                            refreshEnabled = !busy && games.isNotEmpty(),
                            onPreview = if (BuildConfig.DEBUG) ({
                                showSettings = false
                                launchIntent(Intent().setClassName(this@MainActivity, "kr.kopatcher.app.PreviewActivity"))
                            }) else null,
                            onSelectTheme = { next ->
                                themePref = next
                                UiPrefs.saveTheme(this@MainActivity, next)
                            },
                            onSelectHeaderMode = { next ->
                                headerMode = next
                                UiPrefs.saveHeaderMode(this@MainActivity, next)
                            },
                            onNotificationSettings = {
                                val settings = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                                launchIntent(settings)
                            },
                            onRefreshAll = {
                                note = ""
                                refreshInstalled(true, "manual")
                            },
                            onShareDiagLog = { shareDiagnosticLog() },
                            onDismiss = { showSettings = false },
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun gameCardState(base: GameUiState): GameCardState {
        val g = selected(base)
        val key = key(g.entry.id)
        val feed = feeds[key]
        val card = GameCardState(
            g, key.channel, feed, expired(feed), jobs[g.entry.id],
            gameErrors[g.entry.id], jobsUnavailable = jobError != null,
        )
        val candidate = card.candidate
        var valid by remember(candidate, scan) { mutableStateOf<Boolean?>(null) }
        LaunchedEffect(candidate, scan, busy) {
            if (candidate != null && !busy) {
                valid = withContext(Dispatchers.IO) {
                    val file = candidate.apk(this@MainActivity)
                    file.isFile && file.length() > 0 &&
                        (candidate.apkSize <= 0 || file.length() == candidate.apkSize) &&
                        getSharedPreferences("rejected_apks", 0).getString(candidate.game, null) != candidate.id
                }
            }
        }
        return if (candidate == null) card else card.copy(valid = valid)
    }

    @Composable
    private fun GameCardItem(base: GameUiState, card: GameCardState) {
        val g = card.game
        val e = g.entry
        val key = key(e.id)
        val channel = card.channel
        CleanGameCard(
            card = card,
            receipt = receipts[e.id],
            gameCanChange = canChange && card.gameError == null,
            launchEnabled = !busy && jobError == null && card.gameError == null,
            installAllowed = installAllowed,
            onLaunch = {
                if (g.signature == Signature.MATCH) {
                    launchIntent(packageManager.getLaunchIntentForPackage(e.targetPackage))
                } else {
                    launchWarning = g
                }
            },
            onRetryFeed = {
                note = ""
                feeds.refresh(this@MainActivity, base.entry, key, true, "retry")
            },
            onContinueInstall = { requestAction(Action(PatchRequest(g), install = it)) },
            onStartAction = { requestAction(Action(PatchRequest(g))) },
            onDiscardPending = ::discardPending,
            onRecovery = { requestAction(Action(PatchRequest(g), rebuild = true)) },
            onRepairRecord = if (canChange) ({ repairGame = e.id }) else null,
            onToggleChannel = {
                if (!canChange) return@CleanGameCard
                note = ""
                val next = if (channel == "stable") "beta" else "stable"
                getSharedPreferences("channels", 0).edit().putString(e.id, next).apply()
                channels[e.id] = next
                feeds.refresh(this@MainActivity, base.entry, FeedKey(e.id, next), true, "channel")
            },
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("autoOpenedPatcherApk", autoOpenedPatcherApk)
        outState.putString("installerJob", installerJob)
        super.onSaveInstanceState(outState)
    }

    private fun shareDiagnosticLog() {
        lifecycleScope.launch {
            try {
                val exportFile = withContext(Dispatchers.IO) {
                    DiagnosticLog.writeExportFile(this@MainActivity, games)
                }
                if (!foreground) return@launch
                if (exportFile == null) {
                    note = "공유할 진단 로그가 없습니다."
                    return@launch
                }
                val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", exportFile)
                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .putExtra(Intent.EXTRA_SUBJECT, "KoPatcher 진단 로그")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                launchIntent(Intent.createChooser(send, "진단 로그 공유"))
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                note = "진단 로그를 공유할 수 없습니다."
            }
        }
    }

    private fun key(id: String) = FeedKey(id, channels[id] ?: ReleaseChannel.channel(this, id))

    private fun refreshInstalled(force: Boolean, reason: String) {
        if (!BuildConfig.DEBUG) feeds.refresh(this, null, FeedKey.APP, force, reason)
        games.filter { it.source != null || it.modded != null }.forEach {
            feeds.refresh(this, it.entry, key(it.entry.id), force, reason)
        }
    }

    // One local invalidation at expiry. Leaving the screen open never polls the network.
    @Composable
    private fun expired(state: FeedState): Boolean {
        val end = state.app?.until ?: state.entry?.release?.expires ?: return false
        var due by remember(end, scan) { mutableStateOf(state.expired) }
        LaunchedEffect(end, scan) {
            while (!state.expired) delay((end * 1000 - System.currentTimeMillis()).coerceAtLeast(1L))
            due = true
        }
        return due || state.expired
    }

    private fun selected(base: GameUiState): GameUiState {
        val feed = feeds[key(base.entry.id)]
        return base.copy(entry = feed.entry ?: base.entry.copy(unavailable = "배포 정보 확인이 필요합니다."))
    }

    private fun upgrade(next: PatcherRelease) {
        if (!canChange || !foreground) return
        if (!canInstall()) {
            launchIntent(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        note = ""
        autoOpenedPatcherApk = null
        feeds.startPatcherDownload(this, next)
    }

    private fun openPatcherApk(dl: PatcherDownloadState.Ready, feed: FeedState, published: PatcherRelease?) {
        if (dl.apk.isFile && dl.apk.length() == dl.target.size && !feed.checking && feed.confirmed &&
            published == dl.target && dl.target.newer && PatcherUpdate.cached(this).app == dl.target
        ) {
            openInstaller(dl.apk)
        } else {
            feeds.clearPatcherDownload()
            note = "패치기 설치 파일이 변경되었거나 만료되었습니다. 업데이트를 다시 확인해 주세요."
        }
    }

    private fun openInstaller(file: File) {
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        launchIntent(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
    }

    private fun launchIntent(intent: Intent?) {
        runCatching { startActivity(checkNotNull(intent)) }
            .onFailure { note = "열 수 없습니다. 앱과 권한을 확인해 주세요." }
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        foregroundState = true
        installAllowed = canInstall()
        observe(resume = true)
    }

    override fun onPause() {
        foreground = false
        foregroundState = false
        auto = null
        requestedGame = null
        observer?.cancel()
        progress = ""
        val old = verify
        verify = null
        old?.cancel()
        super.onPause()
    }

    // A cancelled IO call may finish after returning from settings or starting a new job.
    private fun verifyInForeground(message: String, block: suspend CoroutineScope.() -> Unit) {
        busy = true
        note = ""
        progress = message
        val task = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            try {
                block()
            } finally {
                if (verify === coroutineContext[kotlinx.coroutines.Job]) {
                    verify = null
                    progress = ""
                    busy = false
                }
            }
        }
        verify = task
        task.start()
    }

    private fun inspect(id: String): GameUiState {
        val base = GameCatalogLoader.loadBundled(this).single { it.id == id }
        val entry = ReleaseChannel.resolve(this, base, ReleaseChannel.channel(this, id))
        return GameCatalogLoader.inspectInstalled(this, listOf(entry)).single()
    }

    private fun discardPending(job: Job) {
        if (!canChange || !foreground || jobs[job.game] != job) return
        verifyInForeground("대기 중인 설치 파일을 정리하고 있습니다.") {
            try {
                withContext(Dispatchers.IO) {
                    val current = inspect(job.game)
                    Job.discardPending(this@MainActivity, job, current)
                    PatchNotifications.dismissResult(this@MainActivity, job)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                note = "설치 대기를 취소하지 못했습니다. 작업 상태를 다시 확인해 주세요."
            }
            verify = null
            progress = ""
            observe()
        }
    }

    private fun repairRecord(id: String) {
        if (!canChange || !foreground || id !in gameErrors) return
        verifyInForeground("작업 기록을 확인하고 있습니다.") {
            try {
                withContext(Dispatchers.IO) { Job.repairRecord(this@MainActivity, id) }
                verify = null
                progress = ""
                observe(resume = true)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                note = "작업 기록을 복구하지 못했습니다. 진행 중인 작업과 저장 공간을 확인한 뒤 다시 시도하세요."
            }
        }
    }

    private fun requestAction(action: Action) {
        if (action.rebuild || action.request.warnings.isNotEmpty()) confirmation = action
        else proceed(action)
    }

    private fun proceed(action: Action) {
        val request = action.request
        val g = request.game
        val key = key(g.entry.id)
        val current = games.find { it.entry.id == g.entry.id }?.let(::selected)
        if (!canChange || !foreground || gameErrors[g.entry.id] != null || feeds[key].checking ||
            !request.matches(current, key.channel) || (action.install != null && jobs[g.entry.id] != action.install)) {
            note = "설치 정보가 변경됐습니다. 확인 후 다시 선택하세요."
            return
        }
        if (action.install != null) {
            install(action.install)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !getSharedPreferences("ui_prefs", 0).getBoolean("notif_prompted", false)
        ) {
            getSharedPreferences("ui_prefs", 0).edit().putBoolean("notif_prompted", true).apply()
            feeds.awaitingPermission = request
            notifPermLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        startPatchNow(g)
    }

    private fun startPatchNow(g: GameUiState) {
        val id = UUID.randomUUID().toString()
        busy = true
        note = ""
        auto = id
        requestedGame = g.entry.id
        try {
            startForegroundService(
                Intent(this, PatchWorkerService::class.java)
                    .putExtra("game", g.entry.id).putExtra("dll", g.entry.dllSha)
                    .putExtra("appName", g.entry.targetAppName)
                    .putExtra("plan", g.entry.identity).putExtra("channel", ReleaseChannel.channel(this, g.entry.id))
                    .putExtra("targetUpdated", g.modded?.updated ?: -1L).putExtra("updated", g.source!!.updated)
                    .putExtra("id", id)
            )
            observe()
        } catch (t: Exception) {
            busy = false
            auto = null
            note = "작업을 시작할 수 없습니다. ${t.message}"
        }
    }

    private fun observe(resume: Boolean = false) {
        observer?.cancel()
        observer = lifecycleScope.launch {
            try {
                busy = true
                val c = this@MainActivity
                val entries = withContext(Dispatchers.IO) { GameCatalogLoader.loadBundled(c) }
                val issued = auto
                val requested = requestedGame
                var wait = 0
                var scanned = false
                while (isActive && foreground) {
                    val (snapshot, logAvailable) = withContext(Dispatchers.IO) {
                        Job.snapshot(c, entries) to File(filesDir, "last_patch.log").isFile
                    }
                    hasDiagLog = logAvailable
                    val (records, alive, error) = snapshot
                    jobError = error
                    gameErrors = snapshot.gameErrors
                    if (error == null && !scanned && issued != null && records[requested]?.id != issued && !alive && wait++ < 40) {
                        delay(350)
                        continue
                    }
                    if (!scanned || !alive) {
                        val (local, history) = withContext(Dispatchers.IO) {
                            val list = GameCatalogLoader.inspectInstalled(c, entries)
                                .sortedByDescending { (if (it.source != null) 4 else 0) + (if (it.modded != null) 2 else 0) }
                            list to list.mapNotNull { g -> RuntimeReceipt.describe(c, g)?.let { g.entry.id to it } }.toMap()
                        }
                        // A READY file or a cancelled installer is not evidence of installation.
                        if (resume && !scanned) {
                            val expected = installerJob
                            installerJob = null
                            completedJob = expected?.takeIf { id ->
                                local.any { game ->
                                    val record = records[game.entry.id]
                                    record?.id == id && record.installedBy(game)
                                }
                            }
                        }
                        games = local
                        receipts = history
                        if (!alive) withContext(Dispatchers.IO) {
                            for (game in local) {
                                val record = records[game.entry.id] ?: continue
                                if (record.installedBy(game)) PatchNotifications.dismissResult(c, record)
                            }
                            Job.reclaimStorage(c, entries, local)
                        }
                        entries.forEach { channels[it.id] = ReleaseChannel.channel(c, it.id) }
                        scan++
                        Log.i("KoRefresh", "local packages, jobs and receipts read")
                        if (resume && !scanned) refreshInstalled(false, "resume")
                        scanned = true
                    }
                    jobs = records
                    if (alive) {
                        delay(550)
                        continue
                    }
                    if (error == null && snapshot != withContext(Dispatchers.IO) { Job.snapshot(c, entries) }) continue
                    legacy = records.isEmpty() && (File(filesDir, "gen2-job.json").exists() || File(filesDir, "patch_status.json").exists())
                    auto = null
                    requestedGame = null
                    busy = false
                    val terminal = records[requested]
                    if (error != null) break
                    if (issued != null && terminal?.id != issued) {
                        note = "새 설치 파일을 만들지 못했습니다. 게임 카드에서 작업 상태를 확인하세요."
                    }
                    if (issued != null && terminal?.id == issued && eligibleNow(terminal) && canInstall()) {
                        // If the feed expired during assembly, leave the APK ready for explicit continuation.
                        val release = feeds[key(terminal.game)].entry?.release
                        if (release != null && !terminal.expiredDuringBuild(release)) {
                            install(terminal, justCompleted = true)
                        }
                    }
                    break
                }
            } catch (t: Exception) {
                if (t is CancellationException) throw t
                auto = null
                requestedGame = null
                busy = false
                jobError = "설치 상태를 확인하지 못했습니다. 다시 시도하세요."
            }
        }
    }

    private fun eligibleNow(job: Job): Boolean {
        val key = key(job.game)
        return job.channel == key.channel && !feeds[key].checking && gameErrors[job.game] == null &&
            job.eligible(games.find { it.entry.id == job.game }?.let(::selected))
    }

    private fun canInstall() = packageManager.canRequestPackageInstalls()

    private fun install(job: Job, justCompleted: Boolean = false) {
        if (!canChange || !foreground || !eligibleNow(job)) return
        if (!canInstall()) {
            launchIntent(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        verifyInForeground("설치 파일을 확인하고 있습니다.") {
            try {
                val file = job.apk(this@MainActivity)
                val selectedGame = selected(games.single { it.entry.id == job.game })
                withContext(Dispatchers.IO) {
                    val fastMatch = justCompleted && file.isFile && job.apkSize > 0L &&
                        file.length() == job.apkSize && file.lastModified() == job.apkMtime
                    if (!fastMatch) {
                        if (file.inputStream().digest256() != job.apkSha) {
                            // A read error must remain retryable. Only reject a completed
                            // digest mismatch, scoped to this particular output.
                            getSharedPreferences("rejected_apks", 0).edit().putString(job.game, job.id).apply()
                            PatchNotifications.dismissResult(this@MainActivity, job)
                            error("APK mismatch")
                        }
                        BuildStamp.verify(this@MainActivity, file, selectedGame, job.id)
                    }
                    // After the expensive file checks, re-read only this game's live state.
                    val current = inspect(job.game)
                    check(
                        Job.read(this@MainActivity, job.game) == job &&
                            job.channel == ReleaseChannel.channel(this@MainActivity, job.game) &&
                            !Job.alive(this@MainActivity) && job.eligible(current)
                    )
                }
                if (foreground && verify === coroutineContext[kotlinx.coroutines.Job]) {
                    check(eligibleNow(job))
                    note = ""
                    installerJob = job.id
                    openInstaller(file)
                }
            } catch (t: Exception) {
                if (t is CancellationException) throw t
                ensureActive()
                note = "설치 파일이나 게임 구성을 확인할 수 없습니다. 다시 시도하거나 설치 파일을 다시 만들어 주세요."
                scan++
            }
        }
    }
}
