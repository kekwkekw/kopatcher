package kr.kopatcher.app.engine

/** Steps are engine milestones, not a download percentage. */
internal enum class PatchStep(val number: Int, val label: String) {
    START(0, "설치 파일 준비 중"),
    DOWNLOAD(0, "모드 다운로드 및 검증 중"),
    EXTRACT(1, "원본 게임 바이너리 추출 중"),
    UNITY(2, "Unity 라이브러리 확인/다운로드 중"),
    ANALYZE(3, "게임 구조 분석 중 · 기기에 따라 몇 분 걸릴 수 있습니다."),
    INTEROP(4, "모드 인터페이스 생성 중 · 기기에 따라 몇 분 걸릴 수 있습니다."),
    MOD(5, "한국어 패치 준비 중"),
    PATCH(6, "APK 패치 주입 중"),
    SIGN(7, "서명과 설치 파일 확인 중");

    val message get() = if (number == 0) label else "$number/$TOTAL · $label"

    companion object {
        const val TOTAL = 7
        fun fromEngine(stage: String): PatchStep? = when (stage) {
            "ExtractIl2Cpp" -> EXTRACT
            "DownloadUnityLibs" -> UNITY
            "Cpp2IL" -> ANALYZE
            "Il2CppInterop" -> INTEROP
            "ExtractMod" -> MOD
            "PatchApk" -> PATCH
            else -> null
        }
    }
}

internal enum class NoticeKind { WORK, DOWNLOAD, READY, ERROR }

internal fun resultTag(game: String, job: String) = "patch:$game:$job"

internal data class PatchNotice(
    val title: String,
    val text: String,
    val kind: NoticeKind,
    val step: Int = 0,
) {
    val ongoing get() = kind == NoticeKind.WORK || kind == NoticeKind.DOWNLOAD

    // Keep the reason visible when the panel allows just one body line.
    val compactText: String get() = when (kind) {
        NoticeKind.ERROR -> text.substringBefore(" · ")
        NoticeKind.WORK -> text.substringBefore(" · 기기에 따라")
        else -> text
    }

    companion object {
        fun progress(game: String, step: PatchStep) = PatchNotice(
            if (game.isBlank()) "한글판 만드는 중" else "$game 한글판 만드는 중",
            if (step == PatchStep.UNITY) "2/7 · Unity 라이브러리 준비 중" else step.message,
            if (step == PatchStep.DOWNLOAD || step == PatchStep.UNITY) NoticeKind.DOWNLOAD else NoticeKind.WORK,
            step.number,
        )

        fun ready(game: String) = PatchNotice("$game 한글판 준비 완료", "탭해서 설치를 계속하세요.", NoticeKind.READY)
        fun failed(game: String, reason: String) = PatchNotice("$game 한글판 만들기 실패", reason, NoticeKind.ERROR)
    }
}
