package app.absentmotion.bridge

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import app.absentmotion.tools.custom.KeyChange
import app.absentmotion.tools.custom.jsonOf
import app.absentmotion.ui.editor.toolProject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import java.io.File

/**
 * Puente de control del editor para otras apps emparejadas (Gelix). Transporte: ContentResolver.call().
 * Cada llamada exige (1) que el paquete que llama esté emparejado (Binder lo garantiza) y (2) su token.
 * Opera sobre el proyecto que el usuario tiene abierto, con la misma interfaz que las tools del editor
 * ([app.absentmotion.tools.custom.ToolProject]): ediciones en un solo paso de deshacer, sin acceso a archivos
 * privados ni a la red. Protocolo v1: ping, info, layers, add_media, set_keys, frame.
 */
class BridgeProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = context ?: return failure("sin contexto")
        if (!BridgeAuth.check(ctx, callingPackage, extras?.getString("token"))) throw SecurityException("Llamada no emparejada")
        return try {
            runBlocking { withTimeout(TIMEOUT_MS) { dispatch(ctx, method, extras ?: Bundle()) } }
        } catch (e: BridgeError) {
            failure(e.message.orEmpty())
        } catch (e: SecurityException) {
            throw e
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            failure("El editor tardó demasiado en responder")
        } catch (e: Exception) {
            failure("${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private class BridgeError(message: String) : Exception(message)

    private fun failure(message: String) = Bundle().apply { putBoolean("ok", false); putString("error", message) }

    private fun success(block: Bundle.() -> Unit = {}) = Bundle().apply { putBoolean("ok", true); block() }

    private suspend fun dispatch(ctx: Context, method: String, extras: Bundle): Bundle = withContext(Dispatchers.Main) {
        if (method == "ping") {
            val editor = BridgeHost.editor()
            return@withContext success { putInt("version", VERSION); putBoolean("editorOpen", editor != null); putString("project", editor?.project?.title) }
        }
        val state = BridgeHost.editor() ?: throw BridgeError("No hay un proyecto abierto en el editor. Envíale medios con editor_send_media o pide al usuario que abra un proyecto.")
        val project = state.toolProject(ctx)
        when (method) {
            "info" -> success { putString("json", jsonOf(project.info())) }
            "layers" -> success { putString("json", jsonOf(project.layers())) }
            "add_media" -> {
                val uris = extras.getStringArrayList("uris").orEmpty().map(Uri::parse)
                if (uris.isEmpty() || uris.size > MAX_MEDIA) throw BridgeError("Indica entre 1 y $MAX_MEDIA archivos")
                val at = if (extras.containsKey("at_ms")) extras.getLong("at_ms") else state.timeMs.toLong()
                val copies = withContext(Dispatchers.IO) { uris.map { copyIn(ctx, it) } }
                val before = state.scene.layers.size
                try {
                    project.commit(copies.map { it to at }, emptyList())
                } finally {
                    withContext(Dispatchers.IO) { copies.forEach { it.delete() } }
                }
                success { putInt("added", (state.scene.layers.size - before).coerceAtLeast(0)) }
            }
            "set_keys" -> {
                val changes = parseKeys(extras.getString("json").orEmpty())
                project.commit(emptyList(), changes)
                success { putInt("changes", changes.size) }
            }
            "frame" -> {
                val s = state.scene
                val ms = extras.getLong("ms", -1L).let { if (it < 0) state.timeMs else it.toInt() }.coerceIn(0, maxOf(s.totalTime - 1, 0))
                val side = extras.getInt("max_side", 1024).coerceIn(64, 2048)
                val w = s.node["exportWidth"]?.toIntOrNull()?.takeIf { it > 0 } ?: s.width
                val h = s.node["exportHeight"]?.toIntOrNull()?.takeIf { it > 0 } ?: s.height
                val fit = minOf(1f, side.toFloat() / maxOf(w, h, 1))
                val dir = framesDir(ctx).also { it.mkdirs() }
                val out = File(dir, "frame_${System.currentTimeMillis()}.png")
                if (!state.engine.stillPng(s, ms, maxOf(1, (w * fit).toInt()), maxOf(1, (h * fit).toInt()), out)) throw BridgeError("El motor no pudo renderizar el cuadro (¿el editor está en segundo plano?)")
                withContext(Dispatchers.IO) { dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(KEEP_FRAMES)?.forEach { it.delete() } }
                val token = extras.getString("token").orEmpty()
                success { putString("uri", "content://${ctx.packageName}.bridge/frames/${out.name}?t=$token"); putInt("ms", ms) }
            }
            else -> throw BridgeError("Método desconocido: $method")
        }
    }

    /** Copia el contenido concedido por el llamador a un archivo temporal del editor (solo imágenes png/jpg/webp y videos). */
    private fun copyIn(ctx: Context, uri: Uri): File {
        if (uri.scheme != "content") throw BridgeError("Solo se admiten URIs content://")
        val mime = ctx.contentResolver.getType(uri).orEmpty()
        val ext = when {
            mime == "image/png" -> "png"
            mime == "image/jpeg" -> "jpg"
            mime == "image/webp" -> "webp"
            mime.startsWith("video/") -> "mp4"
            else -> throw BridgeError("Tipo no admitido por el puente: ${mime.ifEmpty { "desconocido" }} (imágenes png/jpg/webp o video)")
        }
        val dir = File(ctx.cacheDir, "bridge/in").also { it.mkdirs() }
        val file = File(dir, "in_${System.nanoTime()}.$ext")
        var total = 0L
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            file.outputStream().use { out ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_MEDIA_BYTES) { file.delete(); throw BridgeError("Archivo demasiado grande (máx. 1 GB)") }
                    out.write(buf, 0, n)
                }
            }
        } ?: throw BridgeError("No pude leer el archivo enviado (¿faltó el permiso de lectura?)")
        return file
    }

    private fun parseKeys(json: String): List<KeyChange> {
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: throw BridgeError("JSON de keyframes no válido")
        var total = 0
        return (0 until arr.length()).map { i ->
            val c = arr.optJSONObject(i) ?: throw BridgeError("Cambio $i no válido")
            val property = c.optString("property")
            val width = when (property) { "location", "scale" -> 2; "rotation", "opacity" -> 1; else -> throw BridgeError("Propiedad no válida: $property") }
            val id = c.optString("layer").toLongOrNull() ?: throw BridgeError("Cambio $i: id de capa no válido")
            val keys = c.optJSONArray("keys") ?: throw BridgeError("Cambio $i: faltan keys")
            total += keys.length()
            if (total > MAX_KEYS) throw BridgeError("Demasiados keyframes (máx. $MAX_KEYS)")
            KeyChange(id, property, (0 until keys.length()).map { k ->
                val key = keys.optJSONObject(k) ?: throw BridgeError("Cambio $i, key $k no válida")
                val v = key.optJSONArray("v") ?: throw BridgeError("Cambio $i, key $k: falta v")
                if (v.length() < width) throw BridgeError("Cambio $i, key $k: '$property' necesita $width valor(es)")
                key.optInt("ms") to FloatArray(width) { v.optDouble(it).toFloat().takeIf(Float::isFinite) ?: 0f }
            })
        }
    }

    // Archivos: solo los cuadros renderizados, solo lectura, solo para un llamador emparejado con token
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val ctx = context ?: throw SecurityException()
        if (mode != "r" || !BridgeAuth.check(ctx, callingPackage, uri.getQueryParameter("t"))) throw SecurityException("Acceso denegado")
        val dir = framesDir(ctx).canonicalFile
        val file = File(dir, uri.lastPathSegment.orEmpty()).canonicalFile
        if (file.parentFile != dir || !file.isFile) throw java.io.FileNotFoundException()
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun framesDir(ctx: Context) = File(ctx.cacheDir, "bridge/frames")

    override fun getType(uri: Uri) = "image/png"
    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?) = 0

    private companion object {
        const val VERSION = 1
        const val TIMEOUT_MS = 90_000L
        const val MAX_MEDIA = 20
        const val MAX_MEDIA_BYTES = 1L shl 30
        const val MAX_KEYS = 4096
        const val KEEP_FRAMES = 5
    }
}
