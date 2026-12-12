package com.kishore.voiceflow

import android.Manifest
import android.app.*
import android.content.Intent
import android.content.pm.PackageManager
import android.os.*
import android.speech.*
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener as VoskListener
import org.vosk.android.SpeechService
import java.io.File
import java.io.FileOutputStream
import java.net.URL
import java.util.Locale
import java.util.zip.ZipInputStream

class VoiceAgentService : Service() {

    private var voskModel: Model? = null
    private var voskService: SpeechService? = null
    private var commandRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null

    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private lateinit var router: AgentBrainRouter

    private var isRunning = false
    private var isSpeaking = false
    private var isListeningCommand = false
    private var expectFollowUp = false
    private var lastAgentQuestion = ""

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
                            delay(350L)
                            if (expectFollowUp && isRunning) {
                                expectFollowUp = false
                                isListeningCommand = true
                                broadcastLog("Nova जवाब सुन रहा है...")
                                startCommandListening()
                            } else {
                                resumeWakeWordListening()
                            }
                        }
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        isSpeaking = false
                        expectFollowUp = false
                        resumeWakeWordListening()
                    }
                })
            }
        }
        setupCommandRecognizer()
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
            .setContentTitle("VoiceFlow Active (Vosk)")
            .setContentText("Say 'Nova' anytime — zero beep")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setSilent(true)
            .build()
        startForeground(101, notification)
    }

    private fun initVoskWakeWord() {
        serviceScope.launch(Dispatchers.IO) {
            try {
                val modelDir = File(filesDir, "vosk-model-en-in")
                if (!modelDir.exists() || modelDir.listFiles().isNullOrEmpty()) {
                    withContext(Dispatchers.Main) {
                        broadcastLog("Vosk wake-word model download ho raha hai (~36 MB, sirf ek baar)...")
                    }
                    downloadAndUnzipModel(
                        "https://alphacephei.com/vosk/models/vosk-model-small-en-in-0.4.zip",
                        modelDir
                    )
                }

                voskModel = Model(modelDir.absolutePath)
                withContext(Dispatchers.Main) {
                    broadcastLog("Vosk taiyar hai! Ab bina beep ke 'Nova' bolein...")
                    startVoskListening()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    broadcastLog("Vosk setup error: ${e.message}")
                }
            }
        }
    }

    private fun downloadAndUnzipModel(zipUrl: String, targetDir: File) {
        val tempZip = File(cacheDir, "vosk_model.zip")
        URL(zipUrl).openStream().use { input ->
            FileOutputStream(tempZip).use { output ->
                input.copyTo(output)
            }
        }
        targetDir.mkdirs()
        ZipInputStream(tempZip.inputStream()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val relativeName = entry.name.substringAfter("/")
                if (relativeName.isNotEmpty()) {
                    val outFile = File(targetDir, relativeName)
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { fos ->
                            zis.copyTo(fos)
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        tempZip.delete()
    }

    private fun startVoskListening() {
        if (!isRunning || isSpeaking || isListeningCommand) return
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) return

        try {
            voskService?.stop()
            voskService?.shutdown()

            val rec = Recognizer(voskModel, 16000.0f, "[\"nova\", \"noah\", \"november\", \"[unk]\"]")
            voskService = SpeechService(rec, 16000.0f)
            voskService?.startListening(object : VoskListener {
                override fun onPartialResult(hypothesis: String?) {
                    checkWakeWord(hypothesis)
                }
                override fun onResult(hypothesis: String?) {
                    checkWakeWord(hypothesis)
                }
                override fun onFinalResult(hypothesis: String?) {
                    checkWakeWord(hypothesis)
                }
                override fun onError(e: Exception?) {}
                override fun onTimeout() {}
            })
        } catch (e: Exception) {
            broadcastLog("Vosk mic error: ${e.message}")
        }
    }

    private fun checkWakeWord(jsonStr: String?) {
        if (jsonStr.isNullOrBlank() || isListeningCommand || isSpeaking) return
        try {
            val json = JSONObject(jsonStr)
            val text = (json.optString("partial") + " " + json.optString("text")).lowercase()
            if (text.contains("nova") || text.contains("noah")) {
                onWakeWordDetected()
            }
        } catch (_: Exception) {}
    }

    private fun onWakeWordDetected() {
        if (isListeningCommand) return
        isListeningCommand = true
        lastAgentQuestion = ""

        voskService?.stop()
        voskService?.shutdown()
        voskService = null

        broadcastLog("Nova sun raha hai... (ab apni poori command bolein)")
        startCommandListening()
    }

    private fun resumeWakeWordListening() {
        isListeningCommand = false
        lastAgentQuestion = ""
        if (isRunning && !isSpeaking) {
            startVoskListening()
        }
    }

    private fun setupCommandRecognizer() {
        commandRecognizer?.destroy()
        commandRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
        commandRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onError(error: Int) {
                broadcastLog("Koi command nahi mili, wapas 'Nova' mode par...")
                resumeWakeWordListening()
            }

            override fun onResults(results: Bundle?) {
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val spokenText = matches?.firstOrNull() ?: ""
                if (spokenText.isNotBlank()) {
                    val clean = spokenText.replace(Regex("(?i)^nova\\s*|^नोवा\\s*"), "").trim()
                    broadcastLog("आप: $clean")
                    handleCommand(clean)
                } else {
                    resumeWakeWordListening()
                }
            }
        })
    }

    private fun startCommandListening() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 3000L)
        }
        try {
            commandRecognizer?.startListening(intent)
        } catch (_: Exception) {
            resumeWakeWordListening()
        }
    }

    private fun handleCommand(cleanQuery: String) {
        if (cleanQuery.isBlank()) {
            speakAndResume("हाँ किशोर बोलिए", askFollowUp = true)
            return
        }

        // Direct voice auto-type / send commands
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
            speakAndResume(status, askFollowUp = false)
            return
        }

        // Agar pichle turn mein Nova ne sawal pucha tha to uska context saath bhejein
        val finalPrompt = if (lastAgentQuestion.isNotBlank()) {
            "Previous assistant question: '$lastAgentQuestion'. User's answer: '$cleanQuery'"
        } else {
            cleanQuery
        }

        broadcastLog("Nova सोच रहा है...")
        serviceScope.launch {
            val response = router.askAgent(finalPrompt)

            // Agar backend ne auto_type ya whatsapp message action bheja hai to screen par type/send karein
            if (response.textToType.isNotBlank() &&
                (response.action.contains("type", ignoreCase = true) ||
                 response.action.contains("whatsapp", ignoreCase = true) ||
                 response.action.contains("message", ignoreCase = true))
            ) {
                AutoTypeAccessibilityService.instance?.typeTextIntoFocusedField(
                    text = response.textToType,
                    autoSend = response.autoSend
                )
            }

            val shouldFollowUp = isQuestionReply(response.voiceReply)
            lastAgentQuestion = if (shouldFollowUp) response.voiceReply else ""

            broadcastLog("Nova: ${response.voiceReply}")
            speakAndResume(response.voiceReply, askFollowUp = shouldFollowUp)
        }
    }

    private fun isQuestionReply(reply: String): Boolean {
        val lower = reply.lowercase()
        return reply.contains("?") ||
            lower.contains("क्या ") ||
            lower.contains("कौन ") ||
            lower.contains("कहाँ ") ||
            lower.contains("कब ") ||
            lower.contains("बताइए") ||
            lower.contains("बोलिए") ||
            lower.contains("what ") ||
            lower.contains("which ") ||
            lower.contains("who ")
    }

    private fun speakAndResume(reply: String, askFollowUp: Boolean = false) {
        isSpeaking = true
        expectFollowUp = askFollowUp
        val params = Bundle().apply {
            putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "utt_id")
        }
        tts?.speak(reply, TextToSpeech.QUEUE_FLUSH, params, "utt_id")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP_AGENT") {
            isRunning = false
            isListeningCommand = false
            expectFollowUp = false
            voskService?.stop()
            voskService?.shutdown()
            commandRecognizer?.destroy()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!isRunning) {
            isRunning = true
            initVoskWakeWord()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        voskService?.stop()
        voskService?.shutdown()
        voskModel?.close()
        commandRecognizer?.destroy()
        tts?.shutdown()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
