package kr.kopatcher.app.engine

import android.content.Context
import com.android.apksig.ApkSigner
import com.android.apksig.ApkVerifier
import com.reandroid.arsc.chunk.TableBlock
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import com.reandroid.arsc.value.ValueType
import com.reandroid.archive.ArchiveFile
import com.reandroid.archive.ByteInputSource
import com.reandroid.archive.writer.ApkFileWriter
import com.reandroid.archive.writer.ZipAligner
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.io.FileOutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Date
import java.util.Locale
import java.util.zip.ZipFile

class ApkFinalizer(private val context: Context) {
    private val keyAlias = "kopatcher"
    private val keyPass = "kopatcher-local-key".toCharArray()
    private val keyStoreFile = File(context.noBackupFilesDir, "kopatcher-signing.p12")

    fun getLocalSignerCertSha256(): String? {
        if (!keyStoreFile.isFile) return null
        val path = keyStoreFile.absolutePath
        val mtime = keyStoreFile.lastModified()
        val length = keyStoreFile.length()
        cachedSigner?.let {
            if (it.path == path && it.mtime == mtime && it.length == length) return it.sha256
        }
        return runCatching {
            val ks = KeyStore.getInstance("PKCS12")
            keyStoreFile.inputStream().use { ks.load(it, keyPass) }
            val cert = ks.getCertificate(keyAlias) as? X509Certificate ?: return null
            sha256Hex(cert.encoded).also { cachedSigner = SignerCache(path, mtime, length, it) }
        }.getOrNull()
    }

    fun getApkSignerCertSha256(apkFile: File): String? {
        if (!apkFile.isFile) return null
        return runCatching {
            val verify = ApkVerifier.Builder(apkFile)
                .setMinCheckedPlatformVersion(25)
                .build()
                .verify()
            if(!verify.isVerified)return null
              val cert = verify.signerCertificates.singleOrNull() ?: return null
            sha256Hex(cert.encoded)
        }.getOrNull()
    }

    companion object {
        private data class SignerCache(val path: String, val mtime: Long, val length: Long, val sha256: String)
        @Volatile private var cachedSigner: SignerCache? = null

        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                sb.append(String.format(Locale.US, "%02x", b))
            }
            return sb.toString()
        }
    }

    private fun loadOrCreateIdentity(): Pair<PrivateKey, X509Certificate> {
        val ks = KeyStore.getInstance("PKCS12")
        if (keyStoreFile.isFile) {
            keyStoreFile.inputStream().use { ks.load(it, keyPass) }
            val priv = ks.getKey(keyAlias, keyPass) as PrivateKey
            val cert = ks.getCertificate(keyAlias) as X509Certificate
            return priv to cert
        }
        val kpg = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }
        val kp = kpg.generateKeyPair()
        val now = System.currentTimeMillis()
        val notBefore = Date(now - 24L * 60 * 60 * 1000)
        val notAfter = Date(now + 25L * 365 * 24 * 60 * 60 * 1000)
        val subject = X500Name("CN=KoPatcher Local Signer, O=KoPatcher")
        val certBuilder = JcaX509v3CertificateBuilder(
            subject,
            BigInteger(128, SecureRandom()),
            notBefore,
            notAfter,
            subject,
            kp.public,
        )
        val signer = JcaContentSignerBuilder("SHA256withRSA").build(kp.private)
        val cert = JcaX509CertificateConverter().getCertificate(certBuilder.build(signer))

        ks.load(null, keyPass)
        ks.setKeyEntry(keyAlias, kp.private, keyPass, arrayOf(cert))
        keyStoreFile.parentFile?.mkdirs()
        val tmp = File(keyStoreFile.parentFile, keyStoreFile.name + ".tmp")
        try {
            FileOutputStream(tmp).use { ks.store(it, keyPass); it.fd.sync() }
            android.system.Os.rename(tmp.path, keyStoreFile.path)
            cachedSigner = null
        } finally {
            tmp.delete()
        }
        return kp.private to cert
    }

    private data class ManifestPatchResult(
        val replacements: Map<String, ByteArray>,
        val notes: List<String>,
    )

    private fun buildManifestAndLabelReplacements(
        unsignedApk: File,
        appLabel: String?,
        sourcePackage: String?,
    ): ManifestPatchResult {
        val notes = mutableListOf<String>()
        ZipFile(unsignedApk).use { zip ->
            val manifestEntry = zip.getEntry("AndroidManifest.xml")
                ?: return ManifestPatchResult(emptyMap(), notes)
            val manifest = AndroidManifestBlock()
            zip.getInputStream(manifestEntry).use { manifest.readBytes(it) }

            val targetPkg = manifest.packageName.orEmpty().trim()
            val isCoexistence = targetPkg.isNotEmpty() && (
                (!sourcePackage.isNullOrBlank() && sourcePackage != targetPkg) ||
                    targetPkg.endsWith(".mod")
                )

            var manifestChanged = false
            var tableBytes: ByteArray? = null

            // 1) Coexistence isolation: rehost any ContentProvider authority or custom <permission>
            //    that does not belong to targetPkg namespace (e.g. hardcoded third-party/sandbox
            //    authorities like com.MadeComGame.LilyAngeSB.unitywebview.fileprovider in v1.6.101)
            //    so Android never rejects installation with INSTALL_FAILED_CONFLICTING_PROVIDER
            //    or INSTALL_FAILED_DUPLICATE_PERMISSION.
            if (isCoexistence) {
                val appEl = manifest.applicationElement
                if (appEl != null) {
                    for (provider in appEl.listElements("provider")) {
                        val authAttr = provider.searchAttributeByResourceId(0x01010018) ?: continue
                        if (authAttr.valueType != ValueType.STRING) continue
                        val rawAuth = authAttr.valueAsString ?: continue
                        if (rawAuth.isBlank()) continue

                        val tokens = rawAuth.split(';')
                        var providerChanged = false
                        val rewritten = tokens.map { token ->
                            val t = token.trim()
                            when {
                                t.isEmpty() -> t
                                t == targetPkg || t.startsWith("$targetPkg.") -> t
                                !sourcePackage.isNullOrBlank() && t == sourcePackage -> {
                                    providerChanged = true
                                    targetPkg
                                }
                                !sourcePackage.isNullOrBlank() && t.startsWith("$sourcePackage.") -> {
                                    providerChanged = true
                                    targetPkg + t.removePrefix(sourcePackage)
                                }
                                else -> {
                                    providerChanged = true
                                    "$targetPkg.rehosted.$t"
                                }
                            }
                        }
                        if (providerChanged) {
                            val newAuth = rewritten.joinToString(";")
                            authAttr.setValueAsString(newAuth)
                            manifestChanged = true
                            notes.add("Rehosted provider authority: $rawAuth -> $newAuth")
                        }
                    }
                }

                val manifestEl = manifest.manifestElement
                if (manifestEl != null) {
                    if (isCoexistence) {
                        val queries=manifestEl.listElements("queries").firstOrNull() ?: manifestEl.newElement("queries")
                        if(queries.listElements("package").none{it.searchAttributeByResourceId(0x01010003)?.valueAsString=="kr.kopatcher.app"}){
                            queries.newElement("package").getOrCreateAndroidAttribute("name",0x01010003)
                                .setValueAsString("kr.kopatcher.app")
                            manifestChanged=true
                        }
                    }
                    val renamedPerms = mutableMapOf<String, String>()
                    for (permEl in manifestEl.listElements("permission")) {
                        val nameAttr = permEl.searchAttributeByResourceId(0x01010003) ?: continue
                        if (nameAttr.valueType != ValueType.STRING) continue
                        val permName = nameAttr.valueAsString ?: continue
                        if (permName.isBlank()) continue
                        if (permName == targetPkg || permName.startsWith("$targetPkg.")) continue
                        if (permName.startsWith("android.permission.")) continue

                        val newPerm = if (!sourcePackage.isNullOrBlank() && permName.startsWith("$sourcePackage.")) {
                            targetPkg + permName.removePrefix(sourcePackage)
                        } else {
                            "$targetPkg.rehosted.$permName"
                        }
                        nameAttr.setValueAsString(newPerm)
                        renamedPerms[permName] = newPerm
                        manifestChanged = true
                        notes.add("Rehosted permission: $permName -> $newPerm")
                    }
                    if (renamedPerms.isNotEmpty()) {
                        for (usesPerm in manifestEl.listElements("uses-permission")) {
                            val nameAttr = usesPerm.searchAttributeByResourceId(0x01010003) ?: continue
                            if (nameAttr.valueType != ValueType.STRING) continue
                            val cur = nameAttr.valueAsString ?: continue
                            renamedPerms[cur]?.let { replacement ->
                                nameAttr.setValueAsString(replacement)
                                manifestChanged = true
                            }
                        }
                        if (appEl != null) {
                            for (tag in listOf("activity", "service", "receiver", "provider")) {
                                for (comp in appEl.listElements(tag)) {
                                    val pAttr = comp.searchAttributeByResourceId(0x01010006) ?: continue
                                    if (pAttr.valueType != ValueType.STRING) continue
                                    val cur = pAttr.valueAsString ?: continue
                                    renamedPerms[cur]?.let { replacement ->
                                        pAttr.setValueAsString(replacement)
                                        manifestChanged = true
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 2) Optional localized app label override
            if (!appLabel.isNullOrBlank()) {
                runCatching {
                    val arscEntry = zip.getEntry("resources.arsc") ?: return@runCatching
                    val table = TableBlock()
                    zip.getInputStream(arscEntry).use { table.readBytes(it) }

                    val pkgBlock = table.listPackages().firstOrNull { it.name == targetPkg }
                        ?: table.listPackages().firstOrNull()
                        ?: return@runCatching

                    val resName = "kopatcher_app_label"
                    val defaultEntry = pkgBlock.getOrCreate("", "string", resName)
                    defaultEntry.setValueAsString(appLabel)
                    val labelResId = defaultEntry.resourceId

                    val appElement = manifest.applicationElement ?: return@runCatching
                    appElement.getOrCreateAndroidAttribute("label", 0x01010001)
                        .setTypeAndData(ValueType.REFERENCE, labelResId)
                    for (tag in listOf("activity","activity-alias")) for (act in appElement.getElements(tag)) {
                        val labelAttr = act.searchAttributeByResourceId(0x01010001)
                        if (labelAttr != null) {
                            labelAttr.setTypeAndData(ValueType.REFERENCE, labelResId)
                        }
                    }
                    table.refresh()
                    tableBytes = table.bytes
                    manifestChanged = true
                }.onFailure { err ->
                    throw IllegalStateException("앱 이름을 적용하지 못했습니다.",err)
                }
                check(tableBytes!=null){"앱 이름 리소스를 확인할 수 없습니다."}
            }

            if (!manifestChanged) {
                return ManifestPatchResult(emptyMap(), notes)
            }

            manifest.refreshFull()
            val outMap = mutableMapOf<String, ByteArray>(
                "AndroidManifest.xml" to manifest.bytes,
            )
            if (tableBytes != null) {
                outMap["resources.arsc"] = tableBytes!!
            }
            return ManifestPatchResult(outMap, notes)
        }
    }

    /** The worker verifies the finished APK and its signing identity together in BuildStamp.verify. */
    fun finalizeAndSign(
        unsignedApk: File,
        signedApk: File,
        appLabel: String? = null,
        sourcePackage: String? = null,
        buildInfo: ByteArray,
    ): List<String> {
        val patchResult = buildManifestAndLabelReplacements(unsignedApk, appLabel, sourcePackage)
        val replacements = patchResult.replacements
        val alignedApk = File(unsignedApk.parentFile, "aligned.apk")
        try {
            val aligner = ZipAligner.apkAligner().apply {
                setFileAlignment(ZipAligner.PREDICATE_NATIVE_LIBS, 16384)
            }
            val archive = ArchiveFile(unsignedApk)
            try {
                val sources = archive.inputSources
                    .filterNot { src ->
                        if (src.alias == "assets/kopatcher/build.json") return@filterNot true
                        val upper = src.alias.uppercase(Locale.ROOT)
                        upper.startsWith("META-INF/") && (
                            upper == "META-INF/MANIFEST.MF" ||
                                upper.endsWith(".SF") ||
                                upper.endsWith(".RSA") ||
                                upper.endsWith(".DSA") ||
                                upper.endsWith(".EC") ||
                                upper.substringAfter("META-INF/").startsWith("SIG-")
                            )
                    }
                    .map { src ->
                        replacements[src.alias]?.let { bytes ->
                            ByteInputSource(bytes, src.alias).apply { method = src.method }
                        } ?: src
                    }
                    .plus(ByteInputSource(buildInfo, "assets/kopatcher/build.json"))
                    .toTypedArray()

                ApkFileWriter(alignedApk, sources).use { writer ->
                    writer.zipAligner = aligner
                    writer.write()
                }
            } finally {
                archive.close()
            }
            unsignedApk.delete()

            val (privateKey, certificate) = loadOrCreateIdentity()
            signedApk.parentFile?.mkdirs()
            val signerConfig = ApkSigner.SignerConfig.Builder(
                keyAlias,
                privateKey,
                listOf(certificate),
            ).build()

            ApkSigner.Builder(listOf(signerConfig))
                .setInputApk(alignedApk)
                .setOutputApk(signedApk)
                .setMinSdkVersion(25)
                .setV1SigningEnabled(false)
                .setV2SigningEnabled(true)
                .setV3SigningEnabled(true)
                .setV4SigningEnabled(false)
                .setAlignmentPreserved(true)
                .build()
                .sign()
            return patchResult.notes
        } finally {
            alignedApk.delete()
        }
    }
}
