package com.artkashin.aiwalkingguide

import android.media.MediaPlayer
import com.artkashin.aiwalkingguide.tour.TourController
import kotlinx.coroutines.*
import okhttp3.Call
import org.json.JSONObject
import java.io.File

/** Only a user action starts a turn. Local audio never enters the Responses request. */
internal class PlanTurns(
    private val scope: CoroutineScope,
    private val guide: TourController,
    val model: String,
    private val client: Call.Factory,
    private val allowed: () -> Boolean,
    private val listen: suspend (suspend () -> Unit) -> String,
    private val take: (() -> Unit)?,
    private val update: (String, Boolean, String, String, Shot?) -> Unit,
    private val surroundings: (() -> Shot?)? = null,
    private val context: (() -> JSONObject)? = null,
    private val group: com.artkashin.aiwalkingguide.group.GroupHost? = null
) {
    class Shot(val jpeg: String, val takenAt: Long, val scene: JSONObject)
    private var waiting: CompletableDeferred<Shot>? = null
    private var turn: Job? = null
    private var closed = false
    private var previous = ""
    private var player: MediaPlayer? = null

    fun frame(shot: Shot) { waiting?.complete(shot) }

    fun ask(voice: Boolean) {
        if (closed || !allowed() || turn?.isActive == true || (!voice && take == null)) return
        turn = scope.launch {
            var question = ""
            var answer = ""
            fun show(status: String, ready: Boolean = false, shot: Shot? = null) {
                if (!closed && isActive && allowed()) update(status,ready,question,answer,shot)
            }
            try {
                show(if (voice) "Готовлю распознавание на телефоне…" else "Готовлю снимок…")
                question = if (voice) listen { show("Скажите «Гид, …» и задайте вопрос") }.trim().take(500)
                    else "Что интересного видно на этом снимке?"
                if (question.isBlank()) return@launch show("Не расслышал. Повторите вопрос.",true)
                if (!allowed()) return@launch
                val shot = if(voice && !GuideSpeech.wantsPhoto(question)) null else surroundings?.invoke() ?: take?.let { shutter ->
                    show("Снимаю на M02S…")
                    val next = CompletableDeferred<Shot>()
                    waiting = next
                    try {
                        shutter()
                        withTimeout(16000) { next.await() }
                    } finally { waiting = null }
                }
                ensureActive()
                if (!allowed()) return@launch
                show("ChatGPT · жду ответ",shot=shot)
                val token = guide.account.access()
                ensureActive()
                if (!allowed()) return@launch
                if (shot != null && android.os.SystemClock.elapsedRealtime() - shot.takenAt !in 0L..12000L)
                    return@launch show("Кадр устарел. Сделайте новый.",true)
                val call = LiveWeb.turnRequest(client,token,model,question,previous,shot?.scene ?: context?.invoke(),shot?.jpeg,hub=context!=null)
                answer = PlanSearch.execute(call,plain=true).getString("text")
                if (!allowed()) return@launch
                previous = question + " — " + answer
                show("Готовлю голос Realtime…")
                val files = guide.preparePlanSpeech(answer)
                if (group!=null) playHubStory(files,{ !closed && allowed() },{},{},group)
                else for (file in files) {
                    ensureActive()
                    if (!allowed()) return@launch
                    play(file)
                }
                show("Можно задать следующий вопрос",true)
            } catch (_: TimeoutCancellationException) {
                show("Не дождался снимка. Повторите попытку.",true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: LinkageError) {
                show("Локальная голосовая модель недоступна.",true)
            } catch (e: Exception) {
                show(when {
                    answer.isNotBlank() -> "Ответ на экране. Не удалось озвучить."
                    question.isBlank() -> "Не удалось включить локальный микрофон."
                    else -> LiveWeb.problem(e).reason
                },true)
            }
        }
    }

    private suspend fun play(file: File) {
        val audio = MediaPlayer()
        player = audio
        val done = CompletableDeferred<Unit>()
        try {
            audio.setDataSource(file.absolutePath)
            audio.setOnPreparedListener { if (!closed && allowed()) it.start() else done.complete(Unit) }
            audio.setOnCompletionListener { done.complete(Unit) }
            audio.setOnErrorListener { _,_,_ -> done.completeExceptionally(IllegalStateException()); true }
            audio.prepareAsync()
            done.await()
        } finally {
            if (player === audio) { player = null; audio.release() }
        }
    }

    fun close(): Job? {
        closed = true
        waiting?.cancel()
        turn?.cancel()
        player?.release()
        player = null
        return turn
    }
}
