package com.silas.simplecam

import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Decodifica G.711 (A-law / u-law) para PCM 16 bits. */
object G711 {
    fun alaw(v: Int): Short {
        val a = v xor 0x55
        var t = (a and 0x0f) shl 4
        val seg = (a and 0x70) shr 4
        t = when (seg) { 0 -> t + 8; 1 -> t + 0x108; else -> (t + 0x108) shl (seg - 1) }
        return (if (a and 0x80 != 0) t else -t).toShort()
    }

    fun ulaw(v: Int): Short {
        val u = v.inv() and 0xff
        var t = ((u and 0x0f) shl 3) + 0x84
        t = t shl ((u and 0x70) shr 4)
        return (if (u and 0x80 != 0) 0x84 - t else t - 0x84).toShort()
    }

    private val ALAW = ShortArray(256) { alaw(it) }
    private val ULAW = ShortArray(256) { ulaw(it) }

    fun decode(src: ByteArray, off: Int, len: Int, alaw: Boolean): ShortArray {
        val table = if (alaw) ALAW else ULAW
        return ShortArray(len) { table[src[off + it].toInt() and 0xff] }
    }
}

/**
 * Toca o audio da camera. Comeca MUDO: enquanto mudo, os pacotes sao descartados e nada e tocado.
 * A reproducao roda numa thread propria (AudioTrack bloqueia na escrita); se acumular atraso, joga fora o excesso.
 */
class AudioPlayer {
    @Volatile var muted = true
    @Volatile private var rate = 16000
    @Volatile private var released = false
    private val queue = LinkedBlockingQueue<ShortArray>()
    private var thread: Thread? = null

    fun configure(sampleRate: Int) { rate = sampleRate }

    /** Chamado pela rede para cada pacote de audio. Barato quando mudo. */
    fun push(buf: ByteArray, off: Int, len: Int, alaw: Boolean) {
        if (muted || released || len <= 0) return
        if (queue.size > MAX_QUEUE) queue.clear() // atrasou demais: recomeca perto do "agora"
        queue.offer(G711.decode(buf, off, len, alaw))
        if (thread == null) synchronized(this) {
            if (thread == null) thread = Thread({ loop() }, "audio").also { it.isDaemon = true; it.start() }
        }
    }

    private fun loop() {
        var track: AudioTrack? = null
        var playing = false
        try {
            while (!released) {
                val chunk = queue.poll(300, TimeUnit.MILLISECONDS)
                if (muted) {
                    if (playing) { runCatching { track?.pause(); track?.flush() }; playing = false }
                    queue.clear(); continue
                }
                if (chunk == null) continue
                if (track == null) track = makeTrack()
                if (!playing) { track?.play(); playing = true }
                track?.write(chunk, 0, chunk.size)
            }
        } catch (e: Exception) {
            Log.w(TAG, "audio parou: ${e.message}")
        } finally {
            runCatching { track?.stop() }; runCatching { track?.release() }
        }
    }

    private fun makeTrack(): AudioTrack {
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        Log.i(TAG, "AudioTrack ${rate} Hz mono, buffer min=$min")
        return AudioTrack(AudioManager.STREAM_MUSIC, rate, AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(min * 2, rate / 2), AudioTrack.MODE_STREAM)
    }

    fun release() { released = true; queue.clear() }

    private companion object { const val TAG = "SimpleCam"; const val MAX_QUEUE = 30 } // ~30 pacotes de 32 ms (512 amostras a 16 kHz) = ~1 s
}
