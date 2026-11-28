package nu.fgv.register.migration.basedata;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import nu.fgv.register.migration.MigrationContext;
import nu.fgv.register.migration.MigrationProperties;
import nu.fgv.register.migration.apps.Apps;
import nu.fgv.register.migration.model.Spex;
import nu.fgv.register.migration.model.Task;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Maps the old database's spex, revivals and tasks to Spexipedia's, which own them (spexregister-spec,
 * docs/migration.md, 2): a spex by year and title, a revival by its parent and year, a task by its category and name,
 * ignoring case, diacritics and spacing. {@code rules/spex.tsv} and {@code rules/tasks.tsv} (old id, Spexipedia id) say
 * what the names cannot; a file of the same name in {@code work/rules/} replaces the built-in one.
 */
@Component
@Slf4j
public class BaseDataMapping {

    private static final String SPEX_QUERY = """
            { spexAll(includeRetired: true) { id year title revival retired category { name } parent { id } } }""";
    private static final String TASK_QUERY = """
            { tasks(includeRetired: true) { id name retired category { name } } }""";

    private final MigrationProperties properties;
    private final Apps apps;

    public BaseDataMapping(final MigrationProperties properties, final Apps apps) {
        this.properties = properties;
        this.apps = apps;
    }

    /**
     * @param spex  Spexipedia's id of each old spex or revival id that could be mapped
     * @param tasks Spexipedia's id of each old task id that could be mapped
     * @param lines the mapping, for a person to read: kind, old id, old name, Spexipedia id, Spexipedia name, how
     */
    public record Result(Map<Long, String> spex, Map<Long, String> tasks, List<String> lines) {
    }

    public Result map(final MigrationContext context) throws IOException {
        final JsonNode spexipediaSpex = apps.publicGraphql(MigrationProperties.SPEXIPEDIA, SPEX_QUERY, Map.of()).path("spexAll");
        final JsonNode spexipediaTasks = apps.publicGraphql(MigrationProperties.SPEXIPEDIA, TASK_QUERY, Map.of()).path("tasks");
        final Map<Long, String> spexRules = rules("spex.tsv");
        final Map<Long, String> taskRules = rules("tasks.tsv");
        final Map<String, JsonNode> spexById = new HashMap<>();
        final Map<String, List<JsonNode>> originalsByKey = new HashMap<>();
        final Map<String, List<JsonNode>> revivalsByKey = new HashMap<>();
        final Map<String, String> titleById = new HashMap<>();
        final List<String> lines = new ArrayList<>();
        final Map<Long, String> spex = new LinkedHashMap<>();
        final Map<Long, String> tasks = new LinkedHashMap<>();

        spexipediaSpex.forEach(s -> {
            spexById.put(s.path("id").asText(), s);
            titleById.put(s.path("id").asText(), s.path("year").asText() + " " + s.path("title").asText());
            if (s.path("revival").asBoolean()) {
                revivalsByKey.computeIfAbsent(s.path("parent").path("id").asText() + "|" + s.path("year").asText(), k -> new ArrayList<>()).add(s);
            } else {
                originalsByKey.computeIfAbsent(s.path("year").asText() + "|" + normalize(s.path("title").asText()), k -> new ArrayList<>()).add(s);
            }
        });

        // Originals first, so that revivals find their parent
        final List<Spex> ordered = context.getSpex().stream().sorted((a, b) -> Boolean.compare(a.isRevival(), b.isRevival())).toList();

        for (final Spex old : ordered) {
            final String label = old.getYear() + " " + old.getDetails().getTitle() + (old.isRevival() ? " (revival of " + old.getParent().getYear() + ")" : "");
            String id = spexRules.get(old.getId());
            String how = id == null ? null : "rule";

            if (id == null && !old.isRevival()) {
                id = single(originalsByKey.get(old.getYear() + "|" + normalize(old.getDetails().getTitle())));
                how = id == null ? null : "year and title";
            }
            if (id == null && old.isRevival() && spex.containsKey(old.getParent().getId())) {
                id = single(revivalsByKey.get(spex.get(old.getParent().getId()) + "|" + old.getYear()));
                how = id == null ? null : "parent and year";
            }
            if (id != null && !spexById.containsKey(id)) {
                log.warn("rules/spex.tsv names {} for spex {}, which Spexipedia does not have", id, old.getId());
                id = null;
                how = null;
            }
            if (id != null) {
                spex.put(old.getId(), id);
            }
            lines.add(String.join("\t", "spex", Long.toString(old.getId()), label, Objects.requireNonNullElse(id, ""),
                    id == null ? "" : titleById.get(id), Objects.requireNonNullElse(how, "none")));
        }

        final Map<String, List<JsonNode>> tasksByKey = new HashMap<>();
        final Map<String, List<JsonNode>> tasksByName = new HashMap<>();
        final Map<String, String> taskLabelById = new HashMap<>();

        spexipediaTasks.forEach(t -> {
            final String name = normalize(t.path("name").asText());

            taskLabelById.put(t.path("id").asText(), t.path("category").path("name").asText() + " / " + t.path("name").asText());
            tasksByKey.computeIfAbsent(normalize(t.path("category").path("name").asText()) + "|" + name, k -> new ArrayList<>()).add(t);
            tasksByName.computeIfAbsent(name, k -> new ArrayList<>()).add(t);
        });
        for (final Task old : context.getTasks()) {
            final String category = old.getCategory() == null ? "" : old.getCategory().getName();
            String id = taskRules.get(old.getId());
            String how = id == null ? null : "rule";

            if (id == null) {
                id = single(tasksByKey.get(normalize(category) + "|" + normalize(old.getName())));
                how = id == null ? null : "category and name";
            }
            if (id == null) {
                id = single(tasksByName.get(normalize(old.getName())));
                how = id == null ? null : "name only";
            }
            if (id != null && !taskLabelById.containsKey(id)) {
                log.warn("rules/tasks.tsv names {} for task {}, which Spexipedia does not have", id, old.getId());
                id = null;
                how = null;
            }
            if (id != null) {
                tasks.put(old.getId(), id);
            }
            lines.add(String.join("\t", "task", Long.toString(old.getId()), category + " / " + old.getName(),
                    Objects.requireNonNullElse(id, ""), id == null ? "" : taskLabelById.get(id), Objects.requireNonNullElse(how, "none")));
        }

        return new Result(spex, tasks, lines);
    }

    /** Writes the mapping to {@code work/mapping.tsv}; returns the old spex and tasks in use that map to nothing. */
    public List<String> save(final Result result, final MigrationContext context) throws IOException {
        final Path file = properties.work("mapping.tsv");
        final Set<Long> usedSpex = new TreeSet<>();
        final Set<Long> usedTasks = new TreeSet<>();
        final List<String> unmapped = new ArrayList<>();

        Files.createDirectories(file.getParent());
        Files.write(file, concat("kind\told id\told name\tspexipedia id\tspexipedia name\thow", result.lines()), StandardCharsets.UTF_8);
        context.getSpexare().forEach(s -> s.getActivities().forEach(a -> {
            if (a.getSpexActivity() != null) {
                usedSpex.add(a.getSpexActivity().getSpex().getId());
            }
            a.getTaskActivities().forEach(ta -> usedTasks.add(ta.getTask().getId()));
        }));
        usedSpex.stream().filter(id -> !result.spex().containsKey(id)).forEach(id -> unmapped.add("spex " + id));
        usedTasks.stream().filter(id -> !result.tasks().containsKey(id)).forEach(id -> unmapped.add("task " + id));
        log.info("Wrote {}: {} of {} spex and {} of {} tasks mapped", file, result.spex().size(), context.getSpex().size(),
                result.tasks().size(), context.getTasks().size());
        return unmapped;
    }

    /** Lowercase, without diacritics, punctuation or spacing: "Gustaf E:son Vasa" → "gustafesonvasa". */
    public static String normalize(final String text) {
        if (text == null) {
            return "";
        }

        final String folded = text.toLowerCase(Locale.ROOT).replace("æ", "ae").replace("ø", "o").replace("ß", "ss");

        return Normalizer.normalize(folded, Normalizer.Form.NFD).replaceAll("\\p{M}", "").replaceAll("[^\\p{Alnum}]", "");
    }

    private static String single(final List<JsonNode> candidates) {
        return candidates != null && candidates.size() == 1 ? candidates.getFirst().path("id").asText() : null;
    }

    private Map<Long, String> rules(final String name) throws IOException {
        final Path override = properties.work("rules", name);
        final Map<Long, String> rules = new HashMap<>();

        try (InputStream in = Files.exists(override) ? Files.newInputStream(override) : getClass().getResourceAsStream("/rules/" + name);
             BufferedReader reader = new BufferedReader(new InputStreamReader(Objects.requireNonNull(in, name), StandardCharsets.UTF_8))) {
            reader.lines()
                    .filter(line -> !line.isBlank() && !line.startsWith("#"))
                    .map(line -> line.split("\t"))
                    .filter(parts -> parts.length >= 2)
                    .forEach(parts -> rules.put(Long.parseLong(parts[0].strip()), parts[1].strip()));
        }
        return rules;
    }

    private static List<String> concat(final String header, final List<String> lines) {
        return java.util.stream.Stream.concat(java.util.stream.Stream.of(header), lines.stream()).collect(Collectors.toList());
    }
}
