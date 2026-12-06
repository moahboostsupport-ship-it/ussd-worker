package ke.bingwatech.worker

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * [WORKER-API 2026-12-06] talks to the Supabase project only. Nothing here touches the VPS.
 * The anon key and project URL are filled in by the deploy script before the APK is built.
 */
object Api {
    const val SUPABASE_URL = "https://hwegjkkwlxapjduakvux.supabase.co"
    const val ANON_KEY = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6Imh3ZWdqa2t3bHhhcGpkdWFrdnV4Iiwicm9sZSI6ImFub24iLCJpYXQiOjE3OTY1MDQ0ODQsImV4cCI6MjExMjA4MDQ4NH0.uU-pT-6l1IRpWs9SFOuLHtLXkw_R5lHijFAZ3RV7dFk"

    private fun open(path: String, method: String, body: String?, token: String?): HttpURLConnection {
        val c = URL(SUPABASE_URL + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 20000
        c.readTimeout = 30000
        c.setRequestProperty("apikey", ANON_KEY)
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Authorization", "Bearer " + (token ?: ANON_KEY))
        if (body != null) {
            c.doOutput = true
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        return c
    }

    private fun text(c: HttpURLConnection): String {
        val s = if (c.responseCode in 200..299) c.inputStream else c.errorStream
        return s?.bufferedReader()?.use { it.readText() } ?: ""
    }

    fun login(email: String, password: String): String? {
        val body = JSONObject().put("email", email).put("password", password).toString()
        val c = open("/auth/v1/token?grant_type=password", "POST", body, null)
        val raw = text(c)
        if (c.responseCode !in 200..299) return null
        val tok = runCatching { JSONObject(raw).optString("access_token", "") }.getOrDefault("")
        return if (tok.isBlank()) null else tok
    }

    fun call(token: String, payload: JSONObject): JSONObject? {
        val c = open("/functions/v1/agent-api", "POST", payload.toString(), token)
        val raw = text(c)
        if (c.responseCode !in 200..299) return null
        return runCatching { JSONObject(raw) }.getOrNull()
    }

    fun reachable(): Boolean = try {
        val c = URL(SUPABASE_URL + "/auth/v1/health").openConnection() as HttpURLConnection
        c.connectTimeout = 6000
        c.readTimeout = 6000
        c.setRequestProperty("apikey", ANON_KEY)
        val ok = c.responseCode in 200..299
        c.disconnect()
        ok
    } catch (e: Exception) {
        false
    }
}
