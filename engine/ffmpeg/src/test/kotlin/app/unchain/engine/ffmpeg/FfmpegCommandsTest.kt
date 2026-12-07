package app.unchain.engine.ffmpeg

import app.unchain.core.model.AudioAction
import app.unchain.core.model.AudioFormat
import app.unchain.core.model.ProcessingPlan
import app.unchain.core.model.VideoAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FfmpegCommandsTest {
    private val input = File("/work/media.mkv")
    private val output = File("/work/out.mp4")

    private fun plan(
        video: VideoAction = VideoAction.Copy,
        audio: AudioAction = AudioAction.Copy,
        extension: String = "mp4",
    ) = ProcessingPlan(video, audio, extension, fastStart = true)

    @Test
    fun remuxCopiesBothStreamsAndMovesTheIndexForward() {
        val command = FfmpegCommands.process(input, plan(), output).joinToString(" ")
        assertTrue("-c:v copy" in command)
        assertTrue("-c:a copy" in command)
        assertTrue("-movflags +faststart" in command)
        assertTrue(command.endsWith("-f mp4 file:/work/out.mp4"))
        assertTrue("-protocol_whitelist file -i file:/work/media.mkv" in command)
    }

    @Test
    fun hostileMetadataStaysOneArgument() {
        val title = "x\" -i /data/data/secret -f mp4 \"; rm -rf /"
        val command = FfmpegCommands.process(input, plan().copy(metadata = mapOf("title" to title)), output)
        assertTrue("title=$title" in command)
        assertEquals(1, command.count { it == "-i" })
    }

    @Test
    fun transcodedPictureIsMuxedWithTheOriginalAudioAndTrimIsNotAppliedTwice() {
        val trimmed = plan(VideoAction.Transcode(720, 2_000_000), AudioAction.Encode(AudioFormat.AAC, 128_000))
            .copy(trimStart = 1.5, trimEnd = 4.0)
        val command = FfmpegCommands.process(input, trimmed, output, File("/work/video.tmp.mp4"))
        val text = command.joinToString(" ")
        assertTrue("-ss 1.500 -to 4.000 -protocol_whitelist file -i file:/work/media.mkv -protocol_whitelist file -i file:/work/video.tmp.mp4" in text)
        assertTrue("-map 1:V:0?" in text)
        assertTrue("-map 0:a:0?" in text)
        assertTrue("-c:a aac -b:a 128000" in text)
    }

    @Test
    fun audioOnlyWithCover() {
        val audio = ProcessingPlan(VideoAction.Drop, AudioAction.Encode(AudioFormat.MP3, 192_000), "mp3", cover = File("/work/c.jpg"))
        val text = FfmpegCommands.process(input, audio, File("/work/out.mp3")).joinToString(" ")
        assertTrue("-map 1:v:0" in text)
        assertTrue("-disposition:v:0 attached_pic" in text)
        assertTrue("libmp3lame" in text)
        assertFalse("-map 0:V" in text)
    }

    @Test
    fun subtitlesGetTheContainersCodecAndALanguage() {
        val subtitles = plan().copy(subtitles = listOf(File("/work/media.it.vtt")))
        val text = FfmpegCommands.process(input, subtitles, output).joinToString(" ")
        assertTrue("-c:s mov_text" in text)
        assertTrue("-metadata:s:s:0 language=ita" in text)
    }

    @Test
    fun parsesProbeOutput() {
        val json = """{"streams":[
            {"codec_type":"video","codec_name":"mjpeg","disposition":{"attached_pic":1}},
            {"codec_type":"video","codec_name":"hevc","width":1920,"height":1080,"pix_fmt":"yuv420p10le",
             "avg_frame_rate":"30000/1001","color_transfer":"smpte2084","side_data_list":[{"rotation":-90}]},
            {"codec_type":"audio","codec_name":"aac","channels":2,"sample_rate":"48000","tags":{"language":"ita"}}],
            "format":{"format_name":"mov,mp4,m4a","duration":"12.5"}}"""
        val probe = ProbeParser.parse(json, 1000)
        assertEquals("hevc", probe.video!!.codec)
        assertEquals(270, probe.video!!.rotation)
        assertEquals(1080, probe.video!!.displayWidth)
        assertTrue(probe.video!!.hdr)
        assertEquals(29.97, probe.video!!.fps!!, 0.01)
        assertEquals("ita", probe.audio!!.language)
        assertEquals(12.5, probe.durationSeconds!!, 0.0)
    }

    @Test
    fun blurhashMatchesTheReferenceForABlackImage() {
        val black = IntArray(32 * 32) { 0xff000000.toInt() }
        assertEquals("L00000" + "fQ".repeat(11), Blurhash.encode(black, 32, 32, 4, 3))
    }

    @Test
    fun blurhashKeepsTheAverageColour() {
        val red = IntArray(16 * 16) { 0xffff0000.toInt() }
        val hash = Blurhash.encode(red, 16, 16, 1, 1)
        // 1x1 components: size flag, maximum, then the average colour 0xFF0000 in base 83.
        assertEquals("00TI:j", hash)
    }
}
