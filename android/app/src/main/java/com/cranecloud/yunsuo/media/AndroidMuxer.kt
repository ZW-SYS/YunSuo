package com.cranecloud.yunsuo.media

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import com.cranecloud.yunsuo.engine.MediaMuxerHook
import java.io.File
import java.nio.ByteBuffer

/**
 * 用系统 MediaExtractor + MediaMuxer 无损转封装（不重新编码，几秒完成）：
 *  - 一个 TS 输入（视频 + 音频）→ MP4；
 *  - 视频文件 + 音频文件（DASH / m3u8 独立音轨）→ 一个 MP4。
 * 每个输入里各取第一条视频轨、第一条音频轨，按时间戳交错写入。
 */
class AndroidMuxer : MediaMuxerHook {

    private class Src(val ex: MediaExtractor, val track: Int, var outTrack: Int = -1, var done: Boolean = false, var base: Long = Long.MIN_VALUE)

    override fun mux(inputs: List<File>, output: File): Boolean {
        val srcs = ArrayList<Src>()
        var muxer: MediaMuxer? = null
        try {
            var haveVideo = false; var haveAudio = false
            for (f in inputs) {
                val ex = MediaExtractor()
                ex.setDataSource(f.absolutePath)
                var used = false
                for (i in 0 until ex.trackCount) {
                    val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                    val isV = mime.startsWith("video/"); val isA = mime.startsWith("audio/")
                    if ((isV && !haveVideo) || (isA && !haveAudio)) {
                        // 一个 extractor 只读一条轨，第二条轨另开一个，方便按时间戳交错
                        srcs += Src(if (used) MediaExtractor().apply { setDataSource(f.absolutePath); selectTrack(i) } else ex.also { it.selectTrack(i) }, i)
                        used = true
                        if (isV) haveVideo = true else haveAudio = true
                    }
                }
                if (!used) ex.release()
            }
            if (srcs.isEmpty()) return false

            output.delete()
            val mx = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mx
            var maxSize = 1 shl 20
            for (s in srcs) {
                val fmt = s.ex.getTrackFormat(s.track)
                if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) maxSize = maxOf(maxSize, fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                s.outTrack = mx.addTrack(fmt)
            }
            mx.start()
            val buf = ByteBuffer.allocateDirect(maxOf(maxSize, 4 shl 20))
            val info = MediaCodec.BufferInfo()
            // 统一起点：TS 的 PTS 常从很大的值开始，减去各轨最小起始时间
            val start = srcs.minOf { s -> s.ex.sampleTime.takeIf { it >= 0 } ?: Long.MAX_VALUE }.takeIf { it != Long.MAX_VALUE } ?: 0L
            var written = 0L
            while (true) {
                val s = srcs.filter { !it.done }.minByOrNull { it.ex.sampleTime } ?: break
                buf.clear()
                val n = s.ex.readSampleData(buf, 0)
                if (n < 0) { s.done = true; continue }
                info.offset = 0
                info.size = n
                info.presentationTimeUs = (s.ex.sampleTime - start).coerceAtLeast(0)
                info.flags = if (s.ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                mx.writeSampleData(s.outTrack, buf, info)
                written++
                s.ex.advance()
            }
            mx.stop()
            return written > 0 && output.length() > 0
        } catch (e: Exception) {
            Log.w("YunSuo", "mux failed", e)
            output.delete()
            return false
        } finally {
            runCatching { muxer?.release() }
            srcs.map { it.ex }.distinct().forEach { runCatching { it.release() } }
        }
    }
}
