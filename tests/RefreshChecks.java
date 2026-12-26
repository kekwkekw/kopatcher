import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import kotlin.Unit;
import kotlinx.coroutines.Deferred;
import kr.kopatcher.app.engine.DiagnosticLog;
import kr.kopatcher.app.model.*;
import static kr.kopatcher.app.model.RefreshPolicy.Decision.*;

// JDK 17 source mode. Use compiled app classes, kotlin-stdlib and kotlinx-coroutines-core-jvm.
// FeedSession's Android lifecycle and actual HTTP requests are exercised separately on device.
class RefreshChecks {
    static final FeedKey APP = FeedKey.Companion.getAPP();
    static final FeedKey GAME = new FeedKey("lilyange-r18", "stable");
    static final FeedKey BETA = new FeedKey(GAME.getId(), "beta");
    static final FeedKey OTHER = new FeedKey("other", "stable");
    static final long NOW = System.currentTimeMillis(), END = NOW / 1000 + 3600;
    static int count;

    static void check(boolean ok, String description) {
        if (!ok) throw new AssertionError(description);
        count++;
    }

    static void metadataUrls() {
        String base = "https://raw.githubusercontent.com/kekwkekw/kopatcher/main/channels/patcher/stable.json";
        long start = 120_000L;
        check(base.equals(ReleaseChannel.INSTANCE.metadataUrl$app_release(base, false, start)), "cacheable URL");
        String forced = ReleaseChannel.INSTANCE.metadataUrl$app_release(base, true, start);
        check((base + "?v=2").equals(forced), "forced minute bucket");
        check(forced.equals(ReleaseChannel.INSTANCE.metadataUrl$app_release(base, true, start + 59_999L)),
                "same minute bucket");
        check((base + "?v=3").equals(ReleaseChannel.INSTANCE.metadataUrl$app_release(base, true, start + 60_000L)),
                "next minute bucket");
    }

    static void diagnostics() {
        check("<app-data>/files/foo".equals(DiagnosticLog.INSTANCE.sanitize("/data/user/0/kr.kopatcher.app/files/foo")),
                "private data path masked");
        check("<storage>/Download/a".equals(DiagnosticLog.INSTANCE.sanitize("/storage/emulated/0/Download/a")),
                "emulated storage path masked");
        check("<redacted-email>".equals(DiagnosticLog.INSTANCE.sanitize("user@example.com")), "email masked");
        check("Authorization: <redacted>".equals(DiagnosticLog.INSTANCE.sanitize("Authorization: Bearer secret")),
                "authorization masked");
    }

    static void policy() {
        var session = new RefreshPolicy();
        for (var key : new FeedKey[]{APP, GAME}) {
            check(session.begin(key, 0, false, false) == START, "first entry " + key);
            check(session.begin(key, 1, false, false) == JOIN, "rotation in flight");
            check(session.begin(key, 2, true, false) == JOIN, "manual in flight");
            session.finish(key, 1000, true);
            check(new RefreshPolicy().begin(key, 11000, false, false) == START, "new session at +10s");
            check(session.begin(key, 11000, false, false) == RECENT, "retained session at +10s");
            check(session.begin(key, 60000, false, false) == RECENT, "59s from completion");
            check(session.begin(key, 60999, false, false) == RECENT, "59999ms");
            check(session.begin(key, 61000, false, false) == START, "60000ms");
            session.finish(key, 62000, true);
            check(session.begin(key, 62001, true, false) == START, "manual bypasses recent success");
            session.finish(key, 62002, true);
            check(session.begin(key, 62003, false, true) == START, "expired list overrides recent success");
            session.finish(key, 62004, true);
        }
        check(session.begin(BETA, 62005, false, false) == START, "separate beta clock");
        check(session.begin(GAME, 62006, true, false) == START, "switch back to recent stable");
        session.finish(GAME, 62007, true);
        session.finish(BETA, 62008, false);
        check(session.begin(GAME, 62009, false, false) == RECENT, "late beta failure isolated");
        check(session.begin(BETA, 62009, false, false) == BACKOFF, "rotation after failure");
        check(session.begin(BETA, 62010, true, false) == START, "manual retry ignores backoff");
        session.finish(BETA, 63000, false);
        check(session.begin(BETA, 72999, false, false) == BACKOFF, "9999ms after failure");
        check(session.begin(BETA, 73000, false, false) == START, "failure never records success");
        check(session.begin(APP, 122004, false, false) == START, "other feed still refreshes");
    }

    static FeedState mod(FeedKey key, long expires) {
        var r = new Release(1, "0.7.1", 100, "zip", Map.of("mod.dll", "dll"), expires,
                Set.of(204L), "unity", 24, true, "", key.getChannel());
        var game = new GameEntry(key.getId(), "game", "", "", "src", "target", "title",
                "loader", "", true, "", "mod.dll", "dll", "zip", "loader",
                Map.of(), "mod", r.getFiles().keySet(), "original", r, null);
        return new FeedState(game, null, NOW, false, "");
    }

    static FeedState app(long expires) {
        return new FeedState(null, new PatcherRelease(1, 27, "2.1.2", "apk", 100, expires,
                true, ""), NOW, false, "");
    }

    static void display() {
        var live = app(END);
        var requested = live.getApp();
        var paused = new PatcherRelease(2, 27, "2.1.2", "apk", 100, END, false, "");
        check(live.patcherChangeNotice(requested) == null, "real APK failures keep their cause");
        check(new FeedState(null,paused,NOW,false,"").patcherChangeNotice(requested).contains("일시 중지"),
                "withdrawal is not a corrupt APK");
        check(new FeedState(null,paused,NOW,false,"offline").patcherChangeNotice(requested).contains("목록"),
                "failed refresh cannot confirm withdrawal from cache");
        check(app(NOW / 1000).patcherChangeNotice(requested).contains("만료"), "expired while confirming");
        check(app(END+1).patcherChangeNotice(requested).contains("변경"), "replacement needs a new choice");
        for (var state : new FeedState[]{app(END), mod(GAME, END)}) {
            check(state.getConfirmed() && !state.getExpired(), "successful live list");
            var pending = state.copy(state.getEntry(), state.getApp(), NOW, true, "");
            check(!pending.getConfirmed(), "checking cannot claim current");
            var failed = state.copy(state.getEntry(), state.getApp(), NOW, false, "offline");
            check(!failed.getConfirmed() && failed.getChecked() == NOW, "failure with old timestamp");
            check(!state.copy(state.getEntry(), state.getApp(), 0, false, "").getConfirmed(),
                    "unknown check time");
        }
        for (var expired : new FeedState[]{app(NOW / 1000), mod(GAME, NOW / 1000)}) {
            check(expired.getExpired() && !expired.getConfirmed(), "expired list");
        }
    }

    static FeedState await(Deferred<FeedState> request) throws InterruptedException {
        var done = new CountDownLatch(1);
        request.invokeOnCompletion(failure -> { done.countDown(); return Unit.INSTANCE; });
        if (!done.await(5, TimeUnit.SECONDS)) throw new AssertionError("independent request stalled");
        return request.getCompleted();
    }

    static void transfers() throws InterruptedException {
        var requests = FeedRequests.INSTANCE;
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var stable = mod(GAME, END);
        var beta = mod(BETA, END);
        var stalled = requests.get(GAME, () -> {
            entered.countDown();
            try {
                if (!resume.await(20, TimeUnit.SECONDS)) throw new AssertionError("blocked loader timeout");
            } catch (InterruptedException e) { throw new AssertionError(e); }
            return stable;
        });
        try {
            check(entered.await(5, TimeUnit.SECONDS), "stable started");
            var sameKey = new FeedKey(GAME.getId(), GAME.getChannel());
            var joined = requests.get(sameKey, () -> { throw new AssertionError("duplicate load"); });
            check(joined == stalled, "same feed shared across activities");
            var switched = requests.get(BETA, () -> beta);
            check(await(switched) == beta, "channel switch finishes before old response");
            check(await(requests.get(APP, () -> app(END))).getConfirmed(), "self check independent");
            var failure = requests.get(OTHER, () -> new FeedState(null, null, 0, false, "offline"));
            check("offline".equals(await(failure).getError()), "one feed failed");
            var retry = requests.get(OTHER, () -> mod(OTHER, END));
            check(retry != failure && await(retry).getConfirmed(), "retry independent of pending feed");
            check(!stalled.isCompleted(), "stable still outstanding");
            resume.countDown();
            check(await(joined) == stable && await(switched) == beta, "late result isolated by channel");
            var next = requests.get(GAME, () -> mod(GAME, END));
            check(next != stalled && await(next) != stable, "completed requests never reused");
        } finally { resume.countDown(); }
    }

    public static void main(String[] args) throws InterruptedException {
        metadataUrls();
        diagnostics();
        policy();
        display();
        transfers();
        System.out.println(count + " refresh checks passed");
    }
}
