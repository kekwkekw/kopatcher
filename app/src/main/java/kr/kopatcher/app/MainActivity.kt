package kr.kopatcher.app

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kr.kopatcher.app.engine.DiagnosticLog
import kr.kopatcher.app.engine.Job
import kr.kopatcher.app.engine.PatchWorkerService
import kr.kopatcher.app.model.*
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID

class MainActivity : ComponentActivity() {
    private var games by mutableStateOf(emptyList<GameUiState>())
    private var jobs by mutableStateOf(emptyMap<String,Job>())
    private val feeds:FeedSession by viewModels()
    private val channels=mutableStateMapOf<String,String>()
    private var receipts by mutableStateOf(emptyMap<String,String>())
    private var scan by mutableIntStateOf(0)
    private var busy by mutableStateOf(false)
    private var jobError by mutableStateOf<String?>(null)
    private var gameErrors by mutableStateOf(emptyMap<String, String>())
    private var launchWarning by mutableStateOf<GameUiState?>(null)
    private val canChange get()=!busy && jobError==null
    private var note by mutableStateOf("")
    private var progress by mutableStateOf("")
    private var legacy by mutableStateOf(false)
    private var recovery by mutableStateOf<GameUiState?>(null)
    private var pendingOverride by mutableStateOf<GameUiState?>(null)
    private var pendingContinueOverride by mutableStateOf<Pair<GameUiState, Job>?>(null)
    private var auto:String?=null
    private var requestedGame:String?=null
    private var foreground=false
    private var foregroundState by mutableStateOf(false)
    private var hasDiagLog by mutableStateOf(false)
    private var autoOpenedPatcherApk by mutableStateOf<String?>(null)
    private var installAllowed by mutableStateOf(false)
    private var observer:kotlinx.coroutines.Job?=null
    private var verify:kotlinx.coroutines.Job?=null
    private var pendingStartAfterPerm: GameUiState? = null
    private val notifPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        pendingStartAfterPerm?.let {
            pendingStartAfterPerm = null
            begin(it)
        }
    }

    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        autoOpenedPatcherApk=state?.getString("autoOpenedPatcherApk")
        setContent {
            MaterialTheme(colorScheme=lightColorScheme(primary=Color(0xff3651AA),background=Color(0xffF4F6FB))) {
                Surface(Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.background) {
                    launchWarning?.let { g ->
                        AlertDialog(onDismissRequest={launchWarning=null},title={Text("설치 출처 확인")},
                            text={Text("이 기기에서 만든 한글판인지 확인할 수 없습니다. 직접 설치하고 신뢰하는 앱만 실행하세요.")},
                            confirmButton={TextButton(onClick={
                                launchWarning=null
                                if(games.any{it.modded==g.modded})launchIntent(packageManager.getLaunchIntentForPackage(g.entry.targetPackage))
                            }){Text("실행")}},
                            dismissButton={TextButton(onClick={launchWarning=null}){Text("취소")}})
                    }
                    pendingOverride?.let { g ->
                        val warnings = g.overrideWarnings
                        AlertDialog(onDismissRequest={pendingOverride=null},title={Text(warnings.first().title)},
                            text={Text(warnings.joinToString("\n\n") { it.message })},
                            confirmButton={TextButton(enabled=canChange,onClick={
                                pendingOverride=null
                                begin(g)
                            }){Text("계속")}},
                            dismissButton={TextButton(onClick={pendingOverride=null}){Text("취소")}})
                    }
                    pendingContinueOverride?.let { (g, job) ->
                        val warnings = g.overrideWarnings
                        AlertDialog(onDismissRequest={pendingContinueOverride=null},title={Text(warnings.first().title)},
                            text={Text(warnings.joinToString("\n\n") { it.message })},
                            confirmButton={TextButton(enabled=canChange,onClick={
                                pendingContinueOverride=null
                                install(job)
                            }){Text("계속")}},
                            dismissButton={TextButton(onClick={pendingContinueOverride=null}){Text("취소")}})
                    }
                    recovery?.let { g->
                        val warnings = g.overrideWarnings.filter {
                            it.kind == OverrideKind.EXPIRED_FEED || it.kind == OverrideKind.UNITY_PATCH_DRIFT
                        }
                        AlertDialog(onDismissRequest={recovery=null},title={Text("한글판 복구")},
                            text={Text(buildString {
                                append("현재 원본과 검증된 모드 "+g.entry.version+"로 한글판을 다시 만듭니다. 손상된 모드 캐시는 다시 받습니다. 원본 게임, 설정과 서명 키는 삭제하지 않습니다. 설치 후 게임을 완전히 종료하고 재실행하세요.")
                                warnings.forEach { append("\n\n").append(it.message) }
                            })},
                            confirmButton={TextButton(enabled=canChange,onClick={
                                recovery=null
                                begin(g)
                            }){Text("복구 시작")}},
                            dismissButton={TextButton(onClick={recovery=null}){Text("취소")}})
                    }
                    Column(Modifier.systemBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp),
                        verticalArrangement=Arrangement.spacedBy(14.dp)) {
                        Text("한국어 패치",style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Bold)
                        patcherCard()
                        TextButton(enabled=!busy && games.isNotEmpty(),onClick={
                            note=""
                            refreshInstalled(true,"manual")
                        }){Text("업데이트 다시 확인")}
                        jobError?.let{
                            Text(it,color=Color(0xff913821))
                            OutlinedButton(enabled=!busy,onClick={observe(resume=true)}){Text("설치 상태 다시 확인")}
                        }
                        if(progress.isNotEmpty()){
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Text(progress,color=Color(0xff3651AA))
                        } else if(note.isNotEmpty()) Text(note,color=Color(0xff913821))
                        if(games.isEmpty() && note.isEmpty() && jobError==null) Text("설치 정보를 확인하고 있습니다.")
                        games.forEach { gameCard(it) }
                        if(legacy) Text("이전 설치기의 작업 기록을 보관했습니다. 새 설치에는 사용하지 않습니다.")
                        Text("업데이트 후 게임을 한 번 실행하세요. 실행 기록은 기기에만 저장됩니다. 패치기를 지우면 한글판 업데이트에 필요한 서명 키가 사라질 수 있습니다.",
                            style=MaterialTheme.typography.bodySmall)
                        if(hasDiagLog) TextButton(onClick={shareDiagnosticLog()}){Text("진단 로그 공유")}
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState:Bundle) {
        outState.putString("autoOpenedPatcherApk",autoOpenedPatcherApk)
        super.onSaveInstanceState(outState)
    }

    private fun shareDiagnosticLog() {
        lifecycleScope.launch {
            try {
                val exportFile=withContext(Dispatchers.IO){
                    DiagnosticLog.writeExportFile(this@MainActivity,games)
                }
                if(!foreground)return@launch
                if(exportFile==null){
                    note="공유할 진단 로그가 없습니다."
                    return@launch
                }
                val uri=FileProvider.getUriForFile(this@MainActivity,"$packageName.fileprovider",exportFile)
                val send=Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_STREAM,uri)
                    .putExtra(Intent.EXTRA_SUBJECT,"KoPatcher 진단 로그")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                launchIntent(Intent.createChooser(send,"진단 로그 공유"))
            }catch(e:Exception){
                if(e is CancellationException)throw e
                note="진단 로그를 공유할 수 없습니다."
            }
        }
    }

    private fun key(id:String)=FeedKey(id,channels[id] ?: ReleaseChannel.channel(this,id))

    private fun refreshInstalled(force:Boolean,reason:String){
        feeds.refresh(this,null,FeedKey.APP,force,reason)
        games.filter{it.source!=null || it.modded!=null}.forEach {
            feeds.refresh(this,it.entry,key(it.entry.id),force,reason)
        }
    }

    // One local invalidation at expiry. Leaving the screen open never polls the network.
    @Composable private fun expired(state:FeedState):Boolean {
        val end=state.app?.until ?: state.entry?.release?.expires ?: return false
        var due by remember(end,scan){mutableStateOf(state.expired)}
        LaunchedEffect(end,scan) {
            while(!state.expired)delay((end*1000-System.currentTimeMillis()).coerceAtLeast(1L))
            due=true
        }
        return due || state.expired
    }

    @Composable private fun status(state:FeedState,due:Boolean,label:String,retryEnabled:Boolean = !busy,retry:()->Unit){
        val stamp=remember(state.checked){
            if(state.checked<=0L)"확인 기록 없음"
            else "마지막 확인 "+SimpleDateFormat("yyyy.MM.dd HH:mm:ss",Locale.KOREA).format(Date(state.checked))
        }
        val message=when {
            state.checking -> "확인 중"
            state.error.isNotBlank() -> state.error
            due -> "배포 정보 만료"
            state.confirmed -> label
            else -> "확인 대기"
        }
        val warning=!state.checking && (state.error.isNotBlank() || due)
        Text(message+" · "+stamp,style=MaterialTheme.typography.bodySmall,
            color=if(warning)Color(0xff913821) else Color(0xff496187))
        if(warning) TextButton(enabled=retryEnabled,onClick=retry){Text("다시 시도")}
    }

    @Composable private fun patcherCard(){
        val feed=feeds[FeedKey.APP]
        val published=feed.app
        val dl=feeds.patcherDownload
        val due=expired(feed)
        Text("패치기  "+BuildConfig.VERSION_NAME+"     공개  "+(published?.version ?: "—"))
        val label=when {
            published==null -> "목록 확인 대기"
            !published.enabled -> "패치기 배포 일시 중지"
            published.newer -> "패치기 업데이트 가능"
            published.code==BuildConfig.VERSION_CODE.toLong() -> "패치기 최신 버전"
            else -> "공개판보다 높은 패치기 사용 중"
        }
        status(feed,due,label){feeds.refresh(this,null,FeedKey.APP,true,"retry")}
        val offer=published?.takeIf{it.newer && !due && feed.confirmed}
        val next=when(dl){
            is PatcherDownloadState.Running -> dl.target
            is PatcherDownloadState.Failed -> offer ?: dl.target
            else -> offer ?: return
        }
        Card(Modifier.fillMaxWidth()){
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("패치기 "+next.version+" 업데이트",fontWeight=FontWeight.Bold)
                Text(next.summary)
                when {
                    dl is PatcherDownloadState.Running -> {
                        val received=dl.received
                        val total=dl.total
                        LinearProgressIndicator(
                            progress={if(total>0L)(received.toFloat()/total.toFloat()).coerceIn(0f,1f) else 0f},
                            modifier=Modifier.fillMaxWidth())
                        Text("패치기 다운로드 중 (${received / (1024 * 1024)} / ${(total / (1024 * 1024)).coerceAtLeast(1)} MB)")
                    }
                    dl is PatcherDownloadState.Ready && dl.target==next -> {
                        LaunchedEffect(dl,foregroundState) {
                            if(foregroundState && foreground && autoOpenedPatcherApk!=dl.apk.path){
                                autoOpenedPatcherApk=dl.apk.path
                                openPatcherApk(dl, feed, published)
                            }
                        }
                        Button(enabled=canChange,onClick={openPatcherApk(dl, feed, published)}){Text("다운로드 완료 · 설치 열기")}
                    }
                    dl is PatcherDownloadState.Failed -> {
                        Text(dl.message,color=MaterialTheme.colorScheme.error)
                        Button(enabled=canChange && !feed.checking && next==published && next.newer,
                            onClick={upgrade(next)}){Text("다시 시도")}
                    }
                    else -> {
                        if(!installAllowed) Text("패치기에서 직접 업데이트하려면 이 앱의 설치 권한이 필요합니다. 설정 후 돌아와 ‘패치기 업데이트’를 누르세요.")
                        Button(enabled=canChange,onClick={upgrade(next)}){
                            Text(if(installAllowed)"패치기 업데이트" else "앱 설치 권한 설정")
                        }
                    }
                }
            }
        }
    }

    private fun selected(base:GameUiState):GameUiState {
        val feed=feeds[key(base.entry.id)]
        return base.copy(entry=feed.entry ?: base.entry.copy(unavailable="배포 정보 확인이 필요합니다."))
    }

    @Composable private fun gameCard(base:GameUiState) {
        val g=selected(base)
        val e=g.entry
        val record=jobs[e.id]
        val installed=record!=null && g.installed?.job==record.id
        val key=key(e.id)
        val channel=key.channel
        val feed=feeds[key]
        val due=expired(feed)
        val active=g.source!=null || g.modded!=null
        val gameCanChange = canChange && gameErrors[e.id] == null
        val ready = jobError == null && gameErrors[e.id] == null && g.blocked == null && e.release?.channel == channel
        val candidate=record?.takeIf{ready && it.eligible(g) && it.channel==channel}
        var valid by remember(candidate,scan){mutableStateOf<Boolean?>(null)}
        LaunchedEffect(candidate,scan,busy){
            // Only the handoff to the installer needs the full APK digest.
                if(candidate!=null && !busy)valid=withContext(Dispatchers.IO){
                    val file=candidate.apk(this@MainActivity)
                    file.isFile && file.length()>0
                }
        }
        val canContinue=candidate!=null && valid==true
        Card(colors=CardDefaults.cardColors(containerColor=Color.White),modifier=Modifier.fillMaxWidth()){
            Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text(e.name,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
                gameErrors[e.id]?.let { Text(it, color = Color(0xff913821)) }
                Text("원본  "+(g.source?.versionName ?: "미설치")+"     한글판  "+(g.modded?.versionName ?: "미설치"))
                if(active){
                    val available=e.release?.version ?: "—"
                    val label=if(e.release==null || feed.confirmed)"제공" else "이전 확인"
                    val installedMod=when {
                        g.installed?.legacyGCMod==true -> "GCMod "+g.installed.version
                        g.modded==null -> "—"
                        else -> g.installed?.version ?: "확인 불가"
                    }
                    Text("설치 모드  $installedMod     $label  $available")
                    receipts[e.id]?.let{Text(it,style=MaterialTheme.typography.bodyMedium,color=Color(0xff334566))}
                }
                if(g.modded!=null){
                    OutlinedButton(modifier=Modifier.fillMaxWidth(),enabled=gameCanChange,onClick={
                        if(g.signature==Signature.MATCH)launchIntent(packageManager.getLaunchIntentForPackage(e.targetPackage))
                        else launchWarning=g
                    }){Text("한글판 실행")}
                }
                if(active){
                    status(feed,due,if(g.current)"제공 버전과 일치" else "목록 확인 완료",gameCanChange){
                        feeds.refresh(this@MainActivity,base.entry,key,true,"retry")
                    }
                    if (!canContinue && record?.state != "RUNNING")
                        g.sourceAdvisory?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Color(0xff3651AA)) }
                    if(e.release!=null && !g.current && feed.confirmed && e.release.enabled)
                        Text(e.release.summary,style=MaterialTheme.typography.bodySmall)
                    if(e.release==null && e.modAsset.isNotEmpty() && channel=="stable")
                        Text("기존 내장판 · 신규 지원 검토 중",style=MaterialTheme.typography.bodySmall)
                }
                if(!active || !feed.checking && g.blocked!=null)
                    Text(if(channel=="beta" && feed.error=="공개 목록 없음" && e.release==null)
                        "공개된 시험판이 없습니다. 아래에서 안정판으로 전환하세요."
                    else g.blocked.orEmpty(),color=Color(0xff913821))
                when {
                    record?.state=="RUNNING" -> {LinearProgressIndicator(Modifier.fillMaxWidth());Text(record.message)}
                    record?.state=="ERROR" && record.plan==e.identity && record.channel==channel -> Text(record.message,color=Color(0xff913821))
                    canContinue -> Text(if(candidate.message=="설치 준비 완료")"설치 파일 준비 완료 · 설치 대기" else candidate.message+" · 이전 설치 파일 보존",color=Color(0xff3651AA))
                    candidate!=null -> Text(if(valid==null)"설치 파일 확인 중" else "설치 파일이 없습니다. 다시 만들어 주세요.")
                    installed && !g.current && ready -> Text("설치 후 원본 또는 모드가 변경됐습니다.")
                    record?.state=="READY" && !installed && ready && !g.current -> Text("현재 원본과 모드로 다시 만들어 주세요.")
                }
                if(canContinue && due)
                    Text("배포 정보가 만료됐습니다. 갱신이 어려우면 이전 승인본으로 만든 설치 파일을 사용할 수 있습니다.",color=Color(0xff913821))
                if(canContinue && !installAllowed)
                    Text("설치 파일이 준비됐습니다. 이 앱의 설치 권한을 허용한 뒤 돌아와 ‘설치 계속’을 누르세요.")
                if(canContinue) Button(modifier=Modifier.fillMaxWidth(),enabled=gameCanChange && !feed.checking,onClick={
                    when {
                        !installAllowed -> install(candidate)
                        g.overrideWarnings.isNotEmpty() -> pendingContinueOverride = g to candidate
                        else -> install(candidate)
                    }
                }){
                    Text(when {
                        !installAllowed -> "앱 설치 권한 설정"
                        due -> "이전 승인본으로 설치 계속"
                        else -> "설치 계속"
                    })
                }
                if(ready && !feed.checking && record?.state!="RUNNING" && (candidate==null || valid!=null)){
                    if(g.current && !canContinue)
                        TextButton(enabled=gameCanChange,onClick={recovery=g}){Text("한글판 복구")}
                    else if(!canContinue)
                        Button(modifier=Modifier.fillMaxWidth(),enabled=gameCanChange,onClick={
                            if(g.overrideWarnings.isNotEmpty())pendingOverride=g else begin(g)
                        }){Text(g.action)}
                    else if(g.modded!=null)
                        TextButton(enabled=gameCanChange,onClick={recovery=g}){Text("한글판 다시 만들기")}
                }
                if(active) TextButton(enabled=gameCanChange,onClick={
                    val next=if(channel=="stable")"beta" else "stable"
                    getSharedPreferences("channels",0).edit().putString(e.id,next).apply()
                    channels[e.id]=next
                    feeds.refresh(this@MainActivity,base.entry,FeedKey(e.id,next),true,"channel")
                }){ Text(if(channel=="stable")"안정 채널 · 시험판으로 전환" else "시험 채널 · 안정판으로 전환") }
                if(e.vpnHint.isNotBlank() && g.source!=null)Text(e.vpnHint,style=MaterialTheme.typography.bodySmall)
            }
        }
    }
    private fun upgrade(next:PatcherRelease) {
        if(!canChange || !foreground)return
        if(!canInstall()){
            launchIntent(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:$packageName")))
            return
        }
        note=""
        autoOpenedPatcherApk=null
        feeds.startPatcherDownload(this,next)
    }
    private fun openPatcherApk(dl: PatcherDownloadState.Ready, feed: FeedState, published: PatcherRelease?) {
        if (dl.apk.isFile && dl.apk.length() == dl.target.size && !feed.checking && feed.confirmed &&
            published == dl.target && dl.target.newer && PatcherUpdate.cached(this).app == dl.target) {
            openInstaller(dl.apk)
        } else {
            feeds.clearPatcherDownload()
            note = "패치기 설치 파일이 변경되었거나 만료되었습니다. 업데이트를 다시 확인해 주세요."
        }
    }
    private fun openInstaller(file:File){
        val uri=FileProvider.getUriForFile(this,"$packageName.fileprovider",file)
        launchIntent(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }
    private fun launchIntent(intent:Intent?) {
        runCatching{startActivity(checkNotNull(intent))}.onFailure{note="열 수 없습니다. 앱과 권한을 확인해 주세요."}
    }
    override fun onResume(){
        super.onResume()
        foreground=true
        foregroundState=true
        installAllowed=canInstall()
        observe(resume=true)
    }
    override fun onPause(){
        foreground=false
        foregroundState=false
        auto=null
        requestedGame=null
        observer?.cancel()
        progress=""
        val old=verify
        verify=null
        old?.cancel()
        super.onPause()
    }

    // A cancelled IO call may finish after returning from settings or starting a new job.
    private fun verifyInForeground(message:String,block:suspend CoroutineScope.()->Unit){
        busy=true
        note=""
        progress=message
        val task=lifecycleScope.launch(start=CoroutineStart.LAZY) {
            try { block() }
            finally {
                if(verify===coroutineContext[kotlinx.coroutines.Job]){
                    verify=null
                    progress=""
                    busy=false
                }
            }
        }
        verify=task
        task.start()
    }

    private fun inspect(id:String):GameUiState {
        val base=GameCatalogLoader.loadBundled(this).single { it.id==id }
        val entry=ReleaseChannel.resolve(this,base,ReleaseChannel.channel(this,id))
        return GameCatalogLoader.inspectInstalled(this,listOf(entry)).single()
    }

    private fun begin(g:GameUiState) {
        if(!canChange || !foreground || gameErrors[g.entry.id]!=null)return
        val key=key(g.entry.id)
        val current=games.find{it.entry.id==g.entry.id}?.let(::selected)
        if(feeds[key].checking || g!=current || g.blocked!=null || g.entry.release?.channel!=key.channel){
            note="설치 정보가 변경됐습니다. 확인 후 다시 선택하세요."
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !getSharedPreferences("ui_prefs", 0).getBoolean("notif_prompted", false)) {
            getSharedPreferences("ui_prefs", 0).edit().putBoolean("notif_prompted", true).apply()
            pendingStartAfterPerm = g
            notifPermLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        startPatchNow(g)
    }

    private fun startPatchNow(g: GameUiState) {
        val id=UUID.randomUUID().toString()
        busy=true;note="";auto=id;requestedGame=g.entry.id
        try {
            startForegroundService(Intent(this,PatchWorkerService::class.java)
                .putExtra("game",g.entry.id).putExtra("dll",g.entry.dllSha).putExtra("appName",g.entry.targetAppName)
                .putExtra("plan",g.entry.identity).putExtra("channel",ReleaseChannel.channel(this,g.entry.id))
                .putExtra("targetUpdated",g.modded?.updated ?: -1L).putExtra("updated",g.source!!.updated).putExtra("id",id))
            observe()
        } catch(t:Exception){busy=false;auto=null;note="작업을 시작할 수 없습니다. ${t.message}"}
    }

    private fun observe(resume:Boolean=false){
        observer?.cancel()
        observer=lifecycleScope.launch {
            try {
                busy=true
                val c=this@MainActivity
                val entries=withContext(Dispatchers.IO){GameCatalogLoader.loadBundled(c)}
                val issued=auto
                val requested=requestedGame
                var wait=0
                var scanned=false
                while(isActive && foreground){
                    val (snapshot,logAvailable)=withContext(Dispatchers.IO){
                        Job.snapshot(c,entries) to File(filesDir,"last_patch.log").isFile
                    }
                    hasDiagLog=logAvailable
                    val (records,alive,error)=snapshot
                    jobError=error
                    gameErrors=snapshot.gameErrors
                    if(error==null && !scanned && issued!=null && records[requested]?.id!=issued && !alive && wait++<40){
                        delay(350)
                        continue
                    }
                    if(!scanned || !alive){
                        val (local,history)=withContext(Dispatchers.IO){
                            val list=GameCatalogLoader.inspectInstalled(c,entries)
                                .sortedByDescending{(if(it.source!=null)4 else 0)+(if(it.modded!=null)2 else 0)}
                            list to list.mapNotNull{g->RuntimeReceipt.describe(c,g)?.let{g.entry.id to it}}.toMap()
                        }
                        games=local
                        receipts=history
                        if (!alive) withContext(Dispatchers.IO) { Job.reclaimStorage(c, entries, local) }
                        entries.forEach{channels[it.id]=ReleaseChannel.channel(c,it.id)}
                        scan++
                        Log.i("KoRefresh","local packages, jobs and receipts read")
                        if(resume && !scanned)refreshInstalled(false,"resume")
                        scanned=true
                    }
                    jobs=records
                    if(alive){delay(550);continue}
                    if(error==null && snapshot!=withContext(Dispatchers.IO){Job.snapshot(c,entries)})continue
                    legacy=records.isEmpty() && (File(filesDir,"gen2-job.json").exists() || File(filesDir,"patch_status.json").exists())
                    auto=null;requestedGame=null
                    busy=false
                    val terminal=records[requested]
                    if(error!=null)break
                    if(issued!=null && terminal?.id!=issued)
                        note="새 설치 파일을 만들지 못했습니다. 게임 카드에서 작업 상태를 확인하세요."
                    if(issued!=null && terminal?.id==issued && eligibleNow(terminal) && canInstall()) {
                        // If the feed expired during assembly, leave the APK ready for explicit continuation.
                        val release=feeds[key(terminal.game)].entry?.release
                        if(release!=null && !terminal.expiredDuringBuild(release))
                            install(terminal, justCompleted = true)
                    }
                    break
                }
            }catch(t:Exception){
                if(t is CancellationException)throw t
                auto=null;requestedGame=null;busy=false;jobError="설치 상태를 확인하지 못했습니다. 다시 시도하세요."
            }
        }
    }

    private fun eligibleNow(job:Job):Boolean {
        val key=key(job.game)
        return job.channel==key.channel && !feeds[key].checking && gameErrors[job.game]==null &&
            job.eligible(games.find{it.entry.id==job.game}?.let(::selected))
    }

    private fun canInstall()=packageManager.canRequestPackageInstalls()
    private fun install(job: Job, justCompleted: Boolean = false) {
        if(!canChange || !foreground || !eligibleNow(job))return
        if(!canInstall()){
            launchIntent(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:$packageName")))
            return
        }
        verifyInForeground("설치 파일을 확인하고 있습니다.") {
            try {
                val file=job.apk(this@MainActivity)
                val selectedGame=selected(games.single{it.entry.id==job.game})
                withContext(Dispatchers.IO){
                    val fastMatch = justCompleted && file.isFile && job.apkSize > 0L &&
                        file.length() == job.apkSize && file.lastModified() == job.apkMtime
                    if (!fastMatch) {
                        check(job.validFile(this@MainActivity))
                        BuildStamp.verify(this@MainActivity,file,selectedGame,job.id)
                    }
                    // After the expensive file checks, re-read only this game's live state.
                    val current=inspect(job.game)
                    check(Job.read(this@MainActivity,job.game)==job &&
                        job.channel==ReleaseChannel.channel(this@MainActivity,job.game) &&
                        !Job.alive(this@MainActivity) && job.eligible(current))
                }
                if(foreground && verify===coroutineContext[kotlinx.coroutines.Job]){
                    check(eligibleNow(job))
                    note=""
                    openInstaller(file)
                }
            } catch(t:Exception){
                if(t is CancellationException)throw t
                ensureActive()
                note="설치 파일 또는 게임 구성이 변경됐습니다. 업데이트를 확인하고 다시 만들어 주세요."
                scan++
            }
        }
    }
}
