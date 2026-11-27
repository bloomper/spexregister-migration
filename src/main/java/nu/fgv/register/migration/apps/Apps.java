package nu.fgv.register.migration.apps;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import nu.fgv.register.migration.MigrationProperties;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;

/**
 * Calls the applications' GraphQL and import file APIs as the service account {@code fgv-spexregister-migration}, or
 * anonymously for Spexipedia's public reads.
 */
@Component
public class Apps {

    private final MigrationProperties properties;
    private final ObjectMapper objectMapper;
    private final RestClient rest = RestClient.create();
    private String token;
    private Instant tokenExpires = Instant.EPOCH;

    public Apps(final MigrationProperties properties, final ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    /** The answer's {@code data}, as the service account; GraphQL errors throw. */
    public JsonNode graphql(final String app, final String query, final Map<String, Object> variables) {
        return graphql(app, query, variables, true);
    }

    /** The answer's {@code data}, without a token, for public queries. */
    public JsonNode publicGraphql(final String app, final String query, final Map<String, Object> variables) {
        return graphql(app, query, variables, false);
    }

    private JsonNode graphql(final String app, final String query, final Map<String, Object> variables, final boolean authenticated) {
        final byte[] body;

        try {
            body = objectMapper.writeValueAsBytes(Map.of("query", query, "variables", variables));
        } catch (final IOException e) {
            throw new IllegalStateException(e);
        }

        RestClient.RequestBodySpec request = rest.post().uri(api(app) + "/api/graphql").contentType(MediaType.APPLICATION_JSON);

        if (authenticated) {
            request = request.header("Authorization", "Bearer " + token());
        }

        // As bytes, so the request has a Content-Length rather than a chunked body
        final JsonNode response = request.body(body).retrieve().body(JsonNode.class);

        if (response == null || response.has("errors") && !response.path("errors").isEmpty()) {
            throw new IllegalStateException(app + " answered with errors: " + (response == null ? "nothing" : response.path("errors")));
        }
        return response.path("data");
    }

    /** Uploads a file unless the application already holds it; returns whether it was sent. */
    public boolean upload(final String app, final String sha256, final Path file) throws IOException {
        final String uri = api(app) + "/api/import/files/" + sha256;
        final HttpStatusCode head = rest.head().uri(uri).header("Authorization", "Bearer " + token())
                .exchange((request, response) -> response.getStatusCode());

        if (head.is2xxSuccessful()) {
            return false;
        }

        final long size = Files.size(file);

        try (InputStream in = Files.newInputStream(file)) {
            rest.put().uri(uri).header("Authorization", "Bearer " + token())
                    .contentType(MediaType.APPLICATION_OCTET_STREAM)
                    .contentLength(size)
                    .body(in::transferTo)
                    .retrieve()
                    .toBodilessEntity();
        }
        return true;
    }

    private String api(final String app) {
        final String url = properties.apps().get(app);

        if (url == null) {
            throw new IllegalArgumentException("No API address for " + app + " in migration.apps");
        }
        return url.replaceAll("/+$", "");
    }

    private synchronized String token() {
        if (token != null && Instant.now().isBefore(tokenExpires)) {
            return token;
        }

        final MultiValueMap<String, String> form = new LinkedMultiValueMap<>();

        form.add("grant_type", "client_credentials");
        form.add("client_id", properties.clientId());
        form.add("client_secret", properties.clientSecret());

        final JsonNode response = rest.post().uri(properties.tokenUrl())
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(JsonNode.class);

        if (response == null || response.path("access_token").asText("").isEmpty()) {
            throw new IllegalStateException("Keycloak gave no token for " + properties.clientId());
        }
        token = response.path("access_token").asText();
        // A minute's margin, so a batch never starts with a token about to expire
        tokenExpires = Instant.now().plusSeconds(Math.max(30, response.path("expires_in").asInt(300) - 60));
        return token;
    }
}
