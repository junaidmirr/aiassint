package com.judev.fipperai

import android.util.Base64
import android.util.Log
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

class CloudSpeechManager {
    private val apiKey = "AQ.Ab8RN6IocyRnBkfKvR6AgAfd_C_Ui8o6aw5iNvhxjUZ8R_l1dw"
    private val sttEndpoint =
        "https://speech.googleapis.com/v1/speech:recognize?key=$apiKey"
    private val ttsEndpoint =
        "https://texttospeech.googleapis.com/v1/text:synthesize?key=$apiKey"

    fun transcribePcm(pcm: ByteArray, sampleRate: Int): String? {
        return try {
            val audioB64 = Base64.encodeToString(pcm, Base64.NO_WRAP)
            val requestBody = JSONObject()
                .put(
                    "config",
                    JSONObject()
                        .put("encoding", "LINEAR16")
                        .put("sampleRateHertz", sampleRate)
                        .put("languageCode", "en-US")
                        .put("model", "latest_short")
                        .put("enableAutomaticPunctuation", true)
                )
                .put("audio", JSONObject().put("content", audioB64))

            val responseText = postJson(sttEndpoint, requestBody.toString())
            val root = JSONObject(responseText)
            val results = root.optJSONArray("results") ?: return null
            if (results.length() == 0) return null
            val alternatives = results.getJSONObject(0).optJSONArray("alternatives") ?: return null
            if (alternatives.length() == 0) return null
            alternatives.getJSONObject(0).optString("transcript", null)
        } catch (e: Exception) {
            Log.e("CloudSpeechManager", "Transcription failed", e)
            null
        }
    }

    fun synthesize(text: String): ByteArray? {
        val voice = JSONObject()
            .put("languageCode", "en-US")
            .put("name", "en-US-Neural2-D")
        val audioConfig = JSONObject()
            .put("audioEncoding", "MP3")
            .put("speakingRate", 1.0)
            .put("pitch", 0.0)

        return try {
            val requestBody = JSONObject()
                .put("input", JSONObject().put("text", text))
                .put("voice", voice)
                .put("audioConfig", audioConfig)
            val responseText = postJson(ttsEndpoint, requestBody.toString())
            decodeAudioContent(responseText)
        } catch (e: Exception) {
            Log.e("CloudSpeechManager", "Cloud TTS failed", e)
            null
        }
    }

    private fun decodeAudioContent(responseText: String): ByteArray? {
        val root = JSONObject(responseText)
        val audioContent = root.optString("audioContent", "")
        if (audioContent.isBlank()) return null
        return Base64.decode(audioContent, Base64.DEFAULT)
    }

    private fun postJson(endpoint: String, body: String): String {
        val url = URL(endpoint)
        val conn = url.openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.setRequestProperty("Content-Type", "application/json")
        conn.doOutput = true
        BufferedOutputStream(conn.outputStream).use { it.write(body.toByteArray()) }

        val code = conn.responseCode
        val reader = if (code in 200..299) {
            BufferedReader(InputStreamReader(conn.inputStream))
        } else {
            BufferedReader(InputStreamReader(conn.errorStream))
        }
        val responseText = reader.readText()
        reader.close()
        conn.disconnect()

        if (code !in 200..299) {
            Log.e("CloudSpeechManager", "HTTP $code: $responseText")
            throw RuntimeException("HTTP $code")
        }
        return responseText
    }

}
