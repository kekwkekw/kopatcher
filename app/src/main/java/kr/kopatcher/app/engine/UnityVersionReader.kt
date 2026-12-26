package kr.kopatcher.app.engine

import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.zip.ZipFile

object UnityVersionReader {
    private val versionRegex = Regex("[1-9][0-9]*\\.[0-9]+\\.[0-9]+(?:[abfp][0-9]+)?")
    private val candidateFiles = listOf("globalgamemanagers", "mainData", "data.unity3d")

    data class SourceApkInfo(val unity: String?, val engineInputs: Boolean)

    fun inspectSourceApk(apkPath: String): SourceApkInfo = runCatching {
        ZipFile(apkPath).use { zip ->
            SourceApkInfo(runCatching { detectVersion(zip) }.getOrNull(), hasEngineInputs(zip))
        }
    }.getOrDefault(SourceApkInfo(null, false))

    private fun hasEngineInputs(zip: ZipFile): Boolean =
        (zip.getEntry("lib/arm64-v8a/libil2cpp.so")?.size ?: 0L) > 0L &&
            (zip.getEntry("assets/bin/Data/Managed/Metadata/global-metadata.dat")?.size ?: 0L) > 0L

    fun hasEngineInputs(apkPath: String): Boolean = runCatching {
        ZipFile(apkPath).use { hasEngineInputs(it) }
    }.getOrDefault(false)

    fun detectFromApk(apkPath: String): String? = ZipFile(apkPath).use { detectVersion(it) }

    private fun detectVersion(zip: ZipFile): String? {
        for (name in candidateFiles) {
            val entry = zip.getEntry("assets/bin/Data/$name") ?: continue
            val version = zip.getInputStream(entry).use { parseStream(it, name == "data.unity3d") }
            if (version != null) return version
        }
        return null
    }

    private fun parseStream(stream: InputStream, isBundle: Boolean): String? =
        try {
            val data = DataInputStream(stream)
            val v = if (isBundle) parseBundle(data) else parseSerialized(data)
            v?.takeIf(versionRegex::matches)
        } catch (_: EOFException) {
            null
        }

    private fun parseSerialized(data: DataInputStream): String? {
        val header = ByteArray(20).also(data::readFully)
        val buf = ByteBuffer.wrap(header)
        val format = buf.getInt(8)
        if (format !in 9..32 || header[16].toInt() !in 0..1) return null
        var metadataSize = buf.getInt(0).toLong() and 0xffffffffL
        var fileSize = buf.getInt(4).toLong() and 0xffffffffL
        var dataOffset = buf.getInt(12).toLong() and 0xffffffffL
        val headerSize = if (format >= 22) 48L else 20L
        if (format >= 22) {
            metadataSize = data.readInt().toLong() and 0xffffffffL
            fileSize = data.readLong()
            dataOffset = data.readLong()
            data.readLong()
        }
        if (metadataSize == 0L || dataOffset < headerSize + metadataSize || dataOffset > fileSize) return null
        return readCString(data, minOf(metadataSize, 64L).toInt())
    }

    private fun parseBundle(data: DataInputStream): String? {
        val sig = readCString(data, 16) ?: return null
        if (sig !in listOf("UnityFS", "UnityWeb", "UnityRaw")) return null
        val format = data.readInt()
        if (format !in 1..16 || (sig == "UnityFS" && format < 6)) return null
        readCString(data, 64) ?: return null
        return readCString(data, 64)
    }

    private fun readCString(data: DataInputStream, maxLen: Int): String? {
        val sb = StringBuilder()
        repeat(maxLen) {
            val b = data.readUnsignedByte()
            if (b == 0) return sb.toString()
            if (b !in 32..126) return null
            sb.append(b.toChar())
        }
        return null
    }
}
