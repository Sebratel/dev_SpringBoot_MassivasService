package br.com.sebratel.massivas.config;

import br.com.sebratel.massivas.dto.EllevenCredentialsDTO;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Variaveis de ambiente VAZIAS (compose antigo, ou alguem que volte a escrever "${X:-}") nao podem apagar o que veio
 * do Vault. Usa o ambiente de sistema de verdade do Spring, que traduz ELLEVEN_CLIENT_ID para "elleven.client-id";
 * passar a variavel como argumento, como faz o VaultConfigTest, nao reproduz isso.
 */
class VariaveisVaziasTest {

    @Configuration
    static class Vazio {
    }

    @Test
    @DisplayName("Dado a stack com variaveis vazias, Quando o servico le o Vault, Entao toda configuracao recebe o valor do Vault")
    void variaveisVaziasNaoApagamOVault() throws IOException {
        // Dado: o que cada configuracao do perfil "vault" espera, e uma variavel vazia para cada chave
        var yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application-vault.yml"));
        Map<String, String> esperado = new LinkedHashMap<>();
        var chave = Pattern.compile("^\\$\\{cofre\\.([A-Z0-9_]+):");
        yaml.getObject().forEach((propriedade, valor) -> {
            var achado = chave.matcher(String.valueOf(valor));
            if (achado.find()) {
                esperado.put(propriedade.toString(), achado.group(1));
            }
        });
        assertThat(esperado).isNotEmpty();
        Map<String, Object> variaveis = esperado.values().stream().distinct()
                .collect(Collectors.toMap(nome -> nome, nome -> ""));
        var ambiente = new StandardEnvironment();
        ambiente.getPropertySources().replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, variaveis));

        String segredos = esperado.values().stream().distinct()
                .map(nome -> "\"" + nome + "\":\"cofre-" + nome + "\"")
                .collect(Collectors.joining(",", "{", "}"));
        HttpServer vault = vaultDeMentira(segredos);
        // Quando
        try (ConfigurableApplicationContext contexto = new SpringApplicationBuilder(Vazio.class, EllevenCredentialsDTO.class)
                .environment(ambiente)
                .web(WebApplicationType.NONE)
                .run("--spring.profiles.active=vault", "--VAULT_ADDR=http://127.0.0.1:" + vault.getAddress().getPort(),
                        "--VAULT_ROLE_ID=papel", "--VAULT_SECRET_ID=segredo")) {
            // Entao: pelos dois jeitos de ler (@Value e @ConfigurationProperties)
            var binder = Binder.get(contexto.getEnvironment());
            esperado.forEach((propriedade, nome) -> {
                assertThat(contexto.getEnvironment().getProperty(propriedade)).as(propriedade).isEqualTo("cofre-" + nome);
                assertThat(binder.bind(propriedade, String.class).orElse(null)).as(propriedade).isEqualTo("cofre-" + nome);
            });
            var pedido = contexto.getBean(EllevenCredentialsDTO.class).toFormData();
            assertThat(pedido.getFirst("client_id")).isEqualTo("cofre-ELLEVEN_CLIENT_ID");
            assertThat(pedido.getFirst("client_secret")).isEqualTo("cofre-ELLEVEN_CLIENT_SECRET");
        } finally {
            vault.stop(0);
        }
    }

    private static HttpServer vaultDeMentira(String segredos) throws IOException {
        HttpServer vault = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        vault.createContext("/", troca -> {
            String caminho = troca.getRequestURI().getPath();
            troca.getRequestBody().readAllBytes();
            String corpo;
            int status = 200;
            if (caminho.equals("/v1/auth/approle/login")) {
                corpo = "{\"auth\":{\"client_token\":\"token\",\"lease_duration\":3600,\"renewable\":true}}";
            } else if (caminho.startsWith("/v1/sys/internal/ui/mounts/")) {
                corpo = "{\"data\":{\"path\":\"secret/\",\"type\":\"kv\",\"options\":{\"version\":\"2\"}}}";
            } else if (caminho.equals("/v1/secret/data/massivas-service/staging")) {
                corpo = "{\"lease_duration\":0,\"data\":{\"data\":" + segredos + ",\"metadata\":{\"version\":1}}}";
            } else {
                status = 404;
                corpo = "{\"errors\":[]}";
            }
            byte[] bytes = corpo.getBytes(StandardCharsets.UTF_8);
            troca.getResponseHeaders().add("Content-Type", "application/json");
            troca.sendResponseHeaders(status, bytes.length);
            troca.getResponseBody().write(bytes);
            troca.close();
        });
        vault.start();
        return vault;
    }
}
