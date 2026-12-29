import android.content.Context;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import kr.kopatcher.app.BuildConfig;
import kr.kopatcher.app.engine.Job;
import kr.kopatcher.app.engine.UnityVersionReader;
import kr.kopatcher.app.model.*;

// version_matrix.py loads verified 0.7.0 / 0.7.1 data, girlscreation-r18 catalog data, and isolated receipt stores.
class VersionMatrix {
    static String loader, dll, signer, sourcePkg, targetPkg, app;
    static String gcLoader, gcDll, gcDllSha, gcModSha, gcSigner, gcSourcePkg, gcTargetPkg, gcApp, gcArtifact;
    static Release a, b;
    static final String ID = "d919e7dd-a3c9-4f0f-a873-8dbb6756a901";
    static final String GC_ID = "3f2504e0-4f89-11d3-9a0c-0305e82c3301";
    static final String GC_MOD_ID = "5b977b78-26bd-4acd-8c06-0cd7d2ac035b";
    static final String PREV = "60cf80f7-0314-4429-82e2-961a8c9cf566";
    static final String LOCAL = "local";
    static final long END = System.currentTimeMillis()/1000 + 3600L;
    static int n, failures;
    static boolean previous;
    static Context ctx;

    static void expect(String label, boolean valid) {
        if (!valid) failures++;
        System.out.println((valid ? "OK " : "FAIL ") + label);
        n++;
    }

    static Release adjusted(Release base, int min, long expires, boolean enabled, String channel, Long... codes) {
        return base.copy(base.getSerial(), base.getVersion(), base.getBytes(), base.getSha(),
            base.getFiles(), expires, Set.of(codes), base.getUnity(), min, enabled,
            base.getSummary(), channel, base.getModuleId());
    }

    static GameEntry entry(Release offer) {
        return new GameEntry("lilyange-r18", app, "", "", sourcePkg, targetPkg, app, "loader", "",
            true, "", dll, offer.getFiles().get(dll), offer.getSha(), loader, Map.of(),
            "LilyMod-Android-ko", offer.getFiles().keySet(), signer, offer, null);
    }

    static InstalledPkgInfo stock(long code, long time) {
        return new InstalledPkgInfo(sourcePkg, "stock", code, "in", false, time, Set.of(signer), app, b.getUnity());
    }

    static InstalledPkgInfo target(long code, long time) {
        return new InstalledPkgInfo(targetPkg, "translated", code, "out", false, time, Set.of(LOCAL), app, b.getUnity());
    }

    static BuildStamp stamp(Release r, long sourceTime) {
        return new BuildStamp(r.getFiles().get(dll), r.getVersion(), ID, r.getSha(), loader, sourceTime, r.getModuleId());
    }

    static GameUiState state(Release offer, InstalledPkgInfo source, InstalledPkgInfo target, BuildStamp installed) {
        return new GameUiState(entry(offer), source, target, LOCAL, installed);
    }

    static GameUiState standard(Release offer, BuildStamp installed) {
        return state(offer, stock(204,100), target(204,110), installed);
    }

    static String decision(GameUiState state) {
        return state.getBlocked() != null ? state.getBlocked() : state.getCurrent() ? "CURRENT" : state.getAction();
    }

    static void expectBlock(String label, GameUiState g) {
        expect(label+" -> "+decision(g), g.getBlocked()!=null && !g.getCurrent() &&
               (previous || (g.getOverrideWarnings().isEmpty() && g.getSourceAdvisory()==null)));
    }

    static void expectOverride(String label, GameUiState g, OverrideKind kind, String action) {
        if (previous) {
            expectBlock(label,g);
            return;
        }
        expect(label+" -> "+decision(g), g.getBlocked()==null && !g.getCurrent() && action.equals(g.getAction()) &&
            g.getOverrideWarnings().stream().map(OverrideConfirm::getKind).toList().equals(List.of(kind)));
    }

    // Same six arrival orders on compiled clients. Each process checks
    // the intermediate states belonging to its own code, with no APK modification.
    static void mixed(int client) throws IOException {
        var next = adjusted(b,28,END,true,"stable",205L);
        expect("G02 compiled client "+client, (next.issue(null)!=null)==(client==27));
        for (String order : List.of("GMP","GPM","MGP","MPG","PGM","PMG")) {
            for (int step=0; step<=3; step++) {
                String prefix=order.substring(0,step);
                boolean game=prefix.contains("G"), mod=prefix.contains("M"), patcher=prefix.contains("P");
                if (patcher!=(client>=28)) continue;
                var g=state(mod ? next : a, game ? stock(205,200) : stock(204,100),
                            target(204,110), stamp(a,100));
                String why=decision(g);
                boolean ok;
                if (mod && !patcher) ok=g.getBlocked()!=null && why.contains("패치기");
                else if (game && !mod && !previous) ok=why.equals("게임 업데이트") && g.getSourceAdvisory()!=null;
                else if (game!=mod) ok=g.getBlocked()!=null && why.contains("호환");
                else if (game) ok=why.equals("게임·모드 업데이트");
                else ok=g.getCurrent();
                expect("G01 "+order+" step="+step+" patcher="+client+" -> "+why,ok);
            }
        }
        if (client==27) {
            Files.writeString(ctx.getFilesDir().toPath().resolve("ready.plan"), entry(b).getIdentity());
        } else {
            var done=state(next,stock(205,200),target(205,210),stamp(b,200));
            expect("G01 after combined installation -> "+decision(done), done.getCurrent());
            var blocked=standard(adjusted(b,client+1,END,true,"stable",204L),stamp(a,100));
            expectBlock("G02 next patcher required on code "+client,blocked);
            String currentVersion=client==28?"2.1.3":client==29?"2.1.4":client==31?"2.2.1":BuildConfig.VERSION_NAME;
            int patch=currentVersion.lastIndexOf('.')+1;
            String nextVersion=client==28?"2.1.4":client==29?"2.2.0":client==31?"2.3.0":
                currentVersion.substring(0,patch)+(Integer.parseInt(currentVersion.substring(patch))+1);
            var update=new PatcherRelease(4,client+1,nextVersion,"self",100,END,true,"test");
            var current=new PatcherRelease(3,client,currentVersion,"self",100,END,true,"test");
            var delayed=new FeedState(null,update,1,true,"");
            var failed=new FeedState(null,update,1,false,"offline");
            var unpublished=new FeedState(null,current,1,false,"");
            var approved=new FeedState(null,update,1,false,"");
            expect("G02 current patcher version "+currentVersion,current.matchesClient() && !current.getNewer());
            expect("G02 waiting for patcher feed",!delayed.getConfirmed());
            expect("G02 previous app offer unavailable on failure",!failed.getConfirmed());
            expect("G02 patcher not yet published",unpublished.getConfirmed() && !unpublished.getApp().getNewer());
            expect("G02 patcher available, still need installation",approved.getConfirmed() &&
                   approved.getApp().getNewer() && blocked.getBlocked()!=null);
        }
    }

    static Release decode(String fixture, byte[] key) throws IOException {
        var raw=Files.readAllBytes(ctx.getFilesDir().toPath().resolve(fixture+".json"));
        return ReleaseChannel.INSTANCE.decode$app_release(raw,key,entry(b),"stable");
    }

    static void feedChecks() throws IOException {
        var channel=ReleaseChannel.INSTANCE;
        for (String host : List.of("github.com","githubusercontent.com","raw.githubusercontent.com",
                "objects.githubusercontent.com","release-assets.githubusercontent.com",
                "future-cdn.githubusercontent.com","GITHUB.COM"))
            expect("H6 allowed "+host,channel.isAllowedHost$app_release(host));
        for (String host : List.of("evil.com","github.com.evil.com","notgithubusercontent.com"))
            expect("H6 rejected "+host,!channel.isAllowedHost$app_release(host));
        for (String root : List.of("Mods","UserData","Plugins","UserLibs"))
            expect("V2 safe root "+root,channel.isSafeModPath$app_release(root+"/sub/file.dll"));
        for (String path : List.of("","Mods/","Mods//a","Mods/./a","Mods/../a","Mods/a\nb","Mods/a\177b"))
            expect("V2 unsafe segments or characters",!channel.isSafeModPath$app_release(path));

        byte[] key=Files.readAllBytes(ctx.getFilesDir().toPath().resolve("fixture.der"));
        var future=decode("future",key);
        expect("H1 future patcher with renamed files and new loader",
            !loader.equals(future.getLoaderSha()) && !future.getFiles().containsKey(dll) &&
            future.getFiles().size()==2 && "이 모드를 적용하려면 패치기 업데이트가 필요합니다.".equals(future.issue(stock(204,100))));
        var extra=decode("extra",key);
        expect("V2 signed extra file",loader.equals(extra.getLoaderSha()) &&
            extra.getFiles().containsKey("UserData/extra.txt") && extra.issue(stock(204,100))==null);
        expect("V1 signed source floor",extra.getEffectiveMinSourceCode()==203L &&
            extra.issue(stock(203,100))==null && extra.issue(stock(200,100))!=null);
        expect("V1 signed blocked codes",extra.getBlockedCodes().equals(Set.of(205L)) &&
            !extra.isUnverifiedNewerSource(stock(205,100)));
        expectBlock("V1 explicit source block",state(extra,stock(205,100),null,null));
        for (String name : List.of("wrong-loader","missing-dll","parent","absolute","unknown","backslash")) {
            try {
                decode(name,key);
                expect("H1 V2 reject "+name,false);
            } catch (IllegalArgumentException expected) {
                expect("H1 V2 reject "+name,!(expected instanceof ClockSkewException));
            }
        }
        try {
            decode("skew",key);
            expect("M6 clock skew",false);
        } catch (ClockSkewException expected) {
            expect("M6 clock skew","clock skew".equals(expected.getMessage()));
        }
        var expired=decode("expired",key);
        expect("V1 null source floor falls back to source codes",expired.getEffectiveMinSourceCode()==204L);
        expectOverride("V5 expired signed cache",state(expired,stock(204,100),null,null),
            OverrideKind.EXPIRED_FEED,"한글판 만들기");
        try {
            channel.validateUpdate$app_release(null,expired);
            expect("V5 expired network feed",false);
        } catch (IllegalArgumentException expected) {
            expect("V5 expired network feed",true);
        }
    }

    static void sources() {
        var s=stock(204,100);
        expectBlock("C02 missing source",state(b,null,null,null));
        for(long code : new long[]{178,200})
            expectBlock("C02 F03 unsupported source "+code,state(b,stock(code,100),null,null));
        if (previous) {
            expectBlock("C02 F03 unsupported source 205",state(b,stock(205,100),null,null));
        } else {
            for (long code : new long[]{205,206}) {
                var source=stock(code,200);
                var update=state(b,source,target(204,110),stamp(b,100));
                var fresh=state(b,source,null,null);
                var done=state(b,source,target(code,210),stamp(b,200));
                expect("V1 hide advisory after installation "+code,done.getCurrent() && done.getSourceAdvisory()==null);
                expect("V1 unverified source "+code, "2021.3.43f1".equals(source.getUnity()) &&
                    b.isUnverifiedNewerSource(source) && update.getBlocked()==null && fresh.getBlocked()==null &&
                    update.getSourceAdvisory()!=null && fresh.getSourceAdvisory()!=null &&
                    update.getOverrideWarnings().isEmpty() && fresh.getOverrideWarnings().isEmpty() &&
                    decision(update).equals("게임 업데이트") && decision(fresh).equals("한글판 만들기"));
            }
            var drift=new InstalledPkgInfo(sourcePkg,"s",204,"in",false,100,Set.of(signer),app,"2021.3.44f1");
            var changed=state(b,drift,target(204,110),stamp(b,100));
            expectOverride("V1 Unity patch before update",state(b,drift,target(204,110),stamp(b,99)),
                OverrideKind.UNITY_PATCH_DRIFT,"게임 업데이트");
            expect("V1 Unity patch installed, warn only on rebuild", changed.getCurrent() &&
                changed.getOverrideWarnings().stream().map(OverrideConfirm::getKind).toList().equals(List.of(OverrideKind.UNITY_PATCH_DRIFT)));
            expect("V1 patch drift advisory",changed.getSourceAdvisory()==null && b.unityPatchDrift(drift));
            var expired=adjusted(b,26,1L,true,"stable",204L);
            var combined=state(expired,drift,target(204,110),null);
            expect("V3 V1 V5 ordered confirmations",combined.getBlocked()==null &&
                combined.getOverrideWarnings().stream().map(OverrideConfirm::getKind).toList().equals(
                    List.of(OverrideKind.UNIDENTIFIED_MOD,OverrideKind.UNITY_PATCH_DRIFT,OverrideKind.EXPIRED_FEED)));
        }
        expectBlock("C02 split",state(b,new InstalledPkgInfo(sourcePkg,"s",204,"in",true,100,Set.of(signer),app,b.getUnity()),null,null));
        expectBlock("C02 source signer",state(b,new InstalledPkgInfo(sourcePkg,"s",204,"in",false,100,Set.of("wrong"),app,b.getUnity()),null,null));
        for (String unity : new String[]{null, "2022.3.1f1", "6000.3.8f1"})
            expectBlock("C02 Unity "+unity,state(b,new InstalledPkgInfo(sourcePkg,"s",204,"in",false,100,Set.of(signer),app,unity),null,null));
        expect("F03 204 after incompatible source",decision(state(b,s,null,null)).equals("한글판 만들기"));
        var old=stamp(a,100);
        expect("F02 same source, new mod",decision(standard(b,old)).equals("모드 업데이트"));
        expect("F02 after installing new mod",standard(b,stamp(b,100)).getCurrent());
        expect("F04 changed source timestamp",decision(state(b,stock(204,120),target(204,110),stamp(b,100))).equals("게임 업데이트"));
        expect("F04 timestamp updated once",state(b,stock(204,120),target(204,130),stamp(b,120)).getCurrent());
        var pair=adjusted(b,26,END,true,"stable",203L,204L);
        expect("F05 synthetic dual-code offer, 203 to 204",decision(state(pair,s,target(203,90),stamp(pair,80))).equals("게임 업데이트"));
        expect("F05 synthetic dual-code final state",standard(pair,stamp(pair,100)).getCurrent());
        expectBlock("F05 no source downgrade",state(pair,stock(203,120),target(204,110),stamp(pair,100)));
        var legacy=new BuildStamp("old","0.6.4",PREV,"oldZip",loader,100L);
        expect("F09 no false success for 0.6.4",decision(standard(b,legacy)).equals("모드 업데이트") &&
               RuntimeReceipt.Companion.describe(ctx,standard(b,legacy)).contains("미지원"));
    }

    static void receipts() {
        var installed=stamp(b,100);
        var ok=standard(b,installed);
        var base=b.getVersion()+"|"+b.getModuleId();
        var msg=ID+"|"+base+"|ready|current";
        ctx.data.put("code",204L);
        ctx.data.put("updated",110L);
        ctx.data.put("received",100000L);
        expect("E03 first launch pending",text(ok,"첫 실행 확인 대기"));
        String[][] rows={
            {msg.replace(ID,PREV),"첫 실행 확인 대기"},
            {msg.replace(b.getVersion(),a.getVersion()),"불일치"},
            {msg.replace(b.getModuleId(),a.getModuleId()),"불일치"},
            {msg.replace("ready","failed"),"초기화 실패"},
            {msg+"|extra","첫 실행 확인 대기"},
            {msg.replace("current","other"),"첫 실행 확인 대기"}
        };
        for(int i=0;i<rows.length;i++){
            ctx.data.put("receipt",rows[i][0]);
            expect("E03 receipt "+i+" -> "+rows[i][1], text(ok,rows[i][1])&&!text(ok,"초기화 완료"));
        }
        ctx.data.put("receipt",msg);
        expect("E03 late report after target replaced", text(state(b,stock(204,100),target(204,111),installed),"첫 실행 확인 대기"));
        ctx.data.put("code",203L);
        expect("E03 target version changed", text(ok,"첫 실행 확인 대기"));
        ctx.data.put("code",204L);
        String[][] states={{"current","동기화 완료"},{"local","로컬 사용"},{"disabled","이미지 꺼짐"},{"deferred","동기화 보류"},{"pending","확인 중"}};
        for(String[] r:states){
            ctx.data.put("receipt",msg.replace("current",r[0]));
            expect("E04 "+r[0]+" -> "+r[1], text(ok,r[1]) && text(ok,"초기화 완료") && ok.getCurrent());
        }
        for(String local : new String[]{null,"other"}) {
            var g=new GameUiState(entry(b),stock(204,100),target(204,110),local,installed);
            expectBlock("E05 signer "+local,g);
            expect("E05 no trusted receipt "+local, text(g,"서명") && !text(g,"초기화 완료"));
        }
        expectOverride("E05 unreadable installation",standard(b,null),OverrideKind.UNIDENTIFIED_MOD,"기존 한글판 전환");
        expectBlock("V3 unreadable installation with different signer",new GameUiState(entry(b),stock(204,100),target(204,110),"other",null));
    }

    static boolean text(GameUiState g,String fragment) {
        return RuntimeReceipt.Companion.describe(ctx,g).contains(fragment);
    }

    static void installedMetadata() {
        expectOverride("V4 beta to stable",standard(a,stamp(adjusted(b,26,END,true,"beta",204L),100)),
            OverrideKind.DOWNGRADE_CHANNEL,"안정판으로 전환");
        var wrongModule=new BuildStamp(entry(b).getDllSha(),b.getVersion(),ID,b.getSha(),loader,100L,a.getModuleId());
        expectOverride("E03 inconsistent installed module",standard(b,wrongModule),OverrideKind.DIFFERENT_SAME_VERSION,"현재 채널 빌드로 교체");
        var noModule=new BuildStamp(entry(b).getDllSha(),b.getVersion(),ID,b.getSha(),loader,100L);
        var old=standard(b,noModule);
        expect("E03 F09 missing legacy module requests rebuild",!old.getCurrent() && old.getBlocked()==null);
        for(String ver : new String[]{null,"?", "0.8a", "0.7.01"}) {
            var broken=new BuildStamp(entry(b).getDllSha(),ver,ID,b.getSha(),loader,100L,b.getModuleId());
            expectOverride("E05 malformed or ambiguous installed version "+ver,standard(b,broken),
                OverrideKind.UNIDENTIFIED_MOD,"기존 한글판 전환");
        }
    }

    static void jobChecks(int client) throws Exception {
        var e=entry(b);
        var g=standard(b,stamp(a,100));
        var file=File.createTempFile("hash",".sample",ctx.getFilesDir());
        Files.writeString(file.toPath(),"valid");
        var hash=BuildStampKt.digest256(new FileInputStream(file));
        var ready=new Job(PREV,e.getId(),"READY","Ready","",100,100,e.getDllSha(),hash,app,e.getIdentity(),"stable",110);
        var out=ready.apk(ctx).toPath();
        Files.createDirectories(out.getParent());
        expect("D03 missing APK",!ready.validFile(ctx));
        Files.writeString(out,"valid");
        expect("D03 exact APK",ready.validFile(ctx));
        Files.writeString(out,"valid".substring(0,3));
        expect("D03 truncated APK",!ready.validFile(ctx));
        Files.writeString(out,"other");
        expect("D03 changed bytes",!ready.validFile(ctx));
        expect("D04 unchanged inputs",ready.eligible(g));
        if (client >= 32) {
            Path record = Job.Companion.path(ctx,e.getId()).toPath();
            String data = """
                {"id":"%s","game":"%s","state":"READY","stage":"Ready","message":"",
                 "started":100,"sourceUpdated":100,"dll":"%s","apkSha":"%s","appName":"%s",
                 "plan":"%s","channel":"stable","targetUpdated":110}
                """.formatted(PREV,e.getId(),e.getDllSha(),hash,app,e.getIdentity());
            Files.writeString(record,data.replace(PREV,ID));
            try { Job.Companion.discardPending(ctx,ready,g); throw new AssertionError("stale discard"); }
            catch (IllegalStateException expected) {
                expect("D05 superseding job preserved",Files.exists(out) && Files.readString(record).contains(ID));
            }
            Files.writeString(record,data);
            try (var lock=Job.Companion.lock(ctx); var guard=lock.lock()) {
                try { Job.Companion.discardPending(ctx,ready,g); throw new AssertionError("busy discard"); }
                catch (IllegalStateException expected) {
                    expect("D05 active worker protected",Files.exists(out) && Files.exists(record));
                }
            }
            var applied = new BuildStamp(e.getDllSha(),b.getVersion(),PREV,b.getSha(),loader,100L,b.getModuleId());
            try { Job.Companion.discardPending(ctx,ready,standard(b,applied)); throw new AssertionError("installed discard"); }
            catch (IllegalStateException expected) {
                expect("D05 installed record protected",Files.exists(out) && Files.exists(record));
            }
            var missing = new GameUiState(e,null,null,null,null);
            Job.Companion.discardPending(ctx,ready,missing);
            expect("D05 discard only selected output",Files.notExists(out) && Files.notExists(record) && file.exists());
        }
        expect("D04 source replaced",!ready.eligible(state(b,stock(204,101),target(204,110),stamp(a,100))));
        expect("D04 target replaced",!ready.eligible(state(b,stock(204,100),target(204,111),stamp(a,100))));
        var expired=standard(adjusted(b,26,1L,true,"stable",204L),stamp(a,100));
        expectOverride("V5 cached expired feed",expired,OverrideKind.EXPIRED_FEED,"모드 업데이트");
        if (client >= 31) {
            var release=expired.getEntry().getRelease();
            expect("V5 expired while building, keep READY for manual continuation",
                ready.eligible(expired) && !ready.expiredDuringBuild(release,0L) && ready.expiredDuringBuild(release,1L));
            var confirmed=new Job(PREV,e.getId(),"READY","Ready","",1000,100,e.getDllSha(),hash,app,e.getIdentity(),"stable",110);
            expect("V5 already expired at start",!confirmed.expiredDuringBuild(release,2L));
        }
        var withdrawn=standard(adjusted(b,26,END,false,"stable",204L),stamp(a,100));
        expectBlock("V5 withdrawn",withdrawn);
        expect("V5 withdrawn invalidates READY",!ready.eligible(withdrawn));
        for(Release offer:List.of(
                adjusted(b,26,END,true,"beta",204L),
                adjusted(b,client+1,END,true,"stable",204L),
                adjusted(b,26,END,true,"stable",205L))) {
            expect("D04 same ZIP changed constraints "+offer.getChannel()+"/"+offer.getMinimum()+"/"+
                   offer.getEnabled()+"/"+offer.getExpires()+"/"+offer.getCodes(),!ready.eligible(standard(offer,stamp(a,100))));
        }
        var oldIdentity=String.join("|",e.getId(),b.getVersion(),b.getSha(),loader,e.getDllSha(),
                                   e.getTargetPackage(),app,b.getModuleId(),"production-v2");
        var oldPlan=ctx.getFilesDir().toPath().resolve("ready.plan");
        if(Files.isRegularFile(oldPlan)) {
            var actualPlan=Files.readString(oldPlan);
            expect("G03 known code 27 assembly plan",oldIdentity.equals(actualPlan));
            oldIdentity=actualPlan;
        }
        var job27=new Job(PREV,e.getId(),"READY","Ready","",100,100,e.getDllSha(),hash,app,oldIdentity,"stable",110);
        expect("G03 compatible code 27 READY",job27.eligible(g));
        expect("G03 changed assembly identity",!new Job(PREV,e.getId(),"READY","Ready","",100,100,e.getDllSha(),
               hash,app,oldIdentity.replace("production-v2","production-v1"),"stable",110).eligible(g));
        String original=loader;
        loader="different-loader";
        expect("G03 changed loader",!job27.eligible(standard(b,g.getInstalled())));
        loader=original;
    }

    static void gcMigration(GameEntry entry, InstalledPkgInfo source, InstalledPkgInfo target) {
        for (String file : List.of("alpha1.apk", "alpha2.apk")) {
            var stamp=LegacyGCMod.readInstalled(new File(ctx.getFilesDir(),file),entry);
            var state=new GameUiState(entry,source,target,LOCAL,stamp);
            expect("GC02 "+file+" recognized and eligible -> "+decision(state),
                stamp!=null && stamp.getLegacyGCMod() && "7.0.3".equals(stamp.getVersion())
                && "GCCanvas로 전환".equals(decision(state)));
            expectBlock("GC02 "+file+" different signer",new GameUiState(entry,source,target,"other",stamp));
        }
        for (String file : List.of("unknown.apk", "bad-helper.apk", "mixed.apk")) {
            var stamp=LegacyGCMod.readInstalled(new File(ctx.getFilesDir(),file),entry);
            expectOverride("GC02 "+file,new GameUiState(entry,source,target,LOCAL,stamp),
                OverrideKind.UNIDENTIFIED_MOD,"기존 한글판 전환");
        }
    }

    static GameEntry gcEntry(Release gcRelease) {
        return new GameEntry("girlscreation-r18","걸즈 크리에이션 R","FANZA R18","GCCanvas v1.0.9-ko",
            gcSourcePkg,gcTargetPkg,gcApp,"bundled/LemonLoader-v0.7.4-android.4-Android-arm64.zip","",
            true,"",gcDll,gcDllSha,gcModSha,gcLoader,Map.of(gcDllSha,"1.0.9"),
            gcArtifact,Set.of(gcDll),gcSigner,gcRelease,null);
    }

    static void gcCanvasChecks(int client, boolean migrationOnly) {
        var gcRelease=new Release(1,"1.0.9",6660143L,gcModSha,Map.of(gcDll,gcDllSha),END,
            Set.of(144L),"6000.3.8f1",28,true,"GCCanvas Android R18","stable",GC_MOD_ID);
        var gcEntry=gcEntry(gcRelease);
        var gcSrc=new InstalledPkgInfo(gcSourcePkg,"1.6.3",144L,"in",false,300L,Set.of(gcSigner),gcApp,"6000.3.8f1");
        var gcTgt=new InstalledPkgInfo(gcTargetPkg,"1.6.3",144L,"out",false,310L,Set.of(LOCAL),gcApp,"6000.3.8f1");
        var gcStamp=new BuildStamp(gcDllSha,"1.0.9",GC_ID,gcModSha,gcLoader,300L,GC_MOD_ID);
        expect("GC01 fresh R18 install",decision(new GameUiState(gcEntry,gcSrc,null,LOCAL,null)).equals("한글판 만들기"));
        expectOverride("GC02 unreadable mod",new GameUiState(gcEntry,gcSrc,gcTgt,LOCAL,null),
            OverrideKind.UNIDENTIFIED_MOD,"기존 한글판 전환");
        if (migrationOnly) {
            gcMigration(gcEntry,gcSrc,gcTgt);
            return;
        }
        var gcNeedNext=gcEntry(adjusted(gcRelease,client+1,END,true,"stable",144L));
        expectBlock("GC03 next patcher required on "+client,new GameUiState(gcNeedNext,gcSrc,null,LOCAL,null));
        var gcWrongUnity=new InstalledPkgInfo(gcSourcePkg,"1.6.3",144L,"in",false,300L,Set.of(gcSigner),gcApp,"2021.3.43f1");
        expectBlock("GC04 wrong Unity version blocked",new GameUiState(gcEntry,gcWrongUnity,null,LOCAL,null));
        var gcState=new GameUiState(gcEntry,gcSrc,gcTgt,LOCAL,gcStamp);
        expect("GC05 current R18 installation",gcState.getCurrent());

        var lilyState=standard(b,stamp(b,100));
        var lilyPrefs=ctx.store("runtime");
        var gcPrefs=ctx.store("runtime.girlscreation-r18");
        lilyPrefs.clear();
        gcPrefs.clear();
        String lilyMsg=ID+"|"+b.getVersion()+"|"+b.getModuleId()+"|ready|current";
        String gcMsg=GC_ID+"|1.0.9|"+GC_MOD_ID+"|ready|current";
        lilyPrefs.put("receipt",lilyMsg);
        lilyPrefs.put("code",204L);
        lilyPrefs.put("updated",110L);
        lilyPrefs.put("received",100000L);
        expect("GC06 empty GC receipt does not leak Lily receipt",text(gcState,"첫 실행 확인 대기") && text(lilyState,"초기화 완료"));

        gcPrefs.put("receipt",gcMsg);
        gcPrefs.put("code",144L);
        gcPrefs.put("updated",310L);
        gcPrefs.put("received",200000L);
        expect("GC07 isolated dual receipts both ready",
            text(gcState,"1.0.9") && text(gcState,"초기화 완료") && text(gcState,"동기화 완료") &&
            text(lilyState,b.getVersion()) && text(lilyState,"초기화 완료"));

        gcPrefs.put("receipt",gcMsg.replace("ready","failed"));
        expect("GC08 GC failure does not affect Lily",
            text(gcState,"초기화 실패") && text(lilyState,"초기화 완료"));

        gcPrefs.put("receipt",gcMsg);
        lilyPrefs.put("receipt",lilyMsg.replace("ready","failed"));
        expect("GC09 Lily failure does not affect GC",
            text(lilyState,"초기화 실패") && text(gcState,"초기화 완료"));

        // Provider-level write routing & caller authentication checks (RuntimeProvider.record)
        lilyPrefs.clear();
        gcPrefs.clear();
        var catalog=List.of(entry(b),gcEntry);
        var stateById=Map.of("lilyange-r18",lilyState,"girlscreation-r18",gcState);
        expect("GC10 provider accepts valid Lily caller and routes to runtime",
            RuntimeProvider.Companion.record$app_release(ctx,"report-v1",lilyMsg,null,targetPkg,
                ()->new String[]{targetPkg},()->catalog,ge->stateById.get(ge.getId())) &&
            lilyMsg.equals(lilyPrefs.get("receipt")) && gcPrefs.isEmpty());
        expect("GC11 provider accepts valid GC caller and routes to runtime.girlscreation-r18",
            RuntimeProvider.Companion.record$app_release(ctx,"report-v1",gcMsg,null,gcTargetPkg,
                ()->new String[]{gcTargetPkg},()->catalog,ge->stateById.get(ge.getId())) &&
            gcMsg.equals(gcPrefs.get("receipt")) && lilyMsg.equals(lilyPrefs.get("receipt")) &&
            text(gcState,"초기화 완료") && text(lilyState,"초기화 완료"));
        expect("GC12 provider rejects cross-game job spoofing (GC caller sending Lily job)",
            !RuntimeProvider.Companion.record$app_release(ctx,"report-v1",lilyMsg.replace("ready","failed"),null,gcTargetPkg,
                ()->new String[]{gcTargetPkg},()->catalog,ge->stateById.get(ge.getId())) &&
            gcMsg.equals(gcPrefs.get("receipt")) && lilyMsg.equals(lilyPrefs.get("receipt")));
        expect("GC13 provider rejects cross-game job spoofing (Lily caller sending GC job)",
            !RuntimeProvider.Companion.record$app_release(ctx,"report-v1",gcMsg.replace("ready","failed"),null,targetPkg,
                ()->new String[]{targetPkg},()->catalog,ge->stateById.get(ge.getId())) &&
            gcMsg.equals(gcPrefs.get("receipt")) && lilyMsg.equals(lilyPrefs.get("receipt")));
        expect("GC14 provider rejects shared/ambiguous UID packages",
            !RuntimeProvider.Companion.record$app_release(ctx,"report-v1",gcMsg.replace("ready","failed"),null,gcTargetPkg,
                ()->new String[]{gcTargetPkg,targetPkg},()->catalog,ge->stateById.get(ge.getId())));
        expect("GC15 provider rejects removed allages package",
            !RuntimeProvider.Companion.record$app_release(ctx,"report-v1",gcMsg,null,"com.dmm.dmmgames.girlscreation.mod",
                ()->new String[]{"com.dmm.dmmgames.girlscreation.mod"},()->catalog,ge->stateById.get(ge.getId())));
        expect("GC16 provider rejects wrong method",
            !RuntimeProvider.Companion.record$app_release(ctx,"report-v2",gcMsg,null,gcTargetPkg,
                ()->new String[]{gcTargetPkg},()->catalog,ge->stateById.get(ge.getId())));
        var badSigGc=new GameUiState(gcEntry,gcSrc,gcTgt,"other",gcStamp);
        expect("GC17 provider rejects signature mismatch",
            !RuntimeProvider.Companion.record$app_release(ctx,"report-v1",gcMsg.replace("ready","failed"),null,gcTargetPkg,
                ()->new String[]{gcTargetPkg},()->catalog,ge->badSigGc));
        var noModGc=new GameUiState(gcEntry,gcSrc,gcTgt,LOCAL,new BuildStamp(gcDllSha,"1.0.9",GC_ID,gcModSha,gcLoader,300L));
        expect("GC18 provider rejects null moduleId",
            !RuntimeProvider.Companion.record$app_release(ctx,"report-v1",gcMsg.replace("ready","failed"),null,gcTargetPkg,
                ()->new String[]{gcTargetPkg},()->catalog,ge->noModGc));
    }

    // Use reflection only to replay the exact test against the pre-fix binary
    // that exposes neither hasEngineInputs nor the extra constructor field.
    static void abi(String sourceApk) throws Exception {
        var reader=UnityVersionReader.INSTANCE;
        if(sourceApk!=null)
            expect("C02 Unity version from stock APK",b.getUnity().equals(reader.detectFromApk(sourceApk)));
        var missing=ctx.getFilesDir().toPath().resolve("missing-inputs.zip");
        String lib="lib/arm64-v8a/libil2cpp.so";
        String meta="assets/bin/Data/Managed/Metadata/global-metadata.dat";
        var detection=Arrays.stream(UnityVersionReader.class.getMethods()).filter(m->m.getName().equals("hasEngineInputs")).findFirst();
        expect("C02 APK input preflight present",detection.isPresent());
        if(detection.isEmpty())return;
        if(sourceApk!=null)
            expect("C02 stock ABI and metadata",Boolean.TRUE.equals(detection.get().invoke(reader,sourceApk)));
        for(String file:List.of(lib,meta,"lib/armeabi-v7a/libil2cpp.so")) {
            try(var out=new ZipOutputStream(Files.newOutputStream(missing))) {
                out.putNextEntry(new ZipEntry(file));out.write(1);out.closeEntry();
                if(file.contains("armeabi-v7a")){out.putNextEntry(new ZipEntry(meta));out.write(1);out.closeEntry();}
            }
            boolean has=(boolean)detection.get().invoke(reader,missing.toString());
            var source=InstalledPkgInfo.class.getConstructor(String.class,String.class,long.class,String.class,
                boolean.class,long.class,Set.class,String.class,String.class,boolean.class)
                .newInstance(sourcePkg,"1.6.131",204L,missing.toString(),false,100L,Set.of(signer),app,b.getUnity(),has);
            expectBlock("C02 incomplete ABI fixture "+file,state(b,source,null,null));
        }
    }

    public static void main(String[] args) throws Exception {
        var f=Arrays.asList(args).iterator();
        String selected=f.next();
        int code=selected.equals("current")?BuildConfig.VERSION_CODE:Integer.parseInt(selected);
        previous=code<30;
        ctx=new Context(new File(f.next()));
        loader=f.next();dll=f.next();signer=f.next();sourcePkg=f.next();targetPkg=f.next();app=f.next();
        gcLoader=f.next();gcDll=f.next();gcDllSha=f.next();gcModSha=f.next();gcSigner=f.next();
        gcSourcePkg=f.next();gcTargetPkg=f.next();gcApp=f.next();gcArtifact=f.next();
        if ("--gc-migration".equals(args[args.length-1])) {
            gcCanvasChecks(code,true);
        } else {
            a=SignedPromotion.read(f);b=SignedPromotion.read(f);
            if(Math.min(a.getExpires(),b.getExpires())<=System.currentTimeMillis()/1000) {
                a=SignedPromotion.withStatus(a,END,true);b=SignedPromotion.withStatus(b,END,true);
                System.out.println("Historical signatures verified. Expiry shifted for isolated tests only.");
            }
            mixed(code);
            if (!previous) feedChecks();
            if(code>=28){
                sources();
                receipts();
                installedMetadata();
                jobChecks(code);
                gcCanvasChecks(code,false);
                abi(f.hasNext() ? f.next() : null);
            }
        }
        System.out.printf("Client %d: %d checks, %d failures%n",code,n,failures);
        if(failures!=0) throw new AssertionError("Decision matrix failures: "+failures);
    }
}
