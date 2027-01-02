package com.artkashin.aiwalkingguide

import org.json.JSONArray
import org.json.JSONObject

/** One replacement paid session per walk after a transport failure.
 * No dial loop, and no retry on HTTP, credentials or application rejection. */
internal class LiveRedial {
    private var used=false
    fun allow(transport:Boolean):Boolean {
        if(!transport || used)return false
        used=true
        return true
    }
}

/** A connection attempt belongs to one generation. A late callback cannot revive an old link. */
internal class HubLink {
    enum class Phase { IDLE, CONNECTING, READY, RETRY, BLOCKED }
    var phase = Phase.IDLE
        private set
    var generation = 0
        private set
    var next = 0L
        private set
    private var since = 0L
    private var failures = 0
    val ready get() = phase == Phase.READY
    val busy get() = phase == Phase.CONNECTING || ready

    fun start(now: Long): Int? {
        if (busy || phase == Phase.BLOCKED || now < next) return null
        phase = Phase.CONNECTING
        since = now
        return ++generation
    }

    fun connected(id: Int, now: Long): Boolean {
        if (id != generation || phase != Phase.CONNECTING) return false
        phase = Phase.READY
        since = now
        return true
    }

    fun lost(id: Int, now: Long, retry: Boolean = true): Boolean {
        if (id != generation || !busy) return false
        if (ready && now - since >= 30000) failures = 0
        phase = if (retry) Phase.RETRY else Phase.BLOCKED
        next = now + (3000L shl failures.coerceAtMost(4))
        failures = (failures + 1).coerceAtMost(4)
        generation++
        return true
    }

    fun reset() {
        generation++
        next = 0
        failures = 0
        phase = Phase.IDLE
    }
}

internal enum class GuideVoice { REALTIME, LOCAL;
    companion object {
        // Old AUTO, TURNS and LIVE preferences must never restore a fallback voice.
        fun saved(value:String?)=if(value==LOCAL.name) LOCAL else REALTIME
    }
}

/** Embedded MCP server. The only transport is an in-process JSON-RPC function.
 * Data is sampled again on every call, even when the caller has an old tools/list. */
internal class GuideMcp(private val snapshot: () -> JSONObject) {
    private val descriptions = linkedMapOf(
        NearbyPlace.TOOL to "Только по просьбе о конкретном месте из списка Рядом. Передай его точный id, при неоднозначности сначала уточни название.",
        "guide_status" to "Какие источники доступны гиду прямо сейчас.",
        "get_location" to LiveToolCatalog.Tool.GPS.description,
        "search_local" to LiveToolCatalog.Tool.LOCAL.description,
        "find_nearby" to LiveToolCatalog.Tool.OSM.description,
        "get_view" to "Последний свежий кадр M02S и ориентиры при съёмке. Старые кадры недействительны."
    )
    private var initialized = false
    private var listed = emptySet<String>()
    private fun available(data: JSONObject) = buildSet {
        add("guide_status")
        if (data.has("gps") && !data.isNull("gps")) {
            add("get_location")
            if(NearbyPlace.from(data).isNotEmpty()) add(NearbyPlace.TOOL)
            if (data.optBoolean("database")) add("search_local")
            if (data.optJSONObject("osm")?.optString("status") in setOf("ok","empty")) add("find_nearby")
        }
        if (data.has("jpeg") && data.has("frame")) add("get_view")
    }
    fun changes(): JSONObject? {
        if (!initialized || available(snapshot()) == listed) return null
        return JSONObject().put("jsonrpc","2.0").put("method","notifications/tools/list_changed")
    }

    fun handle(req: JSONObject): JSONObject? {
        val response = JSONObject().put("jsonrpc","2.0").put("id",req.opt("id") ?: JSONObject.NULL)
        fun error(n: Int) = response.put("error",JSONObject().put("code",n).put("message","Invalid guide request"))
        fun result(o: JSONObject) = response.put("result",o)
        if (req.optString("jsonrpc") != "2.0") return error(-32600)
        val method = req.optString("method")
        if (method == "initialize") return result(JSONObject().put("protocolVersion","2025-06-18")
            .put("capabilities",JSONObject().put("tools",JSONObject().put("listChanged",true)))
            .put("serverInfo",JSONObject().put("name","walking-guide").put("version","1.0")))
        if (method == "notifications/initialized") { initialized=true; return null }
        if (!initialized) return error(-32600)
        val data = snapshot()
        val names = available(data)
        if (method == "tools/list") {
            listed = names
            return result(JSONObject().put("tools",JSONArray(names.map {
                val schema=JSONObject().put("type","object").put("properties",JSONObject()).put("additionalProperties",false)
                if(it==NearbyPlace.TOOL) {
                    schema.getJSONObject("properties").put("id",JSONObject().put("type","string"))
                    schema.put("required",JSONArray().put("id"))
                }
                JSONObject().put("name",it).put("description",descriptions.getValue(it)).put("inputSchema",schema)
            })))
        }
        if (method != "tools/call") return error(-32601)
        val args = req.optJSONObject("params") ?: return error(-32602)
        val name = args.optString("name")
        val selected=if(name==NearbyPlace.TOOL) {
            NearbyPlace.argument(args.optJSONObject("arguments")?.toString().orEmpty()) ?: return error(-32602)
        } else null
        if (name !in descriptions || selected==null && args.has("arguments") && args.optJSONObject("arguments")?.length() != 0)
            return error(-32602)
        val value = when {
            name !in names -> JSONObject().put("error","unavailable").put("tool",name)
            selected!=null -> NearbyPlace.from(data).singleOrNull { it.key==selected }?.evidence(null)
                ?: JSONObject().put("error","place_unavailable")
            name == "guide_status" -> JSONObject().put("available",JSONArray(names)).put("glasses",data.optString("glasses"))
            name == "get_location" -> data.getJSONObject("gps")
            name == "search_local" -> data.optJSONObject("local") ?: JSONObject().put("status","empty")
            name == "find_nearby" -> data.getJSONObject("osm")
            else -> data.getJSONObject("frame")
        }
        val content = JSONArray().put(JSONObject().put("type","text").put("text",value.toString()))
        if (name == "get_view" && name in names) content.put(JSONObject()
            .put("type","image").put("mimeType","image/jpeg").put("data",data.getString("jpeg")))
        return result(JSONObject().put("isError",name !in names).put("content",content))
    }
}

/** Client bridge for model function calls and Live client delegation. No listening socket. */
internal class GuideTools(private val server: GuideMcp) {
    private var seq = 0L
    private fun request(method: String, params: JSONObject = JSONObject()): JSONObject? {
        val req=JSONObject().put("jsonrpc","2.0").put("method",method).put("params",params)
        if (!method.startsWith("notifications/")) req.put("id",++seq)
        return server.handle(req)?.optJSONObject("result")
    }
    init {
        request("initialize",JSONObject().put("protocolVersion","2025-06-18").put("capabilities",JSONObject())
            .put("clientInfo",JSONObject().put("name","guide").put("version","1.0")))
        request("notifications/initialized")
    }
    fun functions(force: Boolean): JSONArray? {
        if (!force && server.changes() == null) return null
        val list = request("tools/list")!!.getJSONArray("tools")
        return JSONArray((0 until list.length()).map { n ->
            val t=list.getJSONObject(n)
            t.put("type","function").put("parameters",t.remove("inputSchema"))
        })
    }
    fun call(name: String, arguments: String="{}"): JSONObject {
        val invalid = JSONObject().put("error","invalid_request")
        if(name==NearbyPlace.TOOL && NearbyPlace.argument(arguments)==null) return invalid
        if (name!=NearbyPlace.TOOL && (arguments.length > 128 || !arguments.matches(Regex("""\s*\{\s*}\s*""")))) return invalid
        val result=request("tools/call",JSONObject().put("name",name).put("arguments",if(name==NearbyPlace.TOOL) JSONObject(arguments) else JSONObject())) ?: return invalid
        val content=result.getJSONArray("content")
        return JSONObject(content.getJSONObject(0).getString("text")).apply {
            if (content.length()>1) put("jpeg",content.getJSONObject(1).getString("data"))
        }
    }
}
