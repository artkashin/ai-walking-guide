package com.artkashin.aiwalkingguide.routes

import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.net.*
import java.io.*
import java.util.concurrent.TimeUnit
import java.nio.file.*

internal interface RouteSource {
    fun list(): List<CatalogEntry>
    fun refresh(): List<CatalogEntry>
    fun fetch(entry: CatalogEntry? = null): WalkFile
}

internal class FileRouteSource(private val open: () -> InputStream) : RouteSource {
    override fun list() = emptyList<CatalogEntry>()
    override fun refresh() = list()
    override fun fetch(entry: CatalogEntry?) = RouteFormat.read(open().routeBytes())
}

internal fun publicAddress(address: InetAddress): Boolean {
    if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
        address.isSiteLocalAddress || address.isMulticastAddress) return false
    val b = address.address.map { it.toInt() and 255 }
    if (b.size == 16) return b[0] in 32..63 && !(b[0] == 32 && b[1] in listOf(1,2))
    return b[0] in 1..223 && !(b[0] == 100 && b[1] in 64..127) &&
        !(b[0] == 198 && b[1] in 18..19) && !(b[0] == 192 && b[1] == 0) &&
        !(b[0] == 168 && b[1] == 63 && b[2] == 129 && b[3] == 16)
}

internal fun publicUrl(value: String): HttpUrl {
    val parsed = URI(value)
    require(parsed.scheme == "https" && parsed.userInfo == null && parsed.fragment == null && parsed.host != null)
    val url = value.toHttpUrl()
    // Numeric literals bypass the client's DNS hook.
    require(url.port == 443 && url.host.matches(Regex("[a-z0-9.-]+[.][a-z]{2,63}")) &&
        !url.host.endsWith(".local") && !url.host.endsWith(".localhost"))
    return url
}

internal data class Reply(val bytes: ByteArray, val tag: String?)
internal fun interface Transport { fun get(url: HttpUrl, etag: String?): Reply? }

private object PublicHttps : Transport {
    private val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(20,TimeUnit.SECONDS).dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                Dns.SYSTEM.lookup(hostname).also { require(it.isNotEmpty() && it.all(::publicAddress)) }
        }).build()

    override fun get(url: HttpUrl, etag: String?): Reply? {
        val request = Request.Builder().url(url).header("Accept","application/json").apply {
            if (etag != null) header("If-None-Match",etag)
        }.build()
        return client.newCall(request).execute().use {
            if (it.code == 304 && etag != null) return null
            if (it.code != 200) throw IOException("HTTP ${it.code}")
            Reply(requireNotNull(it.body).byteStream().routeBytes(), it.header("ETag")?.takeIf { tag -> tag.length < 512 })
        }
    }
}

internal class WebRoutes(address: String, private val directory: File,
    private val transport: Transport = PublicHttps) : RouteSource {
    private val url = publicUrl(address)
    private val origin = url.toString().toByteArray().digest()
    private val cache = File(directory,origin)
    private fun cached(): Reply? = if (!cache.isFile) null else DataInputStream(cache.inputStream()).use {
        val tag = it.readUTF()
        Reply(it.routeBytes(),tag.ifEmpty { null })
    }
    override fun list() = cached()?.let { RouteFormat.catalog(it.bytes) }.orEmpty()
    override fun refresh(): List<CatalogEntry> {
        val stored = runCatching { cached()?.also { RouteFormat.catalog(it.bytes) } }.getOrNull()
        val reply = transport.get(url,stored?.tag) ?: return RouteFormat.catalog(requireNotNull(stored).bytes)
        val checked = RouteFormat.catalog(reply.bytes)
        directory.mkdirs()
        val tmp = File.createTempFile("catalog", ".tmp", directory)
        try {
            DataOutputStream(tmp.outputStream()).use { it.writeUTF(reply.tag.orEmpty()); it.write(reply.bytes) }
            Files.move(tmp.toPath(),cache.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        } finally { tmp.delete() }
        return checked
    }
    override fun fetch(entry: CatalogEntry?): WalkFile {
        val target = if (entry == null) url else requireNotNull(url.resolve(entry.href))
        require(target.scheme == url.scheme && target.host == url.host && target.port == url.port &&
            target.encodedPath.startsWith(url.encodedPath.substringBeforeLast('/') + "/"))
        val reply = requireNotNull(transport.get(target,null))
        return RouteFormat.read(reply.bytes, origin, entry)
    }
}
