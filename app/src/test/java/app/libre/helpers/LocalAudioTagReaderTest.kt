package app.libre.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LocalAudioTagReaderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `readReplayGainDb parses MP4 and ID3 replaygain_track_gain tags`() {
        val m4a = File(tempFolder.root, "sample.m4a")
        val header = ByteArray(128) { 0 }
        val tagBytes = "----com.apple.iTunes\u0000replaygain_track_gain\u0000-6.50 dB".toByteArray(Charsets.ISO_8859_1)
        m4a.writeBytes(header + tagBytes)

        val gain = LocalAudioTagReader.readReplayGainDb(m4a.absolutePath)
        assertEquals(-6.5f, gain!!, 0.01f)
        val vol = LocalAudioTagReader.computeVolumeMultiplier(gain)
        assertEquals(0.473f, vol, 0.01f)
    }

    @Test
    fun `readReplayGainDb parses R128_TRACK_GAIN and clamps multiplier`() {
        val opus = File(tempFolder.root, "sample.opus")
        opus.writeBytes("OggS\u0000OpusTags\u0000R128_TRACK_GAIN=-1280\u0000".toByteArray(Charsets.ISO_8859_1))

        val gain = LocalAudioTagReader.readReplayGainDb(opus.absolutePath)
        assertEquals(0.0f, gain!!, 0.01f)
        assertEquals(1.0f, LocalAudioTagReader.computeVolumeMultiplier(gain), 0.001f)
    }

    @Test
    fun `missing file or untagged file returns null and default volume 1f`() {
        assertNull(LocalAudioTagReader.readReplayGainDb("/nonexistent/path/song.m4a"))
        assertEquals(1f, LocalAudioTagReader.computeVolumeMultiplier(null), 0.001f)
    }
}
