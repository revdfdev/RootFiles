package com.rootfiles.app.ops

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.InputStream

enum class ArchiveKind(private val endings: List<String>) {
    ZIP(listOf(".zip", ".jar", ".apk")),
    TAR(listOf(".tar", ".tar.gz", ".tgz", ".tar.bz2", ".tbz2", ".tar.xz", ".txz")),
    RAR(listOf(".rar")),
    SEVEN_Z(listOf(".7z"));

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

        fun openTar(name: String, raw: InputStream): TarArchiveInputStream {
            val lower = name.lowercase()
            val buffered = raw.buffered()
            val plain: InputStream = when {
                lower.endsWith("gz") -> GzipCompressorInputStream(buffered, true)
                lower.endsWith("bz2") -> BZip2CompressorInputStream(buffered, true)
                lower.endsWith("xz") -> XZCompressorInputStream(buffered, true)
                else -> buffered
            }
            return TarArchiveInputStream(plain)
        }
    }
}
