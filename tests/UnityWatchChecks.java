import java.nio.file.*;
import java.util.*;
import java.io.*;
import kotlin.Unit;
import kr.kopatcher.app.engine.UnityDownloadWatch;

// Source-mode JVM check: simulated monotonic clock, actual temporary files, no process termination.
class UnityWatchChecks {
    static int checks;
    static void check(boolean ok,String label){if(!ok)throw new AssertionError(label);checks++;}
    static final long LIMIT=UnityDownloadWatch.LIMIT;
    static final String NAME=".Managed-2021.3.43-0123456789abcdef0123456789abcdef.download";
    static class Watch {
        final List<Boolean> marks=new ArrayList<>();
        final UnityDownloadWatch guard;
        String stage=UnityDownloadWatch.STAGE;
        int stops;
        Watch(Path dir){guard=new UnityDownloadWatch(dir.toFile());}
        void poll(long now){poll(now,()->{});}
        void poll(long now,Runnable duringSave){
            guard.poll(now,()->stage,flag->{
                marks.add(flag);
                if(flag)duringSave.run();
                return Unit.INSTANCE;
            },()->{stops++;return Unit.INSTANCE;});
        }
    }
    public static void main(String[] args)throws Exception{
        Path dir=Files.createTempDirectory("kopatcher-guard-");
        Path partial=dir.resolve(NAME), valid=dir.resolve("Managed-2021.3.43-Provider.zip"),
             unrelated=dir.resolve("other.download"), alt=dir.resolve(NAME.replace("01234","abcd1"));
        try{
            check(LIMIT==300_000L,"5 minute idle threshold");
            Files.writeString(valid,"saved archive");Files.writeString(unrelated,"other");
            var a=new Watch(dir);a.poll(0);a.poll(2*LIMIT);
            check(a.stops==0&&a.marks.isEmpty(),"no partial body");
            Files.write(partial,new byte[0]);
            a=new Watch(dir);a.poll(0);a.poll(LIMIT-1);
            check(a.stops==0&&a.marks.isEmpty(),"too early");
            a.poll(LIMIT);
            check(a.stops==1&&a.marks.equals(List.of(true)),"exactly at threshold");
            a=new Watch(dir);a.poll(0);
            for(int i=1;i<=5;i++){
                Files.writeString(partial,"x",StandardOpenOption.APPEND);
                a.poll(i*(LIMIT-1));
                check(a.stops==0&&a.marks.isEmpty(),"progress after "+i+" intervals");
            }
            a.poll(5*(LIMIT-1)+LIMIT);
            check(a.stops==1,"stall after progress");
            for(String stage:new String[]{null,"Start","Download","ExtractIl2Cpp","Cpp2IL","Il2CppInterop","ExtractMod","PatchApk","SignApk","Ready"}){
                var normal=new Watch(dir);normal.poll(0);normal.stage=stage;
                normal.poll(2*LIMIT);check(normal.stops==0&&normal.marks.isEmpty(),"stage "+stage);
            }
            var changed=new Watch(dir);changed.poll(0);
            changed.poll(LIMIT,()->changed.stage="Cpp2IL");
            check(changed.stops==0&&changed.marks.equals(List.of(true,false)),"stage advanced during journal update");
            var resumed=new Watch(dir);resumed.poll(0);
            resumed.poll(LIMIT,()->{
                try{ Files.writeString(partial,"ok",StandardOpenOption.APPEND); }
                catch(IOException ex){ throw new UncheckedIOException(ex); }
            });
            check(resumed.stops==0&&resumed.marks.equals(List.of(true,false)),"body resumed during journal update");
            var done=new Watch(dir);done.poll(0);
            done.poll(LIMIT,()->{
                try{ Files.move(partial,alt); }
                catch(IOException ex){ throw new UncheckedIOException(ex); }
            });
            check(done.stops==0&&done.marks.equals(List.of(true,false)),"resolver moved completed archive");
            Files.writeString(partial,"other source");a=new Watch(dir);a.poll(0);a.poll(LIMIT);
            check(a.stops==0,"ambiguous file set");
            UnityDownloadWatch.Companion.discardInterrupted(dir.toFile());
            check(!Files.exists(partial)&&!Files.exists(alt)&&Files.exists(valid)&&Files.exists(unrelated),"cleanup scoped to resolver partial");
            System.out.println(checks+" Unity transfer watchdog checks passed");
        }finally{
            for(var file:List.of(partial,alt,valid,unrelated,dir))Files.deleteIfExists(file);
        }
    }
}
