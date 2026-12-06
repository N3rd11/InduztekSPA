package cl.induztek.app.model

import java.time.LocalDate

/** Reglas de entrada compartidas por los ViewModels; no dependen de Compose. */
object ValidacionesFormulario {
    private val positivos = setOf("lectura1", "lectura10", "tension", "teorica", "medida", "tap", "resistencia", "ajuste", "corriente", "esperado", "tiempo", "maximo")
    private val longitudes = mapOf("nombre" to 120, "rut" to 12, "correo" to 120, "telefono" to 20, "tag" to 30, "ot" to 20)

    private val formatoCorreo = Regex("^[a-zA-Z0-9!#\$%&'*+/=?^_`{|}~-]+(?:\\.[a-zA-Z0-9!#\$%&'*+/=?^_`{|}~-]+)*@[a-zA-Z0-9](?:[a-zA-Z0-9-]*[a-zA-Z0-9])?(?:\\.[a-zA-Z0-9](?:[a-zA-Z0-9-]*[a-zA-Z0-9])?)+$")
    private val formatoTelefono = Regex("[+0-9() \\-]{7,20}")

    const val REQUISITOS_CLAVE = "Al menos 8 caracteres, una mayúscula, una minúscula, un número y un símbolo."

    fun correoValido(valor: String) = valor.trim().let {
        it.length <= 120 && ':' !in it && it.none(Char::isISOControl) && formatoCorreo.matches(it)
    }

    fun nombre(valor: String): String? = when {
        valor.isBlank() -> "Ingresa el nombre"
        valor.trim().length > 120 -> "Máximo 120 caracteres"
        valor.trim().any(Char::isISOControl) -> "El nombre contiene caracteres no permitidos"
        else -> null
    }

    fun claveNueva(clave: String): String? = when {
        clave.length < 8 -> "Usa al menos 8 caracteres"
        clave.toByteArray(Charsets.UTF_8).size > 72 -> "Máximo 72 bytes"
        clave.any(Char::isISOControl) -> "Evita saltos de línea y otros caracteres de control"
        clave.none { it in 'A'..'Z' } -> "Incluye una mayúscula"
        clave.none { it in 'a'..'z' } -> "Incluye una minúscula"
        clave.none { it in '0'..'9' } -> "Incluye un número"
        clave.none { it in '!'..'~' && !it.isLetterOrDigit() } -> "Incluye un símbolo, como ! o #"
        else -> null
    }

    fun campo(clave: String, valor: String): String? {
        if (valor.isBlank()) return null
        val n = valor.trim().replace(',', '.').toDoubleOrNull()
        return when {
            longitudes[clave]?.let { valor.length > it } == true -> "Máximo ${longitudes.getValue(clave)} caracteres"
            clave == "rut" && !ReglasProtocolos.rutValido(valor) -> "RUT inválido; revisa el dígito verificador"
            clave == "correo" && !correoValido(valor) -> "Ingresa un correo válido, por ejemplo nombre@empresa.cl"
            clave == "telefono" && (!formatoTelefono.matches(valor.trim()) || valor.count { it in '0'..'9' } !in 7..15) -> "Ingresa un teléfono con 7 a 15 dígitos"
            clave in setOf("fecha", "vence") && runCatching { LocalDate.parse(valor) }.isFailure -> "Usa una fecha válida con formato AAAA-MM-DD"
            clave == "anio" && (valor.toIntOrNull() == null || valor.toInt() !in 1900..LocalDate.now().year) -> "Año entre 1900 y ${LocalDate.now().year}"
            clave in positivos && (n == null || !n.isFinite() || n <= 0) -> "Ingresa un número mayor que cero"
            clave == "tap" && n != null && n % 1.0 != 0.0 -> "La posición del tap debe ser un entero"
            clave == "temperatura" && (n == null || !n.isFinite() || n !in -80.0..100.0) -> "Temperatura entre −80 y 100 °C"
            clave == "humedad" && (n == null || !n.isFinite() || n !in 0.0..100.0) -> "Humedad entre 0 y 100 %"
            else -> null
        }
    }

    fun validar(valores: Map<String, String>, requeridos: Set<String>): Map<String, String> = buildMap {
        requeridos.filter { valores[it].isNullOrBlank() }.forEach { put(it, "Campo obligatorio") }
        valores.forEach { (clave, valor) ->
            val medicionOmitida = clave in positivos && (valores["realizada"] == "false" || valores["opera"] == "false")
            if (!medicionOmitida) campo(clave, valor)?.let { put(clave, it) }
        }
        val fecha = runCatching { LocalDate.parse(valores["fecha"]) }.getOrNull()
        val vence = runCatching { LocalDate.parse(valores["vence"]) }.getOrNull()
        if (fecha != null && vence != null && vence < fecha) put("vence", "El vencimiento debe ser igual o posterior a la calibración")
    }

    fun login(correo: String, clave: String) = buildMap {
        if (correo.isBlank()) put("correo", "Ingresa tu correo")
        else if (!correoValido(correo)) put("correo", "Ingresa un correo válido")
        if (clave.isBlank()) put("clave", "Ingresa tu contraseña")
        else if (clave.length > 72 || clave.toByteArray(Charsets.UTF_8).size > 72) put("clave", "La contraseña excede el largo permitido")
    }

    fun cuenta(nombre: String, correo: String, rut: String, clave: String): Map<String, String> {
        val datos = mapOf("nombre" to nombre.trim(), "correo" to correo.trim(), "rut" to rut.trim())
        return validar(datos, datos.keys).toMutableMap().apply {
            nombre(nombre)?.let { put("nombre", it) }
            claveNueva(clave)?.let { put("clave", it) }
        }
    }
}
