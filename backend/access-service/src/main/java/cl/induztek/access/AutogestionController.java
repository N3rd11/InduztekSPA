package cl.induztek.access;

import cl.induztek.common.Json;
import cl.induztek.common.Usuarios;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailException;
import org.springframework.mail.MailSender;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
class AutogestionController {
    record Perfil(String nombre) {}
    record Cambio(String actual, String nueva) {}
    record Solicitud(String correo) {}
    record ConfirmacionClave(String actual) {}
    record Restablecimiento(String correo, String codigo, String nueva) {}
    private record Cuenta(String id, String hash) {}

    private static final long VIGENCIA = Duration.ofMinutes(15).toMillis();
    private static final long ESPERA = Duration.ofMinutes(1).toMillis();
    private static final String CODIGO_INVALIDO = "El código es inválido o venció";
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaccion;
    private final CodigosRespaldo respaldos;
    private final ObjectProvider<MailSender> correo;
    private final String remitente;
    private final BCryptPasswordEncoder bcrypt = new BCryptPasswordEncoder();

    AutogestionController(JdbcTemplate jdbc, Cuentas cuentas, TransactionTemplate transaccion, CodigosRespaldo respaldos,
                          ObjectProvider<MailSender> correo, @Value("${INDUZTEK_CORREO_REMITENTE:}") String remitente) {
        this.jdbc = jdbc;
        this.transaccion = transaccion;
        this.respaldos = respaldos;
        this.correo = correo;
        this.remitente = remitente;
        jdbc.execute("""
            CREATE TABLE IF NOT EXISTS recuperaciones_clave (
                usuario_id VARCHAR(80) PRIMARY KEY, huella VARCHAR(64) NOT NULL,
                emitido_ms BIGINT NOT NULL, vence_ms BIGINT NOT NULL,
                FOREIGN KEY (usuario_id) REFERENCES cuentas(id)
            )
            """);
    }

    @PatchMapping("/api/perfil")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void editar(Authentication autenticacion, @RequestBody Perfil perfil) {
        String nombre = Cuentas.validarNombre(perfil.nombre());
        String id = Usuarios.actual(autenticacion).id();
        jdbc.update("UPDATE cuentas SET nombre=? WHERE id=? AND activo=TRUE", nombre, id);
    }

    @PutMapping("/api/perfil/clave")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void cambiar(Authentication autenticacion, @RequestBody Cambio cambio) {
        Json.exigir(Cuentas.claveValida(cambio.nueva()), Cuentas.REGLAS_CLAVE);
        var usuario = Usuarios.actual(autenticacion);
        transaccion.executeWithoutResult(estado -> actualizarClave(confirmarClave(usuario.correo(), cambio.actual()), cambio.nueva()));
    }

    @PostMapping("/api/perfil/codigo-respaldo")
    ResponseEntity<CodigosRespaldo.Codigo> generarRespaldo(Authentication autenticacion, @RequestBody ConfirmacionClave confirmacion) {
        String correoActual = Usuarios.actual(autenticacion).correo();
        var codigo = transaccion.execute(estado -> respaldos.reemplazar(confirmarClave(correoActual, confirmacion.actual()).id()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(codigo);
    }

    @PostMapping("/api/clave/restablecer-con-respaldo")
    ResponseEntity<CodigosRespaldo.Codigo> restablecerConRespaldo(@RequestBody Restablecimiento solicitud) {
        String destino = Cuentas.normalizarCorreo(solicitud.correo());
        Json.exigir(Cuentas.correoValido(destino), "Correo inválido");
        Json.exigir(solicitud.codigo() != null && solicitud.codigo().matches("[A-Za-z0-9_-]{43}"), "Correo o código de respaldo inválido");
        Json.exigir(Cuentas.claveValida(solicitud.nueva()), Cuentas.REGLAS_CLAVE);
        var codigoNuevo = transaccion.execute(estado -> {
            var cuenta = bloquearCuenta(destino);
            Json.exigir(cuenta != null && respaldos.consumir(cuenta.id(), solicitud.codigo()), "Correo o código de respaldo inválido");
            actualizarClave(cuenta, solicitud.nueva());
            return respaldos.reemplazar(cuenta.id());
        });
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(codigoNuevo);
    }

    @PostMapping("/api/clave/recuperacion")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void solicitar(@RequestBody Solicitud solicitud) {
        String destino = Cuentas.normalizarCorreo(solicitud.correo());
        Json.exigir(Cuentas.correoValido(destino), "Correo inválido");
        MailSender correoServidor = correo.getIfAvailable();
        if (correoServidor == null || remitente.isBlank()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Recuperación por correo no disponible");
        }
        String codigo = CodigosRespaldo.generar();
        String hash = CodigosRespaldo.huella(codigo);
        String id = transaccion.execute(estado -> {
            var cuenta = bloquearCuenta(destino);
            if (cuenta == null) return null;
            long ahora = System.currentTimeMillis();
            var reciente = jdbc.queryForList("SELECT emitido_ms FROM recuperaciones_clave WHERE usuario_id=?",
                Long.class, cuenta.id());
            if (!reciente.isEmpty() && ahora - reciente.get(0) < ESPERA) return null;
            jdbc.update("DELETE FROM recuperaciones_clave WHERE usuario_id=?", cuenta.id());
            jdbc.update("INSERT INTO recuperaciones_clave(usuario_id,huella,emitido_ms,vence_ms) VALUES (?,?,?,?)",
                cuenta.id(), hash, ahora, ahora + VIGENCIA);
            return cuenta.id();
        });
        if (id != null) {
            var mensaje = new SimpleMailMessage();
            mensaje.setFrom(remitente);
            mensaje.setTo(destino);
            mensaje.setSubject("Recuperar contraseña de InduztekSPA");
            mensaje.setText("Pega este código en InduztekSPA. Vence en 15 minutos.\n\n" + codigo +
                "\n\nSi no solicitaste el cambio, ignora este correo.");
            try {
                correoServidor.send(mensaje);
            } catch (MailException fallo) {
                jdbc.update("DELETE FROM recuperaciones_clave WHERE usuario_id=? AND huella=?", id, hash);
            }
        }
    }

    @PostMapping("/api/clave/restablecer")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void restablecer(@RequestBody Restablecimiento solicitud) {
        String destino = Cuentas.normalizarCorreo(solicitud.correo());
        Json.exigir(Cuentas.correoValido(destino), "Correo inválido");
        Json.exigir(solicitud.codigo() != null && solicitud.codigo().matches("[A-Za-z0-9_-]{43}"), CODIGO_INVALIDO);
        Json.exigir(Cuentas.claveValida(solicitud.nueva()), Cuentas.REGLAS_CLAVE);
        transaccion.executeWithoutResult(estado -> {
            var cuenta = bloquearCuenta(destino);
            Json.exigir(cuenta != null, CODIGO_INVALIDO);
            int vigente = jdbc.update("DELETE FROM recuperaciones_clave WHERE usuario_id=? AND huella=? AND vence_ms>?",
                cuenta.id(), CodigosRespaldo.huella(solicitud.codigo()), System.currentTimeMillis());
            Json.exigir(vigente == 1, CODIGO_INVALIDO);
            actualizarClave(cuenta, solicitud.nueva());
        });
    }

    private Cuenta confirmarClave(String correo, String actual) {
        Json.exigir(actual != null && actual.getBytes(StandardCharsets.UTF_8).length <= 72, "Contraseña actual incorrecta");
        var cuenta = bloquearCuenta(correo);
        Json.exigir(cuenta != null && bcrypt.matches(actual, cuenta.hash()), "Contraseña actual incorrecta");
        return cuenta;
    }

    private Cuenta bloquearCuenta(String correo) {
        return jdbc.query("SELECT id, hash FROM cuentas WHERE correo=? AND activo=TRUE FOR UPDATE",
            (rs, fila) -> new Cuenta(rs.getString("id"), rs.getString("hash")), correo).stream().findFirst().orElse(null);
    }

    private void actualizarClave(Cuenta cuenta, String nueva) {
        Json.exigir(!bcrypt.matches(nueva, cuenta.hash()), "Elige una contraseña diferente");
        jdbc.update("UPDATE cuentas SET hash=? WHERE id=?", bcrypt.encode(nueva), cuenta.id());
        jdbc.update("DELETE FROM recuperaciones_clave WHERE usuario_id=?", cuenta.id());
    }
}
