package io.github.titandrive.otterdo

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject

/** The server answered, but not with success. [code] is OpenTodo's error code (`unauthorized`, `insufficient_scope`…). */
class ApiException(val status: Int, val code: String?, message: String) : IOException(message)

/**
 * OpenTodo's REST API (docs/api.md) with a personal API token. Plain HttpURLConnection: redirects
 * are refused so the token is never sent to another address (a proxy's sign-in page, say).
 */
class Api(server: String, private val token: String) {
    private val root = server.trimEnd('/') + "/api/v1"

    fun get(path: String): JSONObject = call("GET", path, null)
    /** [idempotencyKey]: the server creates once per key, so a retry after a lost answer makes no duplicate. */
    fun post(path: String, body: JSONObject?, idempotencyKey: String? = null): JSONObject = call("POST", path, body, idempotencyKey)
    fun patch(path: String, body: JSONObject): JSONObject = call("PATCH", path, body)
    fun delete(path: String): JSONObject = call("DELETE", path, null)

    /** A collection's items: `GET /tasks` answers `{tasks:[…]}`, and so on for projects and labels. */
    fun list(collection: String): JSONArray = list(collection, collection)

    /** The items under [key] in the answer of [path], which may carry a query. */
    fun list(path: String, key: String): JSONArray = get("/$path").optJSONArray(key) ?: JSONArray()

    /**
     * The server's wake-up channel (docs/sync.md "Live updates"): a server-sent event stream that
     * says `ops` whenever something changed and `: ping` every 25 s. The caller reads it and
     * disconnects; a read that waits longer than a few pings means the connection is dead.
     */
    fun openEvents(device: String): HttpURLConnection {
        val c = URL(root + "/sync/events?device=" + java.net.URLEncoder.encode(device, "UTF-8")).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 70_000
        c.instanceFollowRedirects = false
        c.setRequestProperty("Authorization", "Bearer $token")
        c.setRequestProperty("Accept", "text/event-stream")
        c.setRequestProperty("User-Agent", "Otterdo/" + BuildInfo.VERSION)
        val status = c.responseCode
        if (status != 200) {
            val retry = c.getHeaderField("Retry-After")
            c.disconnect()
            throw ApiException(status, if (retry != null) "retry:$retry" else null, "HTTP $status")
        }
        return c
    }

    /** A long answer, read as it arrives: [use] is given the body of `GET [path]`. */
    fun read(path: String, use: (java.io.Reader) -> Unit) {
        val c = URL(root + path).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000
            c.readTimeout = 60_000
            c.instanceFollowRedirects = false
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("User-Agent", "Otterdo/" + BuildInfo.VERSION)
            val status = c.responseCode
            if (status != 200) throw ApiException(status, null, "HTTP $status")
            c.inputStream.bufferedReader().use(use)
        } finally {
            c.disconnect()
        }
    }

    private fun call(method: String, path: String, body: JSONObject?, idempotencyKey: String? = null): JSONObject {
        val c = URL(root + path).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 10_000
            c.readTimeout = 30_000
            c.instanceFollowRedirects = false
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("User-Agent", "Otterdo/" + BuildInfo.VERSION)
            if (idempotencyKey != null) c.setRequestProperty("Idempotency-Key", idempotencyKey)
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val status = c.responseCode
            val text = (if (status < 400) c.inputStream else c.errorStream)?.use { it.bufferedReader().readText() }.orEmpty()
            if (status in 300..399) {
                val to = c.getHeaderField("Location")?.let { runCatching { URL(URL(root), it).host }.getOrNull() }
                throw ApiException(status, "redirect", "The server redirected the request" + (to?.let { " to $it" } ?: "") + ". Is a sign-in proxy in front of the API?")
            }
            if (status !in 200..299) {
                val err = runCatching { JSONObject(text).optJSONObject("error") }.getOrNull()
                throw ApiException(status, err?.optString("code")?.takeIf { it.isNotEmpty() }, err?.optString("message")?.takeIf { it.isNotEmpty() } ?: "HTTP $status")
            }
            return if (text.isBlank()) JSONObject() else try {
                JSONObject(text)
            } catch (e: Exception) {
                throw ApiException(status, "not_json", "The server did not answer with JSON. Is this the OpenTodo address?")
            }
        } finally {
            c.disconnect()
        }
    }
}

object BuildInfo {
    const val VERSION = "0.1.1"
    const val PAGE = "https://github.com/titandrive/otterdo"
}
