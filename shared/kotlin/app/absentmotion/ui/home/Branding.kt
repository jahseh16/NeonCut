package app.absentmotion.ui.home

/**
 * Identidad de NeonCut (fork de AbsentMotion, Apache-2.0). Un solo lugar para el nombre visible, el contacto de soporte
 * y los interruptores de lo que dependía del autor original (actualizador y Comunidad).
 */
internal object Branding {
    const val APP_NAME = "NeonCut"
    const val DEVELOPER = "Jahseh"
    const val INSTAGRAM = "jahseh_hc"
    const val INSTAGRAM_URL = "https://instagram.com/jahseh_hc"
    const val SUPPORT_EMAIL = "contacto@devmatrixs.lat"
    const val WHATSAPP = "+51935040872"
    const val WHATSAPP_URL = "https://wa.me/51935040872"

    /** Crédito obligatorio de la licencia Apache-2.0 del proyecto original (ver NOTICE). */
    const val CREDIT = "Based on AbsentMotion by the AbsentMotion authors"
    const val UPSTREAM = "https://github.com/Comett1225/AbsentMotion"

    /**
     * El actualizador original descarga e instala APKs firmados por el autor de AbsentMotion; la Comunidad lee su
     * repositorio. Apagados en NeonCut. Son `val` con getter (no `const`) para no generar avisos de condición constante.
     */
    val updatesEnabled: Boolean get() = false
    val communityEnabled: Boolean get() = false

    fun mailto(subject: String): String =
        "mailto:$SUPPORT_EMAIL?subject=" + java.net.URLEncoder.encode("$APP_NAME: $subject", "UTF-8").replace("+", "%20")
}
