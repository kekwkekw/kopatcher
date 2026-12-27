import java.util.*;
import kr.kopatcher.app.engine.Job;
import kr.kopatcher.app.BuildConfig;
import kr.kopatcher.app.model.*;
import kr.kopatcher.app.ui.*;

/** Run against the app's Kotlin classes, BuildConfig, android.jar and kotlin-stdlib. */
public final class HomeStateChecks {
    static final Release release = new Release(1, "1.0.13", 1, "", Map.of(), Long.MAX_VALUE,
            Set.of(1L), "2021.3.43f1", 1, true, "", "stable");
    static final GameEntry entry = new GameEntry("a", "Game", "", "", "source", "mod", "Game",
            "", "", false, "", "", "dll", "mod", "loader", Map.of(), "", Set.of(), "cert", release);
    static final InstalledPkgInfo pkg = new InstalledPkgInfo("game", "1.0", 1, "", false, 1,
            Set.of("cert"), "Game", "2021.3.43f1");
    static final BuildStamp stamp = new BuildStamp("dll", "1.0.13", "old", "mod", "loader", 1L);
    static final GameUiState game = new GameUiState(entry, pkg, pkg, "cert", stamp);
    static final FeedState good = new FeedState(entry, null, 1, false, "");
    static int checks;

    static Job job(String state, String stage, String channel, String message) {
        return new Job("new", "a", state, stage, message, 1, 1, "dll", "", "Game",
                entry.getIdentity(), channel, 1);
    }
    static GameCardState card(GameUiState source, FeedState feed, Job job, Boolean valid) {
        return new GameCardState(source, "stable", feed, feed.getExpired(), job, null, false, valid);
    }
    static MascotBannerState banner(boolean allowed, GameCardState... cards) {
        return HomeStateKt.mascotFor(List.of(cards), new FeedState(), false,
                PatcherDownloadState.Idle.INSTANCE, "", false, allowed, false);
    }
    static void expect(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        checks++;
    }
    public static void main(String[] args) {
        GameCardState current = card(game, good, null, null);
        expect(current.getStatus() == GameStatus.CURRENT, "current");
        GameCardState check = card(game, new FeedState(entry, null, 1, true, ""), null, null);
        expect(check.getStatus() == GameStatus.CHECKING, "in-flight cached entry");
        expect(!"모두 최신".equals(banner(true, current, check).getBadge()), "one checking");
        GameCardState failed = card(game, new FeedState(entry, null, 1, false, "offline"), null, null);
        expect(failed.getStatus() == GameStatus.BLOCKED, "cache after failure");
        expect(banner(true, failed, current).getPose() == MascotPose.ERROR, "mixed error");
        expect(new GameCardState(game, "stable", good, true, null, null, false, null).getStatus()
                == GameStatus.BLOCKED, "expired while on screen");
        expect(card(game, good, job("ERROR","Failed","beta","oops"), null).getStatus()
                == GameStatus.CURRENT, "other channel error ignored");
        expect(card(game, good, job("ERROR","Failed","stable","oops"), null).getStatus()
                == GameStatus.ERROR, "same channel error");
        GameCardState create = card(new GameUiState(entry, pkg, null, null, null), good, null, null);
        expect(create.getStatus() == GameStatus.CREATE, "original only");
        expect("설치 가능 1개".equals(banner(true, create, current).getBadge()), "not an update");
        expect(card(new GameUiState(entry, pkg, pkg, null, stamp), good, null, null).getStatus()
                == GameStatus.BLOCKED, "unknown signing key");
        Job ready = job("READY", "Ready", "stable", "설치 준비 완료");
        GameCardState install = card(game, good, ready, true);
        var missing = card(new GameUiState(entry,null,null,null,null), new FeedState(), ready, null);
        expect(!missing.getActive() && missing.getDiscardable() == ready && missing.getCandidate() == null,
            "removed source and game allow cleanup only");
        var updatedSource = new InstalledPkgInfo("game","1.1",2,"",false,2,Set.of("cert"),"Game","2021.3.43f1");
        var stale = card(new GameUiState(entry,updatedSource,pkg,"cert",stamp),good,ready,true);
        expect(stale.getDiscardable() == ready && !stale.getCanContinue(), "source changed after cancel");
        expect(card(game,good,job("READY","Ready","beta",""),true).getDiscardable()!=null,
            "other channel can discard");
        expect(card(game,good,job("RUNNING","Download","stable",""),null).getDiscardable()==null,
            "active record cannot be discarded");
        var applied = new BuildStamp("dll","1.0.13","new","mod","loader",1L);
        expect(card(new GameUiState(entry,pkg,pkg,"cert",applied),good,ready,true).getDiscardable()==null,
            "installed record cannot be discarded");
        expect(banner(true, install).getPose() == MascotPose.INSTALL, "ready is not done");
        expect(banner(false, install).getPose() == MascotPose.ERROR, "permission required");
        expect(card(game, good, ready, null).getStatus() == GameStatus.CHECKING, "checking APK");
        expect(card(game, good, ready, false).getStatus() == GameStatus.BLOCKED, "missing APK");
        GameCardState recovered = card(game, good, job("READY","Ready","stable","failure"), true);
        expect(recovered.getCanContinue() && recovered.getStatus() == GameStatus.BLOCKED,
                "retained APK with warning");
        GameCardState download = card(game, good, job("RUNNING","DownloadUnityLibs","stable",""), null);
        expect(banner(true, failed, download).getPose() == MascotPose.DOWNLOAD, "active transfer");
        GameCardState work = card(game, good, job("RUNNING","SignApk","stable",""), null);
        expect(banner(true, work).getPose() == MascotPose.WORK, "signing");
        for (BuildStamp previous : Arrays.asList(null,
                new BuildStamp("dll","1.0.14","prior","newer","loader",1L),
                new BuildStamp("dll","1.0.13","prior","other","loader",1L))) {
            GameUiState old = new GameUiState(entry,pkg,pkg,"cert",previous);
            PatchRequest request = new PatchRequest(old);
            OverrideKind expected = previous == null ? OverrideKind.UNIDENTIFIED_MOD :
                    previous.getVersion().equals("1.0.14") ? OverrideKind.DOWNGRADE_CHANNEL :
                    OverrideKind.DIFFERENT_SAME_VERSION;
            expect(card(old,good,ready,true).getShowRecovery(), "rebuild option");
            expect(request.getWarnings().size()==1 && request.getWarnings().get(0).getKind()==expected,
                    "warning on rebuild " + expected);
            expect(request.matches(old,"stable") && !request.matches(game,"stable")
                    && !request.matches(old,"beta"), "changed selection rejected");
        }
        GameUiState original = create.getGame();
        Job first = new Job("new","a","READY","Ready","설치 준비 완료",1,1,"dll","","Game",
                entry.getIdentity(),"stable",-1);
        expect(card(original,good,first,true).getShowRecovery(),"first install has a rebuild fallback");
        GameCardState invalid = card(original,good,first,false);
        expect(!invalid.getCanContinue() && invalid.getShowBuild(),"rebuild invalid first APK");
        expect(!new GameCardState(original,"stable",good,false,null,"bad record",false,null).getShowBuild(),
                "cannot overwrite unreadable record");
        BuildStamp done = new BuildStamp("dll","1.0.13","new","mod","loader",1L);
        expect(ready.installedBy(new GameUiState(entry,pkg,pkg,"cert",done)), "dismiss matching notification");
        expect(!ready.installedBy(game) && !ready.installedBy(new GameUiState(entry,pkg,pkg,"other",done)),
                "cancelled install or unknown signer");
        PatcherRelease offer = new PatcherRelease(9,BuildConfig.VERSION_CODE+1,"99.0.0","sha",1000,
                Long.MAX_VALUE,true,"");
        PatcherDownloadState.Failed failure = new PatcherDownloadState.Failed(offer,"failure");
        FeedState offered = new FeedState(null,offer,1,false,"");
        expect(FeedSessionKt.forOffer(failure,offered,false)==failure, "allow retry for matching offer");
        expect(FeedSessionKt.forOffer(failure,offered,true)==PatcherDownloadState.Idle.INSTANCE, "expired");
        for (boolean enabled : List.of(false,true)) {
            PatcherRelease changed = new PatcherRelease(10,BuildConfig.VERSION_CODE+2,"99.0.1","next",1000,
                    Long.MAX_VALUE,enabled,"");
            FeedState updated = new FeedState(null,changed,1,false,"");
            expect(FeedSessionKt.forOffer(failure,updated,false)==PatcherDownloadState.Idle.INSTANCE,
                    "remove stale failure");
            expect(HomeStateKt.mascotFor(List.of(current),updated,false,failure,"",false,true,false)
                    .getPose()==(enabled ? MascotPose.UPDATE : MascotPose.IDLE), "updated mascot");
        }
        System.out.println("HomeStateChecks PASS " + checks);
    }
}
