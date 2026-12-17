package com.mido.nanocontrol

import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * وسيط Firestore عبر REST. وثيقة وحدة لكل كود ربط:
 * sessions/{code}
 *
 * الحقول (مسطّحة باش القراءة تكون ساهلة من الجهتين):
 *  state            idle | requested | active | ended
 *  requestId, requestNote, requestedAt, expiresAt
 *  cmdId, cmdType, cmdX, cmdY, cmdX2, cmdY2, cmdText   (إحداثيات 0..1000)
 *  doneCmdId, cmdStatus
 *  shotId, shot (JPEG base64), shotW, shotH, shotAt
 *  deviceW, deviceH
 *
 * القواعد تمنع list، فاللي ما يعرفش الكود الكامل ما يقدرش يلقى الوثيقة.
 */
object Relay {

    private fun docUrl(code: String): String =
        "https://firestore.googleapis.com/v1/projects/${FirebaseConfig.PROJECT_ID}" +
            "/databases/(default)/documents/sessions/" +
            URLEncoder.encode(code, "UTF-8") + "?key=${FirebaseConfig.API_KEY}"

    /** يرجّع حقول الوثيقة كخريطة نصية، ولا null إذا ما كانش/فشلت الشبكة. */
    fun get(code: String): Map<String, String>? {
        return try {
            val c = URL(docUrl(code)).openConnection() as HttpURLConnection
            c.connectTimeout = 8000; c.readTimeout = 8000
            if (c.responseCode != 200) { c.disconnect(); return null }
            val body = c.inputStream.bufferedReader().use { it.readText() }
            c.disconnect()
            val fields = JSONObject(body).optJSONObject("fields") ?: return emptyMap()
            val out = mutableMapOf<String, String>()
            fields.keys().forEach { k ->
                val v = fields.getJSONObject(k)
                out[k] = when {
                    v.has("stringValue") -> v.getString("stringValue")
                    v.has("integerValue") -> v.getString("integerValue")
                    v.has("doubleValue") -> v.getDouble("doubleValue").toString()
                    v.has("booleanValue") -> v.getBoolean("booleanValue").toString()
                    else -> ""
                }
            }
            out
        } catch (e: Exception) { null }
    }

    /** يكتب الحقول المعطاة برك (updateMask)، وينشئ الوثيقة إذا ما كانش. */
    fun patch(code: String, values: Map<String, Any>): Boolean {
        return try {
            val mask = values.keys.joinToString("") { "&updateMask.fieldPaths=$it" }
            val c = URL(docUrl(code) + mask).openConnection() as HttpURLConnection
            c.requestMethod = "PATCH"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.connectTimeout = 8000; c.readTimeout = 15000
            val fields = JSONObject()
            values.forEach { (k, v) ->
                fields.put(k, when (v) {
                    is Long -> JSONObject().put("integerValue", v.toString())
                    is Int -> JSONObject().put("integerValue", v.toString())
                    is Boolean -> JSONObject().put("booleanValue", v)
                    else -> JSONObject().put("stringValue", v.toString())
                })
            }
            OutputStreamWriter(c.outputStream).use {
                it.write(JSONObject().put("fields", fields).toString())
            }
            val ok = c.responseCode in 200..299
            c.disconnect()
            ok
        } catch (e: Exception) { false }
    }
}
