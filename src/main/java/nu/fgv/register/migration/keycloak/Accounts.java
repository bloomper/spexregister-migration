package nu.fgv.register.migration.keycloak;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.ws.rs.core.Response;
import lombok.extern.slf4j.Slf4j;
import nu.fgv.register.migration.MigrationProperties;
import nu.fgv.register.migration.apps.Applier;
import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.resource.RealmResource;
import org.keycloak.admin.client.resource.UserResource;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.CredentialRepresentation;
import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The Keycloak accounts of Spexregister 1.x's users, made before their {@code USER} records are sent: with the legacy
 * password hash ({@code legacy-fgv}), Spexregister's client roles, or the pending-approval group for users who were
 * waiting. An account that is already there (same username or email) is used as it is, so {@code apply} can be run
 * again.
 */
@Component
@Slf4j
public class Accounts implements Applier.Preparer {

    private final Keycloak keycloak;
    private final MigrationProperties.Keycloak settings;
    private final ObjectMapper objectMapper;
    private String clientId;
    private String pendingGroupId;

    public Accounts(@Lazy final Keycloak keycloak, final MigrationProperties properties, final ObjectMapper objectMapper) {
        this.keycloak = keycloak;
        this.settings = properties.keycloak();
        this.objectMapper = objectMapper;
    }

    /** Users get the subject of their account instead of {@code account}; other records go as they are. */
    @Override
    public Applier.Prepared prepare(final String list, final Map<String, Object> record, final boolean dryRun) {
        if (!"users".equals(list)) {
            return Applier.Prepared.send(record);
        }

        @SuppressWarnings("unchecked") final Map<String, Object> account = (Map<String, Object>) record.get("account");
        final Optional<String> existing = find(account);
        final String externalId;

        if (existing.isPresent()) {
            externalId = existing.get();
        } else if (dryRun) {
            return Applier.Prepared.waiting("the Keycloak account is made by apply");
        } else {
            externalId = create(account);
        }

        final Map<String, Object> sent = new LinkedHashMap<>(record);

        sent.remove("account");
        sent.put("externalId", externalId);
        return Applier.Prepared.send(sent);
    }

    private Optional<String> find(final Map<String, Object> account) {
        final List<UserRepresentation> found = account.containsKey("email")
                ? realm().users().searchByEmail((String) account.get("email"), true)
                : realm().users().searchByUsername((String) account.get("username"), true);

        return found.stream().findFirst().map(UserRepresentation::getId);
    }

    private String create(final Map<String, Object> account) {
        final UserRepresentation user = new UserRepresentation();
        final CredentialRepresentation credential = new CredentialRepresentation();

        if (account.containsKey("email")) {
            user.setEmail((String) account.get("email"));
        } else {
            user.setUsername((String) account.get("username"));
        }
        user.setFirstName((String) account.get("firstName"));
        user.setLastName((String) account.get("lastName"));
        user.setEnabled(Boolean.TRUE.equals(account.get("enabled")));
        try {
            credential.setCredentialData(objectMapper.writeValueAsString(Map.of("algorithm", "legacy-fgv", "hashIterations", 20)));
            credential.setSecretData(objectMapper.writeValueAsString(Map.of(
                    "value", account.get("passwordHash"),
                    "salt", Base64.getEncoder().encodeToString(((String) account.get("passwordSalt")).getBytes(StandardCharsets.US_ASCII)))));
        } catch (final JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        credential.setType(CredentialRepresentation.PASSWORD);
        credential.setTemporary(false);
        user.setCredentials(List.of(credential));

        try (Response response = realm().users().create(user)) {
            if (response.getStatus() != 201) {
                throw new IllegalStateException("Keycloak did not create the account %s (HTTP %d)".formatted(label(account), response.getStatus()));
            }

            final String path = response.getLocation().getPath();
            final String externalId = path.substring(path.lastIndexOf('/') + 1);

            try {
                final UserResource created = realm().users().get(externalId);

                if (Boolean.TRUE.equals(account.get("pending"))) {
                    created.joinGroup(pendingGroupId());
                } else {
                    @SuppressWarnings("unchecked") final List<String> roles = (List<String>) account.get("roles");

                    created.roles().clientLevel(clientId()).add(roles.stream().map(this::role).toList());
                }
            } catch (final RuntimeException e) {
                realm().users().delete(externalId).close();
                throw new IllegalStateException("Could not give the account %s its roles".formatted(label(account)), e);
            }
            return externalId;
        }
    }

    private static String label(final Map<String, Object> account) {
        return String.valueOf(account.getOrDefault("email", account.get("username")));
    }

    private RealmResource realm() {
        return keycloak.realm(settings.realm());
    }

    private synchronized String clientId() {
        if (clientId == null) {
            clientId = realm().clients().findByClientId(settings.clientId()).stream()
                    .filter(c -> c.getClientId().equals(settings.clientId()))
                    .findFirst()
                    .map(ClientRepresentation::getId)
                    .orElseThrow(() -> new IllegalStateException("Keycloak has no client " + settings.clientId()));
        }
        return clientId;
    }

    private synchronized String pendingGroupId() {
        if (pendingGroupId == null) {
            pendingGroupId = realm().getGroupByPath("/" + settings.pendingApprovalGroup()).getId();
        }
        return pendingGroupId;
    }

    private RoleRepresentation role(final String name) {
        return realm().clients().get(clientId()).roles().get(name).toRepresentation();
    }
}
