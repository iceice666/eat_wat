package app.eatwat.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

/** Told by the first bytes: the name and type a file picker reports are not reliable. */
fun isZip(bytes: ByteArray): Boolean =
    bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() && bytes[2] == 3.toByte() && bytes[3] == 4.toByte()

/** Reads to the end, or fails once there are more than [max] bytes. */
fun readLimited(input: InputStream, max: Long): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        out.write(buf, 0, n)
        if (out.size() > max) error("檔案太大")
    }
    return out.toByteArray()
}

/**
 * The files in a zip called one of [names], in any folder, byte for byte. Everything
 * else is left out: the model zip also has user014.json, which looks like a
 * recording and would replace replay.json. [max] limits the unpacked total.
 */
fun unzipNamed(zip: ByteArray, names: Collection<String>, max: Long): List<Pair<String, ByteArray>> {
    val found = mutableListOf<Pair<String, ByteArray>>()
    var left = max
    ZipInputStream(ByteArrayInputStream(zip)).use { z ->
        while (true) {
            val entry = z.nextEntry ?: break
            val name = entry.name.substringAfterLast('/')
            if (entry.isDirectory || name !in names) continue
            val bytes = readLimited(z, left)
            left -= bytes.size
            found += name to bytes
        }
    }
    return found
}
