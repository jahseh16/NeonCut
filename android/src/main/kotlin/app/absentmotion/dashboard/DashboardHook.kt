package app.absentmotion.dashboard

import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Hook ligero para el futuro dashboard web.
 *
 * - Apagado por defecto. Se activa al compilar con
 *   `-Pdashboard.enabled=true -Pdashboard.url=https://tu-servidor/api` (ver BuildConfig.DASHBOARD_*).
 * - Anónimo: un UUID aleatorio por instalación (no es el Android ID, ni la cuenta, ni el ID de anuncios)
 *   y la hora redondeada a la franja horaria UTC. No se envían rutas de archivos, prompts ni contenido del usuario.
 * - Nunca rompe la app: todo corre en un hilo de fondo y cualquier fallo de red se ignora en silencio.
 *
 * Endpoints (JSON por POST):
 * - `<url>/events` → { appId, versionName, installId, platform, sdk, hour, event, props }
 * - `<url>/errors` → { appId, versionName, installId, platform, sdk, hour, fatal, where, type, message, stack }
 */
object DashboardHook {
    private const val PREFS = "dashboard_hook"
    private const val KEY_ID = "install_id"
    private const val PLACEHOLDER = "tu-dashboard.com"
    private const val TIMEOUT_MS = 5_000
    private const val MAX_STACK = 4_000
    private const val MAX_MESSAGE = 300

    @Volatile private var ready = false
    private var baseUrl = ""
    private var appId = ""
    private var versionName = ""
    private var installId = ""
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "dashboard-hook").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }

    /** true solo si está activado y la URL es válida (https y no la de ejemplo). */
    val enabled: Boolean get() = ready

    fun init(context: Context, appId: String, versionName: String, baseUrl: String, enabled: Boolean) {
        if (ready) return
        val url = baseUrl.trim().trimEnd('/')
        if (!enabled || !url.startsWith("https://") || PLACEHOLDER in url) return
        runCatching {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            installId = prefs.getString(KEY_ID, null)
                ?: UUID.randomUUID().toString().also { prefs.edit().putString(KEY_ID, it).apply() }
            this.baseUrl = url
            this.appId = appId
            this.versionName = versionName
            ready = true
            installCrashHook()
        }
    }

    /** Evento de uso anónimo, p. ej. `event("app_open")`. Los valores de [props] deben ser cortos y sin datos personales. */
    fun event(name: String, props: Map<String, String> = emptyMap()) {
        if (!ready) return
        val body = common().put("event", name.take(64)).put("props", JSONObject(props.mapValues { it.value.take(120) }))
        post("events", body)
    }

    /** Reporte de error no fatal (excepción capturada). */
    fun error(error: Throwable, where: String? = null) {
        if (!ready) return
        post("errors", errorBody(error, where, fatal = false))
    }

    private fun installCrashHook() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            // Se espera como máximo 2 s para no retrasar el cierre de la app.
            runCatching { worker.submit(Runnable { send("errors", errorBody(e, "thread:${thread.name}", fatal = true)) }).get(2, TimeUnit.SECONDS) }
            previous?.uncaughtException(thread, e)
        }
    }

    private fun common(): JSONObject = JSONObject()
        .put("appId", appId)
        .put("versionName", versionName)
        .put("installId", installId)
        .put("platform", "android")
        .put("sdk", Build.VERSION.SDK_INT)
        .put("hour", hourBucket())

    private fun errorBody(e: Throwable, where: String?, fatal: Boolean): JSONObject = common()
        .put("fatal", fatal)
        .put("where", where?.take(80) ?: "")
        .put("type", e.javaClass.name)
        .put("message", scrub(e.message.orEmpty()).take(MAX_MESSAGE))
        .put("stack", scrub(runCatching { e.stackTraceToString() }.getOrDefault(e.toString())).take(MAX_STACK))

    /** Quita rutas del almacenamiento del usuario de los mensajes de error. */
    private fun scrub(text: String): String =
        text.replace(Regex("""(/storage/[^\s:'"]+|/sdcard/[^\s:'"]+|/data/user/\d+/[^\s:'"]+|content://[^\s'"]+)"""), "<path>")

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
                conn.responseCode
            } finally {
                conn.disconnect()
            }
        }
    }
}
