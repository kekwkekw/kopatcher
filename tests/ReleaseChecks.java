import java.util.*;
import kr.kopatcher.app.BuildConfig;
import kr.kopatcher.app.model.*;
import kr.kopatcher.app.engine.Job;

// Run against the actual compiled release classes on JDK 17+.
class ReleaseChecks {
    static int n;
    static final String UNITY="2021.3.43f1";
    static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);n++;}
    static void confirm(GameUiState g, OverrideKind kind, String action) {
        check(g.getBlocked()==null && !g.getCurrent() && action.equals(g.getAction()) &&
            g.getOverrideWarnings().stream().map(OverrideConfirm::getKind).toList().equals(List.of(kind)),kind.name());
    }
    static Release release(long seq,String version,String zip,long expires){
        return new Release(seq,version,100,zip,Map.of("Mods/mod.dll","dll"),expires,Set.of(204L),UNITY,24,true,"","stable");
    }
    static void reject(Release a,Release b){
        try{ReleaseChannel.INSTANCE.validateUpdate$app_release(a,b);throw new AssertionError("accepted invalid metadata");}
        catch(IllegalArgumentException expected){n++;}
    }
    static GameEntry entry(String id, Release r){
        return new GameEntry(id,"game","","","src","target","title","loader","bundle",true,"","Mods/mod.dll","dll",r.getSha(),
            "loader",Map.of("dll","0.6.3"),"mod",Set.of("Mods/mod.dll"),"original",r,null);
    }
    public static void main(String[] args){
        long end=System.currentTimeMillis()/1000+600;
        var r=release(2,"0.6.4","new",end);
        var e=entry("lilyange-r18",r);
        var s=new InstalledPkgInfo("src","1",204,"source",false,100,Set.of("original"),"src",UNITY);
        var t=new InstalledPkgInfo("target","1",204,"out",false,110,Set.of("local"),"title",UNITY);
        check(e.getMinPatcher()==24 && r.getEffectiveMinSourceCode()==204L,"catalog and source defaults");
        var old=new BuildStamp("dll","0.6.3","prior","old","loader",100L);
        var g=new GameUiState(e,s,t,"local",old);
        var ready=new Job("id",e.getId(),"READY","ready","",1,100,"dll","sha","title",e.getIdentity(),"stable",110);
        check("모드 업데이트".equals(g.getAction()) && !g.getCurrent() && g.getBlocked()==null,"auxiliary change with same DLL");
        check(ready.eligible(g),"manual resume after cancel");
        var beta=new Job("id",e.getId(),"READY","ready","",1,100,"dll","sha","title",e.getIdentity(),"beta",110);
        check(!beta.eligible(g),"channel changed for same ZIP");
        var withdrawn=new Release(3,r.getVersion(),100,r.getSha(),r.getFiles(),end,Set.of(204L),UNITY,24,false,"","stable");
        var suspended=new GameUiState(entry(e.getId(),withdrawn),s,t,"local",old);
        check("배포가 일시 중단됐습니다.".equals(suspended.getBlocked()) && suspended.getOverrideWarnings().isEmpty() &&
            !ready.eligible(suspended),"same ZIP withdrawn");
        var expired=release(3,r.getVersion(),r.getSha(),1);
        check(expired.isExpired(1) && !expired.isExpired(0),"expiry boundary");
        confirm(new GameUiState(entry(e.getId(),expired),s,t,"local",old),OverrideKind.EXPIRED_FEED,"모드 업데이트");
        reject(null,expired);
        check(!new Job("id",e.getId(),"READY","ready","",1,100,"dll","sha","title",e.getIdentity(),"stable",107).eligible(g),"target changed");
        int code=BuildConfig.VERSION_CODE;
        String version=BuildConfig.VERSION_NAME;
        int patch=version.lastIndexOf('.')+1;
        String next=version.substring(0,patch)+(Integer.parseInt(version.substring(patch))+1);
        check(new PatcherRelease(3,code+1,next,"a",100L,end,true,"test").getNewer(),"future patcher");
        check(!new PatcherRelease(3,code+1,"2.2.1","a",100L,end,true,"test").getNewer(),"higher code with older label");
        check(!new PatcherRelease(3,code,next,"a",100L,end,true,"test").matchesClient(),"same code different label");
        check(!new PatcherRelease(3,code-1,next,"a",100L,end,true,"test").matchesClient(),"older code with higher label");
        check(!new PatcherRelease(3,code+1,next,"a",100L,end,false,"test").getNewer(),"withdrawn future patcher");
        check(!ready.eligible(new GameUiState(entry("girlscreation-r18",r),s,t,"local",old)),"wrong edition");
        check(!ready.eligible(new GameUiState(entry(e.getId(),release(3,"0.6.5","v5",end)),s,t,"local",old)),"superseded");
        check(!ready.eligible(new GameUiState(e,s,t,"other",old)),"local signer");
        check(!ready.eligible(new GameUiState(e,null,t,"local",old)),"missing source");
        var newer=new InstalledPkgInfo("src","2",205,"source",false,200,Set.of("original"),"src",UNITY);
        var updated=new GameUiState(e,newer,t,"local",old);
        check(!ready.eligible(updated) && updated.getBlocked()==null && r.isUnverifiedNewerSource(newer) &&
            "새 원본(2)에 기존 모드를 자동 적용합니다.".equals(updated.getSourceAdvisory()),"new source invalidates prior job");
        var done=new GameUiState(e,s,t,"local",new BuildStamp("dll","0.6.4","id","new","loader",100L));
        check(done.getCurrent() && !ready.eligible(done),"already installed");
        check(new GameUiState(entry(e.getId(),expired),s,t,"local",done.getInstalled()).getCurrent(),"expiry alone preserves current");
        confirm(new GameUiState(e,s,t,"local",null),OverrideKind.UNIDENTIFIED_MOD,"기존 한글판 전환");
        var mismatch=new GameUiState(e,s,t,"other",null);
        check(mismatch.getBlocked()!=null && mismatch.getOverrideWarnings().isEmpty(),"different signer, unknown mod");
        confirm(new GameUiState(e,s,t,"local",new BuildStamp("dll","0.6.4","other","different","loader",100L)),
            OverrideKind.DIFFERENT_SAME_VERSION,"현재 채널 빌드로 교체");
        confirm(new GameUiState(e,s,t,"local",new BuildStamp("dll","0.6.5","other","newer","loader",100L)),
            OverrideKind.DOWNGRADE_CHANNEL,"안정판으로 전환");
        ReleaseChannel.INSTANCE.validateUpdate$app_release(r,r);
        reject(r,release(1,"0.6.5","v5",end));
        reject(r,release(2,"0.6.5","v5",end));
        reject(r,release(3,"0.6.3","old",end));
        reject(r,release(3,"0.6.4","other",end));
        reject(r,release(3,"0.6.5","v5",1));
        var app=new PatcherRelease(1,30,"2.2.0","a",100L,end,true,"test");
        var previous=new PatcherRelease(2,31,"2.2.1","b",100L,end,true,"test");
        var v230=new PatcherRelease(3,32,"2.3.0","c",100L,end,true,"test");
        var current=new PatcherRelease(4,code,version,"d",100L,end,true,"test");
        check(app.matchesClient() && !app.getNewer(),"older patcher");
        check(app.accepts(app),"same patcher metadata");
        check(!app.accepts(new PatcherRelease(2,30,"2.2.0","b",100L,end,true,"test")),"substituted APK");
        check(!app.accepts(new PatcherRelease(2,29,"2.1.4","a",100L,end,true,"test")),"patcher downgrade");
        check(!app.accepts(new PatcherRelease(1,31,"2.2.1","b",100L,end,true,"test")),"repeated sequence");
        check(app.accepts(previous) && previous.accepts(v230),"2.2.0 -> 2.2.1 -> 2.3.0");
        check(app.accepts(v230),"skip 2.2.1");
        check(v230.accepts(current) && v230.matchesClient() && !v230.getNewer(),"2.3.0 -> current patcher");
        check(previous.matchesClient() && !previous.getNewer(),"2.2.1 stable during 2.3.0 staging");
        check(current.matchesClient() && !current.getNewer(),"current patcher is not newer");
        check(!new PatcherRelease(3,code+1,next,"b",100L,1L,true,"test").getNewer(),"expired future patcher");
        check("runtime".equals(RuntimeReceipt.Companion.prefsName("lilyange-r18")),"lilyange receipt prefs compatibility");
        check("runtime.girlscreation-r18".equals(RuntimeReceipt.Companion.prefsName("girlscreation-r18")),"girlscreation receipt prefs isolation");
        String job="d919e7dd-a3c9-4f0f-a873-8dbb6756a901";
        String module="83ef0171-595f-4308-85cb-37abb3f3c556";
        var stamp=new BuildStamp("dll","0.6.5",job,"zip","loader",100L,module);
        String msg=job+"|0.6.5|"+module+"|ready|current";
        var receipt=RuntimeReceipt.Companion.parse(msg);
        check("ready".equals(receipt.state(stamp)),"matching runtime");
        check("unsupported".equals(receipt.state(old)),"old runtime");
        check("pending".equals(RuntimeReceipt.Companion.parse(msg.replace(job,module)).state(stamp)),"old installation");
        check("mismatch".equals(RuntimeReceipt.Companion.parse(msg.replace(module,job)).state(stamp)),"wrong build");
        check("mismatch".equals(RuntimeReceipt.Companion.parse(msg.replace("0.6.5","0.6.4")).state(stamp)),"different version");
        check("failed".equals(RuntimeReceipt.Companion.parse(msg.replace("ready","failed")).state(stamp)),"failed init");
        check(RuntimeReceipt.Companion.parse(msg+"|extra")==null,"extra fields");
        check(RuntimeReceipt.Companion.parse(msg.replace("current","other"))==null,"reject free text");
        System.out.println(n+" checks passed");
    }
}
