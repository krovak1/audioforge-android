package cz.marek.audioforge

import android.net.Uri
import android.util.Base64
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import okhttp3.Credentials
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject

/** Účet v cloudu. roots = složky zařazené do knihovny. */
data class Account(val id: String, val type: String, val name: String, val url: String, val user: String, val roots: List<String> = emptyList(),
                   /** OneDrive: přihlášení povoluje i vlastní složku aplikace. */ val write: Boolean = false) {
    fun json(): JSONObject = JSONObject().put("id", id).put("type", type).put("name", name).put("url", url).put("user", user)
        .put("roots", org.json.JSONArray(roots)).put("write", write)

    companion object {
        fun of(o: JSONObject) = Account(o.optString("id"), o.optString("type"), o.optString("name"), o.optString("url"), o.optString("user"),
            o.optJSONArray("roots")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty(), o.optBoolean("write"))
    }
}

class CloudError(msg: String) : IOException(msg)

/** pCloud, OneDrive a WebDAV (Nextcloud, NAS), jen pro čtení. Volat mimo hlavní vlákno. */
object Clouds {
    val PRESETS = listOf("Nextcloud" to "https://server/remote.php/dav/files/uzivatel", "Jiný WebDAV" to "https://",
        "pCloud (Evropa)" to "https://ewebdav.pcloud.com", "pCloud (USA)" to "https://webdav.pcloud.com")
    const val AUTH_FAIL = "Přihlášení ke cloudu selhalo. Zkontrolujte jméno a heslo, případně se přihlaste znovu."

    // Registrace Marka Chromého v Microsoft Entra: veřejný klient bez tajného klíče, stejná jako v AudioForge pro počítač.
    private const val CLIENT_ID = "e42f2a6e-a6ac-4eb8-8a51-2e8083291ecc"
    private const val AUTHORITY = "https://login.microsoftonline.com/common/oauth2/v2.0"
    private const val GRAPH = "https://graph.microsoft.com/v1.0"
    private const val SCOPES = "Files.Read offline_access"
    private const val SCOPES_W = "Files.Read Files.ReadWrite.AppFolder offline_access"
    private fun scopes(id: String) = if (get(id)?.write == true) SCOPES_W else SCOPES

    val http: OkHttpClient = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .addInterceptor { c -> c.proceed(c.request().newBuilder().header("User-Agent", UA).build()) }.build()
    val UA get() = "AudioForge/${BuildConfig.VERSION_NAME} (Android; https://github.com/krovak1/audioforge-android)"

    private val prefs get() = App.prefs
    private val pw = ConcurrentHashMap<String, String>()
    private val access = ConcurrentHashMap<String, Pair<String, Long>>()
    private val links = ConcurrentHashMap<String, Pair<String, Long>>()

    fun all(): List<Account> = prefs.objects("clouds").map { Account.of(it) }
    fun get(id: String) = all().firstOrNull { it.id == id }
    fun save(a: Account) = prefs.put("clouds", all().let { l -> if (l.any { it.id == a.id }) l.map { if (it.id == a.id) a else it } else l + a }.map { it.json() })

    fun remove(id: String) {
        prefs.put("clouds", all().filter { it.id != id }.map { it.json() })
        prefs.secret(id, null)
        pw.remove(id)
        access.remove(id)
        links.keys.removeAll { it.startsWith("dav://$id/") }
    }

    fun newId(): String = random(5).filter { it.isLetterOrDigit() }.lowercase().ifEmpty { "ucet" } + (System.currentTimeMillis() % 1000)

    fun encode(path: String): String = Uri.encode(path, "/")
    fun trackId(acc: String, path: String) = "dav://$acc" + encode(path)
    fun split(id: String): Pair<Account, String> {
        val s = id.removePrefix("dav://")
        return (get(s.substringBefore('/')) ?: throw CloudError("Účet ke skladbě už neexistuje")) to Uri.decode("/" + s.substringAfter('/'))
    }

    private fun password(id: String) = pw.getOrPut(id) { prefs.secret(id) }

    /** Přidá účet WebDAV, až když se povede přihlásit. */
    fun addDav(name: String, url: String, user: String, password: String): Account {
        val u = url.trim().trimEnd('/')
        if (!u.startsWith("https://") && !u.startsWith("http://")) throw CloudError("Adresa musí začínat https://")
        if (u.startsWith("http://") && !lan(u)) throw CloudError("Bez šifrování (http) jde připojit jen server v domácí síti.")
        val a = Account(newId(), "webdav", name, u, user.trim())
        pw[a.id] = password
        try {
            list(a, "/")
        } catch (e: Exception) {
            pw.remove(a.id)
            throw e
        }
        prefs.secret(a.id, password)
        save(a)
        return a
    }

    private fun lan(u: String): Boolean {
        val h = Uri.parse(u).host.orEmpty()
        return h == "localhost" || h.endsWith(".local") || '.' !in h || Regex("^(10\\.|127\\.|192\\.168\\.|172\\.(1[6-9]|2\\d|3[01])\\.).*").matches(h)
    }

    fun list(a: Account, path: String): List<Entry> = if (a.type == "onedrive") listOne(a, path) else if (a.type == "pcloud") listPcloud(a, path) else {
        val self = "/" + path.trim('/')
        val r = Request.Builder().url(a.url + encode(self).trimEnd('/') + "/").header("Authorization", Credentials.basic(a.user, password(a.id), Charsets.UTF_8))
            .header("Depth", "1").method("PROPFIND", DavXml.QUERY.toRequestBody("application/xml; charset=utf-8".toMediaType())).build()
        call(r).use { x -> DavXml.parse(x.body!!.bytes(), Uri.parse(a.url).encodedPath.orEmpty(), self) }
    }

    private fun call(r: Request): Response {
        val x = try {
            http.newCall(r).execute()
        } catch (e: SocketTimeoutException) {
            throw CloudError("Server neodpovídá")
        } catch (e: java.net.UnknownHostException) {
            throw CloudError("Bez připojení k internetu, nebo server neexistuje")
        } catch (e: java.net.ConnectException) {
            throw CloudError("K serveru se nejde připojit")
        }
        if (x.isSuccessful) return x
        x.close()
        throw CloudError(if (x.code == 401 || x.code == 403) AUTH_FAIL else "Server odpověděl chybou ${x.code}")
    }

    /** Skutečná adresa a hlavičky pro přehrávač. */
    fun locate(id: String, fresh: Boolean = false): Pair<String, Map<String, String>> {
        val (a, path) = split(id)
        if (a.type != "webdav") return link(a, path, id, fresh) to emptyMap()
        return a.url + encode(path) to mapOf("Authorization" to Credentials.basic(a.user, password(a.id), Charsets.UTF_8))
    }

    fun open(id: String, from: Long = 0, to: Long = -1): Response {
        for (fresh in listOf(false, true)) {
            val (u, h) = locate(id, fresh)
            val b = Request.Builder().url(u)
            h.forEach { (k, v) -> b.header(k, v) }
            if (from > 0 || to >= 0) b.header("Range", "bytes=$from-" + if (to >= 0) "$to" else "")
            val x = http.newCall(b.build()).execute()
            if (x.isSuccessful) return x
            x.close()
            if (fresh || !id.startsWith("dav://") || h.isNotEmpty()) throw CloudError(if (x.code == 401) AUTH_FAIL else "Server odpověděl chybou ${x.code}")
        }
        throw CloudError("Soubor nejde otevřít")
    }

    // --- OneDrive ---
    private fun random(n: Int) = Base64.encodeToString(ByteArray(n).also { SecureRandom().nextBytes(it) }, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    /** Počká na odpověď z prohlížeče na adrese localhost v tomhle telefonu. [port] 0 = libovolný volný. */
    private fun listen(port: Int, service: String, cancelled: () -> Boolean, start: (String) -> Unit): Uri {
        val srv = try { ServerSocket(port, 5, InetAddress.getByName("127.0.0.1")) }
            catch (e: IOException) { throw CloudError("Přihlášení teď nejde spustit, port $port používá jiná aplikace.") }
        srv.use {
            srv.soTimeout = 500
            val back = "http://localhost:${srv.localPort}"
            start(back)
            val end = System.currentTimeMillis() + 300_000
            while (System.currentTimeMillis() < end && !cancelled()) {
                val s = try { srv.accept() } catch (_: SocketTimeoutException) { continue }
                s.use {
                    it.soTimeout = 5000
                    val line = runCatching { it.getInputStream().bufferedReader().readLine() }.getOrNull().orEmpty()
                    val u = Uri.parse(back + line.split(' ').getOrElse(1) { "/ne" })
                    val ok = u.getQueryParameter("code") != null || u.getQueryParameter("access_token") != null
                    val done = ok || u.getQueryParameter("error") != null
                    // pCloud vrací přihlášení za znakem #, který prohlížeč serveru neposílá; stránka ho předá sama
                    val hash = !done && u.path == "/"
                    val text = if (ok) "Hotovo, $service je připojený." else if (hash) "Dokončuji přihlášení…" else "Přihlášení se nepovedlo."
                    val html = "<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width'><title>AudioForge</title>" +
                        "<body style='font:18px sans-serif;background:#0d1014;color:#e8ebf0;display:grid;place-items:center;height:90vh;text-align:center'><div><h2>$text" +
                        "</h2><p><a style='color:#2dd4bf' href='audioforge://zpet'>Zpět do AudioForge</a></div>" +
                        if (hash) "<script>if(location.hash.length>1)location.replace('/cb?'+location.hash.substring(1))</script>" else ""
                    val body = (if (done || hash) html else "").toByteArray()
                    runCatching {
                        it.getOutputStream().apply {
                            write("HTTP/1.1 ${if (done || hash) "200 OK" else "404 Not Found"}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n".toByteArray())
                            write(body)
                            flush()
                        }
                    }
                    if (done) return u
                }
            }
        }
        throw CloudError("")
    }

    private fun check(q: Uri, state: String) {
        if (q.getQueryParameter("state") != state) throw CloudError("Neplatná odpověď přihlášení")
        if (q.getQueryParameter("error") != null) throw CloudError(q.getQueryParameter("error_description") ?: "Přihlášení se nepovedlo")
    }

    /** Přihlášení v prohlížeči (PKCE). */
    fun connectOne(old: Account? = null, open: (String) -> Unit, cancelled: () -> Boolean): Account {
        val verifier = random(48)
        val state = random(16)
        val hash = Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        var back = ""
        val q = listen(0, "OneDrive", cancelled) {
            back = it
            open(Uri.parse("$AUTHORITY/authorize").buildUpon().appendQueryParameter("client_id", CLIENT_ID).appendQueryParameter("response_type", "code")
                .appendQueryParameter("redirect_uri", back).appendQueryParameter("response_mode", "query").appendQueryParameter("scope", SCOPES_W)
                .appendQueryParameter("state", state).appendQueryParameter("code_challenge", hash).appendQueryParameter("code_challenge_method", "S256")
                .appendQueryParameter("prompt", "select_account").build().toString())
        }
        check(q, state)
        val id = old?.id ?: newId()
        keep(id, token(mapOf("client_id" to CLIENT_ID, "grant_type" to "authorization_code", "code" to q.getQueryParameter("code").orEmpty(), "redirect_uri" to back,
            "code_verifier" to verifier, "scope" to SCOPES_W)))
        if (old != null) return (get(id) ?: old).copy(write = true).also { save(it) }
        val tmp = Account(id, "onedrive", "OneDrive", "", "", write = true)
        val who = runCatching { graph(tmp, "$GRAPH/me/drive?\$select=owner").getJSONObject("owner").getJSONObject("user").optString("displayName") }
            .getOrDefault("")
        return tmp.copy(user = who).also { save(it) }
    }

    private fun token(form: Map<String, String>): JSONObject {
        val b = FormBody.Builder()
        form.forEach { (k, v) -> b.add(k, v) }
        http.newCall(Request.Builder().url("$AUTHORITY/token").post(b.build()).build()).execute().use { x ->
            val o = runCatching { JSONObject(x.body!!.string()) }.getOrDefault(JSONObject())
            if (x.isSuccessful) return o
            throw CloudError(if (o.optString("error") in setOf("invalid_grant", "interaction_required")) AUTH_FAIL
                else o.optString("error_description").lineSequence().first().ifEmpty { "Microsoft odpověděl chybou ${x.code}" })
        }
    }

    private fun keep(id: String, t: JSONObject) {
        t.optString("refresh_token").takeIf { it.isNotEmpty() }?.let { prefs.secret(id, it) }
        access[id] = t.getString("access_token") to System.currentTimeMillis() + (t.optLong("expires_in", 3600) - 120) * 1000
    }

    @Synchronized
    private fun bearer(id: String): String {
        access[id]?.let { if (System.currentTimeMillis() < it.second) return it.first }
        val r = prefs.secret(id).ifEmpty { throw CloudError(AUTH_FAIL) }
        keep(id, token(mapOf("client_id" to CLIENT_ID, "grant_type" to "refresh_token", "refresh_token" to r, "scope" to scopes(id))))
        return access.getValue(id).first
    }

    private fun graph(a: Account, url: String): JSONObject {
        for (n in 0..3) {
            val x = http.newCall(Request.Builder().url(url).header("Authorization", "Bearer " + bearer(a.id)).build()).execute()
            x.use {
                if (it.isSuccessful) return JSONObject(it.body!!.string())
                when {
                    it.code == 401 && n == 0 -> access.remove(a.id)
                    (it.code == 429 || it.code == 503) && n < 3 -> Thread.sleep(minOf(20L, it.header("Retry-After")?.toLongOrNull() ?: 2L) * 1000)
                    else -> throw CloudError(if (it.code == 401) AUTH_FAIL else "OneDrive odpověděl chybou ${it.code}")
                }
            }
        }
        throw CloudError("OneDrive je přetížený")
    }

    private fun item(path: String) = path.trim('/').let { if (it.isEmpty()) "$GRAPH/me/drive/root" else "$GRAPH/me/drive/root:/" + encode(it) + ":" }

    private fun listOne(a: Account, path: String): List<Entry> {
        val base = "/" + path.trim('/')
        val out = ArrayList<Entry>()
        val df = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        var url = item(path) + "/children?\$top=200&\$select=name,size,folder,file,lastModifiedDateTime"
        while (url.isNotEmpty()) {
            val o = graph(a, url)
            val v = o.getJSONArray("value")
            for (i in 0 until v.length()) v.getJSONObject(i).let { e ->
                out += Entry(e.getString("name"), base.trimEnd('/') + "/" + e.getString("name"), e.has("folder"), e.optLong("size"),
                    runCatching { df.parse(e.optString("lastModifiedDateTime"))!!.time }.getOrDefault(0))
            }
            url = o.optString("@odata.nextLink")
        }
        return DavXml.sort(out)
    }

    /** Přímá adresa souboru: platí asi hodinu a neobsahuje přihlášení k účtu. */
    private fun link(a: Account, path: String, id: String, fresh: Boolean): String {
        links[id]?.let { if (!fresh && System.currentTimeMillis() < it.second) return it.first }
        val u = if (a.type == "pcloud") pcloud(a, "getfilelink", "path" to path).let { o ->
            (if (pcloudTest.isEmpty()) "https://" else "http://") + o.getJSONArray("hosts").getString(0) + o.getString("path")
        } else graph(a, item(path)).optString("@microsoft.graph.downloadUrl").ifEmpty { throw CloudError("Soubor nejde stáhnout") }
        links[id] = u to System.currentTimeMillis() + 2_400_000
        return u
    }

    // --- pCloud ---
    // Registrace Marka Chromého v pCloud My Apps, stejná jako v OneDrive a pCloud klientovi. Tajný klíč se nepoužívá.
    private const val PCLOUD_ID = "FP1Y84oXQ18"
    private const val PCLOUD_PORT = 53682          // návratová adresa http://localhost:53682/ je u registrace napevno
    /** Jen ladicí sestavení: adresa zkušebního serveru. */
    var pcloudTest = ""

    /** Přihlášení na stránce pCloudu; funguje i s dvoufázovým ověřením a heslo aplikace nevidí. */
    fun connectPcloud(open: (String) -> Unit, cancelled: () -> Boolean): Account {
        val state = random(16)
        val q = listen(PCLOUD_PORT, "pCloud", cancelled) { back ->
            if (pcloudTest.isNotEmpty()) android.util.Log.i("AudioForge", "zkouška pCloud state=$state")
            open(Uri.parse("https://my.pcloud.com/oauth2/authorize").buildUpon().appendQueryParameter("client_id", PCLOUD_ID)
                .appendQueryParameter("response_type", "token").appendQueryParameter("redirect_uri", "$back/").appendQueryParameter("state", state).build().toString())
        }
        check(q, state)
        val token = q.getQueryParameter("access_token") ?: throw CloudError("pCloud nevrátil přihlášení")
        // účet je buď v Evropě, nebo v USA; token se nesmí poslat nikam jinam
        val host = q.getQueryParameter("hostname")?.takeIf { it == "api.pcloud.com" || it == "eapi.pcloud.com" }
            ?: if (q.getQueryParameter("locationid") == "2") "eapi.pcloud.com" else "api.pcloud.com"
        val a = Account(newId(), "pcloud", "pCloud", pcloudTest.ifEmpty { "https://$host" }, "")
        pw[a.id] = token
        val who = try { pcloud(a, "userinfo").optString("email") } catch (e: Exception) { pw.remove(a.id); throw e }
        prefs.secret(a.id, token)
        return a.copy(user = who).also { save(it) }
    }

    private fun pcloud(a: Account, method: String, vararg q: Pair<String, String>): JSONObject {
        for (n in 0..3) {
            val b = FormBody.Builder().add("access_token", password(a.id).ifEmpty { throw CloudError(AUTH_FAIL) })
            q.forEach { (k, v) -> b.add(k, v) }
            val o = call(Request.Builder().url("${a.url}/$method").post(b.build()).build()).use { JSONObject(it.body!!.string()) }
            when (val r = o.optInt("result", -1)) {
                0 -> return o
                1000, 2000, 2094, 2095 -> throw CloudError(AUTH_FAIL)
                2003 -> throw CloudError("K tomu pCloud nedal aplikaci přístup")
                2005, 2009 -> throw CloudError("Soubor nebo složka už v pCloudu není")
                4000, 5000, 5001 -> if (n < 3) Thread.sleep(2000L shl n)
                else -> throw CloudError("pCloud odpověděl chybou $r")
            }
        }
        throw CloudError("pCloud je přetížený")
    }

    private fun listPcloud(a: Account, path: String): List<Entry> {
        val base = "/" + path.trim('/')
        val v = pcloud(a, "listfolder", "path" to base, "timeformat" to "timestamp").getJSONObject("metadata").optJSONArray("contents") ?: return emptyList()
        return DavXml.sort((0 until v.length()).map { v.getJSONObject(it) }.map { e ->
            Entry(e.getString("name"), base.trimEnd('/') + "/" + e.getString("name"), e.optBoolean("isfolder"), e.optLong("size"), e.optLong("modified") * 1000)
        })
    }

    /** Zapomene přímou adresu: vypršela, nebo ji pCloud vydal pro jinou IP adresu (přechod z Wi-Fi na data). Vrací, jestli nějaká byla. */
    fun forget(id: String) = links.remove(id) != null

    // --- historie poslechu: jediné, co aplikace do cloudu zapisuje, v nastavení to jde vypnout ---
    private const val APPROOT = "$GRAPH/me/drive/special/approot"
    private val JSON = "application/json".toMediaType()

    fun historyList(a: Account): List<Entry> = when (a.type) {
        // OneDrive: vlastní složka aplikace, ke zbytku má AudioForge dál jen čtení
        "onedrive" -> graph(a, "$APPROOT/children?\$top=200&\$select=name,size,folder").getJSONArray("value").let { v ->
            (0 until v.length()).map { v.getJSONObject(it) }.map { Entry(it.getString("name"), "/" + it.getString("name"), it.has("folder"), it.optLong("size")) }
        }
        else -> {
            val parts = History.DIR.split('/')
            for (i in parts.indices) {
                val p = "/" + parts.take(i + 1).joinToString("/")
                if (a.type == "pcloud") pcloud(a, "createfolderifnotexists", "path" to p)
                else http.newCall(Request.Builder().url(a.url + encode(p) + "/").header("Authorization", auth(a)).method("MKCOL", null).build())
                    .execute().use { if (it.code == 401 || it.code == 403) throw CloudError(AUTH_FAIL) }      // 405 = složka už je
            }
            list(a, "/${History.DIR}").let { if (moveOld(a, it)) list(a, "/${History.DIR}") else it }
        }
    }

    private val OURS = Regex("(historie|mixy|playlisty|fronta|srdce|nastaveni|hrano)-[A-Za-z0-9]+(-\\d{4})?\\.json")

    /**
     * Do verze 1.6.0 byly soubory ve složce AudioForge přímo v kořenu cloudu. Přesune je a prázdnou složku smaže; cizích souborů se nedotkne.
     * Kontroluje se pokaždé, starší verze na jiném zařízení tam totiž píše dál.
     */
    private fun moveOld(a: Account, there: List<Entry>): Boolean {
        val dir = "/" + History.OLD_DIR
        val old = runCatching { list(a, dir) }.getOrNull() ?: return false        // stará složka není
        val have = there.associate { it.name to it.mtime }
        var moved = false
        runCatching {               // co se nepovede, zbude na příště; synchronizaci to nezdrží
            var left = false
            for (e in old) {
                if (e.dir || !OURS.matches(e.name) || e.size > 20_000_000) { left = true; continue }
                if (have[e.name].let { it == null || e.mtime > it }) { historyPut(a, e.name, fetch(a, "$dir/${e.name}")); moved = true }
                if (a.type == "pcloud") pcloud(a, "deletefile", "path" to "$dir/${e.name}")
                else call(Request.Builder().url(a.url + encode("$dir/${e.name}")).header("Authorization", auth(a)).delete().build()).close()
            }
            if (!left && list(a, dir).isEmpty()) {
                if (a.type == "pcloud") pcloud(a, "deletefolder", "path" to dir)
                else call(Request.Builder().url(a.url + encode(dir) + "/").header("Authorization", auth(a)).delete().build()).close()
            }
        }
        return moved
    }

    private fun fetch(a: Account, path: String): ByteArray { val id = trackId(a.id, path); forget(id); return open(id).use { it.body!!.bytes() } }


    private fun auth(a: Account) = Credentials.basic(a.user, password(a.id), Charsets.UTF_8)

    fun historyPut(a: Account, name: String, b: ByteArray) {
        when (a.type) {
            "onedrive" -> call(Request.Builder().url("$APPROOT:/$name:/content").header("Authorization", "Bearer " + bearer(a.id)).put(b.toRequestBody(JSON)).build()).close()
            "pcloud" -> {
                val form = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("access_token", password(a.id)).addFormDataPart("path", "/${History.DIR}")
                    .addFormDataPart("nopartial", "1").addFormDataPart("file", name, b.toRequestBody(JSON)).build()
                val o = call(Request.Builder().url("${a.url}/uploadfile").post(form).build()).use { JSONObject(it.body!!.string()) }
                if (o.optInt("result", -1) != 0) throw CloudError(if (o.optInt("result") == 2003) "pCloud nedovolil zápis" else "pCloud odpověděl chybou ${o.optInt("result")}")
            }
            else -> call(Request.Builder().url(a.url + encode("/${History.DIR}/$name")).header("Authorization", auth(a)).put(b.toRequestBody(JSON)).build()).close()
        }
    }

    fun historyGet(a: Account, name: String): ByteArray = when (a.type) {
        "onedrive" -> {
            val u = graph(a, "$APPROOT:/$name").optString("@microsoft.graph.downloadUrl").ifEmpty { throw CloudError("Soubor nejde stáhnout") }
            call(Request.Builder().url(u).build()).use { it.body!!.bytes() }
        }
        else -> fetch(a, "/${History.DIR}/$name")
    }
}

/** Vzdálený soubor po blocích, pro čtení značek a obalů. */
class CloudBytes(private val id: String, override val size: Long) : Bytes {
    private val blocks = HashMap<Long, ByteArray>()

    override fun read(pos: Long, len: Int): ByteArray {
        val n = minOf(len.toLong(), size - pos).toInt()
        if (n <= 0) return ByteArray(0)
        if (n > 3 * BLOCK) return fetch(pos, n)
        val out = ByteArray(n)
        var done = 0
        while (done < n) {
            val i = (pos + done) / BLOCK
            val o = ((pos + done) % BLOCK).toInt()
            val b = blocks.getOrPut(i) { fetch(i * BLOCK, minOf(BLOCK.toLong(), size - i * BLOCK).toInt()) }
            val k = minOf(n - done, b.size - o)
            if (k <= 0) return out.copyOf(done)
            b.copyInto(out, done, o, o + k)
            done += k
        }
        return out
    }

    private fun fetch(pos: Long, n: Int): ByteArray = Clouds.open(id, pos, pos + n - 1).use { r ->
        if (r.code != 206 && pos > 2_000_000) throw CloudError("Server neumí číst soubor po částech")
        val s = r.body!!.source()
        if (r.code != 206) s.skip(pos)
        s.request(n.toLong())
        s.buffer.readByteArray(minOf(n.toLong(), s.buffer.size))
    }

    private companion object { const val BLOCK = 48 * 1024 }
}
