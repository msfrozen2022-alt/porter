package com.example.portervoiceassistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.os.Bundle
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.Locale

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var tvStatus: TextView
    private var guideTts: TextToSpeech? = null
    private var isGuideTtsReady = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvServiceStatus)
        val btnVoiceGuide = findViewById<Button>(R.id.btnVoiceGuide)
        val btnEnable = findViewById<Button>(R.id.btnEnableService)
        val btnHindiVoice = findViewById<Button>(R.id.btnInstallHindiVoice)
        val btnTestDemo = findViewById<Button>(R.id.btnTestDemoOrder)

        try {
            guideTts = TextToSpeech(this, this)
        } catch (_: Throwable) {
            isGuideTtsReady = false
        }

        requestMicPermissionIfNeeded()

        btnVoiceGuide.setOnClickListener {
            val running = PorterVoiceAccessibilityService.instance != null
            val msg = if (running) {
                "Porter Hindi Sahayak chalu hai. Ab aap Porter app khol sakte hain. Demo sunne ke liye neeche orange button dabayein."
            } else {
                "Namaste. Shuru karne ke liye hara button dabayein. Phir list mein Porter Hindi Voice Sahayak chalu karein."
            }
            speakGuide(msg)
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }

        btnEnable.setOnClickListener {
            speakGuide("Ab list mein Porter Hindi Voice Sahayak dhund kar chalu karein.")
            openAccessibilitySettingsSafely()
        }

        btnHindiVoice.setOnClickListener {
            openTtsSettingsSafely()
        }

        btnTestDemo.setOnClickListener {
            val service = PorterVoiceAccessibilityService.instance
            if (service == null) {
                val msg = "Pehle hara button dabakar Porter Hindi Voice Sahayak chalu karein."
                speakGuide(msg)
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            } else {
                service.showOrderOverlayAndSpeak(
                    fare = "₹450",
                    distance = "12 km",
                    pickup = "Okhla Phase 2",
                    drop = "Noida Sector 62"
                )
            }
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            try {
                val engine = guideTts ?: return
                val locales = listOf(
                    Locale.forLanguageTag("hi-IN"),
                    Locale("hi"),
                    Locale.forLanguageTag("en-IN"),
                    Locale.getDefault()
                )
                for (loc in locales) {
                    val res = engine.setLanguage(loc)
                    if (res != TextToSpeech.LANG_MISSING_DATA &&
                        res != TextToSpeech.LANG_NOT_SUPPORTED
                    ) {
                        isGuideTtsReady = true
                        break
                    }
                }
                engine.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                engine.setSpeechRate(0.92f)
            } catch (_: Throwable) {
                isGuideTtsReady = false
            }
        }
    }

    private fun speakGuide(text: String) {
        if (!isGuideTtsReady) return
        try {
            guideTts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "GUIDE_MSG")
        } catch (_: Throwable) {
        }
    }

    private fun requestMicPermissionIfNeeded() {
        try {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.RECORD_AUDIO),
                    101
                )
            }
        } catch (_: Throwable) {
        }
    }

    private fun openAccessibilitySettingsSafely() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (_: Throwable) {
            try {
                startActivity(Intent(Settings.ACTION_SETTINGS))
                Toast.makeText(
                    this,
                    "Settings mein Accessibility khol kar Porter Hindi Voice Sahayak ON karein",
                    Toast.LENGTH_LONG
                ).show()
            } catch (_: Throwable) {
                Toast.makeText(this, "Phone Settings manually kholein", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun openTtsSettingsSafely() {
        try {
            startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA))
        } catch (_: Throwable) {
            try {
                startActivity(Intent("com.android.settings.TTS_SETTINGS"))
            } catch (_: Throwable) {
                try {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    Toast.makeText(
                        this,
                        "Text-to-Speech setting mein Hindi language chunein",
                        Toast.LENGTH_LONG
                    ).show()
                } catch (_: Throwable) {
                    Toast.makeText(this, "TTS setting is phone mein nahi mili", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val isRunning = PorterVoiceAccessibilityService.instance != null
        if (isRunning) {
            tvStatus.text = "CHALU HAI (ON)"
            tvStatus.setTextColor(0xFF15803D.toInt())
            tvStatus.setBackgroundResource(R.drawable.bg_status_on)
        } else {
            tvStatus.text = "BAND HAI (OFF)"
            tvStatus.setTextColor(0xFFB91C1C.toInt())
            tvStatus.setBackgroundResource(R.drawable.bg_status_off)
        }
    }

    override fun onDestroy() {
        try {
            guideTts?.stop()
            guideTts?.shutdown()
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }
}
