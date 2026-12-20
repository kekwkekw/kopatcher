import kr.kopatcher.app.engine.JobDiagnostics;

// java -cp "<release kotlin classes>;<kotlin-stdlib.jar>" tests/EngineChecks.java
class EngineChecks {
    static final JobDiagnostics engine=JobDiagnostics.INSTANCE;
    static int n;

    static void expect(String stage,String detail,String label) {
        String message=engine.message(stage,detail);
        if(!message.contains(label)||message.contains("/private/"))throw new AssertionError(message);
        n++;
    }

    static void lowSpace(long free,long size) {
        try {
            engine.requireSpace(free,size);
            throw new AssertionError("storage guard allowed "+free+" for "+size);
        }catch(IllegalStateException expected){
            expect(null,expected.toString(),"공간");
        }
    }

    public static void main(String[] args) {
        long stock=378810130L;
        long threshold=3*stock+384L*1024*1024;
        lowSpace(threshold-1,stock);
        lowSpace(threshold,stock);
        lowSpace(Long.MAX_VALUE,0);
        lowSpace(Long.MAX_VALUE,Long.MAX_VALUE);
        engine.requireSpace(threshold+1,stock);
        n++;
        expect("DownloadUnityLibs","IOException /private/unity","Unity");
        expect("DownloadUnityLibs","System.IO.IOException: No space left on device /private/unity","공간");
        expect("DownloadUnityLibs","android.system.ErrnoException ENOSPC","공간");
        expect("Download","java.io.IOException: 모드 다운로드 또는 검증 실패","모드 다운로드");
        expect("Cpp2IL","OutOfMemoryException","메모리");
        expect("Cpp2IL","Error /private/game","게임 분석");
        expect("Il2CppInterop","Error","게임 분석");
        expect("SignApk","서명 오류","서명");
        expect("PatchApk","설치 구성이 변경되었습니다.","변경");
        expect(null,"unexpected /private/data","생성 실패");
        System.out.println(n+" storage and error checks passed");
    }
}
