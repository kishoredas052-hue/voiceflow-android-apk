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

        broadcastLog("Nova sun raha hai... (ab apni poori command ya sawal bolein)")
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

    // Kisi bhi installed app ko naam se kholne ke liye
    private fun openAppByName(rawName: String): Boolean {
        val target = rawName.lowercase().trim()
        val pm = packageManager

        // Common apps ke direct package names
        val knownPackages = mapOf(
            "whatsapp" to "com.whatsapp",
            "व्हाट्सएप" to "com.whatsapp",
            "youtube" to "com.google.android.youtube",
            "यूट्यूब" to "com.google.android.youtube",
            "chrome" to "com.android.chrome",
            "क्रोम" to "com.android.chrome",
            "gmail" to "com.google.android.gm",
            "जीमेल" to "com.google.android.gm",
            "groww" to "com.nextbillion.groww",
            "ग्रो" to "com.nextbillion.groww",
            "settings" to "com.android.settings",
            "सेटिंग्स" to "com.android.settings",
            "camera" to "com.oplus.camera",
            "कैमरा" to "com.oplus.camera"
        )

        for ((key, pkg) in knownPackages) {
            if (target.contains(key)) {
                val launchIntent = pm.getLaunchIntentForPackage(pkg)
                if (launchIntent != null) {
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(launchIntent)
                    return true
                }
            }
        }

        // Baaki sabhi installed apps ke label se match karein
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = pm.queryIntentActivities(mainIntent, 0)
        for (info in apps) {
            val label = info.loadLabel(pm).toString().lowercase()
            if (label.contains(target) || target.contains(label)) {
                val launchIntent = pm.getLaunchIntentForPackage(info.activityInfo.packageName)
                if (launchIntent != null) {
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(launchIntent)
                    return true
                }
            }
        }
        return false
    }

    private fun handleCommand(cleanQuery: String) {
        if (cleanQuery.isBlank()) {
            speakAndResume("हाँ किशोर बोलिए", askFollowUp = true)
            return
        }

        // 1. Direct App Open command (e.g. "open whatsapp" / "whatsapp kholo")
        val openMatch = Regex("(?i)^(?:open|launch|start)\\s+(.+)$|^(.+?)\\s+(?:kholo|kholein|खोलो|ओपन करो|open karo)$")
            .find(cleanQuery)
        if (openMatch != null) {
            val appName = (openMatch.groupValues[1].ifBlank { openMatch.groupValues[2] }).trim()
            val opened = openAppByName(appName)
            val msg = if (opened) "ठीक है किशोर, $appName खोल दिया है।" else "$appName ऐप फ़ोन में नहीं मिला।"
            broadcastLog("Nova: $msg")
            speakAndResume(msg, askFollowUp = false)
            return
        }

        // 2. Direct voice auto-type / send commands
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

        // 3. Koi bhi sawal ya command Render AI backend ko bhejein
        val finalPrompt = if (lastAgentQuestion.isNotBlank()) {
            "Previous assistant question: '$lastAgentQuestion'. User's answer: '$cleanQuery'"
        } else {
            cleanQuery
        }

        broadcastLog("Nova सोच रहा है...")
        serviceScope.launch {
            val response = router.askAgent(finalPrompt)

            // Agar backend ne open_app / whatsapp action bheja hai
            if (response.action.contains("open", ignoreCase = true) ||
                response.action.contains("whatsapp", ignoreCase = true)
            ) {
                val targetApp = response.textToType.ifBlank {
                    if (response.action.contains("whatsapp", ignoreCase = true)) "whatsapp" else cleanQuery
                }
                openAppByName(targetApp)
            }

            // Agar backend ne auto_type ya message bheja hai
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
