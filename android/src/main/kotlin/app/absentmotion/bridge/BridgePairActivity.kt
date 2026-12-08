package app.absentmotion.bridge

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import java.util.Locale

/**
 * Emparejamiento: otra app (Gelix) la abre con startActivityForResult. Se muestra quién pide el control y, si el
 * usuario acepta, se devuelve un token. Sin startActivityForResult no hay `callingActivity` y se rechaza.
 */
class BridgePairActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val caller = callingActivity?.packageName
        if (caller == null || intent.action != ACTION) return cancel()
        val label = runCatching { packageManager.getApplicationLabel(appInfo(caller)).toString() }.getOrDefault(caller)
        val es = Locale.getDefault().language == "es"
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (es) "¿Permitir el control del editor?" else "Allow editor control?")
            .setMessage(
                if (es) "$label ($caller) podrá ver y modificar el proyecto abierto en este editor: añadir capas, animarlas y renderizar cuadros. Puedes revocarlo borrando los datos del editor."
                else "$label ($caller) will be able to view and modify the project open in this editor: add layers, animate them and render frames. You can revoke it by clearing the editor's data.",
            )
            .setPositiveButton(if (es) "Permitir" else "Allow") { _, _ ->
                setResult(RESULT_OK, Intent().putExtra("token", BridgeAuth.issue(this, caller)))
                finish()
            }
            .setNegativeButton(if (es) "Rechazar" else "Deny") { _, _ -> cancel() }
            .setOnCancelListener { cancel() }
            .create()
        dialog.show()
        // Contra tapjacking: no aceptar toques si otra ventana tapa el diálogo
        dialog.window?.decorView?.filterTouchesWhenObscured = true
    }

    private fun appInfo(pkg: String): android.content.pm.ApplicationInfo =
        if (android.os.Build.VERSION.SDK_INT >= 33) packageManager.getApplicationInfo(pkg, android.content.pm.PackageManager.ApplicationInfoFlags.of(0))
        else @Suppress("DEPRECATION") packageManager.getApplicationInfo(pkg, 0)

    private fun cancel() { setResult(RESULT_CANCELED); finish() }

    companion object { const val ACTION = "com.neoncut.editor.bridge.PAIR" }
}
