package kr.kopatcher.app

import android.content.Intent
import android.os.Bundle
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
import kr.kopatcher.app.engine.Job
import kr.kopatcher.app.engine.PatchWorkerService
import kr.kopatcher.app.model.*
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID

class MainActivity : ComponentActivity() {
    private var games by mutableStateOf(emptyList<GameUiState>())
    private var jobs by mutableStateOf(emptyMap<String,Job>())
    private var notices by mutableStateOf(emptyMap<String,String>())
    private var busy by mutableStateOf(false)
    private var note by mutableStateOf("")
    private var legacy by mutableStateOf(false)
    private var patcher by mutableStateOf<PatcherRelease?>(null)
    private var updateNote by mutableStateOf("")
    private var recovery by mutableStateOf<GameUiState?>(null)
    private var auto:String?=null
    private var requestedGame:String?=null
    private var foreground=false
    private var observer:kotlinx.coroutines.Job?=null
    private var verify:kotlinx.coroutines.Job?=null

    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        setContent {
            MaterialTheme(colorScheme=lightColorScheme(primary=Color(0xff3651AA),background=Color(0xffF4F6FB))) {
                Surface(Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.background) {
                    recovery?.let { g->
                        AlertDialog(onDismissRequest={recovery=null},title={Text("한글판 복구")},
                            text={Text("현재 원본과 검증된 모드 "+g.entry.version+"로 한글판을 다시 만듭니다. 손상된 모드 캐시는 다시 받습니다. 원본 게임, 설정과 서명 키는 삭제하지 않습니다. 설치 후 게임을 완전히 종료하고 재실행하세요.")},
                            confirmButton={TextButton(enabled=!busy,onClick={
                                recovery=null
                                games.firstOrNull{it.entry.id==g.entry.id && it.entry.identity==g.entry.identity}?.let{begin(it)}
                            }){Text("복구 시작")}},
                            dismissButton={TextButton(onClick={recovery=null}){Text("취소")}})
                    }
                    Column(Modifier.systemBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp),
                        verticalArrangement=Arrangement.spacedBy(14.dp)) {
                        Text("한국어 패치",style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Bold)
                        Text("설치기 ${BuildConfig.VERSION_NAME}  ·  게임별 업데이트",color=Color(0xff496187))
                        val next=patcher
                        if(next?.newer==true) {
                            Card(Modifier.fillMaxWidth()){
                                Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                                    Text("패치기 "+next.version+" 업데이트",fontWeight=FontWeight.Bold)
                                    Text(next.summary)
                                    Button(enabled=!busy,onClick={upgrade(next)}){Text("패치기 업데이트")}
                                }
                            }
                        } else if(updateNote.isNotBlank()) Text(updateNote,style=MaterialTheme.typography.bodySmall)
                        else if(next!=null)Text(if(!next.enabled)"패치기 배포 일시 중지" else if(next.code==BuildConfig.VERSION_CODE.toLong())"패치기 최신 버전" else "공개판보다 높은 패치기 사용 중",style=MaterialTheme.typography.bodySmall)
                        if(note.isNotEmpty()) Text(note,color=Color(0xff913821))
                        if(games.isEmpty() && note.isEmpty()) Text("설치 정보를 확인하고 있습니다.")
                        games.forEach { gameCard(it) }
                        if(legacy) Text("이전 설치기의 작업 기록을 보관했습니다. 새 설치에는 사용하지 않습니다.")
                        Text("업데이트 후 게임을 한 번 실행하세요. 실행 기록은 기기에만 저장됩니다. 패치기를 지우면 한글판 업데이트에 필요한 서명 키가 사라질 수 있습니다.",
                            style=MaterialTheme.typography.bodySmall)
                        TextButton(enabled=!busy,onClick={note="";observe(true)}){Text("업데이트 다시 확인")}
                    }
                }
            }
        }
    }

    @Composable private fun gameCard(g:GameUiState) {
        val e=g.entry
        val record=jobs[e.id]
        val installed=record!=null && g.installed?.job==record.id
        val channel=ReleaseChannel.channel(this,e.id)
        val canContinue=record?.eligible(g)==true && record.channel==channel && record.apk(this).isFile
        Card(colors=CardDefaults.cardColors(containerColor=Color.White),modifier=Modifier.fillMaxWidth()){
            Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text(e.name,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
                Text("원본  ${g.source?.versionName ?: "미설치"}     한글판  ${g.modded?.versionName ?: "미설치"}")
                val available=if(e.unavailable!=null)"확인 중" else e.version
                Text("설치 모드  ${g.installed?.version ?: if(g.modded==null)"—" else "확인 불가"}     제공  $available")
                RuntimeReceipt.describe(this@MainActivity,g)?.let{ Text(it,style=MaterialTheme.typography.bodyMedium,color=Color(0xff334566)) }
                if(e.release!=null && !g.current) Text(e.release.summary,style=MaterialTheme.typography.bodySmall)
                notices[e.id]?.takeIf{it.isNotBlank()}?.let{Text(it,color=Color(0xff80520A))}
                if(e.release==null && e.modAsset.isNotEmpty()) Text("기존 내장판 · 신규 지원 검토 중",style=MaterialTheme.typography.bodySmall)
                if(g.blocked!=null)Text(g.blocked.orEmpty(),color=Color(0xff913821))
                when {

                    record?.state=="RUNNING" -> {LinearProgressIndicator(Modifier.fillMaxWidth());Text(record.message)}
                    record?.state=="ERROR" && record.plan==e.identity -> Text(record.message,color=Color(0xff913821))
                    canContinue -> Text(if(record?.message=="설치 준비 완료")"설치 파일 준비 완료 · 설치 대기" else record?.message.orEmpty()+" · 이전 설치 파일 보존",color=Color(0xff3651AA))
                    installed && !g.current && g.blocked==null -> Text(g.action+"가 필요합니다.")
                    record?.state=="READY" && !g.current && g.blocked==null -> Text("현재 원본과 모드로 다시 만들어 주세요.")
                    g.current -> Text("제공 버전과 일치",color=Color(0xff16705a))
                }
                if(g.modded!=null){
                    OutlinedButton(modifier=Modifier.fillMaxWidth(),onClick={
                        launchIntent(packageManager.getLaunchIntentForPackage(e.targetPackage))
                    }){Text("한글판 실행")}
                }
                if(canContinue) Button(modifier=Modifier.fillMaxWidth(),enabled=!busy,onClick={install(record!!)}){
                    Text(if(canInstall())"설치 계속" else "앱 설치 권한 설정")
                }
                if(g.blocked==null){
                    if(canContinue || g.current || record?.state=="ERROR" && g.modded!=null) TextButton(enabled=!busy,onClick={recovery=g}){Text("한글판 복구")}
                    else Button(modifier=Modifier.fillMaxWidth(),enabled=!busy,onClick={begin(g)}){Text(g.action)}
                }
                if(g.source!=null) TextButton(enabled=!busy,onClick={
                    getSharedPreferences("channels",0).edit().putString(e.id,if(channel=="stable")"beta" else "stable").commit()
                    observe(true)
                }){ Text(if(channel=="stable")"안정 채널 · 시험판 확인" else "시험 채널 · 안정판으로 전환") }
                if(e.vpnHint.isNotBlank() && g.source!=null)Text(e.vpnHint,style=MaterialTheme.typography.bodySmall)
            }
        }
    }
    private fun upgrade(next:PatcherRelease) {
        if(busy || !foreground)return
        if(!canInstall()){
            launchIntent(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:$packageName")))
            return
        }
        busy=true
        note="패치기 다운로드 및 서명 확인 중"
        verify=lifecycleScope.launch {
            try {
                val apk=withContext(Dispatchers.IO){PatcherUpdate.download(this@MainActivity,next)}
                note=""
                if(foreground)openInstaller(apk)
            }catch(e:Exception){
                if(e is CancellationException)throw e
                note=if(e is java.io.IOException)"패치기 다운로드 실패 · 연결과 저장 공간을 확인한 뒤 다시 시도하세요."
                    else "패치기 검증 실패 · 기존 설치를 유지합니다. 업데이트를 다시 확인하세요."
            }finally{busy=false}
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
    override fun onResume(){ super.onResume();foreground=true;observe() }
    override fun onPause(){ foreground=false;auto=null;requestedGame=null;observer?.cancel();verify?.cancel();super.onPause() }

    private fun inspect():List<GameUiState>{
        val entries=GameCatalogLoader.loadBundled(this).map{ ReleaseChannel.resolve(this,it,ReleaseChannel.channel(this,it.id)) }
        return GameCatalogLoader.inspectInstalled(this,entries)
            .sortedByDescending{(if(it.source!=null)4 else 0)+(if(it.modded!=null)2 else 0)}
    }

    private fun begin(g:GameUiState) {
        if(busy || g.blocked!=null)return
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

    private fun observe(force:Boolean=false){
        observer?.cancel()
        observer=lifecycleScope.launch {
            try {
                busy=true
                val entries=GameCatalogLoader.loadBundled(this@MainActivity)
                val issued=auto
                val requested=requestedGame
                var wait=0
                var checked=false
                while(isActive && foreground){
                    val (records,alive)=withContext(Dispatchers.IO) {
                        val c=this@MainActivity
                        val active=Job.alive(c)
                        entries.mapNotNull{e->Job.read(c,e.id)?.let{e.id to it}}.toMap() to active
                    }
                    if(issued!=null && records[requested]?.id!=issued && !alive && wait++<20){delay(350); continue}
                    if(!checked || !alive) games=withContext(Dispatchers.IO){inspect()}
                    jobs=records
                    if(alive){checked=true;delay(550);continue}
                    if(issued==null && !checked){
                        checked=true
                        legacy=records.isEmpty() && (File(filesDir,"gen2-job.json").exists() || File(filesDir,"patch_status.json").exists())
                        note="업데이트 확인 중"
                        val installed=games.filter{it.source!=null || it.modded!=null}.map{it.entry.id}
                        val self=async(Dispatchers.IO){PatcherUpdate.check(this@MainActivity,force)}
                        notices=withContext(Dispatchers.IO){
                            val c=this@MainActivity
                            entries.filter{it.id in installed}.associate { e->
                                e.id to runCatching{ReleaseChannel.refresh(c,e,ReleaseChannel.channel(c,e.id),force)}.getOrElse{"배포 정보 검증 실패"}
                            }
                        }
                        val (release,explanation)=self.await()
                        patcher=release
                        updateNote=explanation
                        note=""
                        continue
                    }
                    if(records!=withContext(Dispatchers.IO){entries.mapNotNull{e->Job.read(this@MainActivity,e.id)?.let{e.id to it}}.toMap()})continue
                    jobs=records.mapValues { (_,v)->if(v.state=="RUNNING")v.copy(state="ERROR",message="작업 중단됨 · 다시 시작해 주세요.") else v }
                    auto=null;requestedGame=null
                    busy=false
                    val terminal=records[requested]
                    if(issued!=null && terminal?.id!=issued)note=terminal?.message ?: "작업 상태를 다시 확인해 주세요."
                    if(issued!=null && terminal?.id==issued && terminal.eligible(games.find{it.entry.id==terminal.game}) && canInstall()) install(terminal)
                    break
                }
            }catch(t:Exception){
                if(t is CancellationException)throw t
                auto=null;busy=false;note="상태 확인 실패 · ${t.message}"
            }
        }
    }
    private fun canInstall()=packageManager.canRequestPackageInstalls()
    private fun install(job:Job) {
        if(busy || !foreground)return
        if(!canInstall()){
            launchIntent(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:$packageName")))
            return
        }
        busy=true;note="설치 파일을 확인하고 있습니다."
        verify=lifecycleScope.launch {
            try {
                val file=job.apk(this@MainActivity)
                withContext(Dispatchers.IO){
                    check(file.inputStream().digest256()==job.apkSha)
                    val g=inspect().single{it.entry.id==job.game}
                    check(Job.read(this@MainActivity,job.game)==job && job.channel==ReleaseChannel.channel(this@MainActivity,job.game) && !Job.alive(this@MainActivity) && job.eligible(g))
                    BuildStamp.verify(this@MainActivity,file,g,job.id)
                }
                if(foreground){
                    note=""
                    openInstaller(file)
                }
            } catch(t:Exception){
                if(t is CancellationException)throw t
                note="설치 파일 확인 실패 · 기존 게임을 유지합니다. 한글판 복구를 선택하세요."
            } finally { busy=false }
        }
    }
}
