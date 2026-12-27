import kr.kopatcher.app.engine.NoticeKind;
import kr.kopatcher.app.engine.PatchNotice;
import kr.kopatcher.app.engine.PatchStep;
import kr.kopatcher.app.engine.PatchNoticeKt;

// Plain JVM checks, like HomeStateChecks. No Android notification permission required.
class PatchNoticeChecks {
    private static int passed;
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Check " + (passed + 1));
        passed++;
    }

    public static void main(String[] args) {
        check(!PatchNoticeKt.resultTag("a","1").equals(PatchNoticeKt.resultTag("b","1")));
        check(!PatchNoticeKt.resultTag("a","1").equals(PatchNoticeKt.resultTag("a","2")));
        String[] stages = {"ExtractIl2Cpp", "DownloadUnityLibs", "Cpp2IL",
                           "Il2CppInterop", "ExtractMod", "PatchApk"};
        for (int i = 0; i < stages.length; i++) {
            PatchStep stage = PatchStep.Companion.fromEngine(stages[i]);
            PatchNotice notice = PatchNotice.Companion.progress("리리안제", stage);
            check(notice.getStep() == i + 1 && notice.getText().startsWith((i + 1) + "/7 · "));
            check(notice.getOngoing() && notice.getKind() == (i == 1 ? NoticeKind.DOWNLOAD : NoticeKind.WORK));
        }
        check(PatchStep.Companion.fromEngine("unknown") == null);
        check(PatchNotice.Companion.progress("", PatchStep.START).getStep() == 0);
        check(PatchNotice.Companion.progress("게임", PatchStep.DOWNLOAD).getStep() == 0);
        PatchNotice signing = PatchNotice.Companion.progress("게임", PatchStep.SIGN);
        check(signing.getStep() == 7 && signing.getOngoing() && signing.getKind() == NoticeKind.WORK);
        PatchNotice ready = PatchNotice.Companion.ready("게임");
        check(!ready.getOngoing() && ready.getKind() == NoticeKind.READY && ready.getTitle().contains("준비 완료"));
        PatchNotice error = PatchNotice.Companion.failed("게임", "오류 안내");
        check(!error.getOngoing() && error.getKind() == NoticeKind.ERROR && error.getText().equals("오류 안내"));
        PatchNotice storage = PatchNotice.Companion.failed("게임", "저장 공간 부족 · 여유 공간을 확보하세요.");
        check(storage.getCompactText().equals("저장 공간 부족") && storage.getText().endsWith("확보하세요."));
        PatchNotice analysis = PatchNotice.Companion.progress("게임", PatchStep.ANALYZE);
        check(analysis.getCompactText().equals("3/7 · 게임 구조 분석 중") && analysis.getText().contains("몇 분"));
        System.out.println("PatchNoticeChecks PASS " + passed);
    }
}
