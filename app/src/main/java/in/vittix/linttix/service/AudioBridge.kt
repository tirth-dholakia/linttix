package `in`.vittix.linttix.service

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Plays what the guest plays. PulseAudio in the rootfs serves its output as raw
 * PCM on a loopback port (see `bootstrap-xfce.sh`); this reads it into an
 * [AudioTrack] until [stop].
 */
class AudioBridge {
    @Volatile
    private var stopped = false

    @Volatile
    private var socket: Socket? = null

    fun start() {
        thread(name = "linttix-audio", isDaemon = true) {
            while (!stopped) {
                try {
                    play()
                } catch (e: IOException) {
                    // Not listening yet, or no sound in this rootfs.
                }
                if (!stopped) Thread.sleep(RETRY_MS)
            }
        }
    }

    fun stop() {
        stopped = true
        // Unblocks a read in progress.
        try {
            socket?.close()
        } catch (e: IOException) {
            // Closing anyway.
        }
    }

    private fun play() {
        Socket().use { connection ->
            socket = connection
            connection.connect(InetSocketAddress("127.0.0.1", PORT), RETRY_MS.toInt())
            val input = DataInputStream(connection.getInputStream())
            val track = createTrack()
            try {
                track.play()
                val chunk = ByteArray(CHUNK_BYTES)
                while (!stopped) {
                    input.readFully(chunk)
                    // Silence is left out: the track simply runs dry.
                    if (chunk.any { it != 0.toByte() }) track.write(chunk, 0, chunk.size)
                }
            } finally {
                track.release()
            }
        }
    }

    private fun createTrack(): AudioTrack {
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build()
        val minimum = AudioTrack.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        return AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minimum, CHUNK_BYTES * 2))
            .build()
    }

    private companion object {
        /** Must match the guest's `module-simple-protocol-tcp` in `bootstrap-xfce.sh`. */
        const val PORT = 4718
        const val SAMPLE_RATE = 48_000
        /** 20 ms of 16-bit stereo. */
        const val CHUNK_BYTES = SAMPLE_RATE / 50 * 4
        const val RETRY_MS = 500L
    }
}
