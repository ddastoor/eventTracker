package io.github.ddastoor.eventtracker.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** Minimal representation of a Google Tasks resource for 2-way sync. */
@Serializable
data class RemoteTask(
    val id: String,
    val title: String = "",
    val notes: String? = null,
    val due: String? = null,
    val status: String? = null,
    val deleted: Boolean = false,
)

/**
 * Thin OkHttp REST client for the opt-in Google Tasks API (`https://tasks.googleapis.com/tasks/v1`).
 */
class GoogleTasksApi(
    private val tokenProvider: suspend (Boolean) -> String,
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val http: OkHttpClient = GoogleApi.defaultClient(),
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun createTask(title: String, notes: String, dueIso: String): RemoteTask {
        val url = "${baseUrl.trimEnd('/')}/lists/@default/tasks".toHttpUrl()
        val body = buildJsonObject {
            put("title", title)
            if (notes.isNotBlank()) put("notes", notes)
            put("due", dueIso)
        }
        return sendJson("POST", url, body)
    }

    suspend fun updateTask(taskId: String, title: String, notes: String, dueIso: String): RemoteTask {
        val url = "${baseUrl.trimEnd('/')}/lists/@default/tasks".toHttpUrl().newBuilder()
            .addPathSegment(taskId)
            .build()
        val body = buildJsonObject {
            put("title", title)
            put("notes", notes)
            put("due", dueIso)
        }
        return sendJson("PATCH", url, body)
    }

    suspend fun getTask(taskId: String): RemoteTask? {
        val url = "${baseUrl.trimEnd('/')}/lists/@default/tasks".toHttpUrl().newBuilder()
            .addPathSegment(taskId)
            .build()
        return try {
            execute { it.url(url).get() }.use { parseTask(it) }
        } catch (e: ApiException) {
            if (e.code == 404) null else throw e
        }
    }

    suspend fun deleteTask(taskId: String) {
        val url = "${baseUrl.trimEnd('/')}/lists/@default/tasks".toHttpUrl().newBuilder()
            .addPathSegment(taskId)
            .build()
        try {
            execute { it.url(url).delete() }.close()
        } catch (e: ApiException) {
            if (e.code != 404) throw e
        }
    }

    private suspend fun sendJson(method: String, url: HttpUrl, body: JsonElement): RemoteTask =
        execute { it.url(url).method(method, body.toString().toRequestBody(JSON)) }.use { parseTask(it) }

    private fun parseTask(resp: Response): RemoteTask {
        val text = resp.body?.string().orEmpty()
        return json.decodeFromString(RemoteTask.serializer(), text)
    }

    private suspend fun execute(build: (Request.Builder) -> Request.Builder): Response {
        var refreshed = false
        while (true) {
            val token = tokenProvider(refreshed)
            val request = build(Request.Builder()).header("Authorization", "Bearer $token").build()
            val resp = withContext(Dispatchers.IO) { http.newCall(request).execute() }
            if (resp.isSuccessful) return resp
            val code = resp.code
            val errorText = resp.body?.string().orEmpty()
            resp.close()
            when {
                code == 401 && !refreshed -> {
                    refreshed = true
                }
                code == 401 -> throw AuthRequiredException(
                    "Google Tasks authorization expired. Re-enable Google Tasks sync in Settings.",
                )
                code == 403 && isMissingScope(errorText) -> throw AuthRequiredException(
                    "Google Tasks permission is missing. Re-enable 2-way Google Tasks sync in Settings.",
                )
                else -> throw ApiException(code, describeError(code, errorText))
            }
        }
    }

    private fun isMissingScope(body: String): Boolean =
        body.contains("ACCESS_TOKEN_SCOPE_INSUFFICIENT") ||
            body.contains("insufficient authentication scopes", ignoreCase = true)

    private fun describeError(code: Int, body: String): String {
        val message = runCatching {
            json.parseToJsonElement(body).jsonObject["error"]?.jsonObject?.get("message")
                ?.jsonPrimitive?.contentOrNull
        }.getOrNull() ?: body.take(200)
        val hint = when {
            code == 403 && (
                message.contains("has not been used in project", ignoreCase = true) ||
                    message.contains("is disabled", ignoreCase = true) ||
                    body.contains("accessNotConfigured", ignoreCase = true)
                ) -> " — enable the Google Tasks API in your Google Cloud Console."
            else -> ""
        }
        return "Google Tasks API error $code: $message$hint"
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://tasks.googleapis.com/tasks/v1"
        private val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
