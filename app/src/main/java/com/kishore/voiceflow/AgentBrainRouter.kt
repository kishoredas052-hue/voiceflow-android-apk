package com.kishore.voiceflow

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

data class AgentResponse(
    val voiceReply: String,
    val action: String = "none",
    val textToType: String = "",
    val autoSend: Boolean = false
)

class AgentBrainRouter(private val context: Context) {

    private val renderBaseUrl = "https://personal-voice-agent-backend-1.onrender.com"

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(45, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private var offlineLlm: LlmInference? = null
    private var lastOfflineUsedTime = 0L

    private fun isOnline(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    suspend fun askAgent(prompt: String): AgentResponse = withContext(Dispatchers.IO) {
        if (!isOnline()) {
            return@withContext AgentResponse(askOfflineModel(prompt))
        }

        try {
            val payload = JSONObject().apply {
                put("command", prompt)
                put("user", "Kishore")
            }.toString()

            val body = payload.toRequestBody("application/json; charset=utf-8".toMediaType())
            val request = Request.Builder()
                .url("$renderBaseUrl/execute")
                .post(body)
                .build()

            httpClient.newCall(request).execute().use { resp ->
                val raw = resp.body?.string() ?: ""
                if (resp.isSuccessful && raw.isNotBlank()) {
                    return@withContext try {
                        val json = JSONObject(raw)
                        val reply = json.optString("voice_reply", "Command process ho gaya")
                        val action = json.optString("action", "none")
                        val params = json.optJSONObject("params") ?: JSONObject()

                        val textToType = params.optString(
                            "text",
                            params.optString("message", params.optString("body", ""))
                        )
                        val autoSend = action.contains("send", ignoreCase = true) ||
                            params.optBoolean("auto_send", false)

                        AgentResponse(
                            voiceReply = reply,
                            action = action,
                            textToType = textToType,
                            autoSend = autoSend
                        )
                    } catch (_: Exception) {
                        AgentResponse(raw)
                    }
                } else {
                    return@withContext AgentResponse("Server error: HTTP ${resp.code}")
                }
            }
        } catch (e: Exception) {
            return@withContext AgentResponse("Server connect error: ${e.message}")
        }
    }

    private fun askOfflineModel(prompt: String): String {
        val modelFile = File("/storage/emulated/0/Download/gemma-3-1b-it-int4.task")
        if (!modelFile.exists()) {
            return "Internet nahi hai aur offline model file bhi Download folder mein nahi mili."
        }
        return try {
            if (offlineLlm == null) {
                val options = LlmInference.LlmInferenceOptions.builder()
                    .setModelPath(modelFile.absolutePath)
                    .setMaxTokens(256)
                    .build()
                offlineLlm = LlmInference.createFromOptions(context, options)
            }
            lastOfflineUsedTime = System.currentTimeMillis()
            offlineLlm?.generateResponse(prompt) ?: "Offline model se jawab nahi mila."
        } catch (e: Exception) {
            "Offline error: ${e.message}"
        }
    }

    fun checkPendingAlerts(): List<String> {
        if (!isOnline()) return emptyList()
        return try {
            val request = Request.Builder().url("$renderBaseUrl/alerts").get().build()
            httpClient.newCall(request).execute().use { resp ->
                val json = JSONObject(resp.body?.string() ?: "{}")
                val arr = json.optJSONArray("notifications") ?: return emptyList()
                val list = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    list.add(arr.getJSONObject(i).optString("message", ""))
                }
                list
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun releaseOfflineModelIfIdle() {
        if (offlineLlm != null && (System.currentTimeMillis() - lastOfflineUsedTime > 120_000L)) {
            offlineLlm?.close()
            offlineLlm = null
        }
    }
}
