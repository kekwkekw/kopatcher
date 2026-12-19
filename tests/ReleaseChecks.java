import java.util.*;
import kr.kopatcher.app.model.*;
import kr.kopatcher.app.engine.Job;

// Run against the actual compiled release classes on JDK 17+.
class ReleaseChecks {
    static int n;
    static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);n++;}
    static Release release(long seq,String version,String zip,long expires){
        return new Release(seq,version,100,zip,Map.of("Mods/mod.dll","dll"),expires,Set.of(204L),"unity",24,true,"","stable");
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
        var s=new InstalledPkgInfo("src","1",204,"source",false,100,Set.of("original"),"src","unity");
        var t=new InstalledPkgInfo("target","1",204,"out",false,110,Set.of("local"),"title","unity");
        var old=new BuildStamp("dll","0.6.3","prior","old","loader",100L);
        var g=new GameUiState(e,s,t,"local",old);
        var ready=new Job("id",e.getId(),"READY","ready","",1,100,"dll","sha","title",e.getIdentity(),"stable",110);
        check("모드 업데이트".equals(g.getAction()) && !g.getCurrent() && g.getBlocked()==null,"auxiliary change with same DLL");
        check(ready.eligible(g),"manual resume after cancel");
        check(!ready.eligible(new GameUiState(entry("girlscreation-r18",r),s,t,"local",old)),"wrong edition");
        check(!ready.eligible(new GameUiState(entry(e.getId(),release(3,"0.6.5","v5",end)),s,t,"local",old)),"superseded");
        check(!ready.eligible(new GameUiState(e,s,t,"other",old)),"local signer");
        check(!ready.eligible(new GameUiState(e,null,t,"local",old)),"missing source");
        var newer=new InstalledPkgInfo("src","2",205,"source",false,200,Set.of("original"),"src","unity");
        check(!ready.eligible(new GameUiState(e,newer,t,"local",old)) && r.issue(newer)!=null,"unknown source");
        var done=new GameUiState(e,s,t,"local",new BuildStamp("dll","0.6.4","id","new","loader",100L));
        check(done.getCurrent() && !ready.eligible(done),"already installed");
        check(new GameUiState(e,s,t,"local",new BuildStamp("dll","0.6.4","other","different","loader",100L)).getBlocked()!=null,"version collision");
        check(new GameUiState(e,s,t,"local",new BuildStamp("dll","0.6.5","other","newer","loader",100L)).getBlocked()!=null,"installed newer");
        ReleaseChannel.INSTANCE.validateUpdate$app_release(r,r);
        reject(r,release(1,"0.6.5","v5",end));
        reject(r,release(2,"0.6.5","v5",end));
        reject(r,release(3,"0.6.3","old",end));
        reject(r,release(3,"0.6.4","other",end));
        reject(r,release(3,"0.6.5","v5",1));
        System.out.println(n+" checks passed");
    }
}
