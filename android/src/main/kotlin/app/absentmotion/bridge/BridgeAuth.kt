package app.absentmotion.bridge

import android.content.Context
import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Emparejamientos del puente: paquete -> token. El token lo genera el editor cuando el usuario acepta el diálogo
 * de [BridgePairActivity]; cada llamada del puente debe venir de ese paquete (lo garantiza Binder) con ese token.
 * Se guarda el hash SHA-256, no el token.
 */
object BridgeAuth {
    private const val FILE = "bridge_pairs"

    private fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private fun hash(token: String) = Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(token.toByteArray()), Base64.NO_WRAP)

    fun issue(context: Context, pkg: String): String {
        val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val token = Base64.encodeToString(raw, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        prefs(context).edit().putString(pkg, hash(token)).apply()
        return token
    }

    fun check(context: Context, pkg: String?, token: String?): Boolean {
        if (pkg == null || token.isNullOrEmpty()) return false
        val stored = prefs(context).getString(pkg, null) ?: return false
        return MessageDigest.isEqual(stored.toByteArray(), hash(token).toByteArray())
    }

    fun revoke(context: Context, pkg: String) { prefs(context).edit().remove(pkg).apply() }

    fun paired(context: Context): Set<String> = prefs(context).all.keys
}
