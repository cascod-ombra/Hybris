package com.hybris.app.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log

/**
 * Solo debug. Simula un'altra app che prende il focus audio per sempre (AUDIOFOCUS_GAIN):
 *   adb shell am broadcast -n com.hybris.app/.debug.FocusThief --es mode media --ei seconds 15
 * mode: media = suona silenzio (come un video), call = modalità chiamata, none = solo focus.
 */
class FocusThief : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val mode = intent.getStringExtra("mode") ?: "media"
        val seconds = intent.getIntExtra("seconds", 15).coerceIn(1, 600)
        val audio = context.getSystemService(AudioManager::class.java)
        Thread {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                .build()
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener { }
                .build()
            Log.i(TAG, "focus richiesto ($mode, $seconds s): ${audio.requestAudioFocus(request)}")
            val end = System.currentTimeMillis() + seconds * 1000L
            when (mode) {
                "media", "call" -> {
                    // Chiamata via app: modalità chiamata e audio voce (senza, Android annulla la modalità).
                    if (mode == "call") audio.mode = AudioManager.MODE_IN_COMMUNICATION
                    val trackAttrs = if (mode == "call") AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build() else attrs
                    val rate = 44_100
                    val buf = ShortArray(rate / 10)
                    val track = AudioTrack.Builder()
                        .setAudioAttributes(trackAttrs)
                        .setAudioFormat(
                            AudioFormat.Builder().setSampleRate(rate)
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
                        )
                        .setBufferSizeInBytes(buf.size * 2 * 4)
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build()
                    track.play()
                    while (System.currentTimeMillis() < end) track.write(buf, 0, buf.size)
                    track.stop()
                    track.release()
                    if (mode == "call") audio.mode = AudioManager.MODE_NORMAL
                }
                else -> Thread.sleep(seconds * 1000L)
            }
            Log.i(TAG, "fine ($mode): focus resta preso, audio fermo")
            // Come molte app vere: il focus non viene restituito subito.
            Thread.sleep(30_000L)
            audio.abandonAudioFocusRequest(request)
            Log.i(TAG, "focus restituito")
        }.start()
    }

    private companion object { const val TAG = "HybrisDiag" }
}
