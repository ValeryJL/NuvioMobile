package com.nuvio.app.features.downloads

import android.util.AtomicFile
import java.io.File
import java.io.RandomAccessFile
import java.net.URI

private const val HASH_CHUNK_BYTES = 65_536
private const val HASH_LONG_BYTES = 8

internal actual class DownloadSubtitleStorage actual constructor(localVideoUri: String) {
    private val videoFile = File(URI(localVideoUri))
    private val directory = File(videoFile.path + ".subtitles")

    actual fun read(fileName: String): String? =
        runCatching { AtomicFile(file(fileName)).readFully().decodeToString() }.getOrNull()

    actual fun write(fileName: String, text: String) {
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create subtitle directory" }
        val file = AtomicFile(file(fileName))
        val output = file.startWrite()
        try {
            output.write(text.toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (error: Throwable) {
            file.failWrite(output)
            throw error
        }
    }

    actual fun localFileUri(fileName: String): String? =
        file(fileName).takeIf { it.isFile }?.toURI()?.toString()

    actual fun computeLocalVideoHash(): LocalVideoHash? = runCatching {
        if (!videoFile.isFile) return null
        val fileSize = videoFile.length()
        if (fileSize <= 0L) return null
        if (fileSize < HASH_CHUNK_BYTES * 2L) return LocalVideoHash(hash = null, fileSize = fileSize)
        RandomAccessFile(videoFile, "r").use { raf ->
            val buffer = ByteArray(HASH_CHUNK_BYTES)
            raf.seek(0L)
            raf.readFully(buffer)
            val headSum = sumLittleEndianLongs(buffer)
            raf.seek(fileSize - HASH_CHUNK_BYTES)
            raf.readFully(buffer)
            val tailSum = sumLittleEndianLongs(buffer)
            LocalVideoHash(hash = "%016x".format(fileSize + headSum + tailSum), fileSize = fileSize)
        }
    }.getOrNull()

    actual fun remove() {
        directory.deleteRecursively()
    }

    private fun sumLittleEndianLongs(bytes: ByteArray): Long {
        var sum = 0L
        var offset = 0
        while (offset + HASH_LONG_BYTES <= bytes.size) {
            var value = 0L
            for (i in 0 until HASH_LONG_BYTES) {
                value = value or ((bytes[offset + i].toLong() and 0xFFL) shl (i * 8))
            }
            sum += value
            offset += HASH_LONG_BYTES
        }
        return sum
    }

    private fun file(fileName: String): File {
        require(fileName.isNotBlank() && File(fileName).name == fileName && fileName != "." && fileName != "..")
        return File(directory, fileName)
    }
}
