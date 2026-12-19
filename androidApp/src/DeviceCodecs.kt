package dev.mote.client

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import dev.mote.protocol.Codec

/** The video decoders this device has, as protocol [Codec] ids. */
object DeviceCodecs {
    private const val AVC = "video/avc"
    private const val HEVC = "video/hevc"

    /** The codecs to announce in the hello, most preferred first. */
    val decodable: List<Int> by lazy { listOf(Codec.H264, Codec.HEVC).filter { decoder(mime(it)) != null } }

    fun mime(codec: Int): String = if (codec == Codec.HEVC) HEVC else AVC

    /** The decoder for [mime], hardware when the device has one, or null when it has none at all. */
    fun decoder(mime: String): MediaCodecInfo? {
        val decoders = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
            !info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
        }
        return decoders.firstOrNull(::isHardware) ?: decoders.firstOrNull()
    }

    private fun isHardware(info: MediaCodecInfo): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            info.isHardwareAccelerated && !info.isSoftwareOnly
        } else {
            !info.name.startsWith("OMX.google.") && !info.name.startsWith("c2.android.")
        }
}
