package app.absentmotion.ui.home

/** Aviso del panel web, sin dependencias del módulo android. Solo texto; el enlace (https) pide confirmación. */
class DashboardLinkNotice(val id: String, val title: String, val body: String, val url: String?)

/**
 * Puente entre la UI compartida y `app.absentmotion.dashboard.DashboardHook` (módulo android). Lo rellena
 * MainActivity; si nadie lo rellena, todo queda apagado y la tarjeta de privacidad no se muestra.
 */
object DashboardLink {
    var configured: () -> Boolean = { false }

    /** true = aceptó, false = rechazó, null = aún no se le preguntó. */
    var consent: () -> Boolean? = { null }
    var setConsent: (Boolean) -> Unit = {}
    var installIdPreview: () -> String = { "" }
    var resetInstallId: () -> String = { "" }
    var notices: () -> List<DashboardLinkNotice> = { emptyList() }
    var dismissNotice: (String) -> Unit = {}
}
