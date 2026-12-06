package cl.induztek.access;

import cl.induztek.common.ClientesInternos;
import cl.induztek.common.Json;
import cl.induztek.common.Usuarios;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;
import java.util.Set;

@RestController
class CuentasController {
    private final Cuentas cuentas;
    private final RestClient catalogo;
    private final CodigosRespaldo respaldos;
    private final TransactionTemplate transaccion;

    CuentasController(Cuentas cuentas, @Value("${induztek.catalog-url}") String url, ClientesInternos.Fabrica clientes,
                      CodigosRespaldo respaldos, TransactionTemplate transaccion) {
        this.cuentas = cuentas;
        this.respaldos = respaldos;
        this.transaccion = transaccion;
        catalogo = clientes.crear("induztek-catalog-service", url);
    }

    @PostMapping("/api/registro")
    @ResponseStatus(HttpStatus.CREATED)
    ResponseEntity<CodigosRespaldo.Codigo> registrar(@RequestBody Cuentas.Alta alta) {
        var codigo = transaccion.execute(estado -> respaldos.reemplazar(cuentas.registrar(alta).id()));
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(codigo);
    }

    @GetMapping(value = "/api/personal", produces = "application/json")
    String personal(Authentication autenticacion) {
        Json.permiso(Usuarios.actual(autenticacion).interno());
        return Json.GSON.toJson(cuentas.personal());
    }

    @GetMapping(value = "/api/cuentas", produces = "application/json")
    String listar(Authentication autenticacion) {
        exigirJefe(autenticacion);
        var denegadas = cuentas.denegadas();
        return Json.GSON.toJson(cuentas.listar().stream().map(cuenta -> {
            var datos = Json.GSON.toJsonTree(cuenta).getAsJsonObject();
            datos.addProperty("denegada", denegadas.contains(cuenta.id()));
            return datos;
        }).toList());
    }

    record AltaCuenta(String nombre, String correo, String rut, String clave, String clienteId, String rol) {}
    record PermisosCuenta(String rol, String clienteId, Boolean activo) {}

    @PostMapping(value = "/api/cuentas", produces = "application/json")
    @ResponseStatus(HttpStatus.CREATED)
    String crearCuenta(Authentication autenticacion, @RequestHeader("Authorization") String autorizacion,
                       @RequestBody AltaCuenta solicitud) {
        exigirJefe(autenticacion);
        var alta = new Cuentas.Alta(solicitud.nombre(), solicitud.correo(), solicitud.rut(), solicitud.clave(), solicitud.clienteId());
        cuentas.validarDatos(alta);
        String empresa = validarPerfil(solicitud.rol(), solicitud.clienteId(), autorizacion);
        return Json.GSON.toJson(cuentas.crear(alta, solicitud.rol(), empresa));
    }

    @PatchMapping(value = "/api/cuentas/{id}/permisos", produces = "application/json")
    String modificar(Authentication autenticacion, @RequestHeader("Authorization") String autorizacion,
                     @PathVariable("id") String id, @RequestBody PermisosCuenta cambios) {
        exigirJefe(autenticacion);
        Json.exigir(cambios.activo() != null, "Indica si la cuenta está activa");
        String empresa = validarPerfil(cambios.rol(), cambios.clienteId(), autorizacion);
        return Json.GSON.toJson(cuentas.modificar(Usuarios.actual(autenticacion).id(), id,
            cambios.rol(), empresa, cambios.activo()));
    }

    @PatchMapping("/api/cuentas/{id}/denegar")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void denegar(Authentication autenticacion, @PathVariable("id") String id) {
        exigirJefe(autenticacion);
        cuentas.denegar(id);
    }

    private String validarPerfil(String rol, String clienteId, String autorizacion) {
        Json.exigir(rol != null && Set.of("TECNICO", "INGENIERO", "JEFE_TECNICO", "CLIENTE").contains(rol), "Rol inválido");
        if (!"CLIENTE".equals(rol)) return null;
        String empresa = clienteId == null ? "" : clienteId.strip();
        Json.exigir(!empresa.isEmpty() && empresa.length() <= 150, "Selecciona una empresa existente");
        exigirEmpresa(empresa, autorizacion);
        return empresa;
    }

    @GetMapping(value = "/api/cuentas/clientes", produces = "application/json")
    String clientes(Authentication autenticacion) {
        exigirJefe(autenticacion);
        return Json.GSON.toJson(cuentas.clientes());
    }

    @PostMapping(value = "/api/cuentas/clientes", produces = "application/json")
    @ResponseStatus(HttpStatus.CREATED)
    String crear(Authentication autenticacion, @RequestHeader("Authorization") String autorizacion,
                 @RequestBody Cuentas.Alta alta) {
        exigirJefe(autenticacion);
        cuentas.validarAlta(alta);
        exigirEmpresa(alta.clienteId().strip(), autorizacion);
        return Json.GSON.toJson(cuentas.crear(alta));
    }

    private void exigirEmpresa(String empresa, String autorizacion) {
        try {
            catalogo.get().uri("/api/clientes/{id}", empresa)
                .header("Authorization", autorizacion).retrieve().toBodilessEntity();
        } catch (RestClientResponseException error) {
            if (error.getStatusCode().value() == 404) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "La empresa no existe");
            }
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Catálogos no disponible");
        } catch (RestClientException error) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Catálogos no disponible");
        }
    }

    record Estado(Boolean activo, String clienteId) {}

    @PatchMapping("/api/cuentas/clientes/{id}/estado")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void estado(Authentication autenticacion, @PathVariable("id") String id,
                @RequestHeader("Authorization") String autorizacion, @RequestBody Estado estado) {
        exigirJefe(autenticacion);
        Json.exigir(estado.activo() != null, "Indica si la cuenta está activa");
        String empresa = estado.clienteId() == null ? null : estado.clienteId().strip();
        if (empresa != null) {
            Json.exigir(estado.activo() && !empresa.isEmpty() && empresa.length() <= 150, "Selecciona una empresa existente");
            exigirEmpresa(empresa, autorizacion);
        }
        cuentas.estado(id, estado.activo(), empresa);
    }

    private void exigirJefe(Authentication autenticacion) {
        Json.permiso("JEFE_TECNICO".equals(Usuarios.actual(autenticacion).rol()));
    }
}
