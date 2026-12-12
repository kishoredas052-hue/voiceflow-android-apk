package com.kishore.voiceflow

import android.app.*
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.*
import android.speech.*
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import java.util.Locale

class VoiceAgentService : Service() {

    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private lateinit var router: AgentBrainRouter
    private var isRunning = false
    private var isSpeaking = false
    private var isListening = false

    private var savedNotifVol = -1
    private var savedSystemVol = -1

    companion object {
        const val ACTION_LOG = "com.kishore.voiceflow.ACTION_LOG"
        const val EXTRA_TEXT = "extra_text"
    }

    override fun onCreate() {
        super.onCreate()
        router = AgentBrainRouter(this)
        startForegroundNotification()

        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale("hi", "IN")
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        isSpeaking = true
                    }
                    override fun onDone(utteranceId: String?) {
                        serviceScope.launch {
                            isSpeaking = false
                            delay(600L)
                            startListening()
                        }
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        isSpeaking = false
                        scheduleRestart(1000L)
                    }
                })
            }
        }
        setupSpeechRecognizer()
    }

    private fun broadcastLog(message: String) {
        val intent = Intent(ACTION_LOG).apply {
            setPackage(packageName)
            putExtra(EXTRA_TEXT, message)
        }
        sendBroadcast(intent)
    }

    private fun startForegroundNotification() {
        val channelId = "voiceflow_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "VoiceFlow Agent",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setSound(null, null)
                enableVibration(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("VoiceFlow Active")
            .setContentText("Say 'Nova' to command")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setSilent(true)
            .build()
        startForeground(101, notification)
    }

    private fun setupSpeechRecognizer() {
        speechRecognizer?.destroy()
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                isListening = true
                // Mic start beep nikalne ke 250ms baad volume wapas restore karein
                serviceScope.launch {
                    delay(250L)
                    unmuteBeep()
                }
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                isListening = false
                muteBeep()
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onError(error: Int) {
                isListening = false
                muteBeep()
                serviceScope.launch {
                    delay(300L)
                    unmuteBeep()
                }
                // Lamba gap taaki baar-baar restart loop na bane
                val waitTime = if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 3000L else 2200L
                scheduleRestart(waitTime)
            }

            override fun onResults(results: Bundle?) {
                isListening = false
                serviceScope.launch {
                    delay(250L)
                    unmuteBeep()
                }
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val spokenText = matches?.firstOrNull() ?: ""
                if (spokenText.isNotBlank()) {
                    broadcastLog("आप: $spokenText")
                    handleCommand(spokenText)
                } else {
                    scheduleRestart(1500L)
                }
            }
        })
    }

    private fun muteBeep() {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (savedNotifVol == -1) {
                savedNotifVol = am.getStreamVolume(AudioManager.STREAM_NOTIFICATION)
            }
            if (savedSystemVol == -1) {
                savedSystemVol = am.getStreamVolume(AudioManager.STREAM_SYSTEM)
            }
            am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, 0, 0)
            am.setStreamVolume(AudioManager.STREAM_SYSTEM, 0, 0)
        } catch (_: Exception) {}
    }

    private fun unmuteBeep() {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (savedNotifVol >= 0) {
                am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, savedNotifVol, 0)
                savedNotifVol = -1
            }
            if (savedSystemVol >= 0) {
                am.setStreamVolume(AudioManager.STREAM_SYSTEM, savedSystemVol, 0)
                savedSystemVol = -1
            }
        } catch (_: Exception) {}
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!isRunning || isSpeaking) return
        serviceScope.launch {
            delay(delayMs)
            startListening()
        }
    }

    private fun startListening() {
        if (!isRunning || isSpeaking || isListening) return
        muteBeep()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
            // 5 second tak khamoshi par bhi mic baar-baar band nahi hoga
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 5000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 5000L)
        }
        try {
            speechRecognizer?.startListening(intent)
        } catch (_: Exception) {
            unmuteBeep()
            scheduleRestart(2500L)
        }
    }
    
    private fun speakAndResume(reply: String) {
        isSpeaking = true
        isListening = false
        speechRecognizer?.cancel()
        unmuteBeep()
        val params = Bundle().apply {
            putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "utt_id")
        }
        tts?.speak(reply, TextToSpeech.QUEUE_FLUSH, params, "utt_id")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP_AGENT") {
            isRunning = false
            isListening = false
            unmuteBeep()
            speechRecognizer?.destroy()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!isRunning) {
            isRunning = true
            broadcastLog("VoiceFlow चालू है। 'Nova' बोलकर कमांड दें...")
            startListening()
        }
        return START_STICKY
    }
    private fun handleCommand(text: String) {
        val lower = text.lowercase()
        if (!lower.contains("nova") && !lower.contains("नोवा")) {
            scheduleRestart(1200L)
            return
        }

        val cleanQuery = text.replace(Regex("(?i)nova|नोवा"), "").trim()
        if (cleanQuery.isBlank()) {
            speakAndResume("हाँ किशोर बोलिए")
            return
        }

        val isSendCmd = cleanQuery.matches(Regex("(?i)^(send|bhejo|भेजो)\\s+.*"))
        val isTypeCmd = cleanQuery.matches(Regex("(?i)^(type|likho|लिखो)\\s+.*"))

        if (isSendCmd || isTypeCmd) {
            val textToType = cleanQuery.replace(Regex("(?i)^(send|bhejo|भेजो|type|likho|लिखो)\\s+"), "").trim()
            val success = AutoTypeAccessibilityService.instance?.typeTextIntoFocusedField(
                text = textToType,
                autoSend = isSendCmd
            ) ?: false

            val status = when {
                success && isSendCmd -> "भेज दिया: $textToType"
                success -> "टाइप कर दिया: $textToType"
                else -> "कोई टेक्स्ट बॉक्स नहीं मिला, पहले Accessibility चेक करें"
            }
            broadcastLog("Nova: $status")
            speakAndResume(status)
            return
        }

        broadcastLog("Nova सोच रहा है...")
        serviceScope.launch {
            val reply = router.askAgent(cleanQuery)
            broadcastLog("Nova: $reply")
            speakAndResume(reply)
        }
    }
    
    override fun onDestroy() {
        isRunning = false
        isListening = false
        unmuteBeep()
        speechRecognizer?.destroy()
        tts?.shutdown()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
