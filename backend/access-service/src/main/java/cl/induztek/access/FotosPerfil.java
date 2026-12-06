package cl.induztek.access;

import cl.induztek.common.Esquema;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class FotosPerfil {
    private static final Logger LOG = LoggerFactory.getLogger(FotosPerfil.class);
    private static final String PREFIJO = "/api/perfil/foto/";
    private final JdbcTemplate jdbc;
    private final Path carpeta;
    private final String guardarUrl;
    private final boolean mysql;

    FotosPerfil(JdbcTemplate jdbc, Cuentas cuentas,
                @Value("${INDUZTEK_FOTOS_DIR:./data/fotos-perfil}") String directorio) throws IOException {
        this.jdbc = jdbc;
        carpeta = Path.of(directorio).toAbsolutePath().normalize();
        Files.createDirectories(carpeta);
        jdbc.execute("""
            CREATE TABLE IF NOT EXISTS fotos_perfil_urls (
                usuario_id VARCHAR(80) PRIMARY KEY, url VARCHAR(150) NOT NULL,
                FOREIGN KEY (usuario_id) REFERENCES cuentas(id)
            )
            """);
        mysql = Esquema.mysql(jdbc);
        guardarUrl = mysql
            ? "INSERT INTO fotos_perfil_urls(usuario_id,url) VALUES (?,?) ON DUPLICATE KEY UPDATE url=?"
            : "MERGE INTO fotos_perfil_urls(usuario_id,url) KEY(usuario_id) VALUES (?,?)";
        migrarFotos();
    }

    synchronized byte[] leer(String usuario, String archivoSolicitado) throws IOException {
        String url = buscarUrl(usuario);
        if (url == null || (archivoSolicitado != null && !url.equals(PREFIJO + archivoSolicitado))) return null;
        return Files.readAllBytes(ruta(url));
    }

    synchronized void guardar(String usuario, byte[] jpeg) throws IOException {
        String anterior = buscarUrl(usuario);
        String url = PREFIJO + UUID.randomUUID() + ".jpg";
        Path archivo = Files.createFile(ruta(url));
        try {
            Files.write(archivo, jpeg);
            if (mysql) jdbc.update(guardarUrl, usuario, url, url);
            else jdbc.update(guardarUrl, usuario, url);
        } catch (IOException | RuntimeException error) {
            eliminarArchivo(archivo);
            throw error;
        }
        if (anterior != null) eliminarArchivo(ruta(anterior));
    }

    private void eliminarArchivo(Path archivo) {
        try {
            Files.deleteIfExists(archivo);
        } catch (IOException fallo) {
            LOG.warn("No se pudo limpiar un archivo JPEG de perfil", fallo);
        }
    }

    private String buscarUrl(String usuario) {
        return jdbc.queryForList("SELECT url FROM fotos_perfil_urls WHERE usuario_id=?", String.class, usuario)
            .stream().findFirst().orElse(null);
    }

    private Path ruta(String url) {
        if (!url.startsWith(PREFIJO)) throw new IllegalStateException("Ruta de foto inválida");
        String archivo = url.substring(PREFIJO.length());
        if (!archivo.matches("[a-f0-9-]{36}\\.jpg")) throw new IllegalStateException("Nombre de foto inválido");
        return carpeta.resolve(archivo);
    }

    private void migrarFotos() throws IOException {
        boolean hayTablaAnterior = Boolean.TRUE.equals(jdbc.execute((ConnectionCallback<Boolean>) conexion -> {
            try (var tablas = conexion.getMetaData().getTables(conexion.getCatalog(), conexion.getSchema(), "%", null)) {
                while (tablas.next()) {
                    if ("fotos_perfil".equalsIgnoreCase(tablas.getString("TABLE_NAME"))) return true;
                }
                return false;
            }
        }));
        if (!hayTablaAnterior) return;
        for (String id : jdbc.queryForList("SELECT usuario_id FROM fotos_perfil", String.class)) {
            String url = buscarUrl(id);
            if (url == null || !Files.isRegularFile(ruta(url))) {
                byte[] jpeg = jdbc.queryForObject("SELECT jpeg FROM fotos_perfil WHERE usuario_id=?", byte[].class, id);
                guardar(id, jpeg);
            }
            jdbc.update("DELETE FROM fotos_perfil WHERE usuario_id=?", id);
        }
    }
}
