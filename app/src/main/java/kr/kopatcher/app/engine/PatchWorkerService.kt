package kr.kopatcher.app.engine

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.Process
import kr.kopatcher.app.BuildConfig
import kr.kopatcher.app.MainActivity
import kr.kopatcher.app.R
import org.json.JSONObject
import java.io.File
import kr.kopatcher.app.model.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class PatchWorkerService : Service() {

    private val running = AtomicBoolean(false)

    private external fun runCoreClrEngine(
        managedDir: String,
        nativeDir: String,
        requestPath: String,
        classLoader: ClassLoader,
        memoryLimitMb: Int,
    ): Int

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || !running.compareAndSet(false, true)) {
            if (!running.get()) stopSelf(startId)
            return START_NOT_STICKY
        }

        val gameId=intent.getStringExtra("game") ?: ""
        val id=intent.getStringExtra("id") ?: ""
        ensureChannel()
        startForeground(NOTIF_ID,buildNotification("설치 파일 준비 중"))
        thread(name="KoPatcherWorker") {
          try {
            Job.lock(this).use { channel ->
              val lock=channel.tryLock() ?: return@thread
              lock.use {
                if(!id.matches(Regex("[a-f0-9-]{36}")) || !gameId.matches(Regex("[a-zA-Z0-9_-]+")))return@thread
                val job=Job(id,gameId,"RUNNING","Start","설치 파일 준비 중",System.currentTimeMillis(),
                    intent.getLongExtra("updated",-1),intent.getStringExtra("dll") ?: "",
                    appName=intent.getStringExtra("appName").orEmpty(),
                    plan=intent.getStringExtra("plan").orEmpty(),channel=intent.getStringExtra("channel").orEmpty(),
                    targetUpdated=intent.getLongExtra("targetUpdated",-1))
                runJob(job)
              }
            }
          } finally {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            Process.killProcess(Process.myPid())
          }
        }
        return START_NOT_STICKY
    }

    private fun runJob(job:Job) {
        val gameId=job.game
        val baseFilesDir=filesDir.canonicalFile
        val jobDir=File(baseFilesDir,"work/$gameId")
        val signedApk=job.apk(this)
        val logOut=File(baseFilesDir,"last_patch.log")
        val watching=AtomicBoolean(true)
        var watcher:Thread?=null
        fun finishWatching(){
            watching.set(false)
            watcher?.join()
        }
        val previous=Job.read(this,gameId)
        try {
                job.save(this)
                val base=GameCatalogLoader.loadBundled(this).single{it.id==gameId}
                require(job.channel in listOf("stable","beta"))
                val entry=ReleaseChannel.resolve(this,base,job.channel)
                check(entry.identity==job.plan){"모드 구성이 변경되었습니다. 다시 확인해 주세요."}
                check(job.appName==entry.targetAppName){"앱 이름이 바뀌었습니다. 다시 만들어 주세요."}
                fun inspect()=GameCatalogLoader.inspectInstalled(this,listOf(entry)).single().also {
                    check(ReleaseChannel.resolve(this,base,job.channel).identity==job.plan && (it.modded?.updated ?: -1L)==job.targetUpdated){"설치 상태가 변경되었습니다."}
                    check(it.blocked==null){it.blocked.orEmpty()}
                    check(it.source?.updated==job.sourceUpdated && entry.dllSha==job.dll){"원본 또는 모드가 바뀌었습니다. 다시 시도해 주세요."}
                }
                val game=inspect()
                logOut.writeText("Job ${job.id} · $gameId\n")
                val source=checkNotNull(game.source)
                val gameName=entry.name
                val sourcePackage=entry.sourcePackage
                val sourceApkPath=source.sourceApkPath
                val targetPackage=entry.targetPackage
                val targetAppName=entry.targetAppName
                val removeOtherAbis=entry.removeOtherAbis
                jobDir.deleteRecursively()
                check(jobDir.mkdirs())
                signedApk.parentFile!!.mkdirs()
                // Keep the prior output until the replacement has passed verification.
                check(baseFilesDir.usableSpace>File(sourceApkPath).length()*3+384L*1024*1024){"저장 공간을 확보한 뒤 다시 시도해 주세요."}
                val managedDir=prepareManagedRuntime()
                val cacheDir=File(baseFilesDir,"cache").apply{mkdirs()}
                val unityCacheDir=File(cacheDir,"unity-libs").apply{mkdirs()}
                val loaderZip=bundle(entry.loaderAsset,entry.loaderSha,File(cacheDir,"loader-"+entry.loaderSha+".zip"))
                val modZip=if(entry.release!=null){
                    job.copy(stage="Download",message="모드 "+entry.version+" 다운로드 및 검증 중").save(this)
                    updateNotification("모드 다운로드 및 검증 중")
                    ReleaseChannel.fetch(this,entry)
                }else bundle(entry.modAsset,entry.modSha,File(cacheDir,"mod-"+entry.modSha+".zip"))
                val canonicalSourceApk = File(sourceApkPath).canonicalPath
                val unityVersion = UnityVersionReader.detectFromApk(canonicalSourceApk)
                    ?: error("원본 APK에서 Unity 버전을 감지할 수 없습니다.")

                val unsignedApk = File(jobDir, "unsigned.apk")
                val requestJson = JSONObject().apply {
                    put("ApkPath", canonicalSourceApk)
                    put("OutputApkPath", unsignedApk.canonicalPath)
                    put("LoaderZipPath", loaderZip.canonicalPath)
                    put("ModZipPath", modZip.canonicalPath)
                    put("UnityVersion", unityVersion)
                    put("TargetPackageName", targetPackage)
                    put("RemoveOtherAbis", removeOtherAbis)
                    put("UnityCacheDir", unityCacheDir.canonicalPath)
                    put("DeploymentProfile", "production")
                }
                val requestFile = File(jobDir, "request.json")
                requestFile.writeText(requestJson.toString())

                // Watch stage.txt updated by KoPatcher.Engine
                val stageFile = File(jobDir, "stage.txt")
                watcher=thread(isDaemon = true, name = "StageWatcher") {
                    var lastStage = ""
                    while (watching.get()) {
                        if (stageFile.isFile) {
                            val s = runCatching { stageFile.readText().trim() }.getOrDefault("")
                            if (s.isNotEmpty() && s != lastStage) {
                                lastStage = s
                                val label = stageToKorean(s)
                                job.copy(stage=s,message=label).save(this@PatchWorkerService)
                                updateNotification("$gameName: $label")
                            }
                        }
                        try {
                            Thread.sleep(400)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                }

                System.loadLibrary("kopatcher_host")
                val memLimitMb = computeMemoryLimitMb()
                val exitCode = runCoreClrEngine(
                    managedDir.canonicalPath,
                    File(applicationInfo.nativeLibraryDir).canonicalPath,
                    requestFile.canonicalPath,
                    classLoader,
                    memLimitMb,
                )
                finishWatching()

                // Save engine log for diagnostics
                val engineLog = File(jobDir, "engine.log")
                val nativeLog = File(jobDir, "native.log")
                val combined = buildString {
                    if (nativeLog.isFile) {
                        appendLine("=== NATIVE ===")
                        appendLine(nativeLog.readText())
                    }
                    if (engineLog.isFile) {
                        appendLine("=== ENGINE ===")
                        appendLine(engineLog.readText())
                    }
                }
                logOut.writeText(combined)

                val resultFile = File(jobDir, "result.json")
                if (exitCode != 0 || !unsignedApk.isFile) {
                    val errDetail = if (resultFile.isFile) {
                        runCatching { JSONObject(resultFile.readText()).optString("Error") }.getOrDefault("")
                    } else {
                        "엔진 종료 코드: $exitCode"
                    }
                    error(errDetail.ifBlank { "패치 엔진 실패 (code=$exitCode)" })
                }

                job.copy(stage="SignApk",message="7/7 · 서명과 설치 파일 확인 중").save(this)
                updateNotification("$gameName: APK 정렬 및 서명 중...")
                val finalizerNotes = ApkFinalizer(this).finalizeAndSign(
                    unsignedApk = unsignedApk,
                    buildInfo=BuildStamp.metadata(entry,source,job.id),
                    signedApk = signedApk,
                    appLabel = targetAppName,
                    sourcePackage = sourcePackage.ifBlank { null },
                )
                if (finalizerNotes.isNotEmpty()) {
                    logOut.appendText("\n=== FINALIZER ===\n${finalizerNotes.joinToString("\n")}\n")
                }

                BuildStamp.verify(this,signedApk,inspect(),job.id)
                val sha=signedApk.inputStream().digest256()
                job.copy(state="READY",stage="Ready",message="설치 준비 완료",apkSha=sha).save(this)
                if(previous!=null && previous.id!=job.id)runCatching{previous.apk(this).delete()}
        } catch(t:Throwable) {
            finishWatching()
            signedApk.delete()
            runCatching { logOut.appendText(t.stackTraceToString()) }
            val detail=t.message.orEmpty()
            val message=when {
                detail.contains("공간") || detail.contains("ENOSPC") -> "저장 공간 부족 · 여유 공간을 확보한 후 다시 시도하세요."
                detail.startsWith("모드 다운로드") -> "모드 다운로드 또는 검증 실패 · 연결을 확인하고 업데이트를 다시 확인하세요."
                detail.contains("서명") -> "서명 확인 실패 · 앱을 삭제하지 말고 기존 패치기와 키를 확인하세요."
                detail.contains("바뀌") || detail.contains("변경") -> "설치 구성이 변경됐습니다. 업데이트를 다시 확인하세요."
                else -> "한글판 생성 실패 · 기존 설치는 유지됩니다. 원본과 배포 정보를 다시 확인하세요."
            }
            if(previous?.state=="READY" && previous.apk(this).isFile && previous.plan==job.plan)
                previous.copy(message=message).save(this)
            else job.copy(state="ERROR",stage="Failed",message=message).save(this)
        } finally { jobDir.deleteRecursively() }
    }

    private fun bundle(name:String,hash:String,file:File):File {
        if(file.isFile && file.inputStream().digest256()==hash)return file
        val temp=File(file.path+".part")
        assets.open(name).use { input->temp.outputStream().use {input.copyTo(it)} }
        check(temp.inputStream().digest256()==hash){"내장 파일 손상 · 설치기를 다시 받아 주세요."}
        android.system.Os.rename(temp.path,file.path)
        return file
    }

    private fun prepareManagedRuntime(): File {
        val stamp = runCatching {
            packageManager.getPackageInfo(packageName, 0).lastUpdateTime
        }.getOrDefault(BuildConfig.VERSION_CODE.toLong())
        val base = File(filesDir.canonicalFile, "engine-runtime")
        val marker = File(base, ".ready-$stamp")
        if (marker.isFile) return base
        base.deleteRecursively()
        base.mkdirs()
        val files = assets.list("engine") ?: error("엔진 에셋(assets/engine)이 비어 있습니다.")
        for (name in files) {
            assets.open("engine/$name").use { input ->
                File(base, name).outputStream().use { output -> input.copyTo(output) }
            }
        }
        marker.writeText("ok")
        return base
    }

    private fun computeMemoryLimitMb(): Int {
        val am = getSystemService(ActivityManager::class.java)
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        val totalMb = (memInfo.totalMem / (1024L * 1024L)).toInt()
        return when {
            totalMb >= 8000 -> 2560
            totalMb >= 5500 -> 1792
            else -> 1280
        }
    }

    private fun stageToKorean(stage: String): String = when (stage) {
        "ExtractIl2Cpp" -> "1/7 · 원본 게임 바이너리 추출 중..."
        "DownloadUnityLibs" -> "2/7 · Unity 라이브러리 확인/다운로드 중..."
        "Cpp2IL" -> "3/7 · 게임 구조 분석 중 (Cpp2IL, 약 30~60초)..."
        "Il2CppInterop" -> "4/7 · 모드 인터페이스 생성 중 (약 30~90초)..."
        "ExtractMod" -> "5/7 · 한국어 패치 준비 중..."
        "PatchApk" -> "6/7 · APK 패치 주입 중..."
        else -> "$stage 진행 중..."
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "한글패치 진행 상태", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_fg)
            .setContentTitle("한패 설치기")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    companion object {
        const val CHANNEL_ID = "kopatcher_progress"
        const val NOTIF_ID = 1001

    }
}
