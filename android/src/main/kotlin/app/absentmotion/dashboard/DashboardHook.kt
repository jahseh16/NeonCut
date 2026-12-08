package app.absentmotion.dashboard

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Aviso enviado desde el panel web. Se muestra como texto plano y NUNCA se pasa al prompt de la IA. */
data class DashboardNotice(
    val id: String,
    val title: String,
    val body: String,
    /** info | warning | update */
    val level: String,
    /** Solo https; la UI pide confirmación antes de abrirlo. */
    val url: String?
)

/** Consentimiento para las métricas anónimas: se pregunta una sola vez. */
enum class DashboardConsent { UNKNOWN, GRANTED, DENIED }

/**
 * Hook ligero para el dashboard web.
 *
 * - Apagado si la compilación no trae URL: `-Pdashboard.enabled=true -Pdashboard.url=https://tu-servidor/api`
 *   (ver BuildConfig.DASHBOARD_*). Sin URL válida (https y no la de ejemplo) no hace nada de red.
 * - Identidad: [appId] (el applicationId) + un UUID aleatorio por instalación. No es el Android ID, ni la cuenta,
 *   ni el ID de anuncios; `dashboard_hook.xml` está excluido de las copias de seguridad y se puede restablecer.
 * - Métricas (aperturas, funciones por nombre, errores y cierres inesperados) solo con [DashboardConsent.GRANTED],
 *   que se pide una vez. Hora redondeada a la franja UTC. Nunca prompts, respuestas, claves, rutas ni archivos.
 * - Avisos: `GET <url>/notices` con ETag, sin enviar el ID de instalación. Funciona aunque se rechacen las métricas.
 * - Nunca rompe la app: todo va en un hilo de fondo y cualquier fallo de red se ignora en silencio.
 *
 * Endpoints:
 * - `POST <url>/events` → { appId, versionName, installId, platform, sdk, hour, event, props }
 * - `POST <url>/errors` → { appId, versionName, installId, platform, sdk, hour, fatal, where, type, message, stack }
 * - `GET  <url>/notices?appId=…&version=…` → `[ {id, title, body, level, url?, minVersion?, maxVersion?, expiresAt?} ]`
 *   (o `{ "notices": [...] }`); `expiresAt` en milisegundos epoch.
 */
object DashboardHook {
    private const val PREFS = "dashboard_hook"
    private const val KEY_ID = "install_id"
    private const val KEY_CONSENT = "consent"
    private const val KEY_ETAG = "notices_etag"
    private const val KEY_NOTICES = "notices_json"
    private const val KEY_DISMISSED = "notices_dismissed"
    private const val PLACEHOLDER = "tu-dashboard.com"
    private const val TIMEOUT_MS = 5_000
    private const val MAX_STACK = 4_000
    private const val MAX_MESSAGE = 300
    private const val MAX_NOTICES = 20
    private const val MAX_NOTICE_BODY = 4_000
    private const val MAX_NOTICES_BYTES = 128 * 1024
    private const val NOTICES_MIN_INTERVAL_MS = 10 * 60 * 1000L

    @Volatile private var configured = false
    private var prefs: SharedPreferences? = null
    private var baseUrl = ""
    private var appId = ""
    private var versionName = ""
    @Volatile private var lastNoticesFetch = 0L
    private var crashHookInstalled = false
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "dashboard-hook").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }

    private val _consent = MutableStateFlow(DashboardConsent.UNKNOWN)
    val consent: StateFlow<DashboardConsent> = _consent.asStateFlow()

    private val _notices = MutableStateFlow<List<DashboardNotice>>(emptyList())
    /** Avisos vigentes y no descartados. */
    val notices: StateFlow<List<DashboardNotice>> = _notices.asStateFlow()

    /** La compilación trae un servidor válido (si no, no se envía ni se consulta nada). */
    val isConfigured: Boolean get() = configured

    /** Se envían métricas: servidor válido y el usuario aceptó. */
    val enabled: Boolean get() = configured && _consent.value == DashboardConsent.GRANTED

    fun init(context: Context, appId: String, versionName: String, baseUrl: String, enabled: Boolean) {
        if (prefs != null) return
        runCatching {
            val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            prefs = p
            this.appId = appId
            this.versionName = versionName
            _consent.value = runCatching { DashboardConsent.valueOf(p.getString(KEY_CONSENT, null) ?: "UNKNOWN") }
                .getOrDefault(DashboardConsent.UNKNOWN)
            val url = baseUrl.trim().trimEnd('/')
            if (!enabled || !url.startsWith("https://") || PLACEHOLDER in url) return
            this.baseUrl = url
            configured = true
            publishCachedNotices()
            installCrashHook()
            refreshNotices(force = true)
        }
    }

    // ------------------------------------------------------------------ consentimiento e identidad

    fun setConsent(granted: Boolean) {
        val value = if (granted) DashboardConsent.GRANTED else DashboardConsent.DENIED
        _consent.value = value
        prefs?.edit()?.putString(KEY_CONSENT, value.name)?.apply()
    }

    /** Primeros 8 caracteres del ID anónimo (para mostrarlo en Privacidad). */
    fun installIdPreview(): String = installId().take(8)

    /** Genera un ID anónimo nuevo: desde ahora los envíos no se pueden relacionar con los anteriores. */
    fun resetInstallId(): String {
        val id = UUID.randomUUID().toString()
        prefs?.edit()?.putString(KEY_ID, id)?.apply()
        return id.take(8)
    }

    private fun installId(): String {
        val p = prefs ?: return ""
        return p.getString(KEY_ID, null) ?: UUID.randomUUID().toString().also { p.edit().putString(KEY_ID, it).apply() }
    }

    /** Ejemplo literal de lo que se envía, para la pantalla "Ver qué se envía". */
    fun samplePayload(): String {
        val event = common().put("event", "app_open").put("props", JSONObject())
        val error = common().put("fatal", false).put("where", "chat").put("type", "java.io.IOException")
            .put("message", "timeout (las rutas se sustituyen por <path>)").put("stack", "…")
        return "POST /events\n" + event.toString(2) + "\n\nPOST /errors\n" + error.toString(2)
    }

    // ------------------------------------------------------------------ métricas

    /** Evento de uso anónimo, p. ej. `event("app_open")` o `event("feature", mapOf("name" to "editor_on"))`. */
    fun event(name: String, props: Map<String, String> = emptyMap()) {
        if (!enabled) return
        val body = common().put("event", name.take(64)).put("props", JSONObject(props.mapValues { it.value.take(120) }))
        post("events", body)
    }

    /** Reporte de error no fatal (excepción capturada). */
    fun error(error: Throwable, where: String? = null) {
        if (!enabled) return
        post("errors", errorBody(error, where, fatal = false))
    }

    private fun installCrashHook() {
        if (crashHookInstalled) return
        crashHookInstalled = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            if (enabled) {
                // Se espera como máximo 2 s para no retrasar el cierre de la app.
                runCatching { worker.submit(Runnable { send("errors", errorBody(e, "thread:${thread.name}", fatal = true)) }).get(2, TimeUnit.SECONDS) }
            }
            previous?.uncaughtException(thread, e)
        }
    }

    private fun common(): JSONObject = JSONObject()
        .put("appId", appId)
        .put("versionName", versionName)
        .put("installId", installId())
        .put("platform", "android")
        .put("sdk", Build.VERSION.SDK_INT)
        .put("hour", hourBucket())

    private fun errorBody(e: Throwable, where: String?, fatal: Boolean): JSONObject = common()
        .put("fatal", fatal)
        .put("where", where?.take(80) ?: "")
        .put("type", e.javaClass.name)
        .put("message", scrub(e.message.orEmpty()).take(MAX_MESSAGE))
        .put("stack", scrub(runCatching { e.stackTraceToString() }.getOrDefault(e.toString())).take(MAX_STACK))

    /** Quita rutas del almacenamiento del usuario, URIs y cosas con pinta de clave de los mensajes de error. */
    private fun scrub(text: String): String =
        text.replace(Regex("""(/storage/[^\s:'"]+|/sdcard/[^\s:'"]+|/data/user/\d+/[^\s:'"]+|/data/data/[^\s:'"]+|content://[^\s'"]+|file://[^\s'"]+)"""), "<path>")
            .replace(Regex("""\b(sk|gsk|ghp|gho|github_pat|AIza)[-_A-Za-z0-9]{12,}"""), "<key>")

    private fun hourBucket(): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:00'Z'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())

    private fun post(path: String, body: JSONObject) {
        runCatching { worker.execute { send(path, body) } }
    }

    private fun send(path: String, body: JSONObject) {
        runCatching {
            val conn = URI.create("$baseUrl/$path").toURL().openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.connectTimeout = TIMEOUT_MS
                conn.readTimeout = TIMEOUT_MS
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                if (conn.responseCode >= 400) return@runCatching // el servidor aún no existe o falló: se ignora
            } finally {
                conn.disconnect()
            }
        }
    }

    // ------------------------------------------------------------------ avisos

    /** Consulta `<url>/notices` (como mucho cada 10 min salvo [force]). No envía el ID de instalación. */
    fun refreshNotices(force: Boolean = false) {
        if (!configured) return
        val now = System.currentTimeMillis()
        if (!force && now - lastNoticesFetch < NOTICES_MIN_INTERVAL_MS) return
        lastNoticesFetch = now
        runCatching { worker.execute { fetchNotices() } }
    }

    fun dismissNotice(id: String) {
        val p = prefs ?: return
        val dismissed = p.getStringSet(KEY_DISMISSED, emptySet()).orEmpty().toMutableSet().apply { add(id) }
        // Solo se recuerdan los últimos 200 descartes
        p.edit().putStringSet(KEY_DISMISSED, dismissed.toList().takeLast(200).toSet()).apply()
        _notices.value = _notices.value.filter { it.id != id }
    }

    private fun fetchNotices() {
        runCatching {
            val q = "appId=" + URLEncoder.encode(appId, "UTF-8") + "&version=" + URLEncoder.encode(versionName, "UTF-8")
            val conn = URI.create("$baseUrl/notices?$q").toURL().openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "GET"
                conn.connectTimeout = TIMEOUT_MS
                conn.readTimeout = TIMEOUT_MS
                conn.setRequestProperty("Accept", "application/json")
                prefs?.getString(KEY_ETAG, null)?.let { conn.setRequestProperty("If-None-Match", it) }
                when (conn.responseCode) {
                    HttpURLConnection.HTTP_NOT_MODIFIED -> publishCachedNotices()
                    HttpURLConnection.HTTP_OK -> {
                        val bytes = conn.inputStream.use { input ->
                            val buf = java.io.ByteArrayOutputStream()
                            val chunk = ByteArray(8 * 1024)
                            while (buf.size() <= MAX_NOTICES_BYTES) {
                                val n = input.read(chunk)
                                if (n < 0) break
                                buf.write(chunk, 0, n)
                            }
                            buf.toByteArray()
                        }
                        if (bytes.size > MAX_NOTICES_BYTES) return@runCatching
                        val text = bytes.decodeToString()
                        parseNotices(text) // valida antes de guardar
                        prefs?.edit()
                            ?.putString(KEY_NOTICES, text)
                            ?.putString(KEY_ETAG, conn.getHeaderField("ETag"))
                            ?.apply()
                        publishCachedNotices()
                    }
                    else -> Unit
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun publishCachedNotices() {
        val p = prefs ?: return
        val dismissed = p.getStringSet(KEY_DISMISSED, emptySet()).orEmpty()
        _notices.value = runCatching { parseNotices(p.getString(KEY_NOTICES, null) ?: "[]") }.getOrDefault(emptyList())
            .filter { it.id !in dismissed }
    }

    private fun parseNotices(text: String): List<DashboardNotice> {
        val trimmed = text.trim()
        val array = if (trimmed.startsWith("{")) JSONObject(trimmed).optJSONArray("notices") ?: JSONArray() else JSONArray(trimmed)
        val now = System.currentTimeMillis()
        val out = ArrayList<DashboardNotice>()
        for (i in 0 until array.length()) {
            if (out.size >= MAX_NOTICES) break
            val o = array.optJSONObject(i) ?: continue
            val id = o.optString("id").take(64)
            val title = o.optString("title").take(120)
            if (id.isBlank() || title.isBlank()) continue
            val expires = o.optLong("expiresAt", 0L)
            if (expires in 1 until now) continue
            val minVersion = o.optString("minVersion")
            if (minVersion.isNotBlank() && compareVersions(versionName, minVersion) < 0) continue
            val maxVersion = o.optString("maxVersion")
            if (maxVersion.isNotBlank() && compareVersions(versionName, maxVersion) > 0) continue
            val url = o.optString("url").trim().takeIf { it.startsWith("https://") && it.length <= 500 }
            val level = o.optString("level", "info").lowercase().takeIf { it in setOf("info", "warning", "update") } ?: "info"
            out += DashboardNotice(id, title, o.optString("body").take(MAX_NOTICE_BODY), level, url)
        }
        return out
    }

    /** Compara "1.2.10" con "1.2.9" por números; lo que no es número cuenta como 0. */
    private fun compareVersions(a: String, b: String): Int {
        val pa = a.split('.', '-').map { it.toIntOrNull() ?: 0 }
        val pb = b.split('.', '-').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val c = (pa.getOrElse(i) { 0 }).compareTo(pb.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }
}
