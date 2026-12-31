package it.drive.app

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.util.Xml
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Minimal Nextcloud client: WebDAV for files, OCS for account and sharing.
 * Credentials are entered by the user and kept only in the app-private
 * preferences. Nothing is hardcoded.
 */
internal object Nextcloud {
    data class Config(val server: String, val user: String, val password: String) {
        val label: String get() = user + "@" + (Uri.parse(server).host ?: server)
        val basic: String
            get() = "Basic " + Base64.encodeToString(
                (user + ":" + password).toByteArray(Charsets.UTF_8), Base64.NO_WRAP
            )
    }

    data class Item(
        val path: String,
        val name: String,
        val folder: Boolean,
        val mime: String,
        val size: Long?,
        val modified: Long?,
        val etag: String,
        val favorite: Boolean,
        val fileId: String,
        val permissions: String,
        val ownerId: String,
        val trashName: String = "",
        val trashOriginal: String = ""
    )

    @Volatile
    var config: Config? = null

    private const val PREFS = "drive_session"

    fun load(c: Context): Config? {
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val server = p.getString("nc_server", null)
        val user = p.getString("nc_user", null)
        val password = p.getString("nc_password", null)
        val cfg = if (!server.isNullOrBlank() && !user.isNullOrBlank() && !password.isNullOrBlank())
            Config(server, user, password) else null
        config = cfg
        return cfg
    }

    fun save(c: Context, cfg: Config) {
        config = cfg
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("nc_server", cfg.server)
            .putString("nc_user", cfg.user)
            .putString("nc_password", cfg.password)
            .putString("account_email", cfg.label)
            .apply()
    }

    fun clear(c: Context) {
        config = null
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove("nc_server").remove("nc_user").remove("nc_password")
            .remove("account_email").apply()
    }

    /** Returns a normalized https base URL, or null when the input is unusable. */
    fun normalizeServer(input: String): String? {
        var s = input.trim().trimEnd('/')
        if (s.isBlank()) return null
        if (!s.contains("://")) s = "https://" + s
        val uri = runCatching { Uri.parse(s) }.getOrNull() ?: return null
        if (uri.scheme != "https") return null
        if (uri.host.isNullOrBlank() || uri.userInfo != null) return null
        if (!uri.query.isNullOrBlank() || !uri.fragment.isNullOrBlank()) return null
        // Accept a pasted WebDAV / login URL and reduce it to the instance root.
        var path = uri.path.orEmpty().trimEnd('/')
        for (suffix in listOf("/remote.php/dav", "/remote.php/webdav", "/index.php/login", "/login")) {
            if (path.endsWith(suffix)) path = path.removeSuffix(suffix)
        }
        val port = if (uri.port != -1) ":" + uri.port else ""
        return "https://" + uri.host + port + path
    }

    private fun cfg(): Config = config ?: throw IOException("Account Nextcloud non collegato.")

    fun encodePath(path: String): String =
        path.split('/').filter { it.isNotEmpty() }.joinToString("/") { Uri.encode(it) }

    fun davUrl(path: String): String {
        val c = cfg()
        val clean = path.trim('/')
        return c.server + "/remote.php/dav/files/" + Uri.encode(c.user) +
            if (clean.isEmpty()) "/" else "/" + encodePath(clean)
    }

    fun trashUrl(name: String = ""): String {
        val c = cfg()
        val base = c.server + "/remote.php/dav/trashbin/" + Uri.encode(c.user) + "/trash"
        return if (name.isEmpty()) base else base + "/" + Uri.encode(name)
    }

    fun trashRestoreUrl(): String {
        val c = cfg()
        return c.server + "/remote.php/dav/trashbin/" + Uri.encode(c.user) + "/restore"
    }

    fun previewUrl(fileId: String): String =
        cfg().server + "/index.php/core/preview?fileId=" + Uri.encode(fileId) + "&x=256&y=256&a=1"

    fun webLink(fileId: String): String =
        if (fileId.isNotBlank()) cfg().server + "/f/" + Uri.encode(fileId) else cfg().server + "/apps/files/"

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()

    /** Large uploads: slow networks and server-side processing need longer waits. */
    private val uploadClient = client.newBuilder()
        .writeTimeout(60, TimeUnit.SECONDS).readTimeout(5, TimeUnit.MINUTES).build()

    /** HttpURLConnection-shaped wrapper over OkHttp, which accepts WebDAV methods. */
    private class DavConnection(url: URL, private val method: String, private val client: OkHttpClient) : HttpURLConnection(url) {
        private val headers = mutableMapOf<String, String>()
        private val body = ByteArrayOutputStream()
        private var stream: StreamBody? = null
        @Volatile private var call: okhttp3.Call? = null
        @Volatile private var response: okhttp3.Response? = null
        fun stream(length: Long, writer: (java.io.OutputStream) -> Unit) {
            stream = StreamBody(headers["Content-Type"]?.toMediaTypeOrNull(), length, writer)
        }
        override fun setRequestProperty(key: String, value: String) { headers[key] = value }
        override fun getRequestProperty(key: String): String? = headers[key]
        override fun getOutputStream(): java.io.OutputStream = body
        private fun execute(): okhttp3.Response {
            response?.let { return it }
            val rb = if (method in listOf("GET", "HEAD")) null
                else stream ?: body.toByteArray().toRequestBody((headers["Content-Type"] ?: "application/octet-stream").toMediaType())
            val req = Request.Builder().url(url).method(method, rb).apply {
                headers.forEach { (k, v) -> if (!k.equals("Content-Type", true)) header(k, v) }
            }.build()
            val c = (if (stream != null) uploadClient else client).newCall(req); call = c
            val r = c.execute(); response = r; return r
        }
        override fun getResponseCode(): Int = execute().code
        override fun getInputStream(): InputStream = execute().body!!.byteStream()
        override fun getErrorStream(): InputStream? = execute().body?.byteStream()
        override fun getContentLengthLong(): Long = execute().body?.contentLength() ?: -1
        override fun getHeaderField(name: String?): String? = if (name == null) null else execute().header(name)
        override fun connect() { execute() }
        override fun disconnect() { response?.close() ?: call?.cancel() }
        override fun usingProxy(): Boolean = false
    }

    fun connection(url: String, method: String = "GET"): HttpURLConnection {
        val c = cfg()
        return DavConnection(URL(url), method, client).apply {
            setRequestProperty("Authorization", c.basic)
            setRequestProperty("User-Agent", "Drive Nextcloud")
        }
    }

    /** Sends a body of known [length] while [writer] produces it, without keeping it in memory. */
    fun send(conn: HttpURLConnection, length: Long, writer: (java.io.OutputStream) -> Unit) {
        (conn as DavConnection).stream(length, writer)
        conn.connect()
    }

    fun check(conn: HttpURLConnection) {
        val code = conn.responseCode
        if (code !in 200..299) throw IOException(
            when (code) {
                401 -> "Accesso Nextcloud negato: controlla nome utente e password (o password app)."
                403 -> "Nextcloud ha negato l'operazione. Verifica permessi e spazio disponibile."
                404 -> "File o cartella non disponibile su Nextcloud."
                405 -> "Operazione non supportata dal server Nextcloud."
                409 -> "Conflitto: aggiorna l'elenco e riprova."
                412 -> "Il file è cambiato sul server: aggiorna e riprova."
                413 -> "File troppo grande per il server Nextcloud."
                423 -> "File bloccato sul server Nextcloud. Riprova tra poco."
                429 -> "Troppe richieste a Nextcloud. Riprova tra poco."
                507 -> "Spazio insufficiente su Nextcloud."
                in 500..599 -> "Server Nextcloud temporaneamente non disponibile. Riprova."
                else -> "Errore Nextcloud (HTTP $code)"
            }
        )
    }

    private const val PROPS =
        "<d:displayname/><d:getcontenttype/><d:getcontentlength/><d:getlastmodified/>" +
            "<d:getetag/><d:resourcetype/><oc:fileid/><oc:size/><oc:favorite/>" +
            "<oc:permissions/><oc:owner-id/><oc:trashbin-filename/>" +
            "<oc:trashbin-original-location/><oc:trashbin-deletion-time/>"

    private fun propfindBody(): String =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<d:propfind xmlns:d=\"DAV:\" xmlns:oc=\"http://owncloud.org/ns\">" +
            "<d:prop>" + PROPS + "</d:prop></d:propfind>"

    private fun requestItems(url: String, method: String, body: String?, depth: String?): List<Item> {
        val conn = connection(url, method)
        try {
            if (depth != null) conn.setRequestProperty("Depth", depth)
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/xml; charset=utf-8")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            check(conn)
            return conn.inputStream.use { parseMultistatus(it) }
        } finally {
            conn.disconnect()
        }
    }

    fun propfind(path: String, depth: Int): List<Item> =
        requestItems(davUrl(path), "PROPFIND", propfindBody(), depth.toString())

    fun listChildren(path: String): List<Item> {
        val clean = path.trim('/')
        return propfind(clean, 1).filter { it.path.trim('/') != clean }
    }

    fun trashItems(): List<Item> =
        requestItems(trashUrl(), "PROPFIND", propfindBody(), "1")
            .filter { it.trashName.isNotBlank() }

    fun favorites(): List<Item> {
        val body = "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<oc:filter-files xmlns:d=\"DAV:\" xmlns:oc=\"http://owncloud.org/ns\">" +
            "<d:prop>" + PROPS + "</d:prop>" +
            "<oc:filter-rules><oc:favorite>1</oc:favorite></oc:filter-rules></oc:filter-files>"
        return requestItems(davUrl(""), "REPORT", body, null)
    }

    private fun xmlEscape(s: String): String = s
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")

    /** WebDAV SEARCH (RFC 5323 basicsearch) over the whole user files tree. */
    fun search(query: String, limit: Int, recentFirst: Boolean): List<Item> {
        val c = cfg()
        val literal = "%" + query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        val order = if (recentFirst)
            "<d:orderby><d:order><d:prop><d:getlastmodified/></d:prop><d:descending/></d:order></d:orderby>"
        else "<d:orderby/>"
        val body = "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<d:searchrequest xmlns:d=\"DAV:\" xmlns:oc=\"http://owncloud.org/ns\"><d:basicsearch>" +
            "<d:select><d:prop>" + PROPS + "</d:prop></d:select>" +
            "<d:from><d:scope><d:href>/files/" + xmlEscape(Uri.encode(c.user)) +
            "</d:href><d:depth>infinity</d:depth></d:scope></d:from>" +
            "<d:where><d:like><d:prop><d:displayname/></d:prop><d:literal>" +
            xmlEscape(literal) + "</d:literal></d:like></d:where>" + order +
            "<d:limit><d:nresults>" + limit + "</d:nresults></d:limit>" +
            "</d:basicsearch></d:searchrequest>"
        return requestItems(c.server + "/remote.php/dav/", "SEARCH", body, null)
    }

    fun setFavorite(path: String, favorite: Boolean) {
        val body = "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<d:propertyupdate xmlns:d=\"DAV:\" xmlns:oc=\"http://owncloud.org/ns\">" +
            "<d:set><d:prop><oc:favorite>" + (if (favorite) "1" else "0") +
            "</oc:favorite></d:prop></d:set></d:propertyupdate>"
        val conn = connection(davUrl(path), "PROPPATCH")
        try {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/xml; charset=utf-8")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            check(conn)
            conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    fun simple(method: String, url: String, destination: String? = null) {
        val conn = connection(url, method)
        try {
            if (destination != null) {
                conn.setRequestProperty("Destination", destination)
                conn.setRequestProperty("Overwrite", "F")
            }
            check(conn)
            runCatching { conn.inputStream.use { it.readBytes() } }
        } finally {
            conn.disconnect()
        }
    }

    /** OCS call; returns the `ocs.data` node (object or array wrapped by caller). */
    fun ocs(method: String, pathAndQuery: String, form: Map<String, String>? = null): JSONObject {
        val c = cfg()
        val sep = if (pathAndQuery.contains('?')) "&" else "?"
        val conn = connection(c.server + pathAndQuery + sep + "format=json", method)
        try {
            conn.setRequestProperty("OCS-APIRequest", "true")
            conn.setRequestProperty("Accept", "application/json")
            if (form != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
                val encoded = form.entries.joinToString("&") {
                    URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8")
                }
                conn.outputStream.use { it.write(encoded.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val text = runCatching {
                (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
            }.getOrDefault("")
            val json = runCatching { JSONObject(text) }.getOrNull()
            val meta = json?.optJSONObject("ocs")?.optJSONObject("meta")
            val status = meta?.optInt("statuscode", code) ?: code
            if (code !in 200..299 || status !in 200..299) {
                val message = meta?.optString("message").orEmpty()
                throw IOException(
                    when {
                        code == 401 -> "Accesso Nextcloud negato: controlla nome utente e password (o password app)."
                        message.isNotBlank() -> "Nextcloud: $message"
                        else -> "Errore Nextcloud (HTTP $code)"
                    }
                )
            }
            return json?.optJSONObject("ocs") ?: JSONObject()
        } finally {
            conn.disconnect()
        }
    }

    fun parseMultistatus(input: InputStream): List<Item> {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setInput(input, null)
        val items = mutableListOf<Item>()
        var href = ""
        var props = mutableMapOf<String, String>()
        var collection = false
        var inResponse = false
        var inProp = false
        var current: String? = null
        var text = StringBuilder()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "response" -> {
                            inResponse = true; href = ""; props = mutableMapOf(); collection = false
                        }
                        "prop" -> if (inResponse) inProp = true
                        "collection" -> if (inProp) collection = true
                        "href" -> if (inResponse && !inProp) {
                            current = "href"; text = StringBuilder()
                        }
                        else -> if (inProp) {
                            current = parser.name; text = StringBuilder()
                        }
                    }
                }
                XmlPullParser.TEXT -> if (current != null) text.append(parser.text)
                XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        "response" -> {
                            if (inResponse && href.isNotBlank()) items.add(toItem(href, props, collection))
                            inResponse = false; inProp = false; current = null
                        }
                        "prop" -> inProp = false
                        "href" -> if (current == "href") {
                            href = text.toString().trim(); current = null
                        }
                        else -> if (current == parser.name) {
                            val value = text.toString().trim()
                            if (value.isNotEmpty()) props[parser.name] = value
                            current = null
                        }
                    }
                }
            }
            event = parser.next()
        }
        return items
    }

    private fun toItem(href: String, props: Map<String, String>, collection: Boolean): Item {
        val decoded = runCatching { Uri.decode(href) }.getOrDefault(href)
        val c = config
        var path = decoded
        var trashName = ""
        if (c != null) {
            val filesPrefix = "/remote.php/dav/files/" + c.user + "/"
            val filesRoot = "/remote.php/dav/files/" + c.user
            val trashPrefix = "/remote.php/dav/trashbin/" + c.user + "/trash/"
            // The server may be installed in a subfolder; match from the marker.
            val marker = "/remote.php/dav/"
            val idx = decoded.indexOf(marker)
            val tail = if (idx >= 0) decoded.substring(idx) else decoded
            when {
                tail.startsWith(filesPrefix) -> path = tail.removePrefix(filesPrefix).trim('/')
                tail == filesRoot || tail == filesRoot + "/" -> path = ""
                tail.startsWith(trashPrefix) -> {
                    trashName = tail.removePrefix(trashPrefix).trim('/')
                    path = props["trashbin-original-location"].orEmpty().trim('/')
                }
                else -> path = tail.trim('/')
            }
        }
        val name = props["trashbin-filename"]?.takeIf { it.isNotBlank() }
            ?: props["displayname"]?.takeIf { it.isNotBlank() }
            ?: path.substringAfterLast('/').ifBlank { trashName }
        val folder = collection || props["getcontenttype"] == "httpd/unix-directory"
        val mime = when {
            folder -> "httpd/unix-directory"
            !props["getcontenttype"].isNullOrBlank() -> props.getValue("getcontenttype")
            else -> guessMime(name)
        }
        val size = props["getcontentlength"]?.toLongOrNull()
            ?: props["size"]?.toLongOrNull()?.takeIf { it >= 0 }
        return Item(
            path = path,
            name = name,
            folder = folder,
            mime = mime,
            size = size,
            modified = parseDate(props["getlastmodified"]),
            etag = props["getetag"].orEmpty().trim('"'),
            favorite = props["favorite"] == "1",
            fileId = props["fileid"].orEmpty(),
            permissions = props["permissions"].orEmpty(),
            ownerId = props["owner-id"].orEmpty(),
            trashName = trashName,
            trashOriginal = props["trashbin-original-location"].orEmpty()
        )
    }

    fun guessMime(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: "application/octet-stream"
    }

    private fun parseDate(value: String?): Long? {
        if (value.isNullOrBlank()) return null
        for (pattern in listOf("EEE, dd MMM yyyy HH:mm:ss zzz", "EEE, dd MMM yyyy HH:mm:ss 'GMT'")) {
            val parsed = runCatching {
                SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("GMT")
                }.parse(value)?.time
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return value.toLongOrNull()?.let { if (it < 100000000000L) it * 1000 else it }
    }
}
