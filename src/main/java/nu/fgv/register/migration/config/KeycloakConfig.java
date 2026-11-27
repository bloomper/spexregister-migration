package nu.fgv.register.migration.config;

import nu.fgv.register.migration.MigrationProperties;
import org.keycloak.OAuth2Constants;
import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.KeycloakBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

/**
 * Keycloak's admin API, as {@code fgv-admin}, for the users' accounts. Only {@code apply spexregister} uses it, so it is
 * made when first needed.
 */
@Configuration
public class KeycloakConfig {

    @Bean
    @Lazy
    public Keycloak keycloakAdminClient(final MigrationProperties properties) {
        final MigrationProperties.Keycloak keycloak = properties.keycloak();

        return KeycloakBuilder.builder()
                .grantType(OAuth2Constants.CLIENT_CREDENTIALS)
                .serverUrl(keycloak.url())
                .realm(keycloak.realm())
                .clientId(keycloak.adminClientId())
                .clientSecret(keycloak.adminClientSecret())
                .build();
    }
}
