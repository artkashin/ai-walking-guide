package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.net.WalkSource
import com.artkashin.aiwalkingguide.tour.Position
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** One batch per spoken question. All updates are delivered on the caller's dispatcher. */
internal object PlanSearch {
    fun languages(hint: String, point: Position?): List<String> {
        val local = when {
            hint.contains("Odense", true) || hint.contains("Оденсе", true) -> "da"
            point != null -> WalkSource.editions(point).firstOrNull { it != "ru" && it != "en" } ?: "local"
            else -> "local"
        }
        return listOf(local,"en","ru")
    }

    // Cancellation must also stop reading the SSE stream, including when a user interrupts Live.
    suspend fun execute(call: Call, plan: Boolean, synthesis: Boolean = false): JSONObject =
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWith(Result.failure(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    continuation.resumeWith(runCatching {
                        response.use {
                            if (!it.isSuccessful) throw LiveWeb.failed(it.code, plan)
                            if (plan) LiveWeb.streamed(requireNotNull(it.body).source(), synthesis)
                            else LiveGuide.parse(JSONObject(it.peekBody(524288).string()))
                        }
                    })
                }
            })
        }

    private suspend fun bounded(ms: Long, action: suspend () -> JSONObject): Result<JSONObject> {
        return try {
            val value = withTimeoutOrNull(ms) { action() } ?: throw LiveWeb.Failure("Истекло время ожидания ChatGPT.")
            Result.success(value)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun collect(
        languages: List<String>,
        search: suspend (String) -> JSONObject,
        combine: suspend (List<JSONObject>) -> JSONObject,
        publish: (JSONObject) -> Unit
    ) = coroutineScope {
        require(languages.size == 3 && languages.distinct().size == 3)
        val responses = Channel<Pair<String, Result<JSONObject>>>(languages.size)
        languages.forEach { language ->
            launch {
                responses.send(language to bounded(25_000L) { search(language) })
            }
        }
        val reports = mutableListOf<JSONObject>()
        val links = linkedSetOf<String>()
        var failure: LiveWeb.Failure? = null
        fun emit(data: JSONObject, phase: String) {
            ensureActive()
            publish(data.put("phase",phase).put("urls",JSONArray(links.toList()))
                .put("languages",JSONArray(reports.map { it.getString("language") })))
        }
        repeat(languages.size) {
            val (language,outcome) = responses.receive()
            val report = outcome.getOrNull()
            if (report == null) {
                if (failure == null) failure = outcome.exceptionOrNull() as? LiveWeb.Failure
                return@repeat
            }
            val urls = report.getJSONArray("urls")
            for (i in 0 until urls.length()) links.add(urls.getString(i))
            reports.add(report.put("language",language))
            emit(JSONObject().put("text",report.getString("text")), if (reports.size == 1) "first" else "evidence")
        }
        if (reports.isEmpty()) throw failure ?: LiveWeb.Failure("Нет подтверждённых результатов со ссылками.")
        val first = reports.first().getString("text")
        val merged = if (reports.size == 1) null else bounded(15_000L) { combine(reports) }.getOrNull()
        if (merged == null) {
            val fallback = JSONObject().put("text",first)
            if (reports.size > 1) fallback.put("mergeFailed",true)
            emit(fallback, "done")
        } else {
            val extra = merged.getString("addition")
            emit(merged, if (extra.isBlank() || extra.trim() == first.trim()) "done" else "addition")
        }
    }
}
