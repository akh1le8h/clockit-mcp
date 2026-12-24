package dev.clockit.app.alarm

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import dev.clockit.app.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/** The alarm's sound on the alarm stream, getting louder over half a minute, and the vibration. */
class AlarmSound(private val context: Context, private val scope: CoroutineScope) : Noise {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attributes).build()
    private var job: Job? = null

    @Synchronized
    override fun play() {
        val before = job
        if (before?.isActive == true) return
        job = scope.launch(Dispatchers.IO) {
            // The one before gives back the audio focus when it ends. That must not take away ours.
            withTimeoutOrNull(1_000) { before?.join() }
            var voice: Voice? = null
            try {
                attemptQuietly { audio.requestAudioFocus(focus) }
                voice = promptly() ?: beep()
                var loudness = 0f
                while (isActive) {
                    if (voice?.sounds() == false) {
                        Log.w("The alarm sound stopped, going on with a beep")
                        voice.stop()
                        voice = beep()
                    }
                    loudness = min(1f, loudness + STEP.toFloat() / RAMP)
                    // During a call only a hint of it, next to the vibration. It goes on in full when the call is over.
                    voice?.volume(if (onThePhone()) IN_CALL else maxOf(START, loudness * loudness))
                    delay(STEP)
                }
            } finally {
                voice?.stop()
                attemptQuietly { audio.abandonAudioFocusRequest(focus) }
            }
        }
    }

    @Synchronized
    override fun stop() {
        job?.cancel()
        attemptQuietly { vibrator().cancel() }
    }

    private fun onThePhone() = audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION

    private class Voice(val volume: (Float) -> Unit, val sounds: () -> Boolean, val stop: () -> Unit)

    /** The alarm sound, unless it takes too long to open. Then nobody waits for it. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun promptly(): Voice? {
        val opening = scope.async(Dispatchers.IO) { ringtone() }
        return try {
            withTimeout(3_000) { opening.await() }
        } catch (e: CancellationException) {
            opening.invokeOnCompletion { error -> if (error == null) opening.getCompleted()?.stop?.invoke() }
            currentCoroutineContext().ensureActive()
            null
        }
    }

    /** The phone's own alarm sound. Before the first unlock it may not be readable. */
    private fun ringtone(): Voice? {
        for (type in listOf(RingtoneManager.TYPE_ALARM, RingtoneManager.TYPE_RINGTONE)) {
            val uri = RingtoneManager.getActualDefaultRingtoneUri(context, type) ?: continue
            val player = MediaPlayer()
            try {
                player.setAudioAttributes(attributes)
                player.setDataSource(context, uri)
                player.isLooping = true
                player.setVolume(START, START)
                player.prepare()
                player.start()
                return Voice({ player.setVolume(it, it) }, { player.isPlaying }, { attemptQuietly { player.stop() }; player.release() })
            } catch (e: Exception) {
                Log.w("The alarm sound can't be played", e)
                player.release()
            }
        }
        return null
    }

    /** Two beeps a second, made here, so there is always something to ring with. */
    private fun beep(): Voice? = try {
        val samples = beepSamples()
        val track = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(samples.size * 2)
            .build()
        track.write(samples, 0, samples.size)
        track.setLoopPoints(0, samples.size, -1)
        track.setVolume(START)
        track.play()
        Voice({ track.setVolume(it) }, { true }, { attemptQuietly { track.stop() }; track.release() })
    } catch (e: Exception) {
        Log.e("Not even a beep", e)
        null
    }

    override fun shake() = attemptQuietly {
        val effect = VibrationEffect.createWaveform(longArrayOf(0, 500, 500), 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vibrator().vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            @Suppress("DEPRECATION")
            vibrator().vibrate(effect, attributes)
        }
    }

    private fun vibrator(): Vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.getSystemService(VibratorManager::class.java).defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
    }

    private fun attemptQuietly(block: () -> Unit) {
        try { block() } catch (e: Exception) { Log.w("Sound or vibration", e) }
    }

    companion object {
        private const val STEP = 500L
        private const val RAMP = 30_000f
        private const val START = 0.05f
        private const val IN_CALL = 0.05f
        private const val RATE = 44_100

        /** One second: a beep of 150 ms, a pause, another beep, a longer pause. */
        internal fun beepSamples(): ShortArray = ShortArray(RATE) { i ->
            val ms = i * 1000 / RATE
            val into = when (ms) { in 0 until 150 -> ms; in 250 until 400 -> ms - 250; else -> -1 }
            if (into < 0) 0 else {
                // Soft edges, or it clicks.
                val edge = min(1.0, min(into, 150 - into) / 10.0)
                (sin(2 * PI * 880 * i / RATE) * edge * Short.MAX_VALUE * 0.8).toInt().toShort()
            }
        }
    }
}
