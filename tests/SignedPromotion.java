import java.io.File;
import java.util.*;
import kr.kopatcher.app.engine.Job;
import kr.kopatcher.app.model.*;

// Run through signed_promotion.py. The package/installation is simulated.
class SignedPromotion {
    static final ReleaseChannel channel = ReleaseChannel.INSTANCE;

    static Release read(Iterator<String> fields) {
        long serial = Long.parseLong(fields.next());
        String version = fields.next();
        long bytes = Long.parseLong(fields.next());
        String sha = fields.next();
        long expires = Long.parseLong(fields.next());
        String unity = fields.next();
        int minimum = Integer.parseInt(fields.next());
        String summary = fields.next(), track = fields.next(), module = fields.next();
        Set<Long> codes = new HashSet<>();
        for (int n = Integer.parseInt(fields.next()); n > 0; n--) codes.add(Long.parseLong(fields.next()));
        Map<String,String> files = new HashMap<>();
        for (int n = Integer.parseInt(fields.next()); n > 0; n--) files.put(fields.next(), fields.next());
        return new Release(serial, version, bytes, sha, files, expires, codes, unity,
                minimum, true, summary, track, module);
    }

    static Release withStatus(Release r, long expires, boolean enabled) {
        return r.copy(r.getSerial(), r.getVersion(), r.getBytes(), r.getSha(), r.getFiles(),
                expires, r.getCodes(), r.getUnity(), r.getMinimum(), enabled,
                r.getSummary(), r.getChannel(), r.getModuleId());
    }

    static void reject(String name, Runnable action) {
        try { action.run(); }
        catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("Accepted " + name);
    }

    static GameUiState screen(Release offer, Release installed, String loader, String dll) {
        GameEntry e = new GameEntry("lilyange-r18", "game", "", "", "src", "target", "title",
                "loader", "", true, "", dll, offer.getFiles().get(dll), offer.getSha(), loader,
                Map.of(), "mod", offer.getFiles().keySet(), "original", offer, null);
        var source = new InstalledPkgInfo("src","1",204,"in",false,100,Set.of("original"),"src",installed.getUnity());
        var target = new InstalledPkgInfo("target","1",204,"out",false,110,Set.of("local"),"title",installed.getUnity());
        var stamp = new BuildStamp(installed.getFiles().get(dll), installed.getVersion(),
                "installed", installed.getSha(), loader, 100L, installed.getModuleId());
        return new GameUiState(e, source, target, "local", stamp);
    }

    static Job prepared(GameUiState g) {
        GameEntry e = g.getEntry();
        return new Job("next", e.getId(), "READY", "ready", "", 1, 100, e.getDllSha(),
                "apk", e.getTargetAppName(), e.getIdentity(), "stable", 110);
    }

    public static void main(String[] args) {
        var fields = Arrays.asList(args).iterator();
        String loader = fields.next(), dll = fields.next();
        Release a = read(fields), b = read(fields);
        if (fields.hasNext()) {
            File first = new File(fields.next()), second = new File(fields.next());
            channel.checkArchive$app_release(first, a);
            channel.checkArchive$app_release(second, b);
            reject("wrong cached ZIP", () -> channel.checkArchive$app_release(first, b));
            System.out.println("PASS both release ZIPs and rejection of A for B");
        } else {
            System.out.println("SKIP ZIP validation (supply --archives)");
        }

        // Historical feeds eventually expire. Confirm that rejection before
        // replaying the same transition on explicitly time-shifted test copies.
        long now = System.currentTimeMillis() / 1000;
        if (a.getExpires() <= now || b.getExpires() <= now) {
            for (Release r : List.of(a, b)) {
                if (r.getExpires() <= now)
                    reject("expired signed release", () -> channel.validateUpdate$app_release(null, r));
            }
            System.out.println("Expired history rejected; replay uses synthetic expiry only");
            transition(withStatus(a, now + 600, true), withStatus(b, now + 600, true), loader, dll);
        } else {
            transition(a, b, loader, dll);
        }
    }

    static void transition(Release a, Release b, String loader, String dll) {
        channel.validateUpdate$app_release(null, a);
        channel.validateUpdate$app_release(a, b);
        channel.validateUpdate$app_release(b, b);
        reject("late A", () -> channel.validateUpdate$app_release(b, a));
        Release expired = withStatus(b, 1L, true);
        Release withdrawn = withStatus(b, b.getExpires(), false);
        reject("expired B", () -> channel.validateUpdate$app_release(a, expired));
        reject("conflicting sequence", () -> channel.validateUpdate$app_release(b, withdrawn));
        channel.validateUpdate$app_release(a, withdrawn);

        GameUiState before = screen(a, a, loader, dll), after = screen(b, a, loader, dll);
        if (!before.getCurrent() || !prepared(before).eligible(before)
                || after.getCurrent() || after.getBlocked() != null
                || !"모드 업데이트".equals(after.getAction()) || prepared(before).eligible(after)
                || !prepared(after).eligible(after) || !screen(b, b, loader, dll).getCurrent())
            throw new AssertionError("Unexpected update or stale install action");
        for (Release blocked : List.of(expired, withdrawn)) {
            GameUiState state = screen(blocked, a, loader, dll);
            if (state.getBlocked() == null || prepared(after).eligible(state))
                throw new AssertionError("Unavailable release can still be installed");
        }
        System.out.println("PASS Kotlin promotion, replay, late A, expiry, withdrawal, update action and stale APK eligibility");
    }
}
