package app.eatwat

import app.eatwat.core.isZip
import app.eatwat.core.unzipNamed
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ModelZipTest {
    private val names = listOf("model.json", "replay.json", "meal.json", "stack.json")

    private fun zip(vararg files: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, bytes) in files) {
                z.putNextEntry(ZipEntry(name))
                z.write(bytes)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test fun takesOnlyKnownNamesUnchanged() {
        val model = "{\"kind\": \"lstm\"}\r\n".toByteArray()
        val replay = ByteArray(200_000) { it.toByte() } // longer than one read
        val got = unzipNamed(
            zip(
                "models/" to ByteArray(0),
                "models/model.json" to model,
                "__MACOSX/models/._model.json" to byteArrayOf(1),
                "replay.json" to replay,
                "user014.json" to "{\"readings\": []}".toByteArray(),
                "README.md" to byteArrayOf(2),
            ),
            names, 1_000_000,
        )
        assertEquals(listOf("model.json", "replay.json"), got.map { it.first })
        assertArrayEquals(model, got[0].second)
        assertArrayEquals(replay, got[1].second)
    }

    @Test fun limitsTheUnpackedTotal() {
        val z = zip("model.json" to ByteArray(600), "meal.json" to ByteArray(600))
        assertTrue(z.size < 1000)
        assertEquals(2, unzipNamed(z, names, 1200).size)
        assertThrows(IllegalStateException::class.java) { unzipNamed(z, names, 1000) }
    }

    @Test fun tellsZipByContent() {
        assertTrue(isZip(zip("a" to byteArrayOf(1))))
        assertFalse(isZip("{\"kind\": 1}".toByteArray()))
        assertFalse(isZip(ByteArray(0)))
    }
}
