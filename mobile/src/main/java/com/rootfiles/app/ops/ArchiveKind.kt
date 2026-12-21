package com.rootfiles.app.ops

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.lz4.FramedLZ4CompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.InputStream

enum class ArchiveKind(private val endings: List<String>) {
    ZIP(listOf(".zip", ".jar", ".apk", ".apks", ".xapk", ".apkm", ".zip.001")),
    TAR(listOf(".tar", ".tar.gz", ".tgz", ".tar.bz2", ".tbz2", ".tar.xz", ".txz", ".tar.zst", ".tzst")),
    RAR(listOf(".rar", ".part1.rar")),
    SEVEN_Z(listOf(".7z", ".7z.001")),
    LIBARCHIVE(listOf(".iso", ".cab", ".cpio", ".deb", ".rpm", ".lzh", ".lha", ".zipx")),
    ARJ(listOf(".arj")),
    SINGLE(listOf(".gz", ".bz2", ".xz", ".zst", ".lz4"));

    companion object {
        fun of(name: String): ArchiveKind? {
            val lower = name.lowercase()
            return entries.firstOrNull { kind -> kind.endings.any { lower.endsWith(it) } }
        }

        /** The archive's name without its ending, for naming an extract folder. */
        fun baseName(name: String): String {
            val lower = name.lowercase()
            val ending = entries.flatMap { it.endings }.filter { lower.endsWith(it) }.maxByOrNull { it.length }
            return if (ending == null) name else name.dropLast(ending.length).ifEmpty { name }
        }

        const val MAX_MEMORY_LIMIT_KB = 64 * 1024

        fun openTar(name: String, raw: InputStream, maxBytes: Long = Long.MAX_VALUE): TarArchiveInputStream {
            val lower = name.lowercase()
            return try {
                val buffered = raw.buffered()
                val plain: InputStream = when {
                    lower.endsWith("gz") -> GzipCompressorInputStream(buffered, true)
                    lower.endsWith("bz2") -> BZip2CompressorInputStream(buffered, true)
                    lower.endsWith("xz") -> XZCompressorInputStream(buffered, true, MAX_MEMORY_LIMIT_KB)
                    lower.endsWith("zst") -> io.airlift.compress.zstd.ZstdInputStream(buffered)
                    else -> buffered
                }
                val limited = if (maxBytes < Long.MAX_VALUE) com.rootfiles.app.fs.ArchiveFs.bounded(plain, maxBytes) else plain
                TarArchiveInputStream(limited)
            } catch (t: Throwable) {
                try { raw.close() } catch (_: Throwable) {}
                throw t
            }
        }

        fun openSingle(name: String, raw: InputStream): InputStream {
            val lower = name.lowercase()
            return try {
                val buffered = raw.buffered()
                when {
                    lower.endsWith(".gz") -> GzipCompressorInputStream(buffered, true)
                    lower.endsWith(".bz2") -> BZip2CompressorInputStream(buffered, true)
                    lower.endsWith(".xz") -> XZCompressorInputStream(buffered, true, MAX_MEMORY_LIMIT_KB)
                    lower.endsWith(".zst") -> io.airlift.compress.zstd.ZstdInputStream(buffered)
                    lower.endsWith(".lz4") -> FramedLZ4CompressorInputStream(buffered, true)
                    else -> buffered
                }
            } catch (t: Throwable) {
                try { raw.close() } catch (_: Throwable) {}
                throw t
            }
        }
    }
}
