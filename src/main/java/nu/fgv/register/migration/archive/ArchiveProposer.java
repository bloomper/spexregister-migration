package nu.fgv.register.migration.archive;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import nu.fgv.register.migration.MigrationContext;
import nu.fgv.register.migration.MigrationProperties;
import nu.fgv.register.migration.apps.Apps;
import nu.fgv.register.migration.basedata.BaseDataMapping;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static nu.fgv.register.migration.basedata.BaseDataMapping.normalize;
import static org.springframework.util.StringUtils.hasText;

/**
 * The archive's part of the Spexregister proposal (spexregister-spec, docs/migration.md, 6): reads the sheets, matches
 * them ({@link ArchiveMatcher}) and writes what became of every row to {@code work/archive-*.tsv}, for a person to
 * read and resolve with rules.
 */
@Component
@Slf4j
public class ArchiveProposer {

    private static final String QUERY = """
            { spexAll(includeRetired: true) { id year title revival parent { id } characters { id name } }
              tasks(includeRetired: true) { id name category { name } } }""";

    private final MigrationProperties properties;
    private final Apps apps;

    public ArchiveProposer(final MigrationProperties properties, final Apps apps) {
        this.properties = properties;
        this.apps = apps;
    }

    /** Nothing when {@code ARCHIVE_ROOT} is not set. */
    public Optional<ArchiveMatcher.Result> propose(final MigrationContext context, final BaseDataMapping.Result mapping) throws IOException {
        if (!hasText(properties.archiveRoot())) {
            log.info("ARCHIVE_ROOT is not set: the archive's Poster i Spexet and character sheets are left out");
            return Optional.empty();
        }

        final ArchiveSheets.Contents contents = ArchiveSheets.read(Path.of(properties.archiveRoot()));
        final JsonNode data = apps.publicGraphql(MigrationProperties.SPEXIPEDIA, QUERY, Map.of());
        final List<ArchiveMatcher.SpexInfo> spex = new ArrayList<>();
        final List<ArchiveMatcher.TaskInfo> tasks = new ArrayList<>();

        data.path("spexAll").forEach(s -> {
            final List<ArchiveMatcher.CharacterInfo> characters = new ArrayList<>();

            s.path("characters").forEach(c -> characters.add(new ArchiveMatcher.CharacterInfo(c.path("id").asText(), c.path("name").asText())));
            spex.add(new ArchiveMatcher.SpexInfo(s.path("id").asText(), s.path("year").asText(), s.path("title").asText(),
                    s.path("revival").asBoolean(), s.path("parent").path("id").asText(null), characters));
        });
        data.path("tasks").forEach(t -> tasks.add(new ArchiveMatcher.TaskInfo(t.path("id").asText(), t.path("name").asText(),
                t.path("category").path("name").asText())));

        final Map<String, String> spexRules = new HashMap<>();
        final Map<String, String> taskRules = new HashMap<>();
        final Map<String, String> peopleRules = new HashMap<>();

        rules("archive-spex.tsv").forEach(r -> spexRules.put(r[0], r[1]));
        rules("archive-tasks.tsv").forEach(r -> taskRules.put(normalize(r[0]), r[1]));
        // Only in work/rules/: it names people
        rules("archive-people.tsv").filter(r -> r.length >= 3 && !r[2].isBlank())
                .forEach(r -> peopleRules.put(r[0] + "\t" + normalize(r[1]), r[2]));

        if (!properties.actorTaskId().isBlank() && tasks.stream().noneMatch(t -> t.id().equals(properties.actorTaskId()))) {
            throw new IllegalStateException("Spexipedia has no task " + properties.actorTaskId() + " (migration.actor-task-id)");
        }

        final ArchiveMatcher.Result result = new ArchiveMatcher(spex, tasks, context.getSpexare(), mapping,
                new ArchiveMatcher.Rules(spexRules, taskRules, peopleRules), properties.actorTaskId()).match(contents);

        write("archive-posts.tsv", "path\trow\tpost\tperson\told spexare id\ttask\toutcome", result.posts());
        write("archive-played-by.tsv", "path\trow\tcharacter\tplayed by\told spexare id\tcharacter id\toutcome", result.playedBy());
        write("archive-people.tsv", "folder\tname\told spexare id (or skip)\trows\twhat\twhy\tcandidates", result.people());
        write("archive-tasks.tsv", "spelling\trows\tbecame\tnot matched", result.tasks());
        result.notes().forEach(log::info);
        return Optional.of(result);
    }

    private void write(final String name, final String header, final List<String> lines) throws IOException {
        final Path file = properties.work(name);

        Files.createDirectories(file.getParent());
        Files.write(file, Stream.concat(Stream.of(header), lines.stream()).toList(), StandardCharsets.UTF_8);
    }

    /**
     * The lines of a rule file, split at tabs: {@code work/rules/<name>} when there is one, else the built-in one, else
     * none. Comments, blank lines and the header that the matching {@code work/archive-*.tsv} starts with are left out.
     */
    private Stream<String[]> rules(final String name) throws IOException {
        final Path override = properties.work("rules", name);
        final List<String[]> lines = new ArrayList<>();

        try (InputStream in = Files.exists(override) ? Files.newInputStream(override) : getClass().getResourceAsStream("/rules/" + name)) {
            if (in == null) {
                return Stream.empty();
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                reader.lines()
                        .filter(line -> !line.isBlank() && !line.startsWith("#") && !line.startsWith("folder\t") && !line.startsWith("spelling\t"))
                        .map(line -> line.split("\t", -1))
                        .filter(parts -> parts.length >= 2 && !parts[1].isBlank())
                        .map(parts -> {
                            for (int i = 0; i < parts.length; i++) {
                                parts[i] = parts[i].strip();
                            }
                            return parts;
                        })
                        .forEach(lines::add);
            }
        }
        return lines.stream();
    }
}
