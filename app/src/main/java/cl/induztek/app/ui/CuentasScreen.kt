 package cl.induztek.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import cl.induztek.app.data.ClienteEntity
import cl.induztek.app.sync.AltaCliente
import cl.induztek.app.viewmodel.CuentasViewModel
import cl.induztek.app.model.Rol
import cl.induztek.app.model.UsuarioDemo
import cl.induztek.app.model.ValidacionesFormulario
import cl.induztek.app.ui.components.AvisoInduztek
import cl.induztek.app.ui.components.CampoInduztek
import cl.induztek.app.ui.components.Simbolo
import kotlinx.coroutines.launch

@Composable
fun CrearCuentaScreen(vm: CuentasViewModel, empresas: List<ClienteEntity>) {
    var nombre by rememberSaveable { mutableStateOf("") }
    var correo by rememberSaveable { mutableStateOf("") }
    var rut by rememberSaveable { mutableStateOf("") }
    var clave by remember { mutableStateOf("") }
    var empresa by rememberSaveable { mutableStateOf("") }
    var rol by rememberSaveable { mutableStateOf(Rol.CLIENTE) }
    var aviso by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Crea una cuenta activa y asigna su rol.")
        CampoInduztek(nombre, { nombre = it }, "Nombre", vm.errores["nombre"], Simbolo.PERFIL, enabled = !vm.ocupado)
        CampoInduztek(correo, { correo = it }, "Correo", vm.errores["correo"], Simbolo.CORREO,
            KeyboardType.Email, enabled = !vm.ocupado)
        CampoInduztek(rut, { rut = it }, "RUT", vm.errores["rut"], Simbolo.PERFIL, enabled = !vm.ocupado)
        CampoInduztek(clave, { clave = it }, "Contraseña", vm.errores["clave"], Simbolo.CANDADO,
            KeyboardType.Password, transformacion = PasswordVisualTransformation(), enabled = !vm.ocupado,
            ayuda = ValidacionesFormulario.REQUISITOS_CLAVE)
        SelectorRol(rol, !vm.ocupado) { rol = it }
        if (rol == Rol.CLIENTE) {
            SelectorEmpresa(empresas, empresa, !vm.ocupado) { empresa = it }
            if (empresas.isEmpty()) Text("Descarga los catálogos para elegir una empresa.")
            vm.errores["empresa"]?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
        if (vm.ocupado) LinearProgressIndicator(Modifier.fillMaxWidth())
        AvisoInduztek(vm.error, error = true)
        AvisoInduztek(aviso)
        Button(enabled = !vm.ocupado && (rol != Rol.CLIENTE || empresas.isNotEmpty()),
            modifier = Modifier.fillMaxWidth(), onClick = {
                aviso = null
                scope.launch {
                    if (vm.crear(AltaCliente(nombre, correo, rut, clave, empresa, rol))) {
                        nombre = ""
                        correo = ""
                        rut = ""
                        clave = ""
                        empresa = ""
                        aviso = if (rol == Rol.CLIENTE) "Cuenta cliente creada." else "Cuenta creada."
                    }
                }
            }) { Text(if (rol == Rol.CLIENTE) "Crear cuenta cliente" else "Guardar cuenta") }
    }
}

private fun UsuarioDemo.solicitudPendiente() =
    !activo && rol == Rol.CLIENTE && clienteId == null && !denegada

@Composable
fun RevisarSolicitudesScreen(vm: CuentasViewModel, empresas: List<ClienteEntity>, administradorId: String) {
    var cuentaEditada by remember { mutableStateOf<UsuarioDemo?>(null) }
    var solicitudDenegada by remember { mutableStateOf<UsuarioDemo?>(null) }
    var resultado by remember { mutableStateOf<String?>(null) }
    var cargaInicialTerminada by remember(vm) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(vm) {
        vm.cargar()
        cargaInicialTerminada = true
    }

    val ordenadas = vm.cuentas.sortedBy {
        when {
            it.solicitudPendiente() -> 0
            it.denegada -> 2
            else -> 1
        }
    }
    LazyColumn(Modifier.fillMaxSize().testTag("lista-cuentas"), contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text("Revisa las solicitudes nuevas y gestiona el acceso de las cuentas.")
            TextButton(enabled = cargaInicialTerminada && !vm.ocupado, onClick = {
                resultado = null
                scope.launch { vm.cargar() }
            }) { Text("Actualizar lista") }
            if (!cargaInicialTerminada || vm.ocupado) LinearProgressIndicator(Modifier.fillMaxWidth())
            AvisoInduztek(vm.error, error = true)
            AvisoInduztek(resultado)
            if (cargaInicialTerminada && !vm.ocupado && vm.error == null && ordenadas.none { it.solicitudPendiente() }) {
                Text("No hay solicitudes pendientes.", style = MaterialTheme.typography.bodyMedium)
            }
        }
        items(ordenadas, key = { it.id }) { cuenta ->
            val pendiente = cuenta.solicitudPendiente()
            val estado = when {
                cuenta.denegada -> "Solicitud denegada"
                cuenta.activo -> "Activa"
                pendiente -> "Pendiente de aprobación"
                else -> "Inactiva"
            }
            var vinculacion by remember { mutableStateOf("") }
            OutlinedCard(Modifier.fillMaxWidth().testTag("cuenta-cliente")) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${cuenta.nombre} · $estado", style = MaterialTheme.typography.titleMedium)
                    Text(cuenta.correo)
                    Text(cuenta.rol.titulo())
                    if (pendiente) {
                        Text("RUT: ${cuenta.rut}")
                        SelectorEmpresa(empresas, vinculacion, !vm.ocupado) { vinculacion = it }
                        TextButton(enabled = !vm.ocupado && vinculacion.isNotEmpty(), onClick = {
                            resultado = null
                            scope.launch {
                                if (vm.cambiarEstado(cuenta, vinculacion)) resultado = "Solicitud aprobada. La cuenta está activa."
                            }
                        }) { Text("Aprobar y activar") }
                        TextButton(enabled = !vm.ocupado, onClick = {
                            resultado = null
                            solicitudDenegada = cuenta
                        }) {
                            Text("Denegar solicitud", color = MaterialTheme.colorScheme.error)
                        }
                    } else if (cuenta.id != administradorId && !cuenta.denegada) {
                        cuenta.clienteId?.let { id -> Text(empresas.firstOrNull { it.id == id }?.nombre ?: id) }
                        TextButton(enabled = !vm.ocupado, onClick = { scope.launch { vm.cambiarEstado(cuenta) } }) {
                            Text(if (cuenta.activo) "Desactivar" else "Activar")
                        }
                    }
                    if (cuenta.id != administradorId && !pendiente && !cuenta.denegada) {
                        TextButton(enabled = !vm.ocupado, onClick = { cuentaEditada = cuenta }) { Text("Editar rol y acceso") }
                    }
                }
            }
        }
    }
    solicitudDenegada?.let { cuenta ->
        AlertDialog(onDismissRequest = { if (!vm.ocupado) solicitudDenegada = null },
            title = { Text("Denegar solicitud") },
            text = {
                Column {
                    Text("La cuenta de ${cuenta.nombre} quedará sin acceso.")
                    vm.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(enabled = !vm.ocupado, onClick = {
                    scope.launch {
                        if (vm.denegar(cuenta)) {
                            solicitudDenegada = null
                            resultado = "Solicitud denegada. La cuenta sigue sin acceso."
                        }
                    }
                }) { Text("Confirmar denegación") }
            },
            dismissButton = {
                TextButton(enabled = !vm.ocupado, onClick = { solicitudDenegada = null }) { Text("Cancelar") }
            }
        )
    }
    cuentaEditada?.let { cuenta ->
        var nuevoRol by remember(cuenta.id) { mutableStateOf(cuenta.rol) }
        var nuevaEmpresa by remember(cuenta.id) { mutableStateOf(cuenta.clienteId.orEmpty()) }
        var activa by remember(cuenta.id) { mutableStateOf(cuenta.activo) }
        AlertDialog(
            onDismissRequest = { if (!vm.ocupado) cuentaEditada = null },
            title = { Text(cuenta.nombre) },
            text = {
                Column {
                    SelectorRol(nuevoRol, !vm.ocupado) { nuevoRol = it }
                    if (nuevoRol == Rol.CLIENTE) SelectorEmpresa(empresas, nuevaEmpresa, !vm.ocupado) { nuevaEmpresa = it }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Switch(activa, { activa = it }, enabled = !vm.ocupado)
                        Text("Acceso activo", Modifier.padding(top = 14.dp))
                    }
                    vm.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(enabled = !vm.ocupado && (nuevoRol != Rol.CLIENTE || nuevaEmpresa.isNotBlank()), onClick = {
                    scope.launch { if (vm.modificar(cuenta, nuevoRol, nuevaEmpresa, activa)) cuentaEditada = null }
                }) { Text("Guardar cambios") }
            },
            dismissButton = {
                TextButton(enabled = !vm.ocupado, onClick = { cuentaEditada = null }) { Text("Cancelar") }
            }
        )
    }
}

@Composable
private fun SelectorRol(rol: Rol, habilitado: Boolean, elegir: (Rol) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(enabled = habilitado, onClick = { menu = true }) { Text("Rol · ${rol.titulo()}") }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            Rol.entries.forEach { opcion ->
                DropdownMenuItem(text = { Text(opcion.titulo()) }, onClick = { elegir(opcion); menu = false })
            }
        }
    }
}
@Composable
private fun SelectorEmpresa(empresas: List<ClienteEntity>, seleccion: String, habilitado: Boolean, elegir: (String) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { menu = true }, enabled = habilitado && empresas.isNotEmpty()) {
            Text(empresas.firstOrNull { it.id == seleccion }?.nombre ?: "Seleccionar empresa")
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            empresas.forEach { empresa ->
                DropdownMenuItem(text = { Text(empresa.nombre) }, onClick = { elegir(empresa.id); menu = false })
            }
        }
    }
}
