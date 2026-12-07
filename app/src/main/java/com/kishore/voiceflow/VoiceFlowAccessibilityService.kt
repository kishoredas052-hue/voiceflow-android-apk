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
import java.util.Locale

class VoiceFlowAccessibilityService : AccessibilityService() {

    private lateinit var windowManager: WindowManager
    private lateinit var clipboardManager: ClipboardManager
    private var bubbleView: View? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var lastFocusedInput: AccessibilityNodeInfo? = null
    private var isListening = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        initSpeechRecognizer()
    }

    private fun initSpeechRecognizer() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return
        speechRecognizer?.destroy()
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    updateBubbleState(listening = true)
                }

                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    updateBubbleState(listening = false)
                }

                override fun onError(error: Int) {
                    isListening = false
                    updateBubbleState(listening = false)
                }

                override fun onResults(results: Bundle?) {
                    isListening = false
                    updateBubbleState(listening = false)
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val spokenText = matches?.firstOrNull()?.trim() ?: ""
                    if (spokenText.isNotEmpty()) {
                        pasteIntoActiveField(spokenText)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!Settings.canDrawOverlays(this)) return

        val isKeyboardOpen = windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        val focused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val isTypingActive = (focused != null && focused.isEditable) && isKeyboardOpen

        if (isTypingActive) {
            lastFocusedInput = focused
            showBubble()
        } else if (!isListening) {
            hideBubble()
        }
    }

    override fun onInterrupt() {
        stopListening()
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
        if (isListening) {
            stopListening()
        } else {
            startListening()
        }
    }

    private fun startListening() {
        if (speechRecognizer == null) initSpeechRecognizer()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        }
        try {
            isListening = true
            updateBubbleState(listening = true)
            speechRecognizer?.startListening(intent)
        } catch (e: Exception) {
            isListening = false
            updateBubbleState(listening = false)
            Toast.makeText(this, "Mic busy or unavailable", Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopListening() {
        isListening = false
        runCatching { speechRecognizer?.stopListening() }
        updateBubbleState(listening = false)
    }

    private fun updateBubbleState(listening: Boolean) {
        Handler(Looper.getMainLooper()).post {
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

    private fun pasteIntoActiveField(text: String) {
        Handler(Looper.getMainLooper()).post {
            clipboardManager.setPrimaryClip(ClipData.newPlainText("VoiceFlow", text))
            val target = lastFocusedInput ?: rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (target != null && target.isEditable) {
                target.refresh()
                val pasted = target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                if (!pasted) {
                    val existing = target.text?.toString() ?: ""
                    val args = Bundle().apply {
                        putCharSequence(
                            AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                            if (existing.isEmpty()) text else "$existing $text"
                        )
                    }
                    target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                }
            }
        }
    }

    override fun onDestroy() {
        speechRecognizer?.destroy()
        hideBubble()
        super.onDestroy()
    }
}
