package com.artkashin.aiwalkingguide

import org.json.JSONObject

/** A single foreground call. Only one shutter can be in flight, with no queue or replay. */
internal class RealtimeCatalog(
    private val now: () -> Long,
    private val read: (LiveToolCatalog.Tool) -> JSONObject,
    private val capture: () -> Unit,
    private val result: (String, JSONObject, String?) -> Unit
) {
    private val handled = mutableSetOf<String>()
    private var pending: String? = null
    private var last: Long? = null
    private var count = 0

    fun invoke(callId: String, name: String, args: String) {
        if (!callId.matches(Regex("[A-Za-z0-9_-]{1,160}")) || !handled.add(callId)) return
        fun reject(reason: String) = result(callId,JSONObject().put("error",reason),null)
        val tool = LiveToolCatalog.resolve(name,args) ?: return reject("invalid_tool_or_arguments")
        if (tool != LiveToolCatalog.Tool.CAMERA) return result(callId,read(tool),null)
        val stamp = now()
        if (pending != null || last?.let { stamp - it < 5000 } == true || count >= 12)
            return reject("camera_busy_or_limit")
        pending = callId
        last = stamp
        count++
        capture()
    }

    fun frame(scene: JSONObject, image: String) {
        val id = pending ?: return
        pending = null
        result(id,scene,image)
    }
}
