import android.content.Context;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import kr.kopatcher.app.engine.Job;
import kr.kopatcher.app.engine.UnityVersionReader;
import kr.kopatcher.app.model.*;

// version_matrix.py loads verified 0.7.0 / 0.7.1 data and an isolated receipt store.
class VersionMatrix {
    static String loader, dll, signer, sourcePkg, targetPkg, app;
    static Release a, b;
    static final String ID = "d919e7dd-a3c9-4f0f-a873-8dbb6756a901";
    static final String PREV = "60cf80f7-0314-4429-82e2-961a8c9cf566";
    static final String LOCAL = "local";
    static final long END = System.currentTimeMillis()/1000 + 3600L;
    static int n, failures;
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
        expect(label+" -> "+decision(g), g.getBlocked()!=null && !g.getCurrent());
    }

    // Same six arrival orders on two actual compiled clients. Each process checks
    // the intermediate states belonging to its own code, with no APK modification.
    static void mixed(int client) throws IOException {
        var next = adjusted(b,27,END,true,"stable",205L);
        expect("G02 compiled client "+client, (next.issue(null)!=null)==(client==26));
        for (String order : List.of("GMP","GPM","MGP","MPG","PGM","PMG")) {
            for (int step=0; step<=3; step++) {
                String prefix=order.substring(0,step);
                boolean game=prefix.contains("G"), mod=prefix.contains("M"), patcher=prefix.contains("P");
                if (patcher!=(client==27)) continue;
                var g=state(mod ? next : a, game ? stock(205,200) : stock(204,100),
                            target(204,110), stamp(a,100));
                String why=decision(g);
                boolean ok;
                if (mod && !patcher) ok=g.getBlocked()!=null && why.contains("패치기");
                else if (game!=mod) ok=g.getBlocked()!=null && why.contains("호환");
                else if (game) ok=why.equals("게임·모드 업데이트");
                else ok=g.getCurrent();
                expect("G01 "+order+" step="+step+" patcher="+client+" -> "+why,ok);
            }
        }
        if (client==26) {
            Files.writeString(ctx.getFilesDir().toPath().resolve("ready.plan"), entry(b).getIdentity());
        } else {
            var done=state(next,stock(205,200),target(205,210),stamp(b,200));
            expect("G01 after combined installation -> "+decision(done), done.getCurrent());
            var blocked=standard(adjusted(b,28,END,true,"stable",204L),stamp(a,100));
            expectBlock("G02 28 required on code 27",blocked);
            var update=new PatcherRelease(3,28,"2.1.3","self",100,END,true,"test");
            var current=new PatcherRelease(2,27,"2.1.2","self",100,END,true,"test");
            var delayed=new FeedState(null,update,1,true,"");
            var failed=new FeedState(null,update,1,false,"offline");
            var unpublished=new FeedState(null,current,1,false,"");
            var approved=new FeedState(null,update,1,false,"");
            expect("G02 waiting for patcher feed",!delayed.getConfirmed());
            expect("G02 previous app offer unavailable on failure",!failed.getConfirmed());
            expect("G02 patcher not yet published",unpublished.getConfirmed() && !unpublished.getApp().getNewer());
            expect("G02 patcher available, still need installation",approved.getConfirmed() &&
                   approved.getApp().getNewer() && blocked.getBlocked()!=null);
        }
    }

    static void sources() {
        var s=stock(204,100);
        expectBlock("C02 missing source",state(b,null,null,null));
        for(long code : new long[]{178,200,205})
            expectBlock("C02 F03 unsupported source "+code,state(b,stock(code,100),null,null));
        expectBlock("C02 split",state(b,new InstalledPkgInfo(sourcePkg,"s",204,"in",true,100,Set.of(signer),app,b.getUnity()),null,null));
        expectBlock("C02 source signer",state(b,new InstalledPkgInfo(sourcePkg,"s",204,"in",false,100,Set.of("wrong"),app,b.getUnity()),null,null));
        for (String unity : new String[]{null, "2021.3.42f1"})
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
            expect("E05 no trusted receipt "+local, text(g,"확인 불가"));
        }
        expectBlock("E05 unreadable installation",standard(b,null));
    }

    static boolean text(GameUiState g,String fragment) {
        return RuntimeReceipt.Companion.describe(ctx,g).contains(fragment);
    }

    static void installedMetadata() {
        var wrongModule=new BuildStamp(entry(b).getDllSha(),b.getVersion(),ID,b.getSha(),loader,100L,a.getModuleId());
        expectBlock("E03 inconsistent installed module",standard(b,wrongModule));
        var noModule=new BuildStamp(entry(b).getDllSha(),b.getVersion(),ID,b.getSha(),loader,100L);
        var old=standard(b,noModule);
        expect("E03 F09 missing legacy module requests rebuild",!old.getCurrent() && old.getBlocked()==null);
        for(String ver : new String[]{"?", "0.8a", "0.7.01"}) {
            var broken=new BuildStamp(entry(b).getDllSha(),ver,ID,b.getSha(),loader,100L,b.getModuleId());
            expectBlock("E05 malformed or ambiguous installed version "+ver,standard(b,broken));
        }
    }

    static void jobChecks() throws Exception {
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
        expect("D04 source replaced",!ready.eligible(state(b,stock(204,101),target(204,110),stamp(a,100))));
        expect("D04 target replaced",!ready.eligible(state(b,stock(204,100),target(204,111),stamp(a,100))));
        for(Release offer:List.of(
                adjusted(b,26,END,true,"beta",204L),
                adjusted(b,28,END,true,"stable",204L),
                adjusted(b,26,END,false,"stable",204L),
                adjusted(b,26,1L,true,"stable",204L),
                adjusted(b,26,END,true,"stable",205L))) {
            expect("D04 same ZIP changed constraints "+offer.getChannel()+"/"+offer.getMinimum()+"/"+
                   offer.getEnabled()+"/"+offer.getExpires()+"/"+offer.getCodes(),!ready.eligible(standard(offer,stamp(a,100))));
        }
        var oldIdentity=String.join("|",e.getId(),b.getVersion(),b.getSha(),loader,e.getDllSha(),
                                   e.getTargetPackage(),app,b.getModuleId(),"production-v2");
        var oldPlan=ctx.getFilesDir().toPath().resolve("ready.plan");
        if(Files.isRegularFile(oldPlan)) {
            var actualPlan=Files.readString(oldPlan);
            expect("G03 known code 26 assembly plan",oldIdentity.equals(actualPlan));
            oldIdentity=actualPlan;
        }
        var job26=new Job(PREV,e.getId(),"READY","Ready","",100,100,e.getDllSha(),hash,app,oldIdentity,"stable",110);
        expect("G03 compatible code 26 READY",job26.eligible(g));
        expect("G03 changed assembly identity",!new Job(PREV,e.getId(),"READY","Ready","",100,100,e.getDllSha(),
               hash,app,oldIdentity.replace("production-v2","production-v1"),"stable",110).eligible(g));
        String original=loader;
        loader="different-loader";
        expect("G03 changed loader",!job26.eligible(standard(b,g.getInstalled())));
        loader=original;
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
        int code=Integer.parseInt(f.next());
        ctx=new Context(new File(f.next()));
        loader=f.next();dll=f.next();signer=f.next();sourcePkg=f.next();targetPkg=f.next();app=f.next();
        a=SignedPromotion.read(f);b=SignedPromotion.read(f);
        if(Math.min(a.getExpires(),b.getExpires())<=System.currentTimeMillis()/1000) {
            a=SignedPromotion.withStatus(a,END,true);b=SignedPromotion.withStatus(b,END,true);
            System.out.println("Historical signatures verified. Expiry shifted for isolated tests only.");
        }
        mixed(code);
        if(code==27){
            sources();
            receipts();
            installedMetadata();
            jobChecks();
            abi(f.hasNext() ? f.next() : null);
        }
        System.out.printf("Client %d: %d checks, %d failures%n",code,n,failures);
        if(failures!=0) throw new AssertionError("Decision matrix failures: "+failures);
    }
}
