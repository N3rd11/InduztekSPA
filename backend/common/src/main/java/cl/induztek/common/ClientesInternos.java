package cl.induztek.common;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Scope;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration(proxyBeanMethods = false)
public class ClientesInternos {
    // El cliente de Eureka usa una dirección física para consultar su propio registro.
    @Bean
    @Primary
    @Scope("prototype")
    RestClient.Builder clienteDirecto() {
        return RestClient.builder();
    }

    @Bean
    @LoadBalanced
    RestClient.Builder clientePorNombre() {
        return RestClient.builder();
    }

    @Bean
    Fabrica clientes(@LoadBalanced RestClient.Builder clientePorNombre,
                     @Value("${eureka.client.enabled:false}") boolean descubrimiento) {
        return new Fabrica(clientePorNombre, descubrimiento);
    }

    public record Fabrica(RestClient.Builder clientePorNombre, boolean descubrimiento) {
        public RestClient crear(String servicio, String urlDirecta) {
            var factory = new SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(2500);
            factory.setReadTimeout(5000);
            var builder = descubrimiento ? clientePorNombre.clone().baseUrl("http://" + servicio)
                : RestClient.builder().baseUrl(urlDirecta);
            return builder.requestFactory(factory).build();
        }
    }
}
