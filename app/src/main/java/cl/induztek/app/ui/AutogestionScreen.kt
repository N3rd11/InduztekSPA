package cl.induztek.app.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import cl.induztek.app.model.UsuarioDemo
import cl.induztek.app.model.ValidacionesFormulario
import cl.induztek.app.sync.*
import cl.induztek.app.ui.components.AvisoInduztek
import cl.induztek.app.ui.components.CampoInduztek
import cl.induztek.app.ui.components.Simbolo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import retrofit2.HttpException

@Composable
fun RecuperarClaveScreen(onVolver: () -> Unit) {
    var correo by rememberSaveable { mutableStateOf("") }
    var destino by rememberSaveable { mutableStateOf<String?>(null) }
    var codigo by remember { mutableStateOf("") }
    var nueva by remember { mutableStateOf("") }
    var confirmar by remember { mutableStateOf("") }
    var errorCorreo by remember { mutableStateOf<String?>(null) }
    var errorCodigo by remember { mutableStateOf<String?>(null) }
    var errorNueva by remember { mutableStateOf<String?>(null) }
    var errorConfirmar by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var ocupado by remember { mutableStateOf(false) }
    var respaldoNuevo by remember { mutableStateOf<String?>(null) }
    val contexto = LocalContext.current
    val api = remember(contexto) { ServiciosRemotos.autogestion(ConfigSync(contexto).acceso) }
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Recuperar contraseña", style = MaterialTheme.typography.headlineSmall)
        val correoAsociado = destino
        val respaldo = respaldoNuevo
        when {
            respaldo != null -> {
                AvisoInduztek("Contraseña restablecida. Ya puedes ingresar con la nueva.")
                MostrarCodigoRespaldo(respaldo)
            }
            correoAsociado == null -> {
                Text("Ingresa el correo asociado a tu cuenta.")
                CampoInduztek(correo, { correo = it; errorCorreo = null }, "Correo electrónico",
                    errorCorreo, Simbolo.CORREO, KeyboardType.Email, enabled = !ocupado)
                Button(enabled = !ocupado, onClick = {
                    error = null
                    if (!ValidacionesFormulario.correoValido(correo)) {
                        errorCorreo = "Ingresa un correo válido"
                        return@Button
                    }
                    destino = correo.trim()
                }, modifier = Modifier.fillMaxWidth()) { Text("Continuar") }
            }
            else -> {
                Text("Ingresa el código de respaldo que guardaste para $correoAsociado.")
                CampoClave(codigo, { codigo = it; errorCodigo = null }, "Código de respaldo", errorCodigo, !ocupado)
                CampoClave(nueva, { nueva = it; errorNueva = null; errorConfirmar = null }, "Nueva contraseña", errorNueva, !ocupado)
                Text(ValidacionesFormulario.REQUISITOS_CLAVE, style = MaterialTheme.typography.bodySmall)
                CampoClave(confirmar, { confirmar = it; errorConfirmar = null }, "Repite la nueva contraseña", errorConfirmar, !ocupado)
                Button(enabled = !ocupado, onClick = {
                    error = null
                    errorCodigo = if (codigo.trim().matches(Regex("[A-Za-z0-9_-]{43}"))) null else "Pega el código completo"
                    errorNueva = ValidacionesFormulario.claveNueva(nueva)
                    errorConfirmar = confirmarClave(nueva, confirmar)
                    if (errorCodigo != null || errorNueva != null || errorConfirmar != null) return@Button
                    val cambio = RestablecimientoClave(correoAsociado, codigo.trim(), nueva)
                    ocupado = true
                    scope.launch {
                        try {
                            respaldoNuevo = api.restablecer(cambio).codigo
                            codigo = ""
                            nueva = ""
                            confirmar = ""
                        } catch (e: Exception) {
                            error = mensajeAutogestion(e, "Comprueba que el correo y el código correspondan a tu cuenta activa. Usa una contraseña distinta de la anterior.")
                        } finally {
                            ocupado = false
                        }
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("Restablecer contraseña") }
                TextButton(enabled = !ocupado, onClick = {
                    codigo = ""
                    nueva = ""
                    confirmar = ""
                    errorCodigo = null
                    errorNueva = null
                    errorConfirmar = null
                    error = null
                    destino = null
                }) { Text("Cambiar correo") }
            }
        }
        if (ocupado) LinearProgressIndicator(Modifier.fillMaxWidth())
        AvisoInduztek(error, error = true)
        TextButton(enabled = !ocupado, onClick = onVolver) { Text("Volver al inicio de sesión") }
    }
}

@Composable
internal fun DialogoPerfil(
    usuario: UsuarioDemo,
    cambiarClave: Boolean,
    onVolver: () -> Unit,
    onActualizado: (UsuarioDemo) -> Unit,
    onClaveCambiada: () -> Unit
) {
    var nombre by remember { mutableStateOf(usuario.nombre) }
    var actual by remember { mutableStateOf("") }
    var nueva by remember { mutableStateOf("") }
    var confirmar by remember { mutableStateOf("") }
    var errorCampo by remember { mutableStateOf<String?>(null) }
    var errorNueva by remember { mutableStateOf<String?>(null) }
    var errorConfirmar by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var ocupado by remember { mutableStateOf(false) }
    val contexto = LocalContext.current
    val api = remember(contexto, usuario.id) { ServiciosRemotos.autogestion(ConfigSync(contexto).acceso, usuario) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!ocupado) onVolver() },
        title = { Text(if (cambiarClave) "Cambiar contraseña" else "Editar perfil") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (cambiarClave) {
                    CampoClave(actual, { actual = it; errorCampo = null }, "Contraseña actual", errorCampo, !ocupado)
                    CampoClave(nueva, { nueva = it; errorNueva = null; errorConfirmar = null }, "Nueva contraseña", errorNueva, !ocupado)
                    Text(ValidacionesFormulario.REQUISITOS_CLAVE, style = MaterialTheme.typography.bodySmall)
                    CampoClave(confirmar, { confirmar = it; errorConfirmar = null }, "Repite la nueva contraseña", errorConfirmar, !ocupado)
                    Text("Después del cambio, vuelve a iniciar sesión.", style = MaterialTheme.typography.bodySmall)
                } else {
                    CampoInduztek(nombre, { nombre = it; errorCampo = null }, "Nombre completo",
                        errorCampo, Simbolo.PERFIL, enabled = !ocupado)
                }
                if (ocupado) LinearProgressIndicator(Modifier.fillMaxWidth())
                AvisoInduztek(error, error = true)
            }
        },
        confirmButton = {
            TextButton(enabled = !ocupado, onClick = {
                error = null
                if (cambiarClave) {
                    errorCampo = ValidacionesFormulario.login(usuario.correo, actual)["clave"]
                    errorNueva = ValidacionesFormulario.claveNueva(nueva)
                        ?: if (actual == nueva) "Elige una contraseña diferente" else null
                    errorConfirmar = confirmarClave(nueva, confirmar)
                } else {
                    errorCampo = ValidacionesFormulario.nombre(nombre)
                }
                if (errorCampo != null || errorNueva != null || errorConfirmar != null) return@TextButton
                ocupado = true
                scope.launch {
                    try {
                        if (cambiarClave) {
                            api.cambiar(CambioClave(actual, nueva))
                            onClaveCambiada()
                        } else {
                            val valor = nombre.trim()
                            api.editar(NombrePerfil(valor))
                            onActualizado(ServiciosRemotos.actualizarNombre(usuario, valor))
                            onVolver()
                        }
                    } catch (e: Exception) {
                        error = mensajeAutogestion(e, if (cambiarClave) "Comprueba la contraseña actual." else "Revisa el nombre.")
                    } finally {
                        ocupado = false
                    }
                }
            }) { Text("Guardar") }
        },
        dismissButton = { TextButton(enabled = !ocupado, onClick = onVolver) { Text("Cancelar") } }
    )
}

@Composable
internal fun DialogoCodigoRespaldo(usuario: UsuarioDemo, onCerrar: () -> Unit) {
    var actual by remember { mutableStateOf("") }
    var codigo by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var ocupado by remember { mutableStateOf(false) }
    val contexto = LocalContext.current
    val api = remember(contexto, usuario.id) { ServiciosRemotos.autogestion(ConfigSync(contexto).acceso, usuario) }
    val scope = rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = { if (!ocupado) onCerrar() },
        title = { Text("Código de respaldo") },
        text = {
            val respaldo = codigo
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (respaldo != null) {
                    MostrarCodigoRespaldo(respaldo)
                } else {
                    Text("Confirma tu contraseña para generar un código. Esto reemplaza el anterior.")
                    CampoClave(actual, { actual = it; error = null }, "Contraseña actual", error, !ocupado)
                    if (ocupado) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            if (codigo != null) {
                TextButton(onClick = onCerrar) { Text("Listo") }
            } else {
                TextButton(enabled = !ocupado, onClick = {
                    error = ValidacionesFormulario.login(usuario.correo, actual)["clave"]
                    if (error != null) return@TextButton
                    ocupado = true
                    scope.launch {
                        try {
                            codigo = api.generarRespaldo(ConfirmacionClave(actual)).codigo
                            actual = ""
                        } catch (e: Exception) {
                            error = mensajeAutogestion(e, "Comprueba la contraseña actual.")
                        } finally {
                            ocupado = false
                        }
                    }
                }) { Text("Generar código") }
            }
        },
        dismissButton = {
            if (codigo == null) TextButton(enabled = !ocupado, onClick = onCerrar) { Text("Cancelar") }
        }
    )
}

@Composable
internal fun MostrarCodigoRespaldo(codigo: String) {
    val contexto = LocalContext.current
    var copiado by remember(codigo) { mutableStateOf(false) }
    Text("Guarda este código de respaldo en un lugar seguro. Se muestra una sola vez y permite recuperar tu contraseña.")
    SelectionContainer {
        Text(codigo, modifier = Modifier.testTag("respaldo-emitido"),
            fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)
    }
    TextButton(onClick = {
        val clip = ClipData.newPlainText("Código de respaldo", codigo)
        if (Build.VERSION.SDK_INT >= 33) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        contexto.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        copiado = true
    }) { Text(if (copiado) "Código copiado" else "Copiar código") }
}

@Composable
private fun CampoClave(valor: String, cambiar: (String) -> Unit, etiqueta: String, error: String?, habilitado: Boolean) {
    CampoInduztek(valor, cambiar, etiqueta, error, Simbolo.CANDADO, KeyboardType.Password,
        enabled = habilitado, transformacion = PasswordVisualTransformation())
}

private fun confirmarClave(nueva: String, confirmar: String) =
    if (nueva != confirmar) "Las contraseñas no coinciden" else null

private fun mensajeAutogestion(error: Exception, validacion: String): String = when (error) {
    is CancellationException -> throw error
    is HttpException -> when (error.code()) {
        400, 422 -> validacion
        401, 403 -> "Tu sesión venció. Vuelve a iniciar sesión."
        else -> "Usuarios no pudo completar la operación. Intenta nuevamente."
    }
    else -> "No se pudo conectar con el servidor de Usuarios."
}
