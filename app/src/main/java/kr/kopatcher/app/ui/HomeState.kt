package kr.kopatcher.app.ui

import kr.kopatcher.app.engine.Job
import kr.kopatcher.app.model.FeedState
import kr.kopatcher.app.model.GameUiState
import kr.kopatcher.app.model.PatcherDownloadState
import kr.kopatcher.app.model.forOffer

// Independent of the line of dialogue, so new artwork can be mapped to each pose.
enum class MascotPose { IDLE, UPDATE, DOWNLOAD, WORK, INSTALL, DONE, ERROR }

enum class GameStatus(val label: String, val style: BadgeStyle) {
    RUNNING("작업 중", BadgeStyle.ACCENT),
    ERROR("오류", BadgeStyle.ERROR),
    MISSING("미설치", BadgeStyle.MUTED),
    BLOCKED("확인 필요", BadgeStyle.ERROR),
    CHECKING("확인 중", BadgeStyle.MUTED),
    INSTALL("설치 대기", BadgeStyle.ACCENT),
    CURRENT("최신", BadgeStyle.SUCCESS),
    UPDATE("업데이트 있음", BadgeStyle.ACCENT),
    CREATE("설치 가능", BadgeStyle.ACCENT),
}

// A cached release can still be usable with a warning. Keep action eligibility
// independent from a "current" badge, which requires a fresh confirmation.
data class GameCardState(
    val game: GameUiState,
    val channel: String,
    val feed: FeedState,
    val due: Boolean,
    val record: Job?,
    val gameError: String? = null,
    val jobsUnavailable: Boolean = false,
    val valid: Boolean? = null,
) {
    private val entry = game.entry
    val active = game.source != null || game.modded != null
    val ready = !jobsUnavailable && gameError == null && game.blocked == null && entry.release?.channel == channel
    val candidate = record?.takeIf { ready && it.channel == channel && it.eligible(game) }
    val discardable = record?.takeIf { !jobsUnavailable && gameError == null && it.canDiscard(game) }
    val canContinue = candidate != null && valid == true
    val installed = record != null && game.installed?.job == record.id
    val running = record?.state == "RUNNING"
    val canRebuild = ready && !feed.checking && !running && (candidate == null || valid != null)
    val showRecovery = canRebuild && (game.current || canContinue)
    val showBuild = canRebuild && !canContinue && !game.current
    val jobFailed = record?.state == "ERROR" && record.channel == channel && record.plan == entry.identity
    val feedWarning = active && !feed.checking && (feed.error.isNotBlank() || due)
    val status = when {
        running -> GameStatus.RUNNING
        gameError != null || jobFailed -> GameStatus.ERROR
        !active -> GameStatus.MISSING
        jobsUnavailable || feedWarning -> GameStatus.BLOCKED
        feed.checking -> GameStatus.CHECKING
        !ready || !feed.confirmed -> GameStatus.BLOCKED
        candidate != null && valid == null -> GameStatus.CHECKING
        candidate != null && (valid == false || candidate.message != "설치 준비 완료") -> GameStatus.BLOCKED
        canContinue -> GameStatus.INSTALL
        game.current -> GameStatus.CURRENT
        game.modded == null -> GameStatus.CREATE
        else -> GameStatus.UPDATE
    }
}

fun mascotFor(
    cards: List<GameCardState>,
    app: FeedState = FeedState(),
    appExpired: Boolean = false,
    download: PatcherDownloadState = PatcherDownloadState.Idle,
    progress: String = "",
    hasError: Boolean = false,
    installAllowed: Boolean = true,
    justInstalled: Boolean = false,
): MascotBannerState {
    fun banner(pose: MascotPose, speech: String, detail: String, badge: String? = null,
               tone: MascotBadgeTone = MascotBadgeTone.ACCENT) =
        MascotBannerState(speech, detail, badge, tone, pose)

    if (download is PatcherDownloadState.Running) {
        return banner(MascotPose.DOWNLOAD, "받고 있어…", "패치기 ${download.target.version} 다운로드 중", "다운로드 중")
    }
    cards.firstOrNull { it.running }?.record?.let { job ->
        return if (job.stage == "Download" || job.stage == "DownloadUnityLibs")
            banner(MascotPose.DOWNLOAD, "받고 있어…", job.message, "다운로드 중")
        else banner(MascotPose.WORK, "조금만 기다려 줘…", job.message.ifBlank { "한글판을 만들고 있어" }, "작업 중")
    }
    if (progress.isNotBlank()) return banner(MascotPose.WORK, "잠깐만 확인할게…", progress, "확인 중")
    val attention = cards.any { it.status == GameStatus.ERROR || it.status == GameStatus.BLOCKED }
    if (hasError || attention || download.forOffer(app, appExpired) is PatcherDownloadState.Failed ||
        (!app.checking && (app.error.isNotBlank() || appExpired))) {
        return banner(MascotPose.ERROR, "어라…?", "확인이 필요한 항목이 있어", "확인 필요", MascotBadgeTone.ERROR)
    }
    val offer = app.app?.takeIf { it.newer && app.confirmed && !appExpired }
    val appReady = download is PatcherDownloadState.Ready && download.target == offer
    if (appReady || cards.any { it.status == GameStatus.INSTALL }) {
        return if (!installAllowed)
            banner(MascotPose.ERROR, "권한을 확인해 줘.", "앱 설치 권한이 필요해", "권한 필요", MascotBadgeTone.ERROR)
        else banner(MascotPose.INSTALL, "설치만 남았어.", "설치 파일을 준비했어", "설치 대기")
    }
    if (justInstalled) return banner(MascotPose.DONE, "다 됐어!", "한글판 설치를 확인했어", "설치 완료", MascotBadgeTone.SUCCESS)
    if (offer != null) return banner(MascotPose.UPDATE, "새 버전이 왔어", "패치기 업데이트가 준비됐어", "패치기 업데이트")
    val updates = cards.count { it.status == GameStatus.UPDATE }
    val creates = cards.count { it.status == GameStatus.CREATE }
    if (updates > 0) return banner(MascotPose.UPDATE, "새 패치가 왔어.", "업데이트할 게임이 ${updates}개 있어", "업데이트 ${updates}개")
    if (creates > 0) return banner(MascotPose.UPDATE, "한글판 만들까?", "한글판을 만들 수 있어", "설치 가능 ${creates}개")
    if (cards.isEmpty() || app.checking || cards.any { it.status == GameStatus.CHECKING })
        return banner(MascotPose.IDLE, "확인하고 있어…", "설치와 배포 정보를 확인하고 있어", "확인 중")
    if (cards.any { it.status == GameStatus.CURRENT })
        return banner(MascotPose.IDLE, "할 일이 없네…", "설치된 게임이 모두 최신이야", "모두 최신", MascotBadgeTone.SUCCESS)
    return banner(MascotPose.IDLE, "…왔어?", "원본 게임을 설치하면 도와줄게")
}
