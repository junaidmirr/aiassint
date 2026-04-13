package com.judev.fipperai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.Base64
import com.google.ai.client.generativeai.GenerativeModel
import com.google.ai.client.generativeai.type.content
import com.google.ai.client.generativeai.type.generationConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.ByteArrayOutputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject

class GeminiManager {
    private val apiKey = "AIzaSyAWi-r37tD38d20YBzSL1YcmovazUhEhkU"
    
    private val systemInstruction = "Give point-to-point answers only. No extra explanations or conversational filler. End-to-end info based strictly on the prompt."

    private val model = GenerativeModel(
        modelName = "gemini-2.5-flash",
        apiKey = apiKey,
        generationConfig = generationConfig {
            temperature = 0.4f
            topK = 32
            topP = 1f
            maxOutputTokens = 1024
        }
    )

    private val imageEndpoint =
        "https://generativelanguage.googleapis.com/v1beta/models/gemini-3-pro-image-preview:generateContent?key=$apiKey"

    suspend fun generateResponse(prompt: String): String? {
        return try {
            val response = model.generateContent(content {
                text(systemInstruction)
                text(prompt)
            })
            response.text
        } catch (e: Exception) {
            Log.e("GeminiManager", "Text generation failed", e)
            "Error: ${e.localizedMessage}"
        }
    }

    suspend fun generateVisionResponse(prompt: String, bitmap: Bitmap): String? {
        return try {
            val response = model.generateContent(content {
                text(systemInstruction)
                text(prompt)
                image(bitmap)
            })
            response.text
        } catch (e: Exception) {
            Log.e("GeminiManager", "Vision analysis failed", e)
            "Error: ${e.localizedMessage}"
        }
    }

    suspend fun generateImage(prompt: String, sourceBitmap: Bitmap? = null): Bitmap? {
        return try {
            val fullPrompt = "Edit the image based on this instruction. Return only the edited image. $prompt"
            val contents = JSONArray()
            val parts = JSONArray()

            parts.put(JSONObject().put("text", fullPrompt))

            if (sourceBitmap != null) {
                val bytes = bitmapToJpegBytes(sourceBitmap)
                val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                val inline = JSONObject()
                    .put("mimeType", "image/jpeg")
                    .put("data", b64)
                parts.put(JSONObject().put("inlineData", inline))
            }

            contents.put(JSONObject().put("role", "user").put("parts", parts))

            val requestBody = JSONObject()
                .put("contents", contents)
                .put(
                    "generationConfig",
                    JSONObject().put("responseModalities", JSONArray().put("IMAGE").put("TEXT"))
                )

            val url = URL(imageEndpoint)
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.setRequestProperty("Content-Type", "application/json")
            conn.doOutput = true
            BufferedOutputStream(conn.outputStream).use { it.write(requestBody.toString().toByteArray()) }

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
                Log.e("GeminiManager", "Image generation failed: $responseText")
                return null
            }

            val root = JSONObject(responseText)
            val candidates = root.optJSONArray("candidates") ?: return null
            if (candidates.length() == 0) return null
            val content = candidates.getJSONObject(0).optJSONObject("content") ?: return null
            val respParts = content.optJSONArray("parts") ?: return null
            for (i in 0 until respParts.length()) {
                val part = respParts.getJSONObject(i)
                val inline = part.optJSONObject("inlineData") ?: continue
                val data = inline.optString("data", "")
                if (data.isNotEmpty()) {
                    val bytes = Base64.decode(data, Base64.DEFAULT)
                    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }
            }

            Log.w("GeminiManager", "No image data found in response.")
            null
        } catch (e: Exception) {
            Log.e("GeminiManager", "Image generation failed", e)
            null
        }
    }

    fun generateStreamingResponse(prompt: String): Flow<String> = flow {
        try {
            model.generateContentStream(content {
                text(systemInstruction)
                text(prompt)
            }).collect { chunk ->
                chunk.text?.let { emit(it) }
            }
        } catch (e: Exception) {
            emit("Error: ${e.localizedMessage}")
        }
    }

    private fun bitmapToJpegBytes(bitmap: Bitmap): ByteArray {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
        return out.toByteArray()
    }
}
