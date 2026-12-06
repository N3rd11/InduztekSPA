package cl.induztek.access;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class CodigosRespaldo {
    record Codigo(String codigo) {}

    private static final SecureRandom ALEATORIO = new SecureRandom();
    private final JdbcTemplate jdbc;

    CodigosRespaldo(JdbcTemplate jdbc, Cuentas cuentas) {
        this.jdbc = jdbc;
        jdbc.execute("""
            CREATE TABLE IF NOT EXISTS codigos_respaldo (
                usuario_id VARCHAR(80) PRIMARY KEY, huella VARCHAR(64) NOT NULL,
                FOREIGN KEY (usuario_id) REFERENCES cuentas(id)
            )
            """);
    }

    /** Se llama dentro de la transacción que crea o bloquea la cuenta. */
    Codigo reemplazar(String id) {
        String codigo = generar();
        jdbc.update("DELETE FROM codigos_respaldo WHERE usuario_id=?", id);
        jdbc.update("INSERT INTO codigos_respaldo(usuario_id,huella) VALUES (?,?)", id, huella(codigo));
        return new Codigo(codigo);
    }

    boolean consumir(String id, String codigo) {
        return jdbc.update("DELETE FROM codigos_respaldo WHERE usuario_id=? AND huella=?", id, huella(codigo)) == 1;
    }

    static String generar() {
        byte[] bytes = new byte[32];
        ALEATORIO.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String huella(String codigo) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(codigo.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }
}
