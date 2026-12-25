package com.shizuku.gameturbo.shizuku

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.PlaybackParams
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.Equalizer
import android.media.audiofx.NoiseSuppressor
import android.media.audiofx.PresetReverb
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

data class VoiceDspConfig(
    val pitchSemitones: Float = 0f,     // -12f .. +12f
    val noiseGateDb: Float = -45f,      // -60f .. 0f
    val inputGainDb: Float = 0f,        // 0f .. +18f
    val outputGain: Float = 0.9f,       // 0.0f .. 1.0f
    val eqLowDb: Int = 0,               // -12 .. +12
    val eqMidDb: Int = 0,               // -12 .. +12
    val eqHighDb: Int = 0,              // -12 .. +12
    val reverbPreset: Short = PresetReverb.PRESET_NONE,
    val noiseSuppression: Boolean = true,
    val echoCancellation: Boolean = true,
    val bypass: Boolean = false
)

class VoiceDspEngine {

    private val sampleRate = 44100
    private val effectLock = Any()
    private val lifecycleLock = Any()

    @Volatile
    private var running = false

    @Volatile
    private var config = VoiceDspConfig()

    private var thread: Thread? = null
    private var audioRecorder: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var equalizer: Equalizer? = null
    private var reverb: PresetReverb? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var echoCanceler: AcousticEchoCanceler? = null

    fun updateConfig(newConfig: VoiceDspConfig) {
        config = newConfig
        applyTrackEffects()
    }

    fun isRunning(): Boolean = running

    @SuppressLint("MissingPermission")
    fun start(): Boolean = synchronized(lifecycleLock) {
        if (running) return true
        val minRec = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val minPlay = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minRec <= 0 || minPlay <= 0) return false
        val bufSize = maxOf(minRec, minPlay, 2048)

        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufSize * 2
            )
        } catch (_: Throwable) {
            return false
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            try { recorder.release() } catch (_: Throwable) {}
            return false
        }

        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufSize * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (_: Throwable) {
            try { recorder.release() } catch (_: Throwable) {}
            return false
        }
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            try { track.release() } catch (_: Throwable) {}
            try { recorder.release() } catch (_: Throwable) {}
            return false
        }

        val ns = try {
            if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(recorder.audioSessionId) else null
        } catch (_: Throwable) { null }
        val aec = try {
            if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(recorder.audioSessionId) else null
        } catch (_: Throwable) { null }
        val eq = try {
            Equalizer(0, track.audioSessionId)
        } catch (_: Throwable) { null }
        val rev = try {
            PresetReverb(0, 0).also { r ->
                track.attachAuxEffect(r.id)
                track.setAuxEffectSendLevel(0f)
            }
        } catch (_: Throwable) { null }

        val releasedFlag = AtomicBoolean(false)

        synchronized(effectLock) {
            audioRecorder = recorder
            audioTrack = track
            noiseSuppressor = ns
            echoCanceler = aec
            equalizer = eq
            reverb = rev
        }

        running = true
        try {
            recorder.startRecording()
            track.play()
        } catch (_: Throwable) {
            running = false
            releaseSession(releasedFlag, recorder, track, ns, aec, eq, rev)
            return false
        }
        applyTrackEffects()

        thread = Thread {
            val shortBuf = ShortArray(bufSize / 2)
            try {
                while (running) {
                    val read = recorder.read(shortBuf, 0, shortBuf.size)
                    if (read > 0 && running) {
                        val cfg = config
                        if (!cfg.bypass) {
                            processPcm(shortBuf, read, cfg)
                        }
                        track.write(shortBuf, 0, read)
                    } else if (read < 0) {
                        break
                    }
                }
            } catch (_: Throwable) {
            } finally {
                running = false
                releaseSession(releasedFlag, recorder, track, ns, aec, eq, rev)
            }
        }.apply {
            name = "GameTurbo-VoiceDSP"
            start()
        }
        return true
    }

    fun stop() = synchronized(lifecycleLock) {
        running = false
        synchronized(effectLock) {
            try { audioRecorder?.stop() } catch (_: Throwable) {}
            try { audioTrack?.pause(); audioTrack?.flush() } catch (_: Throwable) {}
        }
        try {
            thread?.join(600)
        } catch (_: Throwable) {
        }
        thread = null
    }

    private fun releaseSession(
        releasedFlag: AtomicBoolean,
        recorder: AudioRecord,
        track: AudioTrack,
        ns: NoiseSuppressor?,
        aec: AcousticEchoCanceler?,
        eq: Equalizer?,
        rev: PresetReverb?
    ) {
        if (!releasedFlag.compareAndSet(false, true)) return
        synchronized(effectLock) {
            if (audioRecorder === recorder) audioRecorder = null
            if (audioTrack === track) audioTrack = null
            if (noiseSuppressor === ns) noiseSuppressor = null
            if (echoCanceler === aec) echoCanceler = null
            if (equalizer === eq) equalizer = null
            if (reverb === rev) reverb = null
        }
        try { recorder.stop() } catch (_: Throwable) {}
        try { recorder.release() } catch (_: Throwable) {}
        try { track.stop() } catch (_: Throwable) {}
        try { track.release() } catch (_: Throwable) {}
        try { ns?.release() } catch (_: Throwable) {}
        try { aec?.release() } catch (_: Throwable) {}
        try { eq?.release() } catch (_: Throwable) {}
        try { rev?.release() } catch (_: Throwable) {}
    }

    private fun processPcm(buf: ShortArray, count: Int, cfg: VoiceDspConfig) {
        var sumSq = 0.0
        for (i in 0 until count) {
            val norm = buf[i] / 32768.0
            sumSq += norm * norm
        }
        val rms = sqrt(sumSq / count.coerceAtLeast(1))
        val rmsDb = if (rms > 1e-6) (20.0 * log10(rms)).toFloat() else -90f
        if (rmsDb < cfg.noiseGateDb) {
            for (i in 0 until count) buf[i] = 0
            return
        }

        val gainLinear = 10.0.pow(cfg.inputGainDb / 20.0).toFloat()
        if (gainLinear != 1f) {
            for (i in 0 until count) {
                val v = (buf[i] * gainLinear).toInt().coerceIn(-32767, 32767)
                buf[i] = v.toShort()
            }
        }
    }

    private fun applyTrackEffects() {
        val cfg = config
        synchronized(effectLock) {
            try { noiseSuppressor?.enabled = cfg.noiseSuppression && !cfg.bypass } catch (_: Throwable) {}
            try { echoCanceler?.enabled = cfg.echoCancellation && !cfg.bypass } catch (_: Throwable) {}
            val track = audioTrack
            if (track != null && track.state == AudioTrack.STATE_INITIALIZED) {
                try {
                    track.setVolume(cfg.outputGain.coerceIn(0f, 1f))
                    val pitchFactor = if (cfg.bypass) 1.0f else 2.0.pow(cfg.pitchSemitones / 12.0).toFloat().coerceIn(0.5f, 2.0f)
                    track.playbackParams = PlaybackParams().setSpeed(1.0f).setPitch(pitchFactor)
                } catch (_: Throwable) {
                }
            }

            equalizer?.let { eq ->
                try {
                    eq.enabled = !cfg.bypass
                    val bands = eq.numberOfBands.toInt()
                    if (bands >= 3) {
                        val range = eq.bandLevelRange
                        val minLv = range[0].toInt()
                        val maxLv = range[1].toInt()
                        val lowMb = (cfg.eqLowDb * 100).coerceIn(minLv, maxLv).toShort()
                        val midMb = (cfg.eqMidDb * 100).coerceIn(minLv, maxLv).toShort()
                        val highMb = (cfg.eqHighDb * 100).coerceIn(minLv, maxLv).toShort()
                        eq.setBandLevel(0, lowMb)
                        eq.setBandLevel((bands / 2).toShort(), midMb)
                        eq.setBandLevel((bands - 1).toShort(), highMb)
                    }
                } catch (_: Throwable) {
                }
            }

            reverb?.let { rev ->
                try {
                    val active = !cfg.bypass && cfg.reverbPreset != PresetReverb.PRESET_NONE
                    rev.preset = if (active) cfg.reverbPreset else PresetReverb.PRESET_NONE
                    rev.enabled = active
                    track?.setAuxEffectSendLevel(if (active) 0.55f else 0f)
                } catch (_: Throwable) {
                }
            }
        }
    }
}
