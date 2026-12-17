package com.example.portervoiceassistant

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.media.AudioAttributes
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.TextView
import androidx.core.content.ContextCompat
import java.util.Locale

class PorterVoiceAccessibilityService : AccessibilityService(), TextToSpeech.OnInitListener {

    companion object {
        @Volatile
        var instance: PorterVoiceAccessibilityService? = null

        private const val SCAN_THROTTLE_MS = 600L
        private const val REPEAT_COOLDOWN_MS = 20_000L
        private const val AUTO_CLOSE_OVERLAY_MS = 25_000L
        private const val MIC_TIMEOUT_MS = 8_000L
        private const val MAX_TREE_DEPTH = 15
        private const val MAX_NODES = 150
    }

    private var tts: TextToSpeech? = null
    private var isTtsReady = false
    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var speechRecognizer: SpeechRecognizer? = null

    private var lastScanTime = 0L
    private var lastAnnouncedSignature = ""
    private var lastAnnouncedTime = 0L
    private var currentHindiScript = ""
    private val mainHandler = Handler(Looper.getMainLooper())

    private val autoCloseRunnable = Runnable {
        removeOverlay()
    }

    private val micTimeoutRunnable = Runnable {
        stopSpeechRecognizerSafely()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        try {
            windowManager = getSystemService(WINDOW_SERVICE) as? WindowManager
            tts = TextToSpeech(this, this)
        } catch (_: Throwable) {
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            try {
                val engine = tts ?: return
                val preferredLocales = listOf(
                    Locale.forLanguageTag("hi-IN"),
                    Locale("hi"),
                    Locale.forLanguageTag("en-IN"),
                    Locale.getDefault()
                )
                for (locale in preferredLocales) {
                    val result = engine.setLanguage(locale)
                    if (result != TextToSpeech.LANG_MISSING_DATA &&
                        result != TextToSpeech.LANG_NOT_SUPPORTED
                    ) {
                        isTtsReady = true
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
                isTtsReady = false
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        try {
            val now = System.currentTimeMillis()
            if (now - lastScanTime < SCAN_THROTTLE_MS) return
            lastScanTime = now

            val rootNode = rootInActiveWindow ?: return
            val extractedTexts = mutableListOf<String>()
            val counter = IntArray(1)
            collectVisibleTexts(rootNode, extractedTexts, 0, counter)

            if (extractedTexts.isEmpty()) return

            val fare = extractedTexts.firstOrNull {
                it.contains("₹") || it.matches(Regex("""(?i).*\brs\.?\s*\d+.*"""))
            }
            val distance = extractedTexts.firstOrNull {
                it.matches(Regex("""(?i).*\b\d+(\.\d+)?\s*km\b.*"""))
            }

            if (fare != null && distance != null) {
                val addressCandidates = extractedTexts.filter {
                    it != fare &&
                        it != distance &&
                        it.length > 4 &&
                        !it.equals("Accept", ignoreCase = true) &&
                        !it.equals("Reject", ignoreCase = true) &&
                        !it.equals("Skip", ignoreCase = true) &&
                        !it.equals("Online", ignoreCase = true)
                }.distinct()

                val pickup = addressCandidates.getOrElse(0) { "Pickup jagah" }
                val drop = addressCandidates.getOrElse(1) { "Drop jagah" }

                val signature = "$fare|$distance|$pickup|$drop"
                if (signature != lastAnnouncedSignature || (now - lastAnnouncedTime) > REPEAT_COOLDOWN_MS) {
                    lastAnnouncedSignature = signature
                    lastAnnouncedTime = now
                    showOrderOverlayAndSpeak(fare, distance, pickup, drop)
                }
            }
        } catch (_: Throwable) {
            // Kabhi bhi service crash na ho
        }
    }

    private fun collectVisibleTexts(
        node: AccessibilityNodeInfo?,
        list: MutableList<String>,
        depth: Int,
        counter: IntArray
    ) {
        if (node == null || depth > MAX_TREE_DEPTH || counter[0] >= MAX_NODES) return
        counter[0]++

        try {
            val text = node.text?.toString()?.trim()
            if (!text.isNullOrEmpty()) {
                list.add(text)
            }
            val desc = node.contentDescription?.toString()?.trim()
            if (!desc.isNullOrEmpty() && desc != text) {
                list.add(desc)
            }

            val count = node.childCount
            for (i in 0 until count) {
                if (counter[0] >= MAX_NODES) break
                val child = try {
                    node.getChild(i)
                } catch (_: Throwable) {
                    null
                }
                if (child != null) {
                    collectVisibleTexts(child, list, depth + 1, counter)
                }
            }
        } catch (_: Throwable) {
        }
    }

    fun showOrderOverlayAndSpeak(fare: String, distance: String, pickup: String, drop: String) {
        mainHandler.post {
            try {
                removeOverlay()

                val inflater = LayoutInflater.from(this)
                val view = inflater.inflate(R.layout.overlay_order_card, null)

                val tvFare = view.findViewById<TextView>(R.id.tvFare)
                val tvDistance = view.findViewById<TextView>(R.id.tvDistance)
                val tvPickup = view.findViewById<TextView>(R.id.tvPickup)
                val tvDrop = view.findViewById<TextView>(R.id.tvDrop)
                val tvStatus = view.findViewById<TextView>(R.id.tvVoiceStatus)
                val btnReplay = view.findViewById<Button>(R.id.btnReplay)
                val btnMic = view.findViewById<Button>(R.id.btnMic)
                val btnClose = view.findViewById<Button>(R.id.btnClose)

                tvFare.text = fare
                tvDistance.text = distance
                tvPickup.text = "LENE KI JAGAH: $pickup"
                tvDrop.text = "CHHODNE KI JAGAH: $drop"

                val cleanFare = fare.replace("₹", "").replace("Rs.", "", true)
                    .replace("Rs", "", true).trim()
                val cleanDist = distance.replace("km", "", true).trim()

                currentHindiScript =
                    "Naya order aaya hai! $pickup se $drop tak. Duri $cleanDist kilometer. Kiraya $cleanFare rupaye."

                btnReplay.setOnClickListener {
                    resetAutoCloseTimer()
                    tvStatus.text = "Dubara bol raha hai..."
                    speakHindi(currentHindiScript)
                }

                btnMic.setOnClickListener {
                    resetAutoCloseTimer()
                    startVoiceCommand(tvStatus)
                }

                btnClose.setOnClickListener {
                    stopSpeakingSafely()
                    stopSpeechRecognizerSafely()
                    removeOverlay()
                }

                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    y = 50
                }

                windowManager?.addView(view, params)
                overlayView = view
                resetAutoCloseTimer()
                speakHindi(currentHindiScript)
            } catch (_: Throwable) {
                // Agar overlay display na ho sake toh bhi Hindi awaaz zaroor bole
                speakHindi(currentHindiScript)
            }
        }
    }

    private fun resetAutoCloseTimer() {
        mainHandler.removeCallbacks(autoCloseRunnable)
        mainHandler.postDelayed(autoCloseRunnable, AUTO_CLOSE_OVERLAY_MS)
    }

    private fun speakHindi(text: String) {
        if (!isTtsReady || text.isBlank()) return
        try {
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "PORTER_ORDER_UTTERANCE")
        } catch (_: Throwable) {
        }
    }

    private fun stopSpeakingSafely() {
        try {
            tts?.stop()
        } catch (_: Throwable) {
        }
    }

    private fun startVoiceCommand(tvStatus: TextView) {
        try {
            val hasMicPermission = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED

            if (!hasMicPermission) {
                tvStatus.text = "Mic permission band hai. App khol kar allow karein."
                speakHindi("Mic permission chalu nahi hai.")
                return
            }

            if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                tvStatus.text = "Is phone mein voice command support nahi hai."
                speakHindi("Is phone mein voice command uplabdh nahi hai.")
                return
            }

            stopSpeakingSafely()
            stopSpeechRecognizerSafely()

            val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
            speechRecognizer = recognizer

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            }

            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    tvStatus.text = "Boliye: 'Haan', 'Nahi', ya 'Dubara'..."
                }

                override fun onResults(results: Bundle?) {
                    mainHandler.removeCallbacks(micTimeoutRunnable)
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val spoken = matches?.joinToString(" ")?.lowercase(Locale.ROOT) ?: ""

                    val isYes = listOf("haan", "ha ", "han", "le lo", "accept", "yes", "ok", "हाँ", "हां", "ले लो", "ठीक")
                        .any { spoken.contains(it) } || spoken == "ha"
                    val isNo = listOf("nahi", "nahin", "chhodo", "chodo", "reject", "no", "band", "नहीं", "छोड़ो", "बंद")
                        .any { spoken.contains(it) }
                    val isRepeat = listOf("dubara", "dobara", "phir", "fir", "suno", "repeat", "दुबारा", "दोबारा", "फिर", "सुनो")
                        .any { spoken.contains(it) }

                    when {
                        isYes -> {
                            speakHindi("Theek hai, ab Porter screen par hara button dabayein.")
                            removeOverlay()
                        }
                        isNo -> {
                            speakHindi("Card band kar diya gaya hai.")
                            removeOverlay()
                        }
                        isRepeat -> {
                            tvStatus.text = "Dubara bol raha hai..."
                            speakHindi(currentHindiScript)
                        }
                        else -> {
                            tvStatus.text = "Samajh nahi aaya. Bolo button dubara dabayein."
                        }
                    }
                    stopSpeechRecognizerSafely()
                }

                override fun onError(error: Int) {
                    mainHandler.removeCallbacks(micTimeoutRunnable)
                    tvStatus.text = "Awaaz saaf nahi aayi. Bolo button dubara dabayein."
                    stopSpeechRecognizerSafely()
                }

                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            recognizer.startListening(intent)
            mainHandler.postDelayed(micTimeoutRunnable, MIC_TIMEOUT_MS)
        } catch (_: Throwable) {
            tvStatus.text = "Mic shuru nahi ho paya. Dubara try karein."
            stopSpeechRecognizerSafely()
        }
    }

    private fun stopSpeechRecognizerSafely() {
        mainHandler.removeCallbacks(micTimeoutRunnable)
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Throwable) {
        }
        speechRecognizer = null
    }

    private fun removeOverlay() {
        mainHandler.removeCallbacks(autoCloseRunnable)
        val view = overlayView ?: return
        overlayView = null
        try {
            windowManager?.removeViewImmediate(view)
        } catch (_: Throwable) {
            try {
                windowManager?.removeView(view)
            } catch (_: Throwable) {
            }
        }
    }

    override fun onInterrupt() {
        stopSpeakingSafely()
        stopSpeechRecognizerSafely()
        removeOverlay()
    }

    override fun onDestroy() {
        instance = null
        stopSpeakingSafely()
        try {
            tts?.shutdown()
        } catch (_: Throwable) {
        }
        stopSpeechRecognizerSafely()
        removeOverlay()
        super.onDestroy()
    }
}
