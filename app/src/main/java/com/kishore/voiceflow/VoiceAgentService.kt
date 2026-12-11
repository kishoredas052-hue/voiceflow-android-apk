package com.kishore.voiceflow

import android.app.*
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import java.util.Locale

class VoiceAgentService : Service(), TextToSpeech.OnInitListener {

    private lateinit var router: AgentBrainRouter
    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val handler = Handler(Looper.getMainLooper())

    // Apna wake word yahan badal sakte hain (lowercase mein)
    private var wakeWord = "nova"
    private var isAwaitingCommand = false

    override fun onCreate() {
        super.onCreate()
        router = AgentBrainRouter(this)
        tts = TextToSpeech(this, this)
        startForegroundNotification()
        initSpeechRecognizer()
        startListeningLoop()
        startBackgroundAlertChecker()
    }

    private fun startForegroundNotification() {
        val channelId = "voiceflow_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "VoiceFlow Agent Active",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("VoiceFlow Active")
            .setContentText("Say '$wakeWord' to give a command")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .build()

        startForeground(101, notification)
    }

    private fun initSpeechRecognizer() {
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val spoken = matches?.firstOrNull()?.lowercase(Locale.getDefault()) ?: ""
                handleSpokenText(spoken)
                restartListening(300)
            }

            override fun onError(error: Int) {
                restartListening(600)
            }

            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
    }

    private fun startListeningLoop() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        }
        try {
            speechRecognizer?.startListening(intent)
        } catch (_: Exception) {}
    }

    private fun restartListening(delayMs: Long) {
        handler.postDelayed({ startListeningLoop() }, delayMs)
    }

    private fun handleSpokenText(spoken: String) {
        if (spoken.isBlank()) return

        if (spoken.contains(wakeWord)) {
            val commandPart = spoken.substringAfter(wakeWord).trim()
            if (commandPart.isNotEmpty()) {
                executeCommand(commandPart)
            } else {
                isAwaitingCommand = true
                speak("Haan Kishore, boliye.")
            }
        } else if (isAwaitingCommand) {
            isAwaitingCommand = false
            executeCommand(spoken)
        }
    }

    private fun executeCommand(command: String) {
        serviceScope.launch {
            val result = router.processCommand(command)
            val action = result.optString("action")
            val params = result.optJSONObject("params")
            val reply = result.optString("voice_reply", "Done.")

            if (action == "auto_type" && params != null) {
                val text = params.optString("text", "")
                val autoSend = params.optBoolean("auto_send", false)
                val intent = Intent("com.kishore.voiceflow.ACTION_AUTO_TYPE").apply {
                    setPackage(packageName)
                    putExtra("TEXT_PAYLOAD", text)
                    putExtra("AUTO_SEND", autoSend)
                }
                sendBroadcast(intent)
            }
            speak(reply)
        }
    }

    private fun startBackgroundAlertChecker() {
        serviceScope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(300_000L) // Har 5 minute mein stock alerts aur RAM check
                router.releaseOfflineModelIfIdle()
                val alerts = router.checkPendingAlerts()
                for (msg in alerts) {
                    withContext(Dispatchers.Main) { speak(msg) }
                }
            }
        }
    }

    private fun speak(text: String) {
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "vf_tts")
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale("hi", "IN")
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        speechRecognizer?.destroy()
        tts?.shutdown()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

