import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import kr.kopatcher.app.engine.Job;
import kr.kopatcher.app.model.GameEntry;

// java -cp "$cp" tests/ReclaimChecks.java
class ReclaimChecks {
    static final String LILY="lilyange-r18", GIRLS="girlscreation-r18", RETIRED="girlscreation-allages";
    static final String ACTIVE="a".repeat(64), OLD="b".repeat(64), LOADER="c".repeat(64);
    static final String UNITY="2021.3.43f1";
    static int checks;

    static void check(boolean ok,String label) {
        if(!ok)throw new AssertionError(label);
        checks++;
    }

    static GameEntry entry(String id) {
        return new GameEntry(id,id,"","1.0.0","source."+id,"target."+id,id,"loader","bundle",true,"",
            "Mods/mod.dll","dll",ACTIVE,LOADER,Map.of("dll","1.0.0"),"mod",Set.of("Mods/mod.dll"),"original");
    }

    static Path write(Path root,String name,String data) throws IOException {
        Path path=root.resolve(name);
        Files.createDirectories(path.getParent());
        return Files.writeString(path,data);
    }

    static Path apk(Path root,String id) {
        return root.resolve("output/ko-"+id+".apk");
    }

    static Path stamped(Path root,String game,String id) throws Exception {
        Path path=apk(root,id);
        String stamp="{\"gameId\":\""+game+"\",\"job\":\""+id+"\",\"target\":\"target."+game+"\"}";
        try(ZipOutputStream zip=new ZipOutputStream(Files.newOutputStream(path))) {
            zip.putNextEntry(new ZipEntry("assets/kopatcher/build.json"));
            zip.write(stamp.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return path;
    }

    static Job ready(Path root,String game) throws Exception {
        String id=UUID.randomUUID().toString();
        Path file=stamped(root,game,id);
        String sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
        String json="{\"id\":\""+id+"\",\"game\":\""+game+"\",\"state\":\"READY\",\"stage\":\"Ready\","
            +"\"started\":1,\"sourceUpdated\":2,\"dll\":\"dll\",\"message\":\"\",\"apkSha\":\""+sha+"\","
            +"\"plan\":\"\",\"channel\":\"stable\",\"targetUpdated\":-1}";
        write(root,"job-"+game+".json",json);
        return new Job(id,game,"READY","Ready","",1,2,"dll",sha);
    }

    static void exercise(Path root) throws Exception {
        for(String dir:List.of("output","work","feeds","packages","cache/unity-libs"))
            Files.createDirectories(root.resolve(dir));
        var entries=List.of(entry(LILY),entry(GIRLS));
        var lily=ready(root,LILY);
        var girls=ready(root,GIRLS);
        var records=Map.of(LILY,lily,GIRLS,girls);

        String retiredId=UUID.randomUUID().toString();
        Path retiredJob=write(root,"job-"+RETIRED+".json","{\"id\":\""+retiredId+"\"}");
        Path retiredApk=Files.writeString(apk(root,retiredId),"retired");
        Path retiredFeed=write(root,"feeds/"+RETIRED+"-stable.json","{}");
        write(root,"work/"+RETIRED+"/gen/dummy/assembly.dll","dummy");
        write(root,"work/"+LILY+"/request.json","{\"TargetPackageName\":\"target."+LILY+"\"}");
        write(root,"work/"+GIRLS+"/gen/partial","data");
        Path older=stamped(root,LILY,UUID.randomUUID().toString());
        Path orphan=stamped(root,RETIRED,UUID.randomUUID().toString());
        Path foreign=Files.writeString(apk(root,UUID.randomUUID().toString()),"foreign");
        Path part=write(root,"output/sign.part","partial");
        Path tmp=write(root,"output/sign.tmp","partial");
        Path currentZip=write(root,"packages/"+ACTIVE+".zip","keep");
        Path oldZip=write(root,"packages/"+OLD+".zip","old");
        Path zipPart=write(root,"packages/"+OLD+".zip.part","partial");
        Path currentLoader=write(root,"cache/loader-"+LOADER+".zip","keep");
        Path oldLoader=write(root,"cache/loader-"+OLD+".zip","old");
        Path loaderPart=write(root,"cache/loader.zip.part","partial");
        Path currentUnity=write(root,"cache/unity-libs/2021.3.43/Managed/Unity.dll","keep");
        Path currentZipUnity=write(root,"cache/unity-libs/Managed-2021.3.43-BepInEx.UnityData.zip","keep");
        Path oldZipUnity=write(root,"cache/unity-libs/Managed-2020.3.1-MelonLoader.UnityDependencies.zip","old");
        Path unknownZip=write(root,"cache/unity-libs/Managed-2020.3.1-Custom.zip","keep");
        Path unknownFolder=write(root,"cache/unity-libs/2020.3.1-personal/file","keep");
        Path oldUnity=root.resolve("cache/unity-libs/2020.3.1f1");
        write(oldUnity,"Managed/Unity.dll","old");

        var retired=Job.Companion.reclaimDirectory(root.toFile(),entries,records,Map.of(GIRLS,girls.getId()),
            Set.of(ACTIVE),Set.of(UNITY),Set.of());
        check(retired.equals(Set.of(RETIRED)),"retired IDs "+retired);
        for(Path deleted:List.of(retiredJob,retiredApk,retiredFeed,root.resolve("work/"+RETIRED),
                root.resolve("work/"+LILY),root.resolve("work/"+GIRLS),apk(root,girls.getId()),
                older,orphan,part,tmp,oldZip,zipPart,oldLoader,loaderPart,oldUnity,oldZipUnity))
            check(Files.notExists(deleted),"expected cleanup of "+deleted);
        for(Path kept:List.of(root.resolve("job-"+GIRLS+".json"),root.resolve("job-"+LILY+".json"),
                apk(root,lily.getId()),foreign,currentZip,currentLoader,currentUnity,currentZipUnity,unknownZip,unknownFolder))
            check(Files.isRegularFile(kept),"expected to keep "+kept);

        Path corrupt=write(root,"job-"+LILY+".json","{");
        Path protectedWork=write(root,"work/"+LILY+"/gen/partial","data");
        Path otherWork=Files.createDirectories(root.resolve("work/"+GIRLS));
        Path otherOutput=stamped(root,GIRLS,UUID.randomUUID().toString());
        Job.Companion.reclaimDirectory(root.toFile(),entries,Map.of(GIRLS,girls),Map.of(GIRLS,girls.getId()),
            Set.of(),Set.of(),Set.of(LILY));
        check(Files.readString(corrupt).equals("{"),"corrupt record preserved");
        check(Files.isRegularFile(protectedWork),"corrupt game work preserved");
        check(Files.isRegularFile(apk(root,lily.getId())),"corrupt game output preserved");
        check(Files.notExists(otherWork),"healthy game work reclaimed");
        check(Files.notExists(otherOutput),"healthy game output reclaimed");
        write(root,"damaged-"+LILY+"-"+UUID.randomUUID()+".bak","{");
        Job.Companion.reclaimDirectory(root.toFile(),entries,Map.of(),Map.of(),Set.of(),Set.of(),Set.of());
        check(Files.isRegularFile(apk(root,lily.getId())),"preserve output after record isolation");
    }

    public static void main(String[] args) throws Exception {
        Path root=Files.createTempDirectory("kopatcher-reclaim-");
        try {
            exercise(root);
        } finally {
            try(var paths=Files.walk(root)) {
                for(Path path:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);
            }
        }
        System.out.println(checks+" reclaim checks passed");
    }
}
