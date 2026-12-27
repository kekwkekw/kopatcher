package kr.kopatcher.app.engine

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** Keep diagnostics out of user-facing messages. Engine details may include private paths. */
internal object JobDiagnostics {
    // Only optional diagnostics belong here. Job journals and patch outputs must fail loudly.
    fun write(file: File, text: String, replace: Boolean = false) {
        try {
            if (replace) file.writeText(text) else file.appendText(text)
        } catch (_: IOException) {
        } catch (_: SecurityException) {
        }
    }

    fun tail(file: File): String? = try {
        RandomAccessFile(file, "r").use { input ->
            val length = input.length()
            val bytes = ByteArray(minOf(length, 128L * 1024).toInt())
            input.seek(length - bytes.size)
            input.readFully(bytes)
            (if (length > bytes.size) "[...]\n" else "") + bytes.decodeToString()
        }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    @JvmOverloads
    fun requireSpace(available: Long, source: Long, runtimeReady: Boolean = true) {
        // usableSpace already excludes any previous APK retained for recovery.
        val extra = 384L * 1024 * 1024 + (if (runtimeReady) 0L else 40L * 1024 * 1024)
        check(source in 1..(Long.MAX_VALUE - extra) / 2 && available > source * 2 + extra) {
            "저장 공간을 확보한 뒤 다시 시도해 주세요."
        }
    }

    fun computeMemoryLimitMb(totalMb: Int, availMb: Int): Int {
        val totalCap = when {
            totalMb >= 8000 -> 2560
            totalMb >= 5500 -> 1792
            else -> 1280
        }
        val availCap = (availMb.toLong() * 65L / 100L).toInt().coerceIn(768, totalCap)
        return minOf(totalCap, availCap)
    }

    fun message(stage:String?,detail:String):String = when {
        detail.contains("공간") || detail.contains("ENOSPC") || detail.contains("no space left",true) ||
            detail.contains("disk full",true) -> "저장 공간 부족 · 여유 공간을 확보한 후 다시 시도하세요."
        detail.contains("모드 다운로드") -> "모드 다운로드 또는 검증 실패 · 연결을 확인하고 업데이트를 다시 확인하세요."
        detail.contains("서명") -> "서명 확인 실패 · 앱을 삭제하지 말고 기존 패치기와 키를 확인하세요."
        detail.contains("빌드 도중 새 모드") -> "빌드 도중 새 모드가 공개됐습니다. 업데이트를 확인하고 다시 만들어 주세요."
        detail.contains("바뀌") || detail.contains("변경") -> "설치 구성이 변경됐습니다. 업데이트를 다시 확인하세요."
        detail.contains("OutOfMemory",true) -> "메모리 부족 · 다른 앱을 종료한 뒤 다시 시도하세요."
        stage=="DownloadUnityLibs" -> "2/7 Unity 라이브러리 준비 실패 · 연결과 여유 공간을 확인한 뒤 다시 시도하세요."
        stage=="Cpp2IL" || stage=="Il2CppInterop" -> "게임 분석 실패 · 다른 앱을 종료하고 원본 업데이트를 확인한 뒤 다시 시도하세요."
        else -> "한글판 생성 실패 · 기존 설치는 유지됩니다. 원본과 배포 정보를 다시 확인하세요."
    }
}
