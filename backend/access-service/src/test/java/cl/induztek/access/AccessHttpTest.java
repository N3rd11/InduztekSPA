package cl.induztek.access;

import cl.induztek.common.Json;
import cl.induztek.common.Esquema;
import com.sun.net.httpserver.HttpServer;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.LinkedBlockingQueue;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import java.util.Base64;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "spring.datasource.url=jdbc:h2:mem:usuarios-test;DB_CLOSE_DELAY=-1",
        "INDUZTEK_CORREO_REMITENTE=pruebas@induztek.ejemplo",
        "INDUZTEK_CLAVE_JEFE1=PruebaJefe-91", "INDUZTEK_CLAVE_TECNICO1=PruebaTecnico-91", "induztek.demo=false"
    })
class AccessHttpTest {
    private static final String JEFE = "respinoza@induztek.ejemplo:PruebaJefe-91";
    private static final String TECNICO = "mgodoy@induztek.ejemplo:PruebaTecnico-91";
    private static final HttpServer CATALOGO = catalogo();
    private static final LinkedBlockingQueue<SimpleMailMessage> MENSAJES = new LinkedBlockingQueue<>();
    @TempDir static Path fotos;

    @TestConfiguration
    static class CorreoDePrueba {
        @Bean JavaMailSenderImpl correo() {
            return new JavaMailSenderImpl() {
                @Override public void send(SimpleMailMessage mensaje) { MENSAJES.add(mensaje); }
            };
        }
    }
    @Value("${local.server.port}") int puerto;
    @Autowired JdbcTemplate jdbc;
    @Autowired Cuentas cuentas;
    private final HttpClient http = HttpClient.newHttpClient();

    @DynamicPropertySource static void propiedades(DynamicPropertyRegistry r) {
        r.add("INDUZTEK_FOTOS_DIR", () -> fotos.toString());
        r.add("induztek.catalog-url", () -> "http://127.0.0.1:" + CATALOGO.getAddress().getPort());
    }

    @AfterAll static void pararCatalogo() { CATALOGO.stop(0); }

    @Test void documentacionPublicaMantieneProtegidasLasOperaciones() throws Exception {
        var openApi = enviar("GET", "/v3/api-docs", null, null);
        assertEquals(200, openApi.statusCode());
        var documento = Json.obj(openApi.body());
        var rutas = documento.getAsJsonObject("paths");
        assertTrue(rutas.has("/api/session"));
        var registro = rutas.getAsJsonObject("/api/registro").getAsJsonObject("post");
        assertTrue(registro.getAsJsonArray("security").isEmpty());
        assertTrue(registro.getAsJsonObject("responses").has("201"));
        assertTrue(rutas.getAsJsonObject("/api/clave/recuperacion").getAsJsonObject("post")
            .getAsJsonArray("security").isEmpty());
        assertTrue(rutas.has("/api/perfil/clave"));
        assertTrue(rutas.getAsJsonObject("/api/clave/restablecer-con-respaldo").getAsJsonObject("post")
            .getAsJsonArray("security").isEmpty());
        assertTrue(rutas.has("/api/perfil/codigo-respaldo"));
        assertEquals("basic", documento.getAsJsonObject("components").getAsJsonObject("securitySchemes")
            .getAsJsonObject("cuentaInduztek").get("scheme").getAsString());
        assertEquals(401, enviar("GET", "/api/cuentas", null, null).statusCode());
    }

    @Test void altaValidacionesRolesYDesactivacion() throws Exception {
        String jefe = JEFE;
        String ruta = "/api/cuentas/clientes";
        String correo = "cuenta.prueba@induztek.ejemplo";
        String nueva = correo + ":UnaClaveDemo9!";
        var alta = Json.dato("nombre", "Cliente de prueba", "correo", correo, "rut", "12.345.678-5",
            "clave", "UnaClaveDemo9!", "clienteId", "empresa", "rol", "JEFE_TECNICO");
        assertEquals(401, enviar("POST", ruta, null, alta.toString()).statusCode());
        assertEquals(403, enviar("POST", ruta, TECNICO, alta.toString()).statusCode());
        var invalida = alta.deepCopy();
        invalida.addProperty("rut", "12.345.678-0");
        assertEquals(422, enviar("POST", ruta, jefe, invalida.toString()).statusCode());
        invalida = alta.deepCopy();
        invalida.addProperty("correo", "cuenta:alias@induztek.ejemplo");
        assertEquals(422, enviar("POST", ruta, jefe, invalida.toString()).statusCode());
        invalida = alta.deepCopy();
        invalida.addProperty("clienteId", "ausente");
        assertEquals(422, enviar("POST", ruta, jefe, invalida.toString()).statusCode());
        var creada = enviar("POST", ruta, jefe, alta.toString());
        assertEquals(201, creada.statusCode());
        var perfil = Json.obj(creada.body());
        assertEquals("CLIENTE", Json.s(perfil, "rol"));
        assertEquals("empresa", Json.s(perfil, "clienteId"));
        assertFalse(creada.body().contains("UnaClaveDemo9!"));
        assertFalse(perfil.has("hash"));
        alta.addProperty("correo", correo.toUpperCase(java.util.Locale.ROOT));
        assertEquals(409, enviar("POST", ruta, jefe, alta.toString()).statusCode());
        assertEquals(200, enviar("GET", "/api/session", nueva, null).statusCode());
        assertEquals(401, enviar("GET", "/api/session", correo + ":incorrecta", null).statusCode());
        assertEquals(403, enviar("GET", ruta, nueva, null).statusCode());
        String estado = ruta + "/" + Json.s(perfil, "id") + "/estado";
        assertEquals(204, enviar("PATCH", estado, jefe, "{\"activo\":false}").statusCode());
        assertEquals(401, enviar("GET", "/api/session", nueva, null).statusCode());
        assertEquals(204, enviar("PATCH", estado, jefe, "{\"activo\":true}").statusCode());
        assertEquals(200, enviar("GET", "/api/session", nueva, null).statusCode());
    }

    @Test void registroRequiereAprobacionYEmpresaValidadaPorCatalogos() throws Exception {
        String correo = "registro@cliente.ejemplo";
        String credencial = correo + ":ClaveRegistro-91";
        String registro = Json.dato("nombre", "Solicitud cliente", "correo", correo, "rut", "11.111.111-1",
            "clave", "ClaveRegistro-91", "rol", "JEFE_TECNICO", "clienteId", "empresa").toString();
        assertEquals(401, enviar("GET", "/api/session", "respinoza@induztek.ejemplo:1234", null).statusCode());
        assertEquals(201, enviar("POST", "/api/registro", null, registro).statusCode());
        assertEquals(409, enviar("POST", "/api/registro", null, registro).statusCode());
        var pendiente = enviar("GET", "/api/session", credencial, null);
        assertEquals(403, pendiente.statusCode());
        assertEquals("PENDIENTE_APROBACION", pendiente.headers().firstValue("X-Induztek-Estado").orElseThrow());
        assertTrue(pendiente.body().isEmpty());
        var incorrecta = enviar("GET", "/api/session", correo + ":ClaveErronea-91", null);
        assertEquals(401, incorrecta.statusCode());
        assertTrue(incorrecta.headers().firstValue("X-Induztek-Estado").isEmpty());
        var accesoProtegido = enviar("GET", "/api/perfil/foto", credencial, null);
        assertEquals(401, accesoProtegido.statusCode());
        assertTrue(accesoProtegido.headers().firstValue("X-Induztek-Estado").isEmpty());
        var lista = com.google.gson.JsonParser.parseString(enviar("GET", "/api/cuentas/clientes", JEFE, null).body());
        var cuenta = lista.getAsJsonArray().asList().stream().map(e -> e.getAsJsonObject())
            .filter(e -> correo.equals(Json.s(e, "correo"))).findFirst().orElseThrow();
        assertFalse(cuenta.get("activo").getAsBoolean());
        assertFalse(cuenta.has("clienteId"));
        String estado = "/api/cuentas/clientes/" + Json.s(cuenta, "id") + "/estado";
        assertEquals(403, enviar("PATCH", estado, TECNICO, "{\"activo\":true,\"clienteId\":\"empresa\"}").statusCode());
        assertEquals(422, enviar("PATCH", estado, JEFE, "{\"activo\":true}").statusCode());
        assertEquals(422, enviar("PATCH", estado, JEFE, "{\"activo\":true,\"clienteId\":\"ausente\"}").statusCode());
        String aprobar = "/api/cuentas/" + Json.s(cuenta, "id") + "/permisos";
        assertEquals(200, enviar("PATCH", aprobar, JEFE,
            "{\"rol\":\"CLIENTE\",\"activo\":true,\"clienteId\":\"empresa\"}").statusCode());
        var sesion = enviar("GET", "/api/session", credencial, null);
        assertEquals(200, sesion.statusCode());
        assertEquals("CLIENTE", Json.s(Json.obj(sesion.body()), "rol"));
        assertEquals("empresa", Json.s(Json.obj(sesion.body()), "clienteId"));
    }

    @Test void jefeCreaYModificaRolesYElDirectorioReflejaElCambio() throws Exception {
        String correo = "personal.prueba@induztek.ejemplo";
        String credencial = correo + ":ClavePersonal-91";
        String alta = Json.dato("nombre", "Personal de prueba", "correo", correo, "rut", "22.222.222-2",
            "clave", "ClavePersonal-91", "rol", "TECNICO").toString();
        assertEquals(403, enviar("POST", "/api/cuentas", TECNICO, alta).statusCode());
        var creada = enviar("POST", "/api/cuentas", JEFE, alta);
        assertEquals(201, creada.statusCode());
        String id = Json.s(Json.obj(creada.body()), "id");
        assertEquals("TECNICO", Json.s(Json.obj(enviar("GET", "/api/session", credencial, null).body()), "rol"));
        String cambios = "{\"rol\":\"INGENIERO\",\"activo\":true}";
        assertEquals(403, enviar("PATCH", "/api/cuentas/jefe1/permisos", JEFE, cambios).statusCode());
        assertEquals(200, enviar("PATCH", "/api/cuentas/" + id + "/permisos", JEFE, cambios).statusCode());
        var directorio = enviar("GET", "/api/personal", TECNICO, null);
        assertEquals(200, directorio.statusCode());
        assertFalse(directorio.body().contains(correo));
        assertTrue(directorio.body().contains("\"rol\":\"INGENIERO\""));
        assertEquals("INGENIERO", Json.s(Json.obj(enviar("GET", "/api/session", credencial, null).body()), "rol"));
        assertEquals(200, enviar("PATCH", "/api/cuentas/" + id + "/permisos", JEFE,
            "{\"rol\":\"INGENIERO\",\"activo\":false}").statusCode());
        assertEquals(401, enviar("GET", "/api/session", credencial, null).statusCode());
    }

    @Test void soloElJefePuedeDenegarYLaSolicitudQuedaSinAcceso() throws Exception {
        String correo = "denegada@cliente.ejemplo";
        String registro = Json.dato("nombre", "Solicitud denegada", "correo", correo, "rut", "13.000.000-2",
            "clave", "ClaveCliente-91").toString();
        assertEquals(201, enviar("POST", "/api/registro", null, registro).statusCode());
        String id = jdbc.queryForObject("SELECT id FROM cuentas WHERE correo=?", String.class, correo);
        String ruta = "/api/cuentas/" + id;
        assertEquals(403, enviar("PATCH", ruta + "/denegar", TECNICO, null).statusCode());
        assertEquals(204, enviar("PATCH", ruta + "/denegar", JEFE, null).statusCode());
        assertEquals(204, enviar("PATCH", ruta + "/denegar", JEFE, null).statusCode());
        var cuentas = com.google.gson.JsonParser.parseString(enviar("GET", "/api/cuentas", JEFE, null).body());
        var denegada = cuentas.getAsJsonArray().asList().stream().map(e -> e.getAsJsonObject())
            .filter(e -> id.equals(Json.s(e, "id"))).findFirst().orElseThrow();
        assertTrue(denegada.get("denegada").getAsBoolean());
        String empresa = Json.dato("rol", "CLIENTE", "clienteId", "empresa", "activo", true).toString();
        assertEquals(422, enviar("PATCH", ruta + "/permisos", JEFE, empresa).statusCode());
        assertEquals(422, enviar("PATCH", "/api/cuentas/clientes/" + id + "/estado", JEFE, empresa).statusCode());
        var accesoDenegado = enviar("GET", "/api/session", correo + ":ClaveCliente-91", null);
        assertEquals(401, accesoDenegado.statusCode());
        assertTrue(accesoDenegado.headers().firstValue("X-Induztek-Estado").isEmpty());
    }

    @Test void editarPerfilCambiarYRecuperarClaveConCodigoDeUnUso() throws Exception {
        String correo = "autogestion@cliente.ejemplo";
        String clave = "ClavePerfil-91";
        var alta = Json.dato("nombre", "Perfil de prueba", "correo", correo, "rut", "14.000.000-0",
            "clave", clave, "rol", "INGENIERO");
        for (String debil : new String[] { "Ab1!", "sinmayus1!", "SINMINUS1!", "FaltaNumero!", "SinSimbolo1" }) {
            alta.addProperty("clave", debil);
            assertEquals(422, enviar("POST", "/api/cuentas", JEFE, alta.toString()).statusCode());
        }
        alta.addProperty("clave", clave);
        assertEquals(201, enviar("POST", "/api/cuentas", JEFE, alta.toString()).statusCode());
        String credencial = correo + ":" + clave;
        String perfil = Json.dato("nombre", "  Nombre actualizado  ", "rol", "JEFE_TECNICO").toString();
        assertEquals(401, enviar("PATCH", "/api/perfil", null, perfil).statusCode());
        assertEquals(422, enviar("PATCH", "/api/perfil", credencial, Json.dato("nombre", " ").toString()).statusCode());
        assertEquals(204, enviar("PATCH", "/api/perfil", credencial, perfil).statusCode());
        var guardado = Json.obj(enviar("GET", "/api/session", credencial, null).body());
        assertEquals("Nombre actualizado", Json.s(guardado, "nombre"));
        assertEquals("INGENIERO", Json.s(guardado, "rol"));

        String nueva = "NuevaPerfil-91";
        assertEquals(422, enviar("PUT", "/api/perfil/clave", credencial,
            Json.dato("actual", "incorrecta", "nueva", nueva).toString()).statusCode());
        assertEquals(204, enviar("PUT", "/api/perfil/clave", credencial,
            Json.dato("actual", clave, "nueva", nueva).toString()).statusCode());
        assertEquals(401, enviar("GET", "/api/session", credencial, null).statusCode());
        assertEquals(200, enviar("GET", "/api/session", correo + ":" + nueva, null).statusCode());

        String solicitud = Json.dato("correo", correo).toString();
        assertEquals(204, enviar("POST", "/api/clave/recuperacion", null,
            Json.dato("correo", "no-existe@cliente.ejemplo").toString()).statusCode());
        assertTrue(MENSAJES.isEmpty());
        assertEquals(204, enviar("POST", "/api/clave/recuperacion", null, solicitud).statusCode());
        var mensaje = MENSAJES.remove();
        assertEquals(correo, mensaje.getTo()[0]);
        assertEquals(204, enviar("POST", "/api/clave/recuperacion", null, solicitud).statusCode());
        assertTrue(MENSAJES.isEmpty());
        String codigo = mensaje.getText().split("\\n\\n")[1];
        String huella = jdbc.queryForObject("SELECT huella FROM recuperaciones_clave", String.class);
        assertEquals(64, huella.length());
        assertNotEquals(codigo, huella);

        String restablecida = "Restablecida-91";
        String reset = Json.dato("correo", correo, "codigo", codigo, "nueva", restablecida).toString();
        assertEquals(422, enviar("POST", "/api/clave/restablecer", null,
            Json.dato("correo", correo, "codigo", "a".repeat(43), "nueva", restablecida).toString()).statusCode());
        jdbc.update("UPDATE recuperaciones_clave SET vence_ms=0");
        assertEquals(422, enviar("POST", "/api/clave/restablecer", null, reset).statusCode());
        jdbc.update("UPDATE recuperaciones_clave SET vence_ms=?", System.currentTimeMillis() + 60000);
        assertEquals(204, enviar("POST", "/api/clave/restablecer", null, reset).statusCode());
        assertEquals(422, enviar("POST", "/api/clave/restablecer", null, reset).statusCode());
        assertEquals(401, enviar("GET", "/api/session", correo + ":" + nueva, null).statusCode());
        assertEquals(200, enviar("GET", "/api/session", correo + ":" + restablecida, null).statusCode());
    }

    @Test void unaCuentaRegistradaRecuperaSuClaveConElCorreoYRespaldoSinPedirEnvio() throws Exception {
        String correo = "respaldo@cliente.ejemplo";
        String inicial = "InicialRespaldo-91";
        String nueva = "CambioRespaldo-92";
        String ruta = "/api/clave/restablecer-con-respaldo";
        String solicitud = Json.dato("nombre", "Cliente de recuperación", "correo", correo, "rut", "15.000.000-9",
            "clave", inicial).toString();
        var registro = enviar("POST", "/api/registro", null, solicitud);
        assertEquals(201, registro.statusCode());
        assertEquals("no-store", registro.headers().firstValue("Cache-Control").orElseThrow());
        String codigo = Json.s(Json.obj(registro.body()), "codigo");
        assertTrue(codigo.matches("[A-Za-z0-9_-]{43}"));
        String id = jdbc.queryForObject("SELECT id FROM cuentas WHERE correo=?", String.class, correo);
        assertEquals(CodigosRespaldo.huella(codigo),
            jdbc.queryForObject("SELECT huella FROM codigos_respaldo WHERE usuario_id=?", String.class, id));

        String reset = Json.dato("correo", " " + correo.toUpperCase(java.util.Locale.ROOT) + " ", "codigo", codigo,
            "nueva", nueva).toString();
        assertEquals(422, enviar("POST", ruta, null, reset).statusCode());
        String permisos = Json.dato("rol", "CLIENTE", "activo", true, "clienteId", "empresa").toString();
        var aprobada = enviar("PATCH", "/api/cuentas/" + id + "/permisos", JEFE, permisos);
        assertEquals(200, aprobada.statusCode());
        assertFalse(aprobada.body().contains(codigo));
        assertEquals(422, enviar("POST", ruta, null, Json.dato("correo", correo, "nueva", nueva).toString()).statusCode());
        assertEquals(422, enviar("POST", ruta, null, Json.dato("correo", "mgodoy@induztek.ejemplo", "codigo", codigo,
            "nueva", nueva).toString()).statusCode());
        assertEquals(422, enviar("POST", ruta, null, Json.dato("correo", correo, "codigo", codigo,
            "nueva", inicial).toString()).statusCode());
        assertEquals(200, enviar("GET", "/api/session", correo + ":" + inicial, null).statusCode());

        var recuperada = enviar("POST", ruta, null, reset);
        assertEquals(200, recuperada.statusCode());
        assertEquals("no-store", recuperada.headers().firstValue("Cache-Control").orElseThrow());
        String nuevoCodigo = Json.s(Json.obj(recuperada.body()), "codigo");
        assertTrue(nuevoCodigo.matches("[A-Za-z0-9_-]{43}"));
        assertNotEquals(codigo, nuevoCodigo);
        assertEquals(422, enviar("POST", ruta, null, reset).statusCode());
        assertEquals(401, enviar("GET", "/api/session", correo + ":" + inicial, null).statusCode());
        String acceso = correo + ":" + nueva;
        assertEquals(200, enviar("GET", "/api/session", acceso, null).statusCode());

        String regenerar = "/api/perfil/codigo-respaldo";
        String confirmacion = Json.dato("actual", nueva).toString();
        assertEquals(401, enviar("POST", regenerar, null, confirmacion).statusCode());
        assertEquals(422, enviar("POST", regenerar, acceso, Json.dato("actual", inicial).toString()).statusCode());
        var reemplazo = enviar("POST", regenerar, acceso, confirmacion);
        assertEquals(200, reemplazo.statusCode());
        String emitido = Json.s(Json.obj(reemplazo.body()), "codigo");
        assertNotEquals(nuevoCodigo, emitido);
        assertEquals(422, enviar("POST", ruta, null, Json.dato("correo", correo, "codigo", nuevoCodigo,
            "nueva", inicial).toString()).statusCode());
        assertEquals(200, enviar("POST", ruta, null, Json.dato("correo", correo, "codigo", emitido,
            "nueva", inicial).toString()).statusCode());
    }

    @Test void ingresoIdempotenteYFotoPrivadaPorCuenta() throws Exception {
        String id = UUID.randomUUID().toString();
        String ingreso = Json.dato("id", id).toString();
        assertEquals(401, enviar("POST", "/api/ingresos", null, ingreso).statusCode());
        assertEquals(204, enviar("POST", "/api/ingresos", JEFE, ingreso).statusCode());
        assertEquals(204, enviar("POST", "/api/ingresos", JEFE, ingreso).statusCode());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM ingresos WHERE usuario_id='jefe1' AND id=?", Integer.class, id));

        var jpeg = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(20, 20, BufferedImage.TYPE_INT_RGB), "JPEG", jpeg);
        assertEquals(401, enviarFoto("PUT", null, jpeg.toByteArray()).statusCode());
        assertEquals(422, enviarFoto("PUT", JEFE, new byte[] { 1, 2, 3 }).statusCode());
        assertEquals(413, enviarFoto("PUT", JEFE, new byte[512 * 1024 + 1]).statusCode());
        assertEquals(204, enviarFoto("PUT", JEFE, jpeg.toByteArray()).statusCode());
        assertArrayEquals(jpeg.toByteArray(), enviarFoto("GET", JEFE, null).body());
        assertEquals(204, enviarFoto("GET", TECNICO, null).statusCode());
        String url = jdbc.queryForObject("SELECT url FROM fotos_perfil_urls WHERE usuario_id='jefe1'", String.class);
        assertTrue(url.startsWith("/api/perfil/foto/"));
        Path archivo = fotos.resolve(url.substring(url.lastIndexOf('/') + 1));
        assertArrayEquals(jpeg.toByteArray(), Files.readAllBytes(archivo));
        assertEquals(401, enviar("GET", url, null, null).statusCode());
        assertEquals(404, enviar("GET", url, TECNICO, null).statusCode());
        assertEquals(200, enviar("GET", url, JEFE, null).statusCode());
        assertEquals(204, enviarFoto("PUT", JEFE, jpeg.toByteArray()).statusCode());
        assertFalse(Files.exists(archivo));
        assertEquals(404, enviar("GET", url, JEFE, null).statusCode());
    }

    @Test void convierteLasFotosAnterioresEnArchivosEnElPrimerArranque() throws Exception {
        var anterior = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:fotos-anteriores;DB_CLOSE_DELAY=-1", "sa", ""));
        anterior.execute(Esquema.CUENTAS);
        anterior.update("""
            INSERT INTO cuentas(id,nombre,correo,rut,rol,activo,hash)
            VALUES ('cuenta-antigua','Cuenta antigua','antigua@cliente.ejemplo','123456785','TECNICO',TRUE,'hash')
            """);
        anterior.execute("CREATE TABLE fotos_perfil(usuario_id VARCHAR(80) PRIMARY KEY, jpeg BLOB NOT NULL)");
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(20, 20, BufferedImage.TYPE_INT_RGB), "JPEG", bytes);
        anterior.update("INSERT INTO fotos_perfil(usuario_id,jpeg) VALUES ('cuenta-antigua',?)", bytes.toByteArray());

        Path carpeta = fotos.resolve("migracion");
        var servicio = new FotosPerfil(anterior, cuentas, carpeta.toString());
        assertArrayEquals(bytes.toByteArray(), servicio.leer("cuenta-antigua", null));
        assertEquals(0, anterior.queryForObject("SELECT COUNT(*) FROM fotos_perfil", Integer.class));
        String url = anterior.queryForObject("SELECT url FROM fotos_perfil_urls WHERE usuario_id='cuenta-antigua'", String.class);
        assertArrayEquals(bytes.toByteArray(), Files.readAllBytes(carpeta.resolve(url.substring(url.lastIndexOf('/') + 1))));

        var reiniciado = new FotosPerfil(anterior, cuentas, carpeta.toString());
        assertArrayEquals(bytes.toByteArray(), reiniciado.leer("cuenta-antigua", null));
        try (var archivos = Files.list(carpeta)) {
            assertEquals(1, archivos.count());
        }
    }

    private HttpResponse<byte[]> enviarFoto(String metodo, String credencial, byte[] foto) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + puerto + "/api/perfil/foto"));
        if (credencial != null) req.header("Authorization", "Basic " +
            Base64.getEncoder().encodeToString(credencial.getBytes(StandardCharsets.UTF_8)));
        if (foto != null) req.header("Content-Type", "image/jpeg");
        return http.send(req.method(metodo, foto == null ? HttpRequest.BodyPublishers.noBody() :
            HttpRequest.BodyPublishers.ofByteArray(foto)).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpResponse<String> enviar(String metodo, String ruta, String credencial, String json) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + puerto + ruta));
        if (credencial != null) req.header("Authorization", "Basic " +
            Base64.getEncoder().encodeToString(credencial.getBytes(StandardCharsets.UTF_8)));
        if (json != null) req.header("Content-Type", "application/json");
        return http.send(req.method(metodo, json == null ? HttpRequest.BodyPublishers.noBody() :
            HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpServer catalogo() {
        try {
            var servidor = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            servidor.createContext("/api/clientes", intercambio -> {
                try (intercambio) {
                    intercambio.sendResponseHeaders(intercambio.getRequestURI().getPath().equals("/api/clientes/empresa") ? 200 : 404, -1);
                }
            });
            servidor.start();
            return servidor;
        } catch (java.io.IOException error) {
            throw new IllegalStateException(error);
        }
    }
}
