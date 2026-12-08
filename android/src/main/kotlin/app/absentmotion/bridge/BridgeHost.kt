package app.absentmotion.bridge

import app.absentmotion.MainActivity
import app.absentmotion.editor.EditorState
import java.lang.ref.WeakReference

/**
 * Punto de acceso del puente al editor vivo. El editor (EditorState) pertenece a MainActivity; si la actividad
 * no existe, el puente responde que el editor no está abierto en vez de arrancar nada por su cuenta.
 * Solo se toca desde el hilo principal.
 */
object BridgeHost {
    private var ref: WeakReference<MainActivity>? = null

    fun attach(activity: MainActivity) { ref = WeakReference(activity) }

    fun detach(activity: MainActivity) { if (ref?.get() === activity) ref = null }

    fun activity(): MainActivity? = ref?.get()

    fun editor(): EditorState? = ref?.get()?.editor
}
