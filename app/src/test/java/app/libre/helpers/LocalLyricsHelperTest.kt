package app.libre.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer

class LocalLyricsHelperTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `extractEmbeddedLyrics reads full MP4 ©lyr synced LRC without truncating first timestamp`() {
        val lyrics = "[00:28.89] Agasatha naan paakkuren\n[00:33.35] Aaru kadal naan paakkuren"
        val textBytes = lyrics.toByteArray(Charsets.UTF_8)
        val dataAtomSize = 16 + textBytes.size

        val out = ByteArrayOutputStream()
        out.write(ByteArray(128))
        out.write(byteArrayOf(0x00, 0x00, 0x00, (dataAtomSize + 8).toByte()))
        out.write(byteArrayOf(0xA9.toByte(), 'l'.code.toByte(), 'y'.code.toByte(), 'r'.code.toByte()))
        out.write(ByteBuffer.allocate(4).putInt(dataAtomSize).array())
        out.write("data".toByteArray(Charsets.ISO_8859_1))
        out.write(byteArrayOf(0, 0, 0, 1, 0, 0, 0, 0))
        out.write(textBytes)

        val m4a = File(tempFolder.root, "agasatha.m4a")
        m4a.writeBytes(out.toByteArray())

        val extracted = LocalLyricsHelper.extractEmbeddedLyrics(m4a)
        assertEquals(lyrics, extracted)
        assertTrue(extracted!!.startsWith("[00:28.89]"))
    }
}
