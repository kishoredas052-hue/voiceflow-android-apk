package com.kishore.voiceflow

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast

class VoiceFlowAccessibilityService : AccessibilityService() {

    private lateinit var windowManager: WindowManager
    private lateinit var clipboardManager: ClipboardManager
    private lateinit var audioManager: AudioManager
    private var bubbleView: View? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var lastFocusedInput: AccessibilityNodeInfo? = null
    private var isManualRecording = false
    private var isBeepMuted = false
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        initSpeechRecognizer()
    }

    private fun muteBeepSound() {
        if (isBeepMuted) return
        runCatching {
            audioManager.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_MUTE, 0)
            audioManager.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_MUTE, 0)
            isBeepMuted = true
        }
    }

    private fun unmuteBeepSound() {
        if (!isBeepMuted) return
        mainHandler.postDelayed({
            runCatching {
                audioManager.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_UNMUTE, 0)
                audioManager.adjustStreamVolume(AudioManager.STREAM_SYSTEM, AudioManager.ADJUST_UNMUTE, 0)
                isBeepMuted = false
            }
        }, 250)
    }

    private fun initSpeechRecognizer() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return
        speechRecognizer?.destroy()
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    unmuteBeepSound()
                    if (isManualRecording) updateBubbleState(listening = true)
                }

                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}

                override fun onError(error: Int) {
                    unmuteBeepSound()
                    if (isManualRecording) {
                        restartListeningSession()
                    } else {
                        updateBubbleState(listening = false)
                    }
                }

                override fun onResults(results: Bundle?) {
                    unmuteBeepSound()
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val rawText = matches?.firstOrNull()?.trim() ?: ""
                    if (rawText.isNotEmpty()) {
                        val cleaned = fixHinglishWords(rawText)
                        appendIntoActiveField(cleaned)
                    }
                    if (isManualRecording) {
                        restartListeningSession()
                    } else {
                        updateBubbleState(listening = false)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
    }

    private fun fixHinglishWords(input: String): String {
        var text = input
        val rules = listOf(
            Regex("\\b(?<!Google |Phone|Amazon )pay\\b(?! karo| karna| kar| kiya| kr| money| bill|tm)", RegexOption.IGNORE_CASE) to "pe",
            Regex("\\bhun\\b", RegexOption.IGNORE_CASE) to "hu",
            Regex("\\bhay\\b", RegexOption.IGNORE_CASE) to "hai",
            Regex("\\bhen\\b", RegexOption.IGNORE_CASE) to "hain",
            Regex("\\bmay\\b(?! be| I| you| we| he| she| it| they)", RegexOption.IGNORE_CASE) to "mein",
            Regex("\\bkey\\b(?! board| word| note| pad)", RegexOption.IGNORE_CASE) to "ki",
            Regex("\\bco\\b", RegexOption.IGNORE_CASE) to "ko",
            Regex("\\bsay\\b(?! something| that| what| it| yes| no)", RegexOption.IGNORE_CASE) to "se",
            Regex("\\bparr\\b", RegexOption.IGNORE_CASE) to "par"
        )
        for ((pattern, replacement) in rules) {
            text = text.replace(pattern) { match ->
                if (match.value.first().isUpperCase()) {
                    replacement.replaceFirstChar { it.uppercase() }
                } else {
                    replacement
                }
            }
        }
        return text
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!Settings.canDrawOverlays(this)) return

        val isKeyboardOpen = windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        val focused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val isTypingActive = (focused != null && focused.isEditable) && isKeyboardOpen

        if (isTypingActive) {
            lastFocusedInput = focused
            showBubble()
        } else if (!isManualRecording) {
            hideBubble()
        }
    }

    override fun onInterrupt() {
        stopManualRecording()
        hideBubble()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showBubble() {
        if (bubbleView != null) return

        val bubble = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#8B5CF6"))
                setStroke(5, Color.parseColor("#C4B5FD"))
            }
        }

        val params = WindowManager.LayoutParams(
            116, 116,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 32
            y = 420
        }

        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f

        bubble.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (touchX - event.rawX).toInt()
                    params.y = initialY + (event.rawY - touchY).toInt()
                    windowManager.updateViewLayout(bubble, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val moved = Math.abs(event.rawX - touchX) > 15 || Math.abs(event.rawY - touchY) > 15
                    if (!moved) {
                        toggleListening()
                    }
                    true
                }
                else -> false
            }
        }

        bubbleView = bubble
        windowManager.addView(bubble, params)
    }

    private fun toggleListening() {
        if (isManualRecording) {
            stopManualRecording()
        } else {
            startManualRecording()
        }
    }

    private fun startManualRecording() {
        if (speechRecognizer == null) initSpeechRecognizer()
        isManualRecording = true
        updateBubbleState(listening = true)
        launchRecognizerIntent(silent = false)
    }

    private fun restartListeningSession() {
        mainHandler.postDelayed({
            if (isManualRecording) {
                launchRecognizerIntent(silent = true)
            }
        }, 120)
    }

    private fun launchRecognizerIntent(silent: Boolean) {
        if (silent) muteBeepSound()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 5000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 5000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 3000L)
        }
        try {
            speechRecognizer?.startListening(intent)
        } catch (e: Exception) {
            unmuteBeepSound()
            isManualRecording = false
            updateBubbleState(listening = false)
            Toast.makeText(this, "Mic busy or unavailable", Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopManualRecording() {
        isManualRecording = false
        unmuteBeepSound()
        runCatching { speechRecognizer?.stopListening() }
        updateBubbleState(listening = false)
    }

    private fun updateBubbleState(listening: Boolean) {
        mainHandler.post {
            bubbleView?.apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor(if (listening) "#EF4444" else "#8B5CF6"))
                    setStroke(5, Color.parseColor(if (listening) "#FCA5A5" else "#C4B5FD"))
                }
            }
        }
    }

    private fun hideBubble() {
        bubbleView?.let {
            runCatching { windowManager.removeView(it) }
            bubbleView = null
        }
    }

    private fun appendIntoActiveField(text: String) {
        mainHandler.post {
            clipboardManager.setPrimaryClip(ClipData.newPlainText("VoiceFlow", text))
            val target = lastFocusedInput ?: rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (target != null && target.isEditable) {
                target.refresh()
                val rawExisting = if (target.isShowingHintText) "" else (target.text?.toString() ?: "")
                val hints = setOf("ask gemini", "message", "type a message", "write a message", "search", "comment")
                val existing = if (rawExisting.trim().lowercase() in hints) "" else rawExisting

                val updated = if (existing.isEmpty()) text else "$existing $text"
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
                }
                val setSuccess = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                if (!setSuccess) {
                    target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                }
            }
        }
    }

    override fun onDestroy() {
        isManualRecording = false
        unmuteBeepSound()
        speechRecognizer?.destroy()
        hideBubble()
        super.onDestroy()
    }
}
