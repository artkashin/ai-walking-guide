package com.artkashin.aiwalkingguide

import com.artkashin.aiwalkingguide.tour.TourController
import com.artkashin.aiwalkingguide.voice.VoiceCommands
import kotlinx.coroutines.*

/** Only user input transcripts reach this state machine. Live never decides whether to write the card. */
internal class LivePlaceVoice {
    var draft: LivePlaceDraft? = null
        private set
    var saving = false
        private set

    enum class Action { CREATE, SAVE, CANCEL, ADD, REPLACE, NAME, READ, REFINE, HELP }

    fun action(text: String): Action? {
        val words = VoiceCommands.normalize(text)
        if (draft != null && words in setOf("сохрани место","сохрани достопримечательность")) return Action.SAVE
        if (LiveDiscussion.command(text)) return Action.CREATE
        if (draft == null) return null
        return when {
            words in setOf("сохрани","сохранить","да сохрани","сохрани карточку","сохрани дополнение","запиши") -> Action.SAVE
            words in setOf("отмени","отмена","не сохраняй","удали черновик","отмени сохранение") -> Action.CANCEL
            words.startsWith("добавь ") -> Action.ADD
            words.startsWith("замени на ") -> Action.REPLACE
            words.startsWith("назови ") -> Action.NAME
            words in setOf("прочитай","повтори","прочитай черновик","повтори черновик") -> Action.READ
            words in setOf("выбери факты","выбери интересные факты","отбери факты","сократи") -> Action.REFINE
            else -> Action.HELP
        }
    }

    fun start(value: LivePlaceDraft): String {
        draft = value
        return preview()
    }

    private fun preview(): String {
        val card = requireNotNull(draft)
        val note = card.answer.ifBlank { "Пока нет новых фактов. Скажите «Добавь» и продиктуйте фразу." }
        return "Черновик для «${card.title}». $note Скажите «Сохрани», «Замени на» или «Отмени»."
    }

    fun edit(action: Action, text: String): String {
        val card = requireNotNull(draft)
        if (action == Action.CANCEL) {
            draft = null
            return "Черновик отменён. Карточка не изменилась."
        }
        val value = text.trim().replace(Regex("""(?iu)^(?:замени\s+на|добавь|назови)[\s,:—-]+"""),"").trim(' ','«','»','"','„','“','”')
        draft = when (action) {
            Action.ADD -> card.copy(answer = (card.answer + " " + value).trim())
            Action.REPLACE -> card.copy(answer = value)
            Action.NAME -> if (card.existing == null && card.location == null) card.copy(title = value.take(240))
                else return "У этого места уже есть название. Можно заменить только дополнение."
            Action.READ -> card
            else -> return "Открыт черновик. Скажите «Добавь», «Замени на», «Прочитай», «Выбери факты», «Сохрани» или «Отмени»."
        }
        return preview()
    }

    fun save(guide: TourController, report: (String) -> Unit) {
        val item = draft ?: return
        if (saving) return
        if (item.title.isBlank() || item.answer.isBlank()) return report("Сначала продиктуйте дополнение командой «Добавь».")
        saving = true
        val body = listOf(item.base,item.answer).filter { it.isNotBlank() }.joinToString("\n\n")
        // A voice command never attaches the listener's current position.
        guide.savePlace(item.id,item.title,body,item.location,item.links,item.existing) { error ->
            saving = false
            if (error == null) draft = null
            report(error ?: "Сохранено на телефоне. Карточка «${item.title}» доступна в объектах гида.")
        }
    }

    companion object {
        fun select(rows: List<DiscussionTurn>, topic: LiveTopic): List<DiscussionTurn> {
            val matches = rows.filter { !it.control && !LiveDiscussion.command(it.question) &&
                (it.topic == topic || topic.key != null && it.topic.key == topic.key) }
            val latest = matches.firstOrNull()?.time ?: return emptyList()
            return matches.take(8).filter { latest - it.time in 0..600000L }.asReversed()
        }
    }
}

internal suspend fun TourController.extractFacts(draft: LivePlaceDraft, name: String): String? =
    withTimeoutOrNull(30000L) {
        val model = state.value.model
        check(LiveWeb.planProblem(state.value) == null)
        val access = account.access()
        ensureActive()
        check(LiveWeb.planProblem(state.value) == null && state.value.model == model)
        val call = LiveWeb.factsRequest(LiveSession.client(), access, model, draft, name)
        PlanSearch.execute(call,true,true).getString("summary").takeIf { it.isNotBlank() }
    }
