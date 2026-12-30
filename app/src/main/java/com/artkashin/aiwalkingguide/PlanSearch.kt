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

/** One cancellable investigation per spoken question. All updates are delivered on the caller's dispatcher. */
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
    suspend fun execute(call: Call, synthesis: Boolean = false, editorial: Boolean = false, plain: Boolean = false): JSONObject =
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWith(Result.failure(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    continuation.resumeWith(runCatching {
                        response.use {
                            if (!it.isSuccessful) {
                                if (plain) throw LiveWeb.Failure(PlanMode.rejection(it.code,it.peekBody(16384L).string()),true)
                                val detail = runCatching { JSONObject(it.peekBody(16384L).string()).optJSONObject("error") }.getOrNull()
                                throw LiveWeb.failed(it.code,detail)
                            }
                            LiveWeb.streamed(requireNotNull(it.body).source(), synthesis, editorial, plain)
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
            Result.failure(LiveWeb.problem(e))
        }
    }

    // Keep only the rolling summary and the latest evidence in each assessment.
    // The time budget also bounds the time a pending lookup can keep a paid Live call open.
    suspend fun collect(
        languages: List<String>,
        search: suspend (String, String) -> JSONObject,
        combine: suspend (List<JSONObject>, String) -> JSONObject,
        publish: (JSONObject) -> Unit,
        budgetMs: Long = 90_000L
    ) = coroutineScope {
        require(languages.size == 3 && languages.distinct().size == 3)
        val links = linkedSetOf<String>()
        val usedLanguages = linkedSetOf<String>()
        val queries = mutableSetOf<String>()
        val evidence = mutableSetOf<String>()
        val spoken = mutableSetOf<String>()
        var best = ""
        fun normalized(text: String) = com.artkashin.aiwalkingguide.voice.VoiceCommands.normalize(text)
        fun emit(text: String, phase: String, extra: String = "", more: Boolean = false, note: String = "") {
            ensureActive()
            publish(JSONObject().put("text",text).put("phase",phase).put("addition",extra)
                .put("continuing",more).put("note",note)
                .put("urls",JSONArray(links.toList())).put("languages",JSONArray(usedLanguages.toList())))
        }
        fun partial(message: String) {
            if (best.isBlank()) throw LiveWeb.Failure(message)
            emit(best,"partial",note=message)
        }
        fun accept(report: JSONObject, language: String, query: String): Boolean {
            val text = report.getString("text")
            val urls = report.getJSONArray("urls")
            for (i in 0 until urls.length()) links.add(urls.getString(i))
            usedLanguages.add(language)
            report.put("language",language).put("query",query)
            val fresh = evidence.add(normalized(text))
            if (best.isEmpty()) {
                best = text
                spoken.add(normalized(text))
                emit(text,"first",more=true)
            } else if (fresh) emit(text,"evidence",more=true)
            return fresh
        }
        suspend fun investigate() {
            val responses = Channel<Pair<String, Result<JSONObject>>>(languages.size)
            val initial = mutableListOf<JSONObject>()
            var failure: LiveWeb.Failure? = null
            coroutineScope {
                languages.forEach { language ->
                    launch { responses.send(language to bounded(45_000L) { search(language,"") }) }
                }
                repeat(languages.size) {
                    val (language,outcome) = responses.receive()
                    val report = outcome.getOrNull()
                    if (report != null) {
                        accept(report,language,"")
                        initial.add(report)
                    } else {
                        val reason = outcome.exceptionOrNull() as? LiveWeb.Failure
                        if (failure == null || reason?.stopRequests == true) failure = reason
                    }
                }
            }
            if (initial.isEmpty()) throw failure ?: LiveWeb.Failure("Нет подтверждённых результатов со ссылками.")
            failure?.takeIf { it.stopRequests }?.let { return partial(it.reason) }
            var reports: List<JSONObject> = initial
            var previous = ""
            while (true) {
                currentCoroutineContext().ensureActive()
                val assessment = bounded(25_000L) { combine(reports,previous) }.getOrElse {
                    return partial((it as? LiveWeb.Failure)?.reason ?: "Не удалось объединить источники.")
                }
                best = assessment.getString("text")
                val extra = assessment.optString("addition").takeIf { it.isNotBlank() && spoken.add(normalized(it)) }.orEmpty()
                val query = assessment.optString("next_query").trim()
                val language = assessment.optString("next_language")
                val key = normalized(query)
                val more = query.length in 1..240 && key.isNotBlank() && language in languages &&
                    !query.contains("://") && queries.add(key)
                emit(best,if (extra.isBlank()) "done" else "addition",extra,more)
                if (!more) return
                currentCoroutineContext().ensureActive()
                val next = bounded(45_000L) { search(language,query) }.getOrElse {
                    return partial((it as? LiveWeb.Failure)?.reason ?: "Не удалось проверить дополнительный источник.")
                }
                if (!accept(next,language,query)) return emit(best,"done")
                previous = best
                reports = listOf(next)
            }
        }
        if (withTimeoutOrNull(budgetMs) { investigate() } == null)
            partial("Время исследования истекло.")
    }
}
