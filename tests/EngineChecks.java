import kr.kopatcher.app.engine.JobDiagnostics;
import kr.kopatcher.app.engine.UnityVersionReader;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

// java -cp "<release kotlin classes>;<kotlin-stdlib.jar>" tests/EngineChecks.java
class EngineChecks {
    static final JobDiagnostics engine=JobDiagnostics.INSTANCE;
    static int n;

    static void expect(String stage,String detail,String label) {
        String message=engine.message(stage,detail);
        if(!message.contains(label)||message.contains("/private/"))throw new AssertionError(message);
        n++;
    }

    static void lowSpace(long free,long size,boolean runtimeReady) {
        try {
            engine.requireSpace(free,size,runtimeReady);
            throw new AssertionError("storage guard allowed "+free+" for "+size);
        }catch(IllegalStateException expected){
            expect(null,expected.toString(),"공간");
        }
    }

    static void boundary(long size,boolean ready,long threshold) {
        lowSpace(threshold-1,size,ready);
        lowSpace(threshold,size,ready);
        engine.requireSpace(threshold+1,size,ready);
        n++;
    }

    static void memory(int total,int available,int expected) {
        int actual=engine.computeMemoryLimitMb(total,available);
        if(actual!=expected)throw new AssertionError(total+"/"+available+" MB limit "+actual+" != "+expected);
        n++;
    }

    static void entry(ZipOutputStream zip,String name,byte[] bytes) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(bytes);
        zip.closeEntry();
    }

    static void serialized(int format,boolean inputs) throws IOException {
        String unity="2021.3.43f1";
        byte[] metadata=(unity+"\0").getBytes(StandardCharsets.US_ASCII);
        int end=48+metadata.length;
        ByteBuffer data=ByteBuffer.allocate(end);
        data.putInt(8,format);
        data.position(20);
        data.putInt(metadata.length).putLong(end).putLong(end).putLong(0L).put(metadata);
        Path file=Files.createTempFile("kopatcher-unity-", ".apk");
        try {
            try(ZipOutputStream zip=new ZipOutputStream(Files.newOutputStream(file))) {
                entry(zip,"assets/bin/Data/globalgamemanagers",data.array());
                entry(zip,"lib/arm64-v8a/libil2cpp.so",new byte[]{1});
                entry(zip,"assets/bin/Data/Managed/Metadata/global-metadata.dat",new byte[inputs ? 1 : 0]);
            }
            var scan=UnityVersionReader.INSTANCE.inspectSourceApk(file.toString());
            if(!unity.equals(scan.getUnity()) || scan.getEngineInputs()!=inputs)
                throw new AssertionError("serialized format "+format+" returned "+scan);
            n++;
        } finally {
            Files.deleteIfExists(file);
        }
    }

    public static void main(String[] args) throws IOException {
        long stock=378810130L, mb=1024L*1024L;
        long threshold=2*stock+384*mb;
        boundary(stock,true,threshold);
        boundary(stock,false,threshold+40*mb);
        lowSpace(Long.MAX_VALUE,0,true);
        lowSpace(Long.MAX_VALUE,Long.MAX_VALUE,true);
        lowSpace(Long.MAX_VALUE,(Long.MAX_VALUE-384*mb)/2+1,true);
        engine.requireSpace(1280*mb,360*mb,true);
        Path log=Files.createTempFile("diagnostic",".txt");
        try {
            engine.write(log.toFile(), "x".repeat(256*1024)+"END", true);
            String tail=engine.tail(log.toFile());
            if(!tail.endsWith("END") || tail.length() > 128*1024+10)throw new AssertionError("log cap");
            engine.write(log.getParent().toFile(), "unwritable", true);
            engine.write(log.getParent().toFile(), "unwritable", false);
            if(engine.tail(log.resolve("missing").toFile())!=null)throw new AssertionError("missing log");
            n+=3;
        } finally {
            Files.deleteIfExists(log);
        }
        engine.requireSpace(threshold+1,stock);
        n++;
        memory(4096,900,768);
        memory(5375,1847,1200);
        memory(8192,5000,2560);
        memory(6000,4000,1792);
        serialized(22,true);
        serialized(23,true);
        serialized(32,true);
        serialized(32,false);
        expect("DownloadUnityLibs","IOException /private/unity","Unity");
        expect("DownloadUnityLibs","System.IO.IOException: No space left on device /private/unity","공간");
        expect("DownloadUnityLibs","android.system.ErrnoException ENOSPC","공간");
        expect("Download","java.io.IOException: 모드 다운로드 또는 검증 실패","모드 다운로드");
        expect("Cpp2IL","OutOfMemoryException","메모리");
        expect("Cpp2IL","Error /private/game","게임 분석");
        expect("Il2CppInterop","Error","게임 분석");
        expect("SignApk","서명 오류","서명");
        expect("PatchApk","설치 구성이 변경되었습니다.","변경");
        expect("SignApk","빌드 도중 새 모드(2.3.0)가 공개됐습니다. 변경",
            "빌드 도중 새 모드가 공개됐습니다. 업데이트를 확인하고 다시 만들어 주세요.");
        expect(null,"unexpected /private/data","생성 실패");
        System.out.println(n+" storage, memory, Unity and error checks passed");
    }
}
