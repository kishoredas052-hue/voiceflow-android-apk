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

    // Aapka live Render backend URL
    private val backendUrl = "https://personal-voice-agent-backend-1.onrender.com"

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS) // Render cold-start ke liye 60s
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private var offlineLlm: LlmInference? = null
    private var lastUsedTimestamp: Long = 0L

    fun isOnline(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    suspend fun processCommand(command: String): JSONObject = withContext(Dispatchers.IO) {
        if (isOnline()) {
            try {
                return@withContext callOnlineBackend(command)
            } catch (e: Exception) {
                // Network fail hone par offline fallback
                return@withContext callOfflineEdgeModel(command)
            }
        } else {
            return@withContext callOfflineEdgeModel(command)
        }
    }

    private fun callOnlineBackend(command: String): JSONObject {
        val payload = JSONObject().apply {
            put("command", command)
            put("mode", "ONLINE")
        }
        val body = payload.toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder()
            .url("$backendUrl/execute")
            .post(body)
            .build()

        httpClient.newCall(request).execute().use { response ->
            val respStr = response.body?.string() ?: "{}"
            return JSONObject(respStr)
        }
    }

    private fun callOfflineEdgeModel(command: String): JSONObject {
        // Offline model path (Download folder mein .bin ya .task file)
        val modelFile = File("/sdcard/Download/gemma-3-1b-it-int4.task")
        if (!modelFile.exists()) {
            return JSONObject().apply {
                put("action", "auto_type")
                put("params", JSONObject().apply {
                    put("text", command)
                    put("auto_send", false)
                })
                put("voice_reply", "Offline mode mein direct text type kar raha hoon.")
            }
        }

        if (offlineLlm == null) {
            val options = LlmInference.LlmInferenceOptions.builder()
                .setModelPath(modelFile.absolutePath)
                .setMaxTokens(256)
                .build()
            offlineLlm = LlmInference.createFromOptions(context, options)
        }
        lastUsedTimestamp = System.currentTimeMillis()

        val prompt = """
            Extract JSON for voice command: "$command".
            Keys: "action" ("auto_type" or "unknown"), "params" ({"text": "clean text", "auto_send": false}), "voice_reply" (short Hinglish reply).
            Respond ONLY JSON.
        """.trimIndent()

        val rawOutput = offlineLlm?.generateResponse(prompt) ?: "{}"
        val cleanJson = rawOutput.substringAfter("{").substringBeforeLast("}")
        return try {
            JSONObject("{$cleanJson}")
        } catch (e: Exception) {
            JSONObject().apply {
                put("action", "auto_type")
                put("params", JSONObject().apply { put("text", command); put("auto_send", false) })
                put("voice_reply", "Offline text taiyar hai.")
            }
        }
    }

    fun checkPendingAlerts(): List<String> {
        if (!isOnline()) return emptyList()
        return try {
            val request = Request.Builder().url("$backendUrl/alerts/pending").get().build()
            httpClient.newCall(request).execute().use { resp ->
                val json = JSONObject(resp.body?.string() ?: "{}")
                val arr = json.optJSONArray("notifications") ?: return emptyList()
                val list = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    list.add(arr.getJSONObject(i).optString("message"))
                }
                list
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    // 2 minute inactivity ke baad RAM free karne ke liye
    fun releaseOfflineModelIfIdle() {
        if (offlineLlm != null && (System.currentTimeMillis() - lastUsedTimestamp) > 120_000L) {
            offlineLlm?.close()
            offlineLlm = null
        }
    }    suspend fun askAgent(prompt: String): String {
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val res = routeQuery(prompt)
                res.optString("voice_reply", "Samajh nahi aaya")
            } catch (e: Exception) {
                "Server se connect nahi ho paya"
            }
        }
    }
    
}

