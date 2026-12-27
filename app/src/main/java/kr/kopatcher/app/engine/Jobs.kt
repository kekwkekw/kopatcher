package kr.kopatcher.app.engine

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.system.Os
import kr.kopatcher.app.model.GameCatalogLoader
import kr.kopatcher.app.model.GameEntry
import kr.kopatcher.app.model.GameUiState
import kr.kopatcher.app.model.Release
import kr.kopatcher.app.model.ReleaseChannel
import kr.kopatcher.app.model.Signature
import kr.kopatcher.app.model.digest256
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.zip.ZipFile
import org.json.JSONObject

data class Job @JvmOverloads constructor(
    val id:String,val game:String,val state:String,val stage:String,val message:String,
    val started:Long,val sourceUpdated:Long,val dll:String,val apkSha:String="",val appName:String="",val plan:String="",
    val channel:String="stable",val targetUpdated:Long=-1,val apkSize:Long=0L,val apkMtime:Long=0L
) {
    fun apk(c:Context)=File(c.filesDir,"output/ko-$id.apk")
    fun installedBy(current: GameUiState) = state == "READY" && game == current.entry.id &&
        current.signature == Signature.MATCH && current.installed?.job == id
    // A release or source change can prevent installation without preventing cleanup.
    fun canDiscard(current: GameUiState) = state == "READY" && game == current.entry.id &&
        current.installed?.job != id

    fun expiredDuringBuild(release:Release, nowSec:Long=System.currentTimeMillis()/1000):Boolean =
        started/1000 < release.expires && release.isExpired(nowSec)
    fun validFile(c:Context)=runCatching{
        val file=apk(c)
        file.isFile && file.inputStream().digest256()==apkSha
    }.getOrDefault(false)
    fun eligible(gameState:GameUiState?):Boolean = state=="READY" && gameState!=null &&
        gameState.entry.id==game && gameState.entry.release?.channel==channel && gameState.source?.updated==sourceUpdated && gameState.blocked==null &&
        gameState.entry.identity==plan && (gameState.modded?.updated ?: -1L)==targetUpdated &&
        gameState.entry.dllSha==dll && gameState.entry.targetAppName==appName && gameState.installed?.job!=id
    private fun json()=JSONObject().apply {
            put("id",id);put("game",game);put("state",state);put("stage",stage);put("message",message)
            put("started",started);put("sourceUpdated",sourceUpdated);put("dll",dll);put("apkSha",apkSha)
            put("appName",appName);put("plan",plan);put("channel",channel);put("targetUpdated",targetUpdated)
            put("apkSize",apkSize);put("apkMtime",apkMtime)
    }

    // Keep one rollback record in the same atomic write as each progress update.
    // The usual terminal record is still readable by previous versions.
    @JvmOverloads fun save(c:Context,previous:Job?=null) {
        val data=json()
        if(state=="RUNNING" && previous?.state=="READY" && previous.game==game && previous.id!=id){
            data.put("previous",previous.json().toString())
        }
        val tmp=File(path(c,game).path+".tmp")
        try {
            FileOutputStream(tmp).use {it.write(data.toString().toByteArray());it.fd.sync()}
            Os.rename(tmp.path,path(c,game).path)
        } finally {tmp.delete()}
    }

    internal fun failure(c:Context,previous:Job?,reason:String,current:()->GameUiState):Job {
        val reusable=previous!=null && previous.state=="READY" && previous.id!=id && previous.game==game &&
            previous.plan==plan && previous.channel==channel && previous.sourceUpdated==sourceUpdated &&
            previous.targetUpdated==targetUpdated && previous.appName==appName && previous.dll==dll &&
            runCatching{previous.eligible(current()) && previous.validFile(c)}.getOrDefault(false)
        return if(previous!=null && reusable)previous.copy(message=reason)
            else copy(state="ERROR",stage="Failed",message=reason)
    }

    internal fun finishFailure(c:Context,previous:Job?,reason:String,base:()->GameEntry):Job {
        apk(c).delete()
        // Release staging space first so the terminal record can be written after ENOSPC.
        discardWork(c)
        val terminal=failure(c,previous,reason){
            val entry=ReleaseChannel.resolve(c,base(),channel)
            GameCatalogLoader.inspectInstalled(c,listOf(entry)).single()
        }
        terminal.save(c)
        if(previous?.state=="READY" && previous.game==game && previous.id!=terminal.id)previous.apk(c).delete()
        return terminal
    }

    internal fun discardWork(c:Context) {
        // Only traverse our own staging tree. Never follow linked directories.
        val work=File(c.filesDir,"work")
        if(!game.matches(Regex("[a-zA-Z0-9_-]+")) || Files.isSymbolicLink(work.toPath()))return
        deleteTreeSafe(File(work,game))
    }

    data class Snapshot @JvmOverloads constructor(
        val records:Map<String,Job>,val alive:Boolean,val error:String?=null,
        val gameErrors:Map<String,String> = emptyMap()
    )

    companion object {
        fun path(c:Context,game:String):File {
            require(game.matches(Regex("[a-zA-Z0-9_-]+")))
            return File(c.filesDir,"job-"+game+".json")
        }
        fun lock(c:Context)=RandomAccessFile(File(c.filesDir,"gen2.lock"),"rw").channel
        private fun <T> withStatus(c:Context,block:(Boolean)->T):T =
            lock(c).use { ch ->
                val guard=try {ch.tryLock()} catch(_:OverlappingFileLockException){null}
                if(guard==null)block(true) else guard.use{block(false)}
            }

        // Fail closed for the final installer check. An inaccessible lock is not a live job.
        @Synchronized fun alive(c:Context):Boolean=withStatus(c){it}

        // Cancelling Android's dialog keeps READY resumable. Only an explicit
        // discard may retire this exact output, never a newer job for the game.
        @Synchronized fun discardPending(c: Context, expected: Job, current: GameUiState) =
            withStatus(c) { active ->
                check(!active && expected.canDiscard(current) && read(c, expected.game) == expected)
                val file = expected.apk(c)
                check(!Files.isSymbolicLink(file.parentFile!!.toPath()))
                if (!Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    check(file.isPlainFile())
                    Files.delete(file.toPath())
                }
                Files.delete(path(c, expected.game).toPath())
                swept = null
            }

        // Re-read under the worker lock. Never replace a valid record or treat an
        // I/O exception as malformed JSON. A backup is private to this game.
        @Synchronized fun repairRecord(c: Context, game: String) = withStatus(c) { active ->
            check(!active)
            val file = path(c, game)
            if (Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return@withStatus
            check(file.isPlainFile())
            if (read(c, game) != null) return@withStatus
            val backup = File(c.filesDir, "damaged-$game-${java.util.UUID.randomUUID()}.bak")
            Files.move(file.toPath(), backup.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            swept = null
        }

        // A process can die between committing READY and deleting both the staging
        // tree and the superseded APK. Check once per terminal state, under lock.
        private data class SweepKey(val root: File, val entries: List<GameEntry>, val records: Map<String, Job>,
                                    val corruptGames: Set<String>)
        private var swept: SweepKey? = null
        private val uuid = Regex("[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}")
        private val outputName = Regex("ko-(${uuid.pattern})\\.apk")
        private val jobName = Regex("job-([a-z0-9-]+)\\.json")
        private val packageName = Regex("([0-9a-f]{64})\\.zip")
        // LemonLoader caches 2021.3.43f1 as 2021.3.43. Only prune its known files.
        private const val UNITY_VERSION = """[1-9][0-9]*\.[0-9]+\.[0-9]+"""
        private val unityName = Regex("($UNITY_VERSION)(?:[abfp][0-9]+)?")
        private val unityArchive = Regex(
            """Managed-($UNITY_VERSION)-(?:MelonLoader\.UnityDependencies|BepInEx\.UnityData)\.zip"""
        )
        private fun unityKey(name: String) = unityName.matchEntire(name)?.groupValues?.get(1)
        private fun stamp(file:File):JSONObject?=runCatching{
            ZipFile(file).use { zip->
                val info=zip.getEntry("assets/kopatcher/build.json") ?: return@use null
                if(info.size !in 1..8192)return@use null
                val bytes=ByteArray(info.size.toInt())
                DataInputStream(zip.getInputStream(info)).use { input->
                    input.readFully(bytes)
                    check(input.read()==-1)
                }
                JSONObject(bytes.decodeToString(throwOnInvalidSequence=true))
            }
        }.getOrNull()

        private fun File.isPlainFile() = !Files.isSymbolicLink(toPath()) && isFile
        private fun File.isPlainDirectory() = !Files.isSymbolicLink(toPath()) && isDirectory

        internal fun deleteTreeSafe(folder: File) {
            if (!folder.isPlainDirectory()) return
            folder.walkBottomUp().onEnter { !Files.isSymbolicLink(it.toPath()) }.forEach {
                if (!Files.isSymbolicLink(it.toPath())) it.delete()
            }
        }

        private fun validFileInRoot(root: File, cur: Job): Boolean = runCatching {
            val file = File(root, "output/ko-${cur.id}.apk")
            file.parentFile == File(root, "output") && file.isPlainFile() && file.inputStream().digest256() == cur.apkSha
        }.getOrDefault(false)

        private fun staleWork(folder: File, entry: GameEntry): Boolean {
            if (!folder.isPlainDirectory()) return false
            val request = File(folder, "request.json")
            if (Files.isSymbolicLink(request.toPath())) return false
            if (request.exists()) {
                if (!request.isFile || request.length() > 65536L) return false
                val target = runCatching { JSONObject(request.readText()).optString("TargetPackageName") }.getOrNull()
                if (!target.isNullOrEmpty()) return target == entry.targetPackage
            }
            // A worker can be interrupted before request.json is completely written.
            return runCatching {
                Files.walk(folder.toPath()).use { paths -> paths.noneMatch { Files.isSymbolicLink(it) } }
            }.getOrDefault(false)
        }

        @JvmName("reclaimDirectory")
        internal fun reclaimDirectory(
            root: File, entries: List<GameEntry>, records: Map<String, Job>,
            installedJobIds: Map<String, String> = emptyMap(),
            keepPackageShas: Set<String> = emptySet(), keepUnityVersions: Set<String> = emptySet(),
            corruptGames: Set<String> = emptySet()
        ): Set<String> {
            if (!root.isPlainDirectory()) return emptySet()
            val games = entries.associateBy { it.id }
            val retired = mutableSetOf<String>()
            val output = File(root, "output").takeIf { it.isPlainDirectory() }
            val work = File(root, "work").takeIf { it.isPlainDirectory() }
            val feeds = File(root, "feeds").takeIf { it.isPlainDirectory() }
            // A recovered record no longer identifies its old APK. Keep that
            // output until a replacement is available.
            val backups = root.listFiles().orEmpty().filter { it.name.endsWith(".bak") }

            fun deleteOutput(id: String) {
                if (output == null) return
                val apk = File(output, "ko-$id.apk")
                if (apk.parentFile == output && apk.isPlainFile()) apk.delete()
            }

            for (file in root.listFiles().orEmpty()) {
                val id = jobName.matchEntire(file.name)?.groupValues?.get(1) ?: continue
                if (id in games || !file.isPlainFile()) continue
                runCatching { JSONObject(file.readText()).optString("id") }.getOrNull()
                    ?.takeIf(uuid::matches)?.let(::deleteOutput)
                if (work != null) deleteTreeSafe(File(work, id))
                for (feed in feeds?.listFiles().orEmpty()) {
                    if (feed.name.startsWith("$id-") && feed.name.endsWith(".json") && feed.isPlainFile()) feed.delete()
                }
                file.delete()
                retired.add(id)
            }

            for ((game, id) in installedJobIds) {
                if (records[game]?.id == id) deleteOutput(id)
            }
            val keep = records.values.filter { it.state == "READY" && installedJobIds[it.game] != it.id }
                .mapTo(mutableSetOf()) { it.id }
            val verified = mutableMapOf<String, Boolean>()
            for (file in output?.listFiles().orEmpty()) {
                if (!file.isPlainFile()) continue
                if (file.name.endsWith(".tmp") || file.name.endsWith(".part")) {
                    file.delete()
                    continue
                }
                val id = outputName.matchEntire(file.name)?.groupValues?.get(1) ?: continue
                if (id in keep) continue
                val meta = stamp(file) ?: continue
                val game = meta.optString("gameId")
                if (meta.optString("job") != id) continue
                if (game !in games) {
                    file.delete()
                    continue
                }
                if (game in corruptGames || meta.optString("target") != games[game]?.targetPackage) continue
                val cur = records[game]
                if (cur?.state != "READY" && backups.any { it.name.startsWith("damaged-$game-") }) continue
                if (cur == null || installedJobIds[game] == cur.id || cur.state == "ERROR" ||
                    (cur.state == "READY" && verified.getOrPut(game) { validFileInRoot(root, cur) })) {
                    file.delete()
                }
            }

            if (work != null) for (entry in entries) {
                if (entry.id in corruptGames || !entry.id.matches(Regex("[a-zA-Z0-9_-]+"))) continue
                val folder = File(work, entry.id)
                if (staleWork(folder, entry)) deleteTreeSafe(folder)
            }

            val packages = File(root, "packages")
            if (keepPackageShas.isNotEmpty() && packages.isPlainDirectory()) {
                for (file in packages.listFiles().orEmpty()) {
                    if (!file.isPlainFile()) continue
                    val sha = packageName.matchEntire(file.name)?.groupValues?.get(1)
                    if (file.name.endsWith(".part") || (sha != null && sha !in keepPackageShas)) file.delete()
                }
            }

            val cache = File(root, "cache")
            if (cache.isPlainDirectory()) {
                val loaders = entries.map { "loader-${it.loaderSha}.zip" }.toSet()
                for (file in cache.listFiles().orEmpty()) {
                    if (!file.isPlainFile()) continue
                    if (file.name.endsWith(".part") ||
                        (file.name.startsWith("loader-") && file.name.endsWith(".zip") && file.name !in loaders)) {
                        file.delete()
                    }
                }
                val unity = File(cache, "unity-libs")
                val keepVersions = keepUnityVersions.mapNotNullTo(mutableSetOf(), ::unityKey)
                if (keepVersions.isNotEmpty() && unity.isPlainDirectory()) {
                    for (item in unity.listFiles().orEmpty()) {
                        val version = unityKey(item.name)
                        if (version != null) {
                            if (version !in keepVersions) deleteTreeSafe(item)
                            continue
                        }
                        val archive = unityArchive.matchEntire(item.name) ?: continue
                        if (archive.groupValues[1] !in keepVersions && item.isPlainFile()) item.delete()
                    }
                }
            }
            return retired
        }

        private fun pruneRetired(c: Context, retired: Set<String>) {
            if (retired.isEmpty()) return
            val channels = c.getSharedPreferences("channels", 0).edit()
            val approved = c.getSharedPreferences("approved-lists", 0).edit()
            for (game in retired) {
                channels.remove(game)
                for (channel in listOf("stable", "beta")) {
                    val name = "$game-$channel.json"
                    approved.remove(name).remove("$name.checked")
                }
            }
            channels.apply()
            approved.apply()
        }

        @Synchronized fun reclaimStorage(c: Context, entries: List<GameEntry>, games: List<GameUiState>) {
            withStatus(c) { active ->
                if (active) return@withStatus
                val installedJobIds = games.mapNotNull { g -> g.installed?.job?.let { g.entry.id to it } }.toMap()
                val keepPackageShas = entries.mapTo(mutableSetOf()) { it.modSha }
                val keepUnityVersions = games.mapNotNullTo(mutableSetOf()) { it.source?.unity }
                for (entry in entries) for (channel in listOf("stable", "beta")) {
                    val release = ReleaseChannel.cached(c, entry, channel).entry?.release ?: continue
                    keepPackageShas.add(release.sha)
                    keepUnityVersions.add(release.unity)
                }
                val corruptGames = mutableSetOf<String>()
                val records = readRecords(c, entries, corruptGames)
                val retired = reclaimDirectory(c.filesDir, entries, records, installedJobIds,
                    keepPackageShas, keepUnityVersions, corruptGames)
                pruneRetired(c, retired)
            }
        }

        private fun detectOomReason(c: Context, started: Long): String? {
            if (Build.VERSION.SDK_INT < 30) return null
            return runCatching {
                val exit = c.getSystemService(ActivityManager::class.java)
                    .getHistoricalProcessExitReasons(c.packageName, 0, 10)
                    .filter { it.processName == "${c.packageName}:engine" && it.timestamp >= started }
                    .maxByOrNull { it.timestamp } ?: return@runCatching null
                if (exit.reason == ApplicationExitInfo.REASON_LOW_MEMORY ||
                    (exit.reason == ApplicationExitInfo.REASON_SIGNALED && exit.status == 9 &&
                        (exit.description?.contains("lmk", true) == true || exit.description?.contains("oom", true) == true))) {
                    "메모리 부족으로 작업이 중단됐습니다. 다른 앱을 종료한 뒤 다시 시도해 주세요."
                } else null
            }.getOrNull()
        }

        private fun readRecords(c: Context, entries: List<GameEntry>, corruptGames: MutableSet<String>,
                                recoverInterrupted: Boolean = false): Map<String, Job> {
            val records = mutableMapOf<String, Job>()
            for (entry in entries) {
                val id = entry.id
                val (x, job) = try {
                    if (Files.notExists(path(c, id).toPath(), LinkOption.NOFOLLOW_LINKS)) continue
                    val data = checkNotNull(record(c, id))
                    data to checkNotNull(parse(data, id))
                } catch (_: Exception) {
                    corruptGames.add(id)
                    continue
                }
                records[id] = if (recoverInterrupted && job.state == "RUNNING") {
                    val old = runCatching { parse(JSONObject(x.optString("previous")), id) }.getOrNull()
                    UnityDownloadWatch.discardInterrupted(File(c.filesDir, "cache/unity-libs"))
                    val reason = if (job.stage == UnityDownloadWatch.TIMED_OUT) UnityDownloadWatch.MESSAGE
                        else detectOomReason(c, job.started) ?: "작업 중단됨 · 다시 시도해 주세요."
                    job.finishFailure(c, old, reason) { entry }
                } else job
            }
            return records
        }

        // Read and recover under the same file lock as the worker.
        @Synchronized fun snapshot(c: Context, entries: List<GameEntry>): Snapshot = try {
            withStatus(c) { active ->
                val corruptGames = mutableSetOf<String>()
                val records = readRecords(c, entries, corruptGames, recoverInterrupted = !active)
                if (active) swept = null else {
                    val key = SweepKey(c.filesDir, entries, records, corruptGames)
                    if (swept != key) runCatching {
                        val retired = reclaimDirectory(c.filesDir, entries, records, corruptGames = corruptGames)
                        pruneRetired(c, retired)
                        swept = key
                    }
                }
                Snapshot(records, active, gameErrors = corruptGames.associateWith {
                    "작업 기록을 읽을 수 없습니다. 기록을 다시 확인하고 복구해 주세요."
                })
            }
        } catch (_: Exception) {
            Snapshot(emptyMap(), false, "작업 상태를 읽을 수 없습니다. 저장 공간을 확인한 뒤 다시 시도하세요.")
        }

        private fun record(c:Context,game:String):JSONObject? {
            val f=path(c,game)
            if(!f.isPlainFile() || f.length() !in 1L..65536L)return null
            val raw=f.readText()
            return runCatching{JSONObject(raw)}.getOrNull()
        }

        fun read(c:Context,game:String):Job?=record(c,game)?.let{parse(it,game)}

        private fun parse(x:JSONObject,game:String):Job? =
            runCatching {
                val id=x.getString("id")
                require(id.matches(Regex("[a-f0-9-]{36}")))
                require(x.getString("game")==game)
                require(x.getString("state") in setOf("RUNNING","ERROR","READY"))
                require(x.getString("channel") in setOf("stable","beta"))
                Job(id,game,x.getString("state"),x.getString("stage"),x.getString("message"),
                    x.getLong("started"),x.getLong("sourceUpdated"),x.getString("dll"),x.optString("apkSha"),x.optString("appName"),x.getString("plan"),x.getString("channel"),x.getLong("targetUpdated"),
                    x.optLong("apkSize",0L),x.optLong("apkMtime",0L))
            }.getOrNull()
    }
}
