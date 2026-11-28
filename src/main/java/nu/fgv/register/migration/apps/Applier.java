package nu.fgv.register.migration.apps;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import lombok.extern.slf4j.Slf4j;
import nu.fgv.register.migration.MigrationProperties;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Sends a proposal through its application's import API, in batches of whole groups, and keeps the ids the application
 * gave each source key in {@code work/ids/<app>.json}, for references from other proposals.
 */
@Component
@Slf4j
public class Applier {

    private static final String BATCH = """
            mutation($input: ImportBatchInput!, $dryRun: Boolean!) { importBatch(input: $input, dryRun: $dryRun) {
                created updated unchanged kept failed items { kind sourceKey id outcome message warnings }
            } }""";
    private static final String REF = "ref:";

    private final MigrationProperties properties;
    private final Apps apps;
    private final ObjectMapper objectMapper;
    private final Map<String, Map<String, String>> idCache = new HashMap<>();

    public Applier(final MigrationProperties properties, final Apps apps, final ObjectMapper objectMapper) {
        this.properties = properties;
        this.apps = apps;
        this.objectMapper = objectMapper;
    }

    /**
     * Turns a record into what is sent, or says why it waits. The record is the one in the proposal, with notes and
     * references already resolved.
     */
    @FunctionalInterface
    public interface Preparer {

        Prepared prepare(String list, Map<String, Object> record, boolean dryRun);

        Preparer NONE = (list, record, dryRun) -> Prepared.send(record);
    }

    /**
     * @param record  what to send, or null when it waits
     * @param waiting why it waits
     */
    public record Prepared(Map<String, Object> record, String waiting) {

        public static Prepared send(final Map<String, Object> record) {
            return new Prepared(record, null);
        }

        public static Prepared waiting(final String reason) {
            return new Prepared(null, reason);
        }
    }

    public Proposal load(final String name) {
        final Path file = properties.work("proposals", name + ".json");

        if (!Files.exists(file)) {
            throw new IllegalStateException("No proposal " + file + ": run propose first");
        }
        try {
            return objectMapper.readValue(file.toFile(), Proposal.class);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void save(final Proposal proposal) throws IOException {
        final Path file = properties.work("proposals", proposal.name() + ".json");

        Files.createDirectories(file.getParent());
        objectMapper.writer().with(SerializationFeature.INDENT_OUTPUT).writeValue(file.toFile(), proposal);
        log.info("Wrote {}: {} records in {} groups, {} files", file, proposal.recordCount(), proposal.groups().size(), proposal.files().size());
        proposal.notes().forEach(note -> log.warn("Look at: {}", note));
    }

    /** The totals by outcome. */
    public Map<String, Integer> apply(final String name, final boolean dryRun, final Preparer preparer) throws IOException {
        final Proposal proposal = load(name);
        final Map<String, String> ids = ids(proposal.app());
        final Map<String, Integer> totals = new TreeMap<>();
        final List<Map<String, Object>> results = new ArrayList<>();
        final Set<String> uploaded = new HashSet<>();
        final List<List<Proposal.Group>> batches = batches(proposal);

        log.info("{} {} to {}: {} records in {} batches", dryRun ? "Trying" : "Applying", name, proposal.app(),
                proposal.recordCount(), batches.size());
        for (int b = 0; b < batches.size(); b++) {
            final Map<String, List<Object>> input = new LinkedHashMap<>();

            for (final Proposal.Group group : batches.get(b)) {
                group.records().forEach((list, records) -> {
                    for (final Map<String, Object> record : records) {
                        if (Boolean.TRUE.equals(record.get("_skip"))) {
                            continue;
                        }

                        final List<String> missing = new ArrayList<>();
                        @SuppressWarnings("unchecked") final Map<String, Object> resolved = (Map<String, Object>) resolve(record, missing);

                        if (!missing.isEmpty()) {
                            results.add(result(list, record, "not applied yet: " + String.join(", ", missing)));
                            totals.merge("waiting", 1, Integer::sum);
                            continue;
                        }

                        final Prepared prepared = preparer.prepare(list, resolved, dryRun);

                        if (prepared.record() == null) {
                            results.add(result(list, record, prepared.waiting()));
                            totals.merge("waiting", 1, Integer::sum);
                        } else {
                            input.computeIfAbsent(list, l -> new ArrayList<>()).add(prepared.record());
                        }
                    }
                });
            }
            if (input.isEmpty()) {
                continue;
            }
            upload(proposal, input, uploaded);

            final JsonNode result = apps.graphql(proposal.app(), BATCH, Map.of("input", input, "dryRun", dryRun)).path("importBatch");

            for (final JsonNode item : result.path("items")) {
                final String outcome = item.path("outcome").asText();

                totals.merge(outcome.toLowerCase(Locale.ROOT), 1, Integer::sum);
                if (!dryRun && !item.path("id").isNull() && !"FAILED".equals(outcome)) {
                    ids.put(item.path("sourceKey").asText(), item.path("id").asText());
                }
                if (!"UNCHANGED".equals(outcome) || !item.path("warnings").isEmpty()) {
                    results.add(objectMapper.convertValue(item, new TypeReference<Map<String, Object>>() {
                    }));
                }
            }
            log.info("Batch {} of {}: {}", b + 1, batches.size(), totals);
            if (!dryRun) {
                saveIds(proposal.app(), ids);
            }
        }

        final Path out = properties.work("results", name + (dryRun ? "-dry-run" : "") + ".json");

        Files.createDirectories(out.getParent());
        objectMapper.writer().with(SerializationFeature.INDENT_OUTPUT).writeValue(out.toFile(),
                Map.of("proposal", name, "app", proposal.app(), "dryRun", dryRun, "totals", totals, "items", results));
        log.info("{}: {}; details in {}", name, totals, out);
        return totals;
    }

    public int forget(final String app, final String sourcePrefix) {
        final int removed = apps.graphql(app, "mutation($p: String!) { importForget(sourcePrefix: $p) }", Map.of("p", sourcePrefix))
                .path("importForget").asInt();
        final Map<String, String> ids = ids(app);

        ids.keySet().removeIf(key -> key.startsWith(sourcePrefix));
        saveIds(app, ids);
        return removed;
    }

    /** The ids an application gave the source keys of earlier applies. */
    public Map<String, String> ids(final String app) {
        return idCache.computeIfAbsent(app, a -> {
            final Path file = properties.work("ids", a + ".json");

            try {
                return Files.exists(file) ? new TreeMap<>(objectMapper.readValue(file.toFile(), new TypeReference<Map<String, String>>() {
                })) : new TreeMap<>();
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    /** Whole groups per batch, up to the batch size; a group larger than that goes alone. */
    private List<List<Proposal.Group>> batches(final Proposal proposal) {
        final List<List<Proposal.Group>> batches = new ArrayList<>();
        List<Proposal.Group> current = new ArrayList<>();
        int size = 0;

        for (final Proposal.Group group : proposal.groups()) {
            if (Boolean.TRUE.equals(group.skip())) {
                continue;
            }

            final int n = group.records().values().stream().mapToInt(List::size).sum();

            if (size > 0 && size + n > properties.batchSize()) {
                batches.add(current);
                current = new ArrayList<>();
                size = 0;
            }
            current.add(group);
            size += n;
        }
        if (!current.isEmpty()) {
            batches.add(current);
        }
        return batches;
    }

    /** The record without notes, with references to other applications' records replaced by their ids. */
    private Object resolve(final Object value, final List<String> missing) {
        if (value instanceof Map<?, ?> map) {
            final Map<String, Object> out = new LinkedHashMap<>();

            map.forEach((key, v) -> {
                if (!String.valueOf(key).startsWith("_")) {
                    out.put(String.valueOf(key), resolve(v, missing));
                }
            });
            return out;
        }
        if (value instanceof List<?> list) {
            return list.stream().map(v -> resolve(v, missing)).toList();
        }
        if (value instanceof String text && text.startsWith(REF)) {
            final String[] parts = text.substring(REF.length()).split(":", 2);
            final Optional<String> id = Optional.ofNullable(ids(parts[0]).get(parts[1]));

            if (id.isEmpty()) {
                missing.add(text);
            }
            return id.orElse(null);
        }
        return value;
    }

    private void upload(final Proposal proposal, final Object input, final Set<String> uploaded) throws IOException {
        final Set<String> needed = new HashSet<>();

        collectFiles(input, needed);
        needed.removeAll(uploaded);
        for (final String sha : needed) {
            final String path = proposal.files().get(sha);

            if (path == null) {
                throw new IllegalStateException("The proposal names no file for " + sha);
            }
            apps.upload(proposal.app(), sha, properties.work(path));
            uploaded.add(sha);
        }
        if (!needed.isEmpty()) {
            log.info("Uploaded or found {} files", needed.size());
        }
    }

    private static void collectFiles(final Object value, final Set<String> into) {
        if (value instanceof Map<?, ?> map) {
            if (map.get("sha256") instanceof String sha) {
                into.add(sha);
            }
            map.values().forEach(v -> collectFiles(v, into));
        } else if (value instanceof List<?> list) {
            list.forEach(v -> collectFiles(v, into));
        }
    }

    private static Map<String, Object> result(final String list, final Map<String, Object> record, final String message) {
        final Map<String, Object> map = new LinkedHashMap<>();

        map.put("kind", list);
        map.put("sourceKey", record.get("sourceKey"));
        map.put("outcome", "WAITING");
        map.put("message", message);
        return map;
    }

    private void saveIds(final String app, final Map<String, String> ids) {
        final Path file = properties.work("ids", app + ".json");

        try {
            Files.createDirectories(file.getParent());
            objectMapper.writer().with(SerializationFeature.INDENT_OUTPUT).writeValue(file.toFile(), ids);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
