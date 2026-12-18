package com.artkashin.aiwalkingguide.net

import com.artkashin.aiwalkingguide.tour.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.coroutineContext

class ServiceFailure(val safeMessage: String,val httpStatus: Int?=null): Exception(safeMessage)

object GuideHttp {
    fun query(params: Map<String,String>) = params.entries.joinToString("&") { (k,v)->"$k=${URLEncoder.encode(v,"UTF-8")}" }
    fun connection(url: String, token: String?=null): HttpsURLConnection {
        require(URL(url).host in WalkSource.hosts || URL(url).host in setOf("auth.openai.com","api.openai.com"))
        return (URL(url).openConnection() as HttpsURLConnection).apply {
            connectTimeout=15000;readTimeout=90000;instanceFollowRedirects=false
            setRequestProperty("User-Agent","AIWalkingGuide/0.2 (https://github.com/artkashin/ai-walking-guide)")
            if(token!=null) setRequestProperty("Authorization","Bearer $token")
        }
    }
    fun check(c: HttpsURLConnection) {
        if(c.responseCode !in 200..299) {
            val allowed=setOf("invalid_grant","invalid_client","invalid_scope","access_denied","unauthorized_client","temporarily_unavailable","invalid_request","server_error","unsupported_grant_type",
                "subscription_sharing_user_not_eligible","subscription_sharing_usage_limit_exceeded","subscription_sharing_usage_unavailable","subscription_sharing_unsupported_capability","subscription_sharing_route_not_supported","subscription_sharing_invalid_user","chatpass_v2_scope_not_authorized","chatpass_v2_invalid_authorization_context")
            val code=try {
                val bytes=c.errorStream?.use{input->val out=java.io.ByteArrayOutputStream();val buffer=ByteArray(1024);while(out.size()<16384){val n=input.read(buffer,0,minOf(buffer.size,16384-out.size()));if(n<0)break;out.write(buffer,0,n)};out.toByteArray()}
                val j=JSONObject(bytes?.toString(Charsets.UTF_8)?:"{}");val value=j.opt("error")
                (if(value is JSONObject)value.optString("code") else value as? String)?.takeIf{it in allowed}
            } catch(_: Exception) { null }
            throw ServiceFailure(when(c.responseCode) {
            401->"Сеанс ChatGPT истёк. Войдите снова."
            403->"Сервис не разрешил доступ этому приложению или аккаунту."
            429->"Достигнут лимит сервиса. Повторите позже; платного переключения нет."
            else->"Сервис временно недоступен (HTTP ${c.responseCode})."
            }+" HTTP ${c.responseCode}."+(code?.let{" Код сервера: $it."}?: ""),c.responseCode)
        }
    }
    suspend fun json(url: String, body: String?=null, token: String?=null, form: Boolean=false, timeoutMs: Int?=null): JSONObject = withContext(Dispatchers.IO) {
        val c=connection(url,token)
        if (timeoutMs != null) { c.connectTimeout=timeoutMs; c.readTimeout=timeoutMs }
        try {
            if(body!=null) { c.requestMethod="POST";c.doOutput=true;c.setRequestProperty("Content-Type",if(form) "application/x-www-form-urlencoded" else "application/json");c.outputStream.use{it.write(body.toByteArray())} }
            check(c)
            val bytes=c.inputStream.use { input ->
                val out=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192)
                while(true) { coroutineContext.ensureActive();val n=input.read(buffer);if(n<0)break;out.write(buffer,0,n);if(out.size()>2_000_000)throw ServiceFailure("Ответ сервиса слишком большой.") }
                out.toByteArray()
            }
            if(bytes.size>2_000_000) throw ServiceFailure("Ответ сервиса слишком большой.")
            JSONObject(bytes.toString(Charsets.UTF_8))
        } finally { c.disconnect() }
    }
    suspend fun response(token: String,model: String,prompt: String,image: String?=null): String = withContext(Dispatchers.IO) {
        val content=JSONArray().put(JSONObject().put("type","input_text").put("text",prompt))
        if(image!=null) content.put(JSONObject().put("type","input_image").put("image_url","data:image/jpeg;base64,$image"))
        val body=JSONObject().put("model",model).put("store",false).put("stream",true)
            .put("input",JSONArray().put(JSONObject().put("role","user").put("content",content)))
        val c=connection("https://api.openai.com/v1/responses",token)
        try {
            c.requestMethod="POST";c.doOutput=true;c.setRequestProperty("Content-Type","application/json")
            c.outputStream.use{it.write(body.toString().toByteArray())};check(c)
            val events=ResponseEvents();val data=StringBuilder();var size=0
            fun event() {
                if(data.isEmpty()) return
                val raw=data.toString().trim();data.setLength(0)
                events.accept(raw)
            }
            c.inputStream.bufferedReader().use { reader ->
                while(true) {
                    coroutineContext.ensureActive()
                    val lineBuffer=StringBuilder()
                    var eof=false
                    while(true) {
                        val ch=reader.read()
                        if(ch<0) { eof=true;break }
                        if(ch==10)break
                        lineBuffer.append(ch.toChar())
                        if(lineBuffer.length>262144)throw ServiceFailure("Событие сервиса слишком большое.")
                    }
                    val line=lineBuffer.toString().removeSuffix("\r")
                    size+=line.length+1;if(size>2_000_000) throw ServiceFailure("Ответ ChatGPT слишком большой.")
                    if(line.isEmpty()) { event();if(events.completed) break }
                    else if(line.startsWith("data:")) { if(data.isNotEmpty()) data.append('\n');data.append(line.removePrefix("data:").trimStart()) }
                    if(eof)break
                }
                if(!events.completed) event()
            }
            events.result()
        } finally { c.disconnect() }
    }
}

class WikipediaPois {
    internal data class Article(val primary: Poi, val language: String, val linkedTitle: String)

    private suspend fun article(lang: String, key: String, value: String): JSONObject {
        val params = mapOf("action" to "query", "format" to "json", "formatversion" to "2",
            "prop" to "extracts|langlinks|info", key to value, "explaintext" to "1", "exsectionformat" to "wiki",
            "lllimit" to "100", "inprop" to "url")
        val data = GuideHttp.json("https://$lang.wikipedia.org/w/api.php?${GuideHttp.query(params)}", timeoutMs = 2500)
        return data.getJSONObject("query").getJSONArray("pages").getJSONObject(0)
    }

    internal suspend fun storyMaterial(p: Poi): Article? {
        val (lang, id) = WalkSource.pageId(p) ?: return null
        val page = article(lang, "pageids", id)
        if (page.optString("pageid") != id || page.optString("title") != p.title) return null
        val links = page.optJSONArray("langlinks") ?: JSONArray()
        val byLanguage = (0 until links.length()).mapNotNull { links.optJSONObject(it) }
            .associate { it.optString("lang") to it.optString("title") }
        val other = WalkSource.editions(p.position).firstOrNull { it != lang && !byLanguage[it].isNullOrBlank() } ?: "en"
        val title = byLanguage[other].orEmpty()
        return Article(p.copy(extract = WalkSource.select(page.optString("extract"), p.extract)), other, title)
    }

    internal suspend fun alternate(a: Article): Poi? {
        if (a.linkedTitle.isBlank() || '|' in a.linkedTitle) return null
        val page = article(a.language, "titles", a.linkedTitle)
        val url = page.optString("fullurl")
        if (page.optString("title") != a.linkedTitle || !url.startsWith("https://${a.language}.wikipedia.org/wiki/")) return null
        val body = page.optString("extract")
        val lead = body.substringBefore("\n==").take(1200)
        return a.primary.copy(source = url, extract = WalkSource.select(body, lead))
    }

    suspend fun nearby(position: Position): List<Poi> = coroutineScope {
        val searches = WalkSource.editions(position).map { lang ->
            async {
                try { search(position, lang) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
            }
        }
        val available = searches.mapNotNull { it.await() }
        if (available.isEmpty()) throw ServiceFailure("Поиск Wikipedia временно недоступен.")
        WalkSource.merge(available.flatten())
    }
    private suspend fun search(p: Position,lang: String): List<Poi> {
        val params=mapOf("action" to "query","format" to "json","formatversion" to "2","generator" to "geosearch",
            "ggscoord" to "${p.lat}|${p.lon}","ggsradius" to "2000","ggslimit" to "20","ggsnamespace" to "0",
            "prop" to "extracts|coordinates|pageprops|info","exintro" to "1","exlimit" to "20","explaintext" to "1","exchars" to "1200","inprop" to "url")
        val result=GuideHttp.json("https://$lang.wikipedia.org/w/api.php?${GuideHttp.query(params)}", timeoutMs = 6000)
        if(result.has("error")) throw ServiceFailure("Поиск Wikipedia временно недоступен.")
        val pages=result.optJSONObject("query")?.optJSONArray("pages")?:return emptyList()
        return (0 until pages.length()).mapNotNull { i ->
            val j=pages.getJSONObject(i);val pos=j.optJSONArray("coordinates")?.optJSONObject(0)?:return@mapNotNull null
            val page="wiki:$lang:${j.getLong("pageid")}";val wd=j.optJSONObject("pageprops")?.optString("wikibase_item").orEmpty()
            val id=if(wd.matches(Regex("Q[0-9]+"))) "wd:$wd" else page
            Poi(id,j.getString("title"),Position(pos.getDouble("lat"),pos.getDouble("lon")),j.optString("extract"),j.optString("fullurl"),setOf(page))
        }.filter { it.extract.isNotBlank() }
    }
}
