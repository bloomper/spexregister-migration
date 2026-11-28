package nu.fgv.register.migration;

import lombok.extern.slf4j.Slf4j;
import nu.fgv.register.migration.apps.Applier;
import nu.fgv.register.migration.basedata.BaseDataMapping;
import nu.fgv.register.migration.keycloak.Accounts;
import nu.fgv.register.migration.propose.MedlemskapProposer;
import nu.fgv.register.migration.propose.SpexregisterProposer;
import nu.fgv.register.migration.reader.Reader;
import nu.fgv.register.migration.util.NotificationSuspender;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds Spexregister's first database, and Medlemskap's first FGV memberships, from Spexregister 1.x, through the
 * applications' import APIs (spexregister-spec, docs/migration.md).
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@Slf4j
public class MigrationApplication {

    static final String USAGE = """
            Usage:
              map                           match the old spex, revivals and tasks to Spexipedia's (work/mapping.tsv)
              propose                       write work/proposals/spexregister.json and medlemskap.json
              try <app>                     send a proposal as a dry run (work/results/<app>-dry-run.json)
              apply <app>                   send a proposal (work/results/<app>.json, work/ids/<app>.json)
              check                         the old database's counts against what was applied (work/check.md)
              forget <app> <source prefix>  remove what an import made and nobody has changed
            Apps: spexregister, then medlemskap (it refers to the spexare Spexregister made).""";

    static void main(final String[] args) {
        System.exit(SpringApplication.exit(SpringApplication.run(MigrationApplication.class, args)));
    }

    @Bean
    CommandLineRunner run(final List<Reader> readers, final BaseDataMapping mapping, final SpexregisterProposer spexregister,
                          final MedlemskapProposer medlemskap, final Applier applier, final Accounts accounts,
                          final NotificationSuspender notificationSuspender, final MigrationProperties properties) {
        return args -> {
            final String command = args.length == 0 ? "" : args[0];

            switch (command) {
                case "map" -> {
                    final MigrationContext context = read(readers);
                    final List<String> unmapped = mapping.save(mapping.map(context), context);

                    unmapped.forEach(u -> log.warn("In use but mapped to nothing: {}", u));
                }
                case "propose" -> {
                    final MigrationContext context = read(readers);
                    final BaseDataMapping.Result result = mapping.map(context);
                    final List<String> unmapped = mapping.save(result, context);

                    if (!unmapped.isEmpty()) {
                        unmapped.forEach(u -> log.error("In use but mapped to nothing: {}", u));
                        throw new IllegalStateException("Map every spex and task in use first (rules/spex.tsv, rules/tasks.tsv in work/rules/)");
                    }
                    applier.save(spexregister.propose(context, result));
                    applier.save(medlemskap.propose(context));
                }
                case "try", "apply" -> {
                    if (args.length != 2) {
                        throw new IllegalArgumentException(USAGE);
                    }

                    final boolean dryRun = "try".equals(command);

                    switch (args[1]) {
                        case SpexregisterProposer.NAME -> {
                            if (dryRun) {
                                applier.apply(SpexregisterProposer.NAME, true, accounts);
                            } else {
                                // Nobody is emailed about the accounts the migration makes
                                notificationSuspender.requireRole();
                                try (NotificationSuspender.Suspension ignored = notificationSuspender.suspend()) {
                                    applier.apply(SpexregisterProposer.NAME, false, accounts);
                                }
                            }
                        }
                        case MedlemskapProposer.NAME -> applier.apply(MedlemskapProposer.NAME, dryRun, Applier.Preparer.NONE);
                        default -> throw new IllegalArgumentException("No proposal " + args[1] + "\n" + USAGE);
                    }
                }
                case "check" -> check(read(readers), applier, properties);
                case "forget" -> {
                    if (args.length != 3 || args[2].isBlank()) {
                        throw new IllegalArgumentException(USAGE);
                    }
                    log.info("Removed {}", applier.forget(args[1], args[2]));
                }
                default -> System.err.println(USAGE);
            }
        };
    }

    private static MigrationContext read(final List<Reader> readers) {
        final MigrationContext context = new MigrationContext();

        // In the order the readers depend on each other
        readers.stream()
                .sorted(java.util.Comparator.comparingInt(Reader::order))
                .forEach(reader -> reader.read(context));
        log.info("Read {} spexare, {} users, {} tags, {} news, {} spex, {} tasks from Spexregister 1.x",
                context.getSpexare().size(), context.getUsers().size(), context.getTags().size(), context.getNews().size(),
                context.getSpex().size(), context.getTasks().size());
        return context;
    }

    /** What the old database holds per kind against the ids the applications gave (work/ids/). */
    private static void check(final MigrationContext context, final Applier applier, final MigrationProperties properties)
            throws java.io.IOException {
        final Map<String, String> spexregisterIds = applier.ids(MigrationProperties.SPEXREGISTER);
        final Map<String, String> medlemskapIds = applier.ids(MigrationProperties.MEDLEMSKAP);
        final Map<String, long[]> counts = new LinkedHashMap<>();

        counts.put("tag", new long[]{context.getTags().size(), count(spexregisterIds, "tag")});
        counts.put("spexare", new long[]{context.getSpexare().size(), count(spexregisterIds, "spexare")});
        counts.put("news", new long[]{context.getNews().size(), count(spexregisterIds, "news")});
        counts.put("user", new long[]{context.getUsers().size(), count(spexregisterIds, "user")});
        counts.put("task activity", new long[]{context.getSpexare().stream().flatMap(s -> s.getActivities().stream())
                .mapToLong(a -> a.getTaskActivities().isEmpty() ? 0 : a.getTaskActivities().size()).sum(), count(spexregisterIds, "task-activity")});
        counts.put("FGV membership (spexare, year)", new long[]{context.getSpexare().stream()
                .mapToLong(s -> s.getMemberships().stream().filter(m -> properties.isInternal(m.getType().getId())).map(m -> m.getYear().strip()).distinct().count())
                .sum(), medlemskapIds.size()});

        final StringBuilder report = new StringBuilder("""
                # Check

                | Kind | Spexregister 1.x | Applied |
                |------|------------------|---------|
                """);

        counts.forEach((kind, n) -> report.append("| %s | %d | %d |%n".formatted(kind, n[0], n[1])));
        report.append("| archive activity (work/archive-posts.tsv, work/archive-played-by.tsv) | | %d |%n"
                .formatted(spexregisterIds.keySet().stream().filter(key -> key.startsWith("archive:")).count()));
        report.append("""

                Then compare Spexregister's FGV memberships with Medlemskap's: Spexregister's `medlemskapFgvMemberships`
                (the `MEMBERSHIP` role) against Medlemskap's list of members per year, after Spexregister has pulled
                Medlemskap's feed (Admin → Maintenance).
                """);

        final Path file = properties.work("check.md");

        Files.createDirectories(file.getParent());
        Files.writeString(file, report);
        log.info("Wrote {}:\n{}", file, report);
    }

    private static long count(final Map<String, String> ids, final String kind) {
        final String prefix = "spexregister1:" + kind + ":";

        return ids.keySet().stream().filter(key -> key.startsWith(prefix)).count();
    }
}
