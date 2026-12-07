package com.kishore.voiceflow

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView

class VoiceFlowAccessibilityService : AccessibilityService() {

    private lateinit var windowManager: WindowManager
    private lateinit var clipboardManager: ClipboardManager
    private var bubbleView: View? = null
    private var overlayPanel: View? = null
    private var webView: WebView? = null
    private var lastFocusedInput: AccessibilityNodeInfo? = null
    private var isPanelOpen = false
    private val appUrl = "https://voice-flow-ai-rho.vercel.app/"

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        if (!isPanelOpen) return@OnPrimaryClipChangedListener
        val clip = clipboardManager.primaryClip ?: return@OnPrimaryClipChangedListener
        if (clip.itemCount > 0) {
            val text = clip.getItemAt(0).coerceToText(this)?.toString() ?: return@OnPrimaryClipChangedListener
            if (text.isNotBlank()) {
                pasteIntoActiveField(text)
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboardManager.addPrimaryClipChangedListener(clipListener)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!Settings.canDrawOverlays(this)) return
        val source = event?.source ?: return

        if (event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED) {
            if (source.isEditable) {
                lastFocusedInput = source
                showBubble()
            } else if (!isPanelOpen) {
                hideBubble()
            }
        }
    }

    override fun onInterrupt() {
        removeAllViews()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showBubble() {
        if (bubbleView != null || isPanelOpen) return

        val bubble = TextView(this).apply {
            text = "🎙"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#0EA5E9"))
                setStroke(4, Color.parseColor("#38BDF8"))
            }
        }

        val params = WindowManager.LayoutParams(
            136, 136,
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
                        openFloatingPanel()
                    }
                    true
                }
                else -> false
            }
        }

        bubbleView = bubble
        windowManager.addView(bubble, params)
    }

    private fun hideBubble() {
        bubbleView?.let {
            runCatching { windowManager.removeView(it) }
            bubbleView = null
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun openFloatingPanel() {
        if (isPanelOpen) return
        hideBubble()
        isPanelOpen = true

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = 40f
                setColor(Color.parseColor("#121212"))
                setStroke(3, Color.parseColor("#0EA5E9"))
            }
            setPadding(16, 16, 16, 16)
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(16, 4, 8, 12)
        }

        val label = TextView(this).apply {
            text = "VoiceFlow AI"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val closeBtn = TextView(this).apply {
            text = "✕"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 16f
            setPadding(24, 8, 24, 8)
            setOnClickListener { closeFloatingPanel() }
        }

        topBar.addView(label)
        topBar.addView(closeBtn)

        val wv = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            webViewClient = WebViewClient()
            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest?) {
                    request?.grant(request.resources)
                }
            }
            loadUrl(appUrl)
        }

        val wvParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            680
        )

        container.addView(topBar)
        container.addView(wv, wvParams)

        val panelParams = WindowManager.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.92).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 140
        }

        webView = wv
        overlayPanel = container
        windowManager.addView(container, panelParams)
    }

    private fun closeFloatingPanel() {
        overlayPanel?.let {
            runCatching { windowManager.removeView(it) }
        }
        webView?.destroy()
        webView = null
        overlayPanel = null
        isPanelOpen = false
    }

    private fun pasteIntoActiveField(text: String) {
        Handler(Looper.getMainLooper()).postDelayed({
            closeFloatingPanel()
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
        }, 250)
    }

    private fun removeAllViews() {
        hideBubble()
        closeFloatingPanel()
    }

    override fun onDestroy() {
        clipboardManager.removePrimaryClipChangedListener(clipListener)
        removeAllViews()
        super.onDestroy()
    }
}
