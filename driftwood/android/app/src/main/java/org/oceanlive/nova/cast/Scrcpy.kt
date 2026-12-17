package org.oceanlive.nova.cast

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The scrcpy v2.7 protocol (server/src/main/java/com/genymobile/scrcpy: DesktopConnection, Streamer,
 * ControlMessageReader), for Nova Link over USB. The server (assets/scrcpy-server-v2.7, unmodified, Apache 2.0)
 * runs on the box and listens on localabstract "scrcpy"; Nova connects the video stream, then the control stream.
 *
 * Video stream: 1 dummy byte, 64-byte device name, codec meta (codec id, width, height: big-endian u32),
 * then packets: pts-and-flags u64 (bit 63 config, bit 62 key frame), size u32, data.
 * Control: INJECT_TOUCH_EVENT = type 2, action u8, pointer id i64, x i32, y i32, width u16, height u16,
 * pressure u16 (fixed point, 0xffff = 1.0), action button i32, buttons i32 (32 bytes, big-endian).
 */
object Scrcpy {
    const val VERSION = "2.7"
    const val ASSET = "scrcpy-server-v2.7"
    const val REMOTE = "/data/local/tmp/nova-scrcpy-server.jar"
    const val SOCKET = "localabstract:scrcpy"
    const val FLAG_CONFIG = 1L shl 63
    const val H264 = 0x68323634   // "h264"
    private const val POINTER_FINGER = -2L

    /** The shell command that starts the server: video and control, no audio, at most 1280 px, 30 fps. */
    fun startCommand(maxSize: Int = 1280, bitRate: Int = 6_000_000): String =
        "CLASSPATH=$REMOTE app_process / com.genymobile.scrcpy.Server $VERSION tunnel_forward=true audio=false " +
            "control=true cleanup=true video_codec=h264 max_size=$maxSize video_bit_rate=$bitRate max_fps=30 " +
            "stay_awake=false power_off_on_close=false clipboard_autosync=false"

    data class Meta(val codec: Int, val width: Int, val height: Int)

    fun meta(b: ByteArray): Meta = ByteBuffer.wrap(b).order(ByteOrder.BIG_ENDIAN).let { Meta(it.int, it.int, it.int) }

    data class Packet(val ptsFlags: Long, val size: Int) { val config get() = ptsFlags and FLAG_CONFIG != 0L }

    fun packet(b: ByteArray): Packet = ByteBuffer.wrap(b).order(ByteOrder.BIG_ENDIAN).let { Packet(it.long, it.int) }

    /** One touch (Android MotionEvent action: 0 down, 1 up, 2 move) at box pixels (x, y) of a w x h picture. */
    fun touch(action: Int, x: Int, y: Int, w: Int, h: Int): ByteArray =
        ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN)
            .put(2).put(action.toByte()).putLong(POINTER_FINGER).putInt(x).putInt(y)
            .putShort(w.toShort()).putShort(h.toShort())
            .putShort(if (action == 1) 0 else 0xffff.toShort().toInt().toShort())
            .putInt(0).putInt(0).array()
}
