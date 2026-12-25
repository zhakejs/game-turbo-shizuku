package com.shizuku.gameturbo.shizuku

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.media.audiofx.PresetReverb
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

data class VoiceDspConfig(
    val pitchSemitones: Float = 0f,     // -12f .. +12f
    val noiseGateDb: Float = -56f,      // -60f .. 0f
    val inputGainDb: Float = 0f,        // 0f .. +18f
    val outputGain: Float = 0.92f,      // 0.0f .. 1.0f
    val eqLowDb: Int = 0,               // -12 .. +12 (Low Shelf @ 200 Hz)
    val eqMidDb: Int = 0,               // -12 .. +12 (Peaking @ 1050 Hz)
    val eqHighDb: Int = 0,              // -12 .. +12 (High Shelf @ 4200 Hz)
    val reverbPreset: Short = PresetReverb.PRESET_NONE,
    val noiseSuppression: Boolean = false,
    val echoCancellation: Boolean = false,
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
    private var reverb: PresetReverb? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var echoCanceler: AcousticEchoCanceler? = null

    // Pure-Kotlin Dual-Tap Hann Overlap-Add Pitch Shifter state (replaces Android Sonic time-stretcher)
    private val ringSize = 4096
    private val ringMask = ringSize - 1
    private val winLen = 1024 // ~23.2 ms at 44.1 kHz
    private val ringBuf = FloatArray(ringSize)
    private var writePos = 0
    private var phasor = 0.0

    // Smooth Noise Gate state (attack 5ms, hold 160ms, release 180ms — zero chopping)
    private var gateGain = 1.0f
    private var gateHoldSamples = 0
    private val holdSamplesTarget = (sampleRate * 0.16f).toInt()
    private val attackCoeff = 1.0f - kotlin.math.exp(-1.0 / (sampleRate * 0.005)).toFloat()
    private val releaseCoeff = 1.0f - kotlin.math.exp(-1.0 / (sampleRate * 0.180)).toFloat()

    // 3-band Biquad Formant EQ (Low Shelf 200 Hz, Mid Peak 1050 Hz, High Shelf 4200 Hz)
    private val lowShelf = BiquadFilter()
    private val midPeak = BiquadFilter()
    private val highShelf = BiquadFilter()
    private var lastEqLow = Int.MIN_VALUE
    private var lastEqMid = Int.MIN_VALUE
    private var lastEqHigh = Int.MIN_VALUE

    fun updateConfig(newConfig: VoiceDspConfig) {
        config = newConfig
        applyTrackEffects()
    }

    fun isRunning(): Boolean = running

    private fun resetDspState() {
        ringBuf.fill(0f)
        writePos = 0
        phasor = 0.0
        gateGain = 1.0f
        gateHoldSamples = 0
        lowShelf.reset()
        midPeak.reset()
        highShelf.reset()
        lastEqLow = Int.MIN_VALUE
        lastEqMid = Int.MIN_VALUE
        lastEqHigh = Int.MIN_VALUE
    }

    @SuppressLint("MissingPermission")
    fun start(): Boolean = synchronized(lifecycleLock) {
        if (running) return true
        resetDspState()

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

        val audioSource = if (config.noiseSuppression || config.echoCancellation) {
            MediaRecorder.AudioSource.VOICE_COMMUNICATION
        } else {
            MediaRecorder.AudioSource.MIC
        }

        val recorder = try {
            AudioRecord(
                audioSource,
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
            reverb = rev
        }

        running = true
        try {
            recorder.startRecording()
            track.play()
        } catch (_: Throwable) {
            running = false
            releaseSession(releasedFlag, recorder, track, ns, aec, rev)
            return false
        }
        applyTrackEffects()

        thread = Thread {
            val shortBuf = ShortArray(512)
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
                releaseSession(releasedFlag, recorder, track, ns, aec, rev)
            }
        }.apply {
            name = "GameTurbo-VoiceDSP"
            priority = Thread.MAX_PRIORITY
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
        rev: PresetReverb?
    ) {
        if (!releasedFlag.compareAndSet(false, true)) return
        synchronized(effectLock) {
            if (audioRecorder === recorder) audioRecorder = null
            if (audioTrack === track) audioTrack = null
            if (noiseSuppressor === ns) noiseSuppressor = null
            if (echoCanceler === aec) echoCanceler = null
            if (reverb === rev) reverb = null
        }
        try { recorder.stop() } catch (_: Throwable) {}
        try { recorder.release() } catch (_: Throwable) {}
        try { track.stop() } catch (_: Throwable) {}
        try { track.release() } catch (_: Throwable) {}
        try { ns?.release() } catch (_: Throwable) {}
        try { aec?.release() } catch (_: Throwable) {}
        try { rev?.release() } catch (_: Throwable) {}
    }

    private fun updateEqCoefficients(cfg: VoiceDspConfig) {
        if (cfg.eqLowDb != lastEqLow) {
            if (cfg.eqLowDb == 0) lowShelf.reset()
            else lowShelf.setLowShelf(sampleRate.toFloat(), 200f, cfg.eqLowDb.toFloat())
            lastEqLow = cfg.eqLowDb
        }
        if (cfg.eqMidDb != lastEqMid) {
            if (cfg.eqMidDb == 0) midPeak.reset()
            else midPeak.setPeaking(sampleRate.toFloat(), 1050f, 0.9f, cfg.eqMidDb.toFloat())
            lastEqMid = cfg.eqMidDb
        }
        if (cfg.eqHighDb != lastEqHigh) {
            if (cfg.eqHighDb == 0) highShelf.reset()
            else highShelf.setHighShelf(sampleRate.toFloat(), 4200f, cfg.eqHighDb.toFloat())
            lastEqHigh = cfg.eqHighDb
        }
    }

    private fun processPcm(buf: ShortArray, count: Int, cfg: VoiceDspConfig) {
        updateEqCoefficients(cfg)

        // 1. Block RMS for smooth Noise Gate decision
        var sumSq = 0.0
        for (i in 0 until count) {
            val norm = buf[i] / 32768.0
            sumSq += norm * norm
        }
        val rms = sqrt(sumSq / count.coerceAtLeast(1))
        val rmsDb = if (rms > 1e-6) (20.0 * log10(rms)).toFloat() else -90f
        val gateOpen = cfg.noiseGateDb <= -59f || rmsDb >= cfg.noiseGateDb
        if (gateOpen) {
            gateHoldSamples = holdSamplesTarget
        }

        val gainLinear = 10.0.pow(cfg.inputGainDb / 20.0).toFloat()
        val doPitch = abs(cfg.pitchSemitones) >= 0.1f
        val pitchRatio = if (doPitch) 2.0.pow(cfg.pitchSemitones / 12.0).coerceIn(0.5, 2.0) else 1.0
        val phasorStep = (1.0 - pitchRatio) / winLen.toDouble()
        val doLow = cfg.eqLowDb != 0
        val doMid = cfg.eqMidDb != 0
        val doHigh = cfg.eqHighDb != 0

        for (i in 0 until count) {
            // Smooth gate envelope (never hard-cuts syllables)
            val targetGate = if (gateOpen || gateHoldSamples > 0) {
                if (!gateOpen && gateHoldSamples > 0) gateHoldSamples--
                1.0f
            } else {
                0.015f // -36 dB gentle floor instead of harsh digital zero
            }
            val coeff = if (targetGate > gateGain) attackCoeff else releaseCoeff
            gateGain += coeff * (targetGate - gateGain)

            var x = (buf[i] / 32768.0f) * gainLinear * gateGain

            // 2. Dual-Tap Hann Overlap-Add Pitch Shifter
            ringBuf[writePos] = x
            if (doPitch) {
                val p1 = phasor
                var p2 = p1 + 0.5
                if (p2 >= 1.0) p2 -= 1.0

                val d1 = p1 * winLen
                val d2 = p2 * winLen
                val s1 = readRingInterpolated(writePos - d1)
                val s2 = readRingInterpolated(writePos - d2)

                val w1 = (0.5 * (1.0 - cos(2.0 * PI * p1))).toFloat()
                val w2 = (0.5 * (1.0 - cos(2.0 * PI * p2))).toFloat()
                x = s1 * w1 + s2 * w2

                phasor += phasorStep
                if (phasor >= 1.0) phasor -= 1.0
                else if (phasor < 0.0) phasor += 1.0
            }
            writePos = (writePos + 1) and ringMask

            // 3. 3-Band Biquad Formant EQ
            if (doLow) x = lowShelf.process(x)
            if (doMid) x = midPeak.process(x)
            if (doHigh) x = highShelf.process(x)

            // 4. Soft limiter (prevents harsh clipping at high Mid boost)
            if (abs(x) > 0.85f) {
                x = tanh(x.toDouble()).toFloat()
            }
            buf[i] = (x * 32767.0f).toInt().coerceIn(-32767, 32767).toShort()
        }
    }

    private fun readRingInterpolated(pos: Double): Float {
        var idx = pos
        while (idx < 0.0) idx += ringSize
        val i0 = idx.toInt() and ringMask
        val i1 = (i0 + 1) and ringMask
        val frac = (idx - idx.toInt()).toFloat()
        return ringBuf[i0] * (1.0f - frac) + ringBuf[i1] * frac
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
                } catch (_: Throwable) {
                }
            }
            reverb?.let { rev ->
                try {
                    val active = !cfg.bypass && cfg.reverbPreset != PresetReverb.PRESET_NONE
                    rev.preset = if (active) cfg.reverbPreset else PresetReverb.PRESET_NONE
                    rev.enabled = active
                    track?.setAuxEffectSendLevel(if (active) 0.45f else 0f)
                } catch (_: Throwable) {
                }
            }
        }
    }

    private class BiquadFilter {
        @Volatile private var b0 = 1.0f
        @Volatile private var b1 = 0.0f
        @Volatile private var b2 = 0.0f
        @Volatile private var a1 = 0.0f
        @Volatile private var a2 = 0.0f
        private var z1 = 0.0f
        private var z2 = 0.0f

        fun reset() {
            z1 = 0.0f
            z2 = 0.0f
        }

        fun setPeaking(sr: Float, freq: Float, q: Float, gainDb: Float) {
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * freq / sr
            val alpha = sin(w0) / (2.0 * q)
            val cw = cos(w0)
            val a0 = 1.0 + alpha / a
            b0 = ((1.0 + alpha * a) / a0).toFloat()
            b1 = ((-2.0 * cw) / a0).toFloat()
            b2 = ((1.0 - alpha * a) / a0).toFloat()
            a1 = ((-2.0 * cw) / a0).toFloat()
            a2 = ((1.0 - alpha / a) / a0).toFloat()
        }

        fun setLowShelf(sr: Float, freq: Float, gainDb: Float) {
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * freq / sr
            val cw = cos(w0)
            val sw = sin(w0)
            val alpha = sw / 2.0 * sqrt(2.0)
            val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
            val a0 = (a + 1.0) + (a - 1.0) * cw + twoSqrtAAlpha
            b0 = (a * ((a + 1.0) - (a - 1.0) * cw + twoSqrtAAlpha) / a0).toFloat()
            b1 = (2.0 * a * ((a - 1.0) - (a + 1.0) * cw) / a0).toFloat()
            b2 = (a * ((a + 1.0) - (a - 1.0) * cw - twoSqrtAAlpha) / a0).toFloat()
            a1 = (-2.0 * ((a - 1.0) + (a + 1.0) * cw) / a0).toFloat()
            a2 = (((a + 1.0) + (a - 1.0) * cw - twoSqrtAAlpha) / a0).toFloat()
        }

        fun setHighShelf(sr: Float, freq: Float, gainDb: Float) {
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * freq / sr
            val cw = cos(w0)
            val sw = sin(w0)
            val alpha = sw / 2.0 * sqrt(2.0)
            val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
            val a0 = (a + 1.0) - (a - 1.0) * cw + twoSqrtAAlpha
            b0 = (a * ((a + 1.0) + (a - 1.0) * cw + twoSqrtAAlpha) / a0).toFloat()
            b1 = (-2.0 * a * ((a - 1.0) + (a + 1.0) * cw) / a0).toFloat()
            b2 = (a * ((a + 1.0) + (a - 1.0) * cw - twoSqrtAAlpha) / a0).toFloat()
            a1 = (2.0 * ((a - 1.0) - (a + 1.0) * cw) / a0).toFloat()
            a2 = (((a + 1.0) - (a - 1.0) * cw - twoSqrtAAlpha) / a0).toFloat()
        }

        fun process(input: Float): Float {
            val out = b0 * input + z1
            z1 = b1 * input - a1 * out + z2
            z2 = b2 * input - a2 * out
            return out
        }
    }
}
