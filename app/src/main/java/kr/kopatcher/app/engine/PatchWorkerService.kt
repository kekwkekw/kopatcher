package kr.kopatcher.app.engine

import android.app.ActivityManager
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import kr.kopatcher.app.BuildConfig
import kr.kopatcher.app.MainActivity
import kr.kopatcher.app.R
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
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
        translatedArm: Boolean,
    ): Int

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        startForeground(NOTIF_ID, buildNotification("설치 파일 준비 중"))
        if (intent == null) {
            if (!running.get()) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
            return START_NOT_STICKY
        }
        if (!running.compareAndSet(false, true)) return START_NOT_STICKY

        val gameId=intent.getStringExtra("game") ?: ""
        val id=intent.getStringExtra("id") ?: ""
        thread(name="KoPatcherWorker") {
          try {
            Job.lock(this).use { channel ->
              // The UI may be reading records for this very start. Wait for its brief
              // snapshot instead of silently dropping the user's request.
              channel.lock().use {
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

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
        Process.killProcess(Process.myPid())
    }

    private fun runJob(job:Job) {
        val gameId=job.game
        var gameName=gameId
        val baseFilesDir=filesDir.canonicalFile
        val jobDir=File(baseFilesDir,"work/$gameId")
        val signedApk=job.apk(this)
        val logOut=File(baseFilesDir,"last_patch.log")
        val watching=AtomicBoolean(true)
        var watcher:Thread?=null
        fun finishWatching(){
            synchronized(watching){watching.set(false)}
            watcher?.join()
        }
        val previous=Job.read(this,gameId)
        val wl = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KoPatcher:PatchWorker").apply {
                setReferenceCounted(false)
                acquire(20L * 60L * 1000L)
            }
        try {
                job.save(this,previous)
                val base=GameCatalogLoader.loadBundled(this).single{it.id==gameId}
                gameName=base.name
                require(job.channel in listOf("stable","beta"))
                val entry=ReleaseChannel.resolve(this,base,job.channel)
                check(job.appName==entry.targetAppName){"앱 이름이 바뀌었습니다. 다시 만들어 주세요."}
                fun inspect(selected:GameEntry):GameUiState {
                    check(selected.identity==job.plan && selected.dllSha==job.dll){"모드 구성이 변경되었습니다. 다시 확인해 주세요."}
                    val state=GameCatalogLoader.inspectInstalled(this,listOf(selected)).single()
                    check((state.modded?.updated ?: -1L)==job.targetUpdated){"설치 상태가 변경되었습니다."}
                    check(state.blocked==null){state.blocked.orEmpty()}
                    check(state.source?.updated==job.sourceUpdated){"원본 또는 모드가 바뀌었습니다. 다시 시도해 주세요."}
                    return state
                }
                val game=inspect(entry)
                logOut.writeText("Job ${job.id} · $gameId\n")
                val source=checkNotNull(game.source)
                val sourcePackage=entry.sourcePackage
                val sourceApkPath=source.sourceApkPath
                val targetPackage=entry.targetPackage
                val targetAppName=entry.targetAppName
                val removeOtherAbis=entry.removeOtherAbis
                job.discardWork(this)
                check(jobDir.mkdirs())
                signedApk.parentFile!!.mkdirs()
                // Keep the prior output until the replacement has passed verification.
                val prevOutputBytes = previous?.takeIf { it.state == "READY" }?.apk(this)?.takeIf { it.isFile }?.length() ?: 0L
                JobDiagnostics.requireSpace(baseFilesDir.usableSpace, File(sourceApkPath).length(), prevOutputBytes, isManagedRuntimeReady())
                val managedDir=prepareManagedRuntime()
                val cacheDir=File(baseFilesDir,"cache").apply{mkdirs()}
                val unityCacheDir=File(cacheDir,"unity-libs").apply{mkdirs()}
                UnityDownloadWatch.discardInterrupted(unityCacheDir)
                val loaderZip=bundle(entry.loaderAsset,entry.loaderSha,File(cacheDir,"loader-"+entry.loaderSha+".zip"))
                val modZip=if(entry.release!=null){
                    job.copy(stage="Download",message="모드 "+entry.version+" 다운로드 및 검증 중").save(this,previous)
                    updateNotification("모드 다운로드 및 검증 중")
                    ReleaseChannel.fetch(this,entry)
                }else bundle(entry.modAsset,entry.modSha,File(cacheDir,"mod-"+entry.modSha+".zip"))
                val canonicalSourceApk = File(sourceApkPath).canonicalPath
                val unityVersion = source.unity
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
                    val guard=if(runCatching{isEngineProcess()}.getOrDefault(false))UnityDownloadWatch(unityCacheDir) else null
                    fun stage()=runCatching{stageFile.readText().trim()}.getOrNull()
                    while (watching.get()) {
                        if (stageFile.isFile) {
                            val s = stage().orEmpty()
                            if (s.isNotEmpty() && s != lastStage) {
                                val label = stageToKorean(s)
                                // A failed progress write (e.g. ENOSPC) must not kill the worker.
                                if(runCatching{job.copy(stage=s,message=label).save(this@PatchWorkerService,previous)}.isSuccess){
                                    lastStage=s
                                    updateNotification("$gameName: $label")
                                }
                            }
                            if(guard!=null && s==UnityDownloadWatch.STAGE)synchronized(watching){
                                if(watching.get())guard.poll(SystemClock.uptimeMillis(),::stage,{stalled->
                                    val mark=if(stalled)job.copy(stage=UnityDownloadWatch.TIMED_OUT,message=UnityDownloadWatch.MESSAGE)
                                             else job.copy(stage=s,message=stageToKorean(s))
                                    runCatching{mark.save(this@PatchWorkerService,previous)}
                                }){
                                    // The managed call has no body cancellation token. Only terminate
                                    // this isolated worker, never the UI or an unrelated process.
                                    stopForeground(STOP_FOREGROUND_REMOVE)
                                    stopSelf()
                                    Process.killProcess(Process.myPid())
                                }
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
                val memLimitMb = computeMemoryLimitMb(logOut)
                val exitCode = runCoreClrEngine(
                    managedDir.canonicalPath,
                    File(applicationInfo.nativeLibraryDir).canonicalPath,
                    requestFile.canonicalPath,
                    classLoader,
                    memLimitMb,
                    // The bundled CoreCLR only ships for ARM64. Some Android
                    // virtual devices run it via an x86 native bridge.
                    Build.SUPPORTED_ABIS.any { it == "x86_64" || it == "x86" },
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
                logOut.appendText(combined)

                val resultFile = File(jobDir, "result.json")
                if (exitCode != 0 || !unsignedApk.isFile) {
                    val errDetail = if (resultFile.isFile) {
                        runCatching { JSONObject(resultFile.readText()).optString("Error") }.getOrDefault("")
                    } else {
                        "엔진 종료 코드: $exitCode"
                    }
                    error(errDetail.ifBlank { "패치 엔진 실패 (code=$exitCode)" })
                }
                runCatching { Job.deleteTreeSafe(File(jobDir, "gen")) }
                runCatching { Job.deleteTreeSafe(File(jobDir, "deployment")) }

                job.copy(stage="SignApk",message="7/7 · 서명과 설치 파일 확인 중").save(this,previous)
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

                // Verify the produced file against the inputs we used, then refresh the
                // selected release and installed packages once before publishing READY.
                BuildStamp.verify(this,signedApk,game,job.id)
                val sha=signedApk.inputStream().digest256()
                val latest=ReleaseChannel.resolve(this,base,job.channel)
                check(latest.release?.enabled != false) { "모드 배포 상태가 변경되었습니다." }
                if (latest.version != entry.version) {
                    throw IllegalStateException("빌드 도중 새 모드(${latest.version})가 공개됐습니다.")
                }
                check(inspect(latest).source?.versionCode==source.versionCode){"원본 버전이 변경되었습니다."}
                job.copy(state="READY",stage="Ready",message="설치 준비 완료",apkSha=sha,
                    apkSize=signedApk.length(),apkMtime=signedApk.lastModified()).save(this)
                if(previous!=null && previous.id!=job.id)runCatching{previous.apk(this).delete()}
                postResultNotification("$gameName 한글판 준비 완료", "탭해서 설치를 계속하세요.")
        } catch(t:Throwable) {
            finishWatching()
            runCatching { logOut.appendText(t.stackTraceToString()) }
            val stage=runCatching{File(jobDir,"stage.txt").readText().trim()}.getOrNull()
            val message=JobDiagnostics.message(stage,t.toString())
            job.finishFailure(this,previous,message){
                GameCatalogLoader.loadBundled(this).single{it.id==gameId}
            }
            postResultNotification("$gameName 한글판 만들기 실패", message)
        } finally {
            if (wl.isHeld) runCatching { wl.release() }
            job.discardWork(this)
        }
    }

    private fun bundle(name:String,hash:String,file:File):File {
        if(file.isFile && file.inputStream().digest256()==hash)return file
        val temp=File(file.path+".part")
        try {
            assets.open(name).use { input->temp.outputStream().use {input.copyTo(it)} }
            check(temp.inputStream().digest256()==hash){"내장 파일 손상 · 설치기를 다시 받아 주세요."}
            android.system.Os.rename(temp.path,file.path)
        }finally{temp.delete()}
        return file
    }

    private fun managedRuntimeMarker(base: File): File {
        val stamp = runCatching {
            packageManager.getPackageInfo(packageName, 0).lastUpdateTime
        }.getOrDefault(BuildConfig.VERSION_CODE.toLong())
        return File(base, ".ready-$stamp")
    }

    private fun isManagedRuntimeReady(): Boolean =
        managedRuntimeMarker(File(filesDir.canonicalFile, "engine-runtime")).isFile

    private fun prepareManagedRuntime(): File {
        val base = File(filesDir.canonicalFile, "engine-runtime")
        val marker = managedRuntimeMarker(base)
        if (marker.isFile) return base
        val files = assets.list("engine").orEmpty()
        check(files.isNotEmpty() && "KoPatcher.Engine.dll" in files) { "엔진 에셋(assets/engine)이 비어 있습니다." }
        base.deleteRecursively()
        base.mkdirs()
        for (name in files) {
            assets.open("engine/$name").use { input ->
                File(base, name).outputStream().use { output -> input.copyTo(output) }
            }
        }
        val tmp = File(base, marker.name + ".tmp")
        try {
            FileOutputStream(tmp).use { it.write("ok".toByteArray()); it.fd.sync() }
            android.system.Os.rename(tmp.path, marker.path)
        } finally {
            tmp.delete()
        }
        return base
    }

    private fun isEngineProcess():Boolean {
        val name=if(Build.VERSION.SDK_INT>=28) Application.getProcessName()
            else getSystemService(ActivityManager::class.java).runningAppProcesses
                ?.firstOrNull{it.pid==Process.myPid()}?.processName
        return name==packageName+":engine"
    }

    private fun computeMemoryLimitMb(logOut: File): Int {
        val am = getSystemService(ActivityManager::class.java)
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        val totalMb = (memInfo.totalMem / (1024L * 1024L)).toInt()
        val availMb = (memInfo.availMem / (1024L * 1024L)).toInt()
        val memLimitMb = JobDiagnostics.computeMemoryLimitMb(totalMb, availMb)
        logOut.appendText("Memory: total=${totalMb}MB avail=${availMb}MB limit=${memLimitMb}MB\n")
        return memLimitMb
    }

    private fun stageToKorean(stage: String): String = when (stage) {
        "ExtractIl2Cpp" -> "1/7 · 원본 게임 바이너리 추출 중..."
        "DownloadUnityLibs" -> "2/7 · Unity 라이브러리 확인/다운로드 중..."
        "Cpp2IL" -> "3/7 · 게임 구조 분석 중 · 기기에 따라 몇 분 걸릴 수 있습니다."
        "Il2CppInterop" -> "4/7 · 모드 인터페이스 생성 중 · 기기에 따라 몇 분 걸릴 수 있습니다."
        "ExtractMod" -> "5/7 · 한국어 패치 준비 중..."
        "PatchApk" -> "6/7 · APK 패치 주입 중..."
        else -> "$stage 진행 중..."
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "한글패치 진행 상태", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RESULT_ID, "한글패치 완료 알림", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    private fun postResultNotification(title: String, text: String) {
        try {
            val pending = PendingIntent.getActivity(
                this, 0, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = Notification.Builder(this, CHANNEL_RESULT_ID)
                .setSmallIcon(R.drawable.ic_launcher_fg)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(pending)
                .build()
            getSystemService(NotificationManager::class.java).notify(NOTIF_RESULT_ID, notification)
        } catch (_: SecurityException) {}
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
        // Progress is still available in the app if notifications are denied.
        try { nm.notify(NOTIF_ID, buildNotification(text)) }catch(_:SecurityException){}
    }

    companion object {
        const val CHANNEL_ID = "kopatcher_progress"
        const val NOTIF_ID = 1001
        const val CHANNEL_RESULT_ID = "kopatcher_result"
        const val NOTIF_RESULT_ID = 1002

    }
}
