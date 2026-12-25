package com.shizuku.gameturbo.ui

import android.Manifest
import android.content.pm.PackageManager
import android.media.audiofx.PresetReverb
import android.os.Bundle
import android.widget.Button
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.shizuku.gameturbo.R
import com.shizuku.gameturbo.shizuku.VoiceDspConfig
import com.shizuku.gameturbo.shizuku.VoiceDspEngine

class VoiceStudioActivity : AppCompatActivity() {

    private val engine = VoiceDspEngine()
    private lateinit var btnToggle: Button

    private lateinit var sbPitch: SeekBar
    private lateinit var sbGate: SeekBar
    private lateinit var sbGain: SeekBar
    private lateinit var sbEqLow: SeekBar
    private lateinit var sbEqMid: SeekBar
    private lateinit var sbEqHigh: SeekBar
    private lateinit var swNs: Switch
    private lateinit var swAec: Switch
    private lateinit var swReverb: Switch
    private lateinit var swBypass: Switch

    private lateinit var tvPitch: TextView
    private lateinit var tvGate: TextView
    private lateinit var tvGain: TextView
    private lateinit var tvEqLow: TextView
    private lateinit var tvEqMid: TextView
    private lateinit var tvEqHigh: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_voice_studio)

        btnToggle = findViewById(R.id.btnToggleMonitor)
        sbPitch = findViewById(R.id.sbPitch)
        sbGate = findViewById(R.id.sbGate)
        sbGain = findViewById(R.id.sbInputGain)
        sbEqLow = findViewById(R.id.sbEqLow)
        sbEqMid = findViewById(R.id.sbEqMid)
        sbEqHigh = findViewById(R.id.sbEqHigh)
        swNs = findViewById(R.id.swNs)
        swAec = findViewById(R.id.swAec)
        swReverb = findViewById(R.id.swReverb)
        swBypass = findViewById(R.id.swBypass)

        tvPitch = findViewById(R.id.tvPitchVal)
        tvGate = findViewById(R.id.tvGateVal)
        tvGain = findViewById(R.id.tvGainVal)
        tvEqLow = findViewById(R.id.tvEqLow)
        tvEqMid = findViewById(R.id.tvEqMid)
        tvEqHigh = findViewById(R.id.tvEqHigh)

        val seekListener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                pushConfig()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        }

        listOf(sbPitch, sbGate, sbGain, sbEqLow, sbEqMid, sbEqHigh).forEach {
            it.setOnSeekBarChangeListener(seekListener)
        }
        listOf(swNs, swAec, swReverb, swBypass).forEach {
            it.setOnCheckedChangeListener { _, _ -> pushConfig() }
        }

        btnToggle.setOnClickListener {
            if (engine.isRunning()) {
                engine.stop()
                btnToggle.text = "Mulai Tes Monitor Suara"
            } else {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                    != PackageManager.PERMISSION_GRANTED
                ) {
                    ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 3001)
                    return@setOnClickListener
                }
                pushConfig()
                val ok = engine.start()
                if (ok) {
                    btnToggle.text = "Hentikan Monitor Suara"
                } else {
                    Toast.makeText(this, "Gagal membuka audio DSP", Toast.LENGTH_SHORT).show()
                }
            }
        }

        findViewById<Button>(R.id.btnPresetAsli).setOnClickListener {
            applyPreset(pitchSt = 0, gateDb = -58, gainDb = 0, eqL = 0, eqM = 0, eqH = 0)
        }
        findViewById<Button>(R.id.btnPresetPerempuan).setOnClickListener {
            applyPreset(pitchSt = 6, gateDb = -56, gainDb = 0, eqL = -10, eqM = 8, eqH = 0)
        }
        findViewById<Button>(R.id.btnPresetWanita).setOnClickListener {
            applyPreset(pitchSt = 5, gateDb = -56, gainDb = 0, eqL = -8, eqM = 6, eqH = 1)
        }

        findViewById<Button>(R.id.btnResetDsp).setOnClickListener {
            applyPreset(pitchSt = 0, gateDb = -56, gainDb = 0, eqL = 0, eqM = 0, eqH = 0)
        }

        pushConfig()
    }

    private fun applyPreset(pitchSt: Int, gateDb: Int, gainDb: Int, eqL: Int, eqM: Int, eqH: Int) {
        sbPitch.progress = (pitchSt + 12).coerceIn(0, 24)
        sbGate.progress = (gateDb + 60).coerceIn(0, 60)
        sbGain.progress = gainDb.coerceIn(0, 18)
        sbEqLow.progress = (eqL + 12).coerceIn(0, 24)
        sbEqMid.progress = (eqM + 12).coerceIn(0, 24)
        sbEqHigh.progress = (eqH + 12).coerceIn(0, 24)
        swNs.isChecked = false
        swAec.isChecked = false
        swReverb.isChecked = false
        swBypass.isChecked = false
        pushConfig()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 3001) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                pushConfig()
                if (engine.start()) {
                    btnToggle.text = "Hentikan Monitor Suara"
                } else {
                    Toast.makeText(this, "Gagal membuka audio DSP", Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(this, "Izin mikrofon ditolak", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onStop() {
        if (engine.isRunning()) {
            engine.stop()
            btnToggle.text = "Mulai Tes Monitor Suara"
        }
        super.onStop()
    }

    override fun onDestroy() {
        engine.stop()
        super.onDestroy()
    }

    private fun pushConfig() {
        val pitch = (sbPitch.progress - 12).toFloat()
        val gate = (sbGate.progress - 60).toFloat()
        val gain = sbGain.progress.toFloat()
        val eqL = sbEqLow.progress - 12
        val eqM = sbEqMid.progress - 12
        val eqH = sbEqHigh.progress - 12

        tvPitch.text = "Tune / Pitch: ${if (pitch > 0) "+" else ""}${pitch.toInt()} st"
        tvGate.text = "Noise Gate: ${gate.toInt()} dB"
        tvGain.text = "Input Gain: +${gain.toInt()} dB"
        tvEqLow.text = "EQ Low (Bass 200Hz): ${if (eqL > 0) "+" else ""}$eqL dB"
        tvEqMid.text = "EQ Mid (Vokal 1kHz): ${if (eqM > 0) "+" else ""}$eqM dB"
        tvEqHigh.text = "EQ High (Treble 4kHz): ${if (eqH > 0) "+" else ""}$eqH dB"

        engine.updateConfig(
            VoiceDspConfig(
                pitchSemitones = pitch,
                noiseGateDb = gate,
                inputGainDb = gain,
                eqLowDb = eqL,
                eqMidDb = eqM,
                eqHighDb = eqH,
                reverbPreset = if (swReverb.isChecked) PresetReverb.PRESET_MEDIUMROOM else PresetReverb.PRESET_NONE,
                noiseSuppression = swNs.isChecked,
                echoCancellation = swAec.isChecked,
                bypass = swBypass.isChecked
            )
        )
    }
}
