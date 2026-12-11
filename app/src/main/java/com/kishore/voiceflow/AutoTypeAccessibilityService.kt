package com.kishore.voiceflow

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class AutoTypeAccessibilityService : AccessibilityService() {

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val text = intent?.getStringExtra("TEXT_PAYLOAD") ?: return
            val autoSend = intent.getBooleanExtra("AUTO_SEND", false)
            typeAndOptionallySend(text, autoSend)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        val filter = IntentFilter("com.kishore.voiceflow.ACTION_AUTO_TYPE")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(receiver, filter)
        }
    }

    private fun typeAndOptionallySend(text: String, autoSend: Boolean) {
        val root = rootInActiveWindow ?: return
        val inputNode = findEditable(root) ?: return

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        inputNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        inputNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

        if (autoSend) {
            Handler(Looper.getMainLooper()).postDelayed({
                val updatedRoot = rootInActiveWindow ?: return@postDelayed
                findSendButton(updatedRoot)?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }, 350)
        }
    }

    private fun findEditable(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable && node.isFocusable) return node
        for (i in 0 until node.childCount) {
            val found = findEditable(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    private fun findSendButton(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        for (label in listOf("Send", "भेजें", "Submit")) {
            val nodes = root.findAccessibilityNodeInfosByText(label)
            for (n in nodes) {
                if (n.isClickable) return n
                if (n.parent?.isClickable == true) return n.parent
            }
        }
        return null
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        unregisterReceiver(receiver)
    }
}

