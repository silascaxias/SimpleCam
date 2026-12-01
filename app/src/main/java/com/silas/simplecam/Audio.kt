package com.silas.simplecam

import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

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
