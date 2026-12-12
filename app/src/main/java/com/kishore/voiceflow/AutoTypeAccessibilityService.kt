package com.kishore.voiceflow

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class AutoTypeAccessibilityService : AccessibilityService() {

    companion object {
        var instance: AutoTypeAccessibilityService? = null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    fun typeTextIntoFocusedField(text: String, autoSend: Boolean = false): Boolean {
        val rootNode = rootInActiveWindow ?: return false
        val focusedNode = rootNode.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findFirstEditableNode(rootNode)
            ?: return false

        val existingText = focusedNode.text?.toString() ?: ""
        val hintText = focusedNode.hintText?.toString() ?: ""
        val finalText = if (existingText.isNotBlank() && existingText != hintText) {
            "$existingText $text"
        } else {
            text
        }

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, finalText)
        }
        val typed = focusedNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

        if (typed && autoSend) {
            clickSendButton(rootNode)
        }
        return typed
    }

    private fun findFirstEditableNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        if (node.isEditable) return node
        for (i in 0 until node.childCount) {
            val found = findFirstEditableNode(node.getChild(i))
            if (found != null) return found
        }
        return null
    }

    private fun clickSendButton(rootNode: AccessibilityNodeInfo): Boolean {
        val sendKeywords = listOf("Send", "भेजें", "Post", "Submit")
        for (keyword in sendKeywords) {
            val nodes = rootNode.findAccessibilityNodeInfosByText(keyword)
            for (node in nodes) {
                if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true
                }
                var parent = node.parent
                while (parent != null) {
                    if (parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        return true
                    }
                    parent = parent.parent
                }
            }
        }
        return false
    }
}
