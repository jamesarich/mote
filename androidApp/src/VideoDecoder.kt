package dev.mote.client

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private const val START_WIDTH = 1920
private const val START_HEIGHT = 1080
private const val MAX_ACCESS_UNIT_BYTES = 4 shl 20
private const val INPUT_WAIT_MILLIS = 50L

/**
 * A hardware decoder rendering Annex-B access units to [surface]. [queue] runs on the reader thread and blocks while the
 * decoder has no free input buffer, which slows the host's sending. [onSize] reports the picture size and [onError] a
 * decoder failure, both from the decoder's thread; after a failure this decoder is finished and must be [release]d.
 * An access unit larger than the input buffer is a failure.
 */
class VideoDecoder(
    mime: String,
    surface: Surface,
    private val onSize: (decoder: VideoDecoder, width: Int, height: Int) -> Unit,
    private val onError: (VideoDecoder) -> Unit,
) {
    private val thread: HandlerThread
    private val inputs = ArrayBlockingQueue<Int>(64)
    private val codec: MediaCodec
    private val failed = AtomicBoolean()

    @Volatile private var released = false

    // A delta frame means nothing before the first keyframe.
    @Volatile private var synced = false

    init {
        val info = checkNotNull(DeviceCodecs.decoder(mime)) { "no decoder for $mime" }
        codec = MediaCodec.createByCodecName(info.name)
        thread = HandlerThread("mote-decoder").apply { start() }
        try {
            codec.setCallback(
                object : MediaCodec.Callback() {
                    override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {
                        inputs.offer(index)
                    }

                    override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                        codec.releaseOutputBuffer(index, true)
                    }

                    override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
                        onSize(this@VideoDecoder, width(format), height(format))
                    }

                    override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) = fail()
                },
                Handler(thread.looper),
            )
            codec.configure(format(mime, info), surface, null, 0)
            codec.start()
        } catch (e: Throwable) {
            release()
            throw e
        }
    }

    /** Decodes one access unit; delta frames are dropped until a keyframe has been queued. */
    fun queue(keyframe: Boolean, ptsMicros: Long, buffer: ByteArray, offset: Int, length: Int) {
        if (!synced) {
            if (!keyframe) return
            synced = true
        }
        val index = awaitInput() ?: return
        try {
            val input = codec.getInputBuffer(index)
            if (input == null || input.capacity() < length) {
                fail()
                return
            }
            input.clear()
            input.put(buffer, offset, length)
            codec.queueInputBuffer(index, 0, length, ptsMicros, if (keyframe) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
        } catch (_: IllegalStateException) {
            fail()
        } catch (_: MediaCodec.CodecException) {
            fail()
        }
    }

    private fun awaitInput(): Int? {
        while (!released) {
            val index = inputs.poll(INPUT_WAIT_MILLIS, TimeUnit.MILLISECONDS)
            if (index != null) return index
        }
        return null
    }

    fun release() {
        released = true
        try {
            codec.stop()
        } catch (_: IllegalStateException) {
            // Never started, or already failed.
        }
        codec.release()
        thread.quitSafely()
    }

    private fun fail() {
        synced = false
        if (!released && failed.compareAndSet(false, true)) onError(this)
    }

    private fun format(mime: String, info: MediaCodecInfo): MediaFormat {
        val format = MediaFormat.createVideoFormat(mime, START_WIDTH, START_HEIGHT)
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MAX_ACCESS_UNIT_BYTES)
        format.setInteger(MediaFormat.KEY_PRIORITY, 0)
        val capabilities = info.getCapabilitiesForType(mime)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            capabilities.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)
        ) {
            format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        }
        val video = capabilities.videoCapabilities
        if (video != null && capabilities.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_AdaptivePlayback)) {
            format.setInteger(MediaFormat.KEY_MAX_WIDTH, video.supportedWidths.upper)
            format.setInteger(MediaFormat.KEY_MAX_HEIGHT, video.supportedHeights.upper)
        }
        return format
    }

    // The crop rectangle, when the decoder reports one, is the visible picture inside its aligned buffer.
    private fun width(format: MediaFormat): Int =
        if (format.containsKey(CROP_LEFT) && format.containsKey(CROP_RIGHT)) {
            format.getInteger(CROP_RIGHT) - format.getInteger(CROP_LEFT) + 1
        } else {
            format.getInteger(MediaFormat.KEY_WIDTH)
        }

    private fun height(format: MediaFormat): Int =
        if (format.containsKey(CROP_TOP) && format.containsKey(CROP_BOTTOM)) {
            format.getInteger(CROP_BOTTOM) - format.getInteger(CROP_TOP) + 1
        } else {
            format.getInteger(MediaFormat.KEY_HEIGHT)
        }

    private companion object {
        const val CROP_LEFT = "crop-left"
        const val CROP_RIGHT = "crop-right"
        const val CROP_TOP = "crop-top"
        const val CROP_BOTTOM = "crop-bottom"
    }
}
