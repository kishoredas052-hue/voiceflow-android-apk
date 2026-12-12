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

    suspend fun askAgent(prompt: String): String = withContext(Dispatchers.IO) {
        if (!isOnline()) {
            return@withContext askOfflineModel(prompt)
        }

        val endpoints = listOf("/ask", "/chat", "/query", "/process", "/api/chat", "")
        val payload = JSONObject().apply {
            put("query", prompt)
            put("message", prompt)
            put("prompt", prompt)
            put("text", prompt)
            put("user", "Kishore")
        }.toString()

        val body = payload.toRequestBody("application/json; charset=utf-8".toMediaType())

        for (path in endpoints) {
            try {
                val request = Request.Builder()
                    .url("$renderBaseUrl$path")
                    .post(body)
                    .build()

                httpClient.newCall(request).execute().use { resp ->
                    val raw = resp.body?.string() ?: ""
                    if (resp.isSuccessful && raw.isNotBlank()) {
                        return@withContext try {
                            val json = JSONObject(raw)
                            json.optString(
                                "voice_reply",
                                json.optString("reply", json.optString("response", json.optString("answer", raw)))
                            )
                        } catch (_: Exception) {
                            raw
                        }
                    }
                }
            } catch (e: Exception) {
                return@withContext "Server connect error: ${e.message}"
            }
        }
        return@withContext "Render server par koi matching endpoint nahi mila (404). Apne backend repo ka main.py check karein."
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
