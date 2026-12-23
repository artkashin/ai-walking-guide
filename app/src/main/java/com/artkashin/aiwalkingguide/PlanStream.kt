package com.artkashin.aiwalkingguide

import org.json.JSONArray
import org.json.JSONObject

/** Reconcile streamed output items with the final snapshot. Nothing is published before completion. */
internal class PlanStream {
    private val items = linkedMapOf<Int,JSONObject>()
    private val annotations = JSONArray()
    private val deltas = StringBuilder()
    private var webDone = false

    fun accept(event: JSONObject): JSONObject? {
        when (event.optString("type")) {
            "response.output_item.done" -> event.optJSONObject("item")?.let {
                items[event.optInt("output_index",items.size)] = it
            }
            "response.web_search_call.completed" -> webDone = true
            "response.output_text.delta" -> deltas.append(event.optString("delta"))
            "response.output_text.annotation.added" -> event.optJSONObject("annotation")?.let { annotations.put(it) }
            "response.failed","response.incomplete","error" -> throw LiveWeb.failed(0,
                event.optJSONObject("response")?.optJSONObject("error") ?: event.optJSONObject("error") ?: event)
            "response.completed" -> {
                val response = event.getJSONObject("response")
                if (response.optString("status","completed") != "completed" || !response.isNull("error"))
                    throw LiveWeb.failed(0,response.optJSONObject("error"))
                val output = response.optJSONArray("output") ?: JSONArray()
                val all = (0 until output.length()).mapNotNull { output.optJSONObject(it) }
                val done = items.toSortedMap().values
                fun hasText(item: JSONObject): Boolean {
                    val content = item.optJSONArray("content") ?: return false
                    return (0 until content.length()).any {
                        val part = content.optJSONObject(it)
                        part?.optString("type") == "output_text" && part.optString("text").isNotBlank()
                    }
                }
                // Never concatenate the final text with a second copy from deltas.
                if (all.none(::hasText)) {
                    if (done.any(::hasText)) done.filter(::hasText).forEach { output.put(it) }
                    else if (deltas.isNotBlank()) {
                        val part = JSONObject().put("type","output_text").put("text",deltas.toString())
                        output.put(JSONObject().put("content",JSONArray().put(part)))
                    }
                }
                done.filter { it.optString("type") == "web_search_call" }.forEach { output.put(it) }
                if (webDone) output.put(JSONObject().put("type","web_search_call").put("status","completed"))
                if (annotations.length() > 0) {
                    val part = JSONObject().put("type","output_text").put("text","").put("annotations",annotations)
                    output.put(JSONObject().put("content",JSONArray().put(part)))
                }
                return response.put("output",output)
            }
        }
        return null
    }
}
