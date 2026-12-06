package cl.induztek.common;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.*;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.www.BasicAuthenticationEntryPoint;
import org.springframework.http.HttpMethod;

@Configuration
@Import({DocumentacionApi.class, ClientesInternos.class})
public class Seguridad {
    public interface Verificador {
        Usuarios.Usuario autenticar(String correo, String clave);
    }
    public static final class AprobacionPendiente extends BadCredentialsException {
        public AprobacionPendiente() { super("Solicitud pendiente de aprobación"); }
    }

    private Verificador demo() {
        var encoder = new BCryptPasswordEncoder();
        var hash = encoder.encode("1234");
        return (correo, clave) -> clave.getBytes(StandardCharsets.UTF_8).length <= 72 && encoder.matches(clave, hash)
            ? Usuarios.TODOS.stream().filter(u -> u.correo().equalsIgnoreCase(correo)).findFirst().orElse(null)
            : null;
    }
    @Bean SecurityFilterChain filtro(HttpSecurity http, ObjectProvider<Verificador> local,
                                     @Value("${induztek.access-url:}") String url,
                                     @Value("${induztek.demo:false}") boolean demo, ClientesInternos.Fabrica clientes) throws Exception {
        Verificador verificador = local.getIfAvailable();
        boolean servicioUsuarios = verificador != null;
        if (verificador == null) verificador = !url.isBlank() || clientes.descubrimiento() ? remoto(clientes, url) : demo ? demo() : (correo, clave) -> null;
        var origen = verificador;
        http.authenticationManager(solicitud -> {
            var usuario = origen.autenticar(solicitud.getName(), String.valueOf(solicitud.getCredentials()));
            if (usuario == null || !usuario.activo()) throw new BadCredentialsException("Credenciales inválidas");
            return UsernamePasswordAuthenticationToken.authenticated(usuario, null,
                List.of(new SimpleGrantedAuthority("ROLE_" + usuario.rol())));
        });
        return http.csrf(csrf -> csrf.disable())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(a -> {
                a.requestMatchers(HttpMethod.GET, "/swagger-ui.html", "/swagger-ui/**",
                    "/v3/api-docs", "/v3/api-docs/**", "/v3/api-docs.yaml").permitAll();
                if (servicioUsuarios) a.requestMatchers(HttpMethod.POST, "/api/registro", "/api/clave/recuperacion", "/api/clave/restablecer", "/api/clave/restablecer-con-respaldo").permitAll();
                a.anyRequest().authenticated();
            })
            .httpBasic(basic -> {
                if (servicioUsuarios) basic.authenticationEntryPoint(entradaUsuarios());
            }).build();
    }

    private AuthenticationEntryPoint entradaUsuarios() {
        var entradaNormal = new BasicAuthenticationEntryPoint();
        entradaNormal.setRealmName("Realm");
        return (solicitud, respuesta, error) -> {
            if (error instanceof AprobacionPendiente && HttpMethod.GET.matches(solicitud.getMethod())
                && solicitud.getRequestURI().equals(solicitud.getContextPath() + "/api/session")) {
                respuesta.setStatus(HttpServletResponse.SC_FORBIDDEN);
                respuesta.setHeader("X-Induztek-Estado", "PENDIENTE_APROBACION");
                return;
            }
            entradaNormal.commence(solicitud, respuesta, error);
        };
    }

    private Verificador remoto(ClientesInternos.Fabrica clientes, String url) {
        var cliente = clientes.crear("induztek-usuarios-service", url);
        return (correo, clave) -> {
            try {
                var cuerpo = cliente.get().uri("/api/session")
                    .headers(h -> h.setBasicAuth(correo, clave, StandardCharsets.UTF_8))
                    .retrieve().body(String.class);
                return Json.GSON.fromJson(cuerpo, Usuarios.Usuario.class);
            } catch (RestClientResponseException error) {
                if (error.getStatusCode().value() == 401 || error.getStatusCode().value() == 403) return null;
                throw new AuthenticationServiceException("Servicio de usuarios no disponible", error);
            } catch (RestClientException error) {
                throw new AuthenticationServiceException("Servicio de usuarios no disponible", error);
            }
        };
    }
}
