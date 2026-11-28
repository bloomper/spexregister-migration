package nu.fgv.register.migration.archive;

import nu.fgv.register.migration.basedata.BaseDataMapping;
import nu.fgv.register.migration.model.Activity;
import nu.fgv.register.migration.model.Actor;
import nu.fgv.register.migration.model.Spexare;
import nu.fgv.register.migration.model.TaskActivity;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static nu.fgv.register.migration.basedata.BaseDataMapping.normalize;

/**
 * Matches the archive's Poster i Spexet rows and characters' actors to the old database's spexare and to Spexipedia's
 * spex, tasks and characters (spexregister-spec, docs/migration.md, 6). Only what matches is proposed; the rest is
 * listed for a person to resolve with rules.
 * <ul>
 *     <li>A spex folder {@code <year> <title>} is Spexipedia's original of that year and title, or the only original of
 *     that year, or what {@code rules/archive-spex.tsv} says.</li>
 *     <li>A task is what {@code rules/archive-tasks.tsv} says for the spelling, else Spexipedia's task of that name.
 *     A name several categories have (an instrument) is the one in the orchestra the old database has in the spex.</li>
 *     <li>A person is a spexare whose nickname or full name, else first name or first name and initial, is the name:
 *     first among those the old database has in the spex (for an actor: its actors there), then in the spex of the
 *     two years around it. Exactly one must match. {@code work/rules/archive-people.tsv} says the rest.</li>
 *     <li>A row the old database already has (spexare, spex, task) gives nothing new. An actor the old database has
 *     gets the character on its actor; one it does not have gets an actor of {@code actorTaskId}, vocal
 *     {@code UNKNOWN}.</li>
 * </ul>
 */
public final class ArchiveMatcher {

    public static final String KEY_PREFIX = "archive:";
    static final String UNKNOWN_VOCAL = "UNKNOWN";
    private static final Pattern FOLDER = Pattern.compile("((?:19|20)\\d\\d) (.+)");
    private static final Pattern YEAR = Pattern.compile("(?:19|20)\\d\\d");
    private static final Pattern UUID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final int NEIGHBOUR_YEARS = 2;
    private static final int HINTS = 8;

    public record SpexInfo(String id, String year, String title, boolean revival, String parentId, List<CharacterInfo> characters) {
    }

    public record CharacterInfo(String id, String name) {
    }

    public record TaskInfo(String id, String name, String category) {
    }

    /**
     * @param spex   spex folder to Spexipedia's id
     * @param tasks  a task's spelling (normalized) to {@code skip} or tasks joined by {@code " + "}, each an id,
     *               {@code Category / Name} or a name
     * @param people a folder and a name (normalized), joined by a tab, to an old spexare id or {@code skip}
     */
    public record Rules(Map<String, String> spex, Map<String, String> tasks, Map<String, String> people) {
    }

    /** A character for an actor of the old database: on its actor, or, without {@code actorId}, as another actor. */
    public record CharacterLink(Long actorId, String vocal, String role, String characterId) {
    }

    /**
     * @param records  new activity records by old spexare id
     * @param links    characters for the old database's actors, by old task activity id
     * @param posts    every Poster i Spexet row and what became of it, for {@code work/archive-posts.tsv}
     * @param playedBy every character's actor and what became of it, for {@code work/archive-played-by.tsv}
     * @param people   the names to resolve, for {@code work/archive-people.tsv}
     * @param tasks    every task spelling and what it became, for {@code work/archive-tasks.tsv}
     * @param notes    what a person should read
     */
    public record Result(Map<Long, List<Map<String, Object>>> records, Map<Long, List<CharacterLink>> links,
                         List<String> posts, List<String> playedBy, List<String> people, List<String> tasks,
                         List<String> notes) {
    }

    private record Found(Spexare spexare, String how, List<Spexare> candidates, String why, boolean skipped) {

        static Found of(final Spexare spexare, final String how) {
            return new Found(spexare, how, List.of(), null, false);
        }

        static Found none(final List<Spexare> candidates, final String why) {
            return new Found(null, null, candidates, why, false);
        }

        static Found skip() {
            return new Found(null, null, List.of(), null, true);
        }
    }

    private record Tasks(List<String> ids, String how, String problem, boolean skipped) {
    }

    private record Keys(String nick, String full, String first, String firstInitial) {
    }

    private static final class Unresolved {
        int rows;
        final Set<String> what = new LinkedHashSet<>();
        List<Spexare> candidates = List.of();
        String why;
    }

    private static final class Spelling {
        int rows;
        final Set<String> resolved = new TreeSet<>();
        final Set<String> problems = new TreeSet<>();
    }

    private final Map<String, SpexInfo> spexById = new LinkedHashMap<>();
    private final Map<String, List<SpexInfo>> originalsByYear = new HashMap<>();
    private final Map<String, TaskInfo> taskById = new LinkedHashMap<>();
    private final Map<String, List<TaskInfo>> tasksByName = new HashMap<>();
    private final Map<String, Spexare> spexareById = new HashMap<>();
    // By identity: the model's equals and hashCode walk the spexare's activities, which point back at the spexare
    private final Map<Spexare, Keys> keys = new IdentityHashMap<>();
    private final Map<String, Set<Spexare>> members = new HashMap<>();
    private final Map<String, Set<String>> categoriesInSpex = new HashMap<>();
    private final Set<String> existing = new HashSet<>();
    private final Map<String, List<TaskActivity>> actorActivities = new HashMap<>();
    private final Map<Long, TaskActivity> taskActivityOfActor = new HashMap<>();
    private final Map<String, Optional<String>> folderSpex = new HashMap<>();
    private final Map<String, Set<Spexare>> neighbours = new HashMap<>();
    private final Rules rules;
    private final String actorTaskId;
    private final List<String> notes = new ArrayList<>();

    public ArchiveMatcher(final List<SpexInfo> spex, final List<TaskInfo> tasks, final List<Spexare> spexare,
                          final BaseDataMapping.Result mapping, final Rules rules, final String actorTaskId) {
        this.rules = rules;
        this.actorTaskId = actorTaskId;
        spex.forEach(s -> {
            spexById.put(s.id(), s);
            if (!s.revival()) {
                originalsByYear.computeIfAbsent(s.year(), k -> new ArrayList<>()).add(s);
            }
        });
        tasks.forEach(t -> {
            taskById.put(t.id(), t);
            tasksByName.computeIfAbsent(normalize(t.name()), k -> new ArrayList<>()).add(t);
        });
        for (final Spexare s : spexare) {
            spexareById.put(Long.toString(s.getId()), s);
            keys.put(s, keys(s));
            for (final Activity a : Objects.requireNonNullElse(s.getActivities(), List.<Activity>of())) {
                final String sp = a.getSpexActivity() == null ? null : mapping.spex().get(a.getSpexActivity().getSpex().getId());

                if (sp == null) {
                    continue;
                }
                members.computeIfAbsent(sp, k -> identitySet()).add(s);
                for (final TaskActivity ta : Objects.requireNonNullElse(a.getTaskActivities(), List.<TaskActivity>of())) {
                    final String task = mapping.tasks().get(ta.getTask().getId());
                    final List<Actor> actors = Objects.requireNonNullElse(ta.getActors(), List.of());

                    if (task != null) {
                        existing.add(key(s, sp, task));
                        if (taskById.containsKey(task)) {
                            categoriesInSpex.computeIfAbsent(sp, k -> new HashSet<>()).add(normalize(taskById.get(task).category()));
                        }
                    }
                    if (actorTaskId.equals(task) || !actors.isEmpty()) {
                        actorActivities.computeIfAbsent(s.getId() + "|" + sp, k -> new ArrayList<>()).add(ta);
                        actors.forEach(actor -> taskActivityOfActor.put(actor.getId(), ta));
                    }
                }
            }
        }
    }

    public Result match(final ArchiveSheets.Contents contents) {
        final Map<Long, List<Map<String, Object>>> records = new LinkedHashMap<>();
        final Map<Long, List<CharacterLink>> links = new LinkedHashMap<>();
        final Map<String, Map<String, Object>> archiveByTask = new HashMap<>();
        final Map<String, Unresolved> unresolved = new LinkedHashMap<>();
        final Map<String, Spelling> spellings = new LinkedHashMap<>();
        final Set<Long> linkedActors = new HashSet<>();
        final List<String> posts = new ArrayList<>();
        final List<String> playedBy = new ArrayList<>();
        int created = 0;
        int known = 0;
        int characters = 0;

        notes.addAll(contents.notes());

        for (final ArchiveSheets.Post post : contents.posts()) {
            final String row = post.path() + "\t" + post.row() + "\t" + post.post();
            Optional<String> spex = spex(post.folder());

            if (spex.isEmpty()) {
                posts.add(row + "\t" + post.person() + "\t\t\tspex folder not matched");
                continue;
            }
            if (!post.revival().isBlank()) {
                spex = revival(spex.get(), post.revival());
                if (spex.isEmpty()) {
                    posts.add(row + "\t" + post.person() + "\t\t\tSpexipedia has no revival " + post.revival());
                    continue;
                }
            }

            final String sp = spex.get();
            final List<String> names = ArchiveSheets.names(post.person());
            final Tasks tasks = tasks(post.post(), sp);
            final Spelling spelling = spellings.computeIfAbsent(post.post().strip(), k -> new Spelling());

            spelling.rows++;
            if (tasks.skipped()) {
                spelling.resolved.add("skip");
                posts.add(row + "\t" + post.person() + "\t\t\ttask skipped (rule)");
                continue;
            }
            if (tasks.problem() != null) {
                spelling.problems.add(post.folder() + ": " + tasks.problem());
                posts.add(row + "\t" + post.person() + "\t\t\ttask not matched: " + tasks.problem());
                continue;
            }
            spelling.resolved.add(tasks.ids().stream().map(this::label).collect(Collectors.joining(" + ")) + " (" + tasks.how() + ")");
            if (names.isEmpty()) {
                posts.add(row + "\t" + post.person() + "\t\t\tno person");
                continue;
            }
            for (int p = 0; p < names.size(); p++) {
                final String name = names.get(p);
                final Found found = find(post.folder(), name, sp, null);
                final String taskLabels = tasks.ids().stream().map(this::label).collect(Collectors.joining(" + "));

                if (found.skipped()) {
                    posts.add(row + "\t" + name + "\t\t" + taskLabels + "\tperson skipped (rule)");
                    continue;
                }
                if (found.spexare() == null) {
                    unresolved(unresolved, post.folder(), name, post.post(), found);
                    posts.add(row + "\t" + name + "\t\t" + taskLabels + "\tperson not matched: " + found.why());
                    continue;
                }

                final Spexare s = found.spexare();

                for (int t = 0; t < tasks.ids().size(); t++) {
                    final String task = tasks.ids().get(t);
                    final String key = key(s, sp, task);
                    final String outcome;

                    if (existing.contains(key)) {
                        outcome = "in the register";
                        known++;
                    } else if (archiveByTask.containsKey(key)) {
                        outcome = "same as " + archiveByTask.get(key).get("sourceKey");
                    } else {
                        final Map<String, Object> record = activity(sourceKey(post.path(), post.row(), names.size() > 1 ? p + 1 : 0,
                                tasks.ids().size() > 1 ? t + 1 : 0), s, sp, task, post.post() + ": " + name);

                        archiveByTask.put(key, record);
                        records.computeIfAbsent(s.getId(), k -> new ArrayList<>()).add(record);
                        outcome = "new";
                        created++;
                    }
                    posts.add(row + "\t" + name + "\t" + s.getId() + "\t" + label(task) + "\t" + outcome + " (" + found.how() + ")");
                }
            }
        }

        for (final ArchiveSheets.Played played : contents.played()) {
            final String row = played.path() + "\t" + played.row() + "\t" + played.character();
            final Optional<String> spex = spex(played.folder());

            if (!played.playedByRevival().isBlank()) {
                playedBy.add(row + "\t" + played.playedByRevival() + "\t\t\tSpelad av (nyupp) is not migrated: the sheet does not say which revival");
            }
            if (played.playedBy().isBlank()) {
                continue;
            }
            if (spex.isEmpty()) {
                playedBy.add(row + "\t" + played.playedBy() + "\t\t\tspex folder not matched");
                continue;
            }

            final String sp = spex.get();
            final List<CharacterInfo> found = spexById.get(sp).characters().stream()
                    .filter(c -> normalize(c.name()).equals(normalize(played.character())))
                    .toList();

            if (spexById.get(sp).characters().isEmpty()) {
                playedBy.add(row + "\t" + played.playedBy() + "\t\t\tSpexipedia has no characters for the spex yet");
                continue;
            }
            if (found.size() != 1) {
                playedBy.add(row + "\t" + played.playedBy() + "\t\t\t" + (found.isEmpty() ? "Spexipedia has no character of that name" : "Spexipedia has several characters of that name"));
                continue;
            }

            final CharacterInfo character = found.getFirst();
            final List<String> names = ArchiveSheets.names(played.playedBy());

            for (int p = 0; p < names.size(); p++) {
                final String name = names.get(p);
                final Set<Spexare> actors = Objects.requireNonNullElse(members.get(sp), Set.<Spexare>of()).stream()
                        .filter(s -> actorActivities.containsKey(s.getId() + "|" + sp))
                        .collect(Collectors.toCollection(ArchiveMatcher::identitySet));
                final Found person = find(played.folder(), name, sp, actors);

                if (person.skipped()) {
                    playedBy.add(row + "\t" + name + "\t\t" + character.id() + "\tperson skipped (rule)");
                    continue;
                }
                if (person.spexare() == null) {
                    unresolved(unresolved, played.folder(), name, "plays " + played.character(), person);
                    playedBy.add(row + "\t" + name + "\t\t" + character.id() + "\tperson not matched: " + person.why());
                    continue;
                }

                final Spexare s = person.spexare();
                final List<TaskActivity> theirs = actorActivities.get(s.getId() + "|" + sp);
                final String outcome;

                if (theirs != null) {
                    final List<Actor> registered = theirs.stream().flatMap(ta -> Objects.requireNonNullElse(ta.getActors(), List.<Actor>of()).stream()).toList();
                    final List<Actor> byRole = registered.stream().filter(a -> normalize(a.getRole()).equals(normalize(character.name()))).toList();
                    final Actor chosen = byRole.size() == 1 ? byRole.getFirst() : registered.size() == 1 ? registered.getFirst() : null;

                    if (chosen != null && linkedActors.add(chosen.getId())) {
                        links.computeIfAbsent(taskActivityOfActor.get(chosen.getId()).getId(), k -> new ArrayList<>())
                                .add(new CharacterLink(chosen.getId(), null, null, character.id()));
                        outcome = "on the register's actor";
                    } else if (chosen != null) {
                        links.computeIfAbsent(taskActivityOfActor.get(chosen.getId()).getId(), k -> new ArrayList<>())
                                .add(new CharacterLink(null, vocal(chosen), character.name(), character.id()));
                        outcome = "another character of the register's actor";
                    } else if (registered.isEmpty()) {
                        links.computeIfAbsent(theirs.getFirst().getId(), k -> new ArrayList<>())
                                .add(new CharacterLink(null, UNKNOWN_VOCAL, character.name(), character.id()));
                        outcome = "an actor in the register's actor task";
                    } else {
                        playedBy.add(row + "\t" + name + "\t" + s.getId() + "\t" + character.id()
                                     + "\tthe register has several actors of the spexare in the spex and none has the role; left out");
                        continue;
                    }
                } else {
                    final String key = key(s, sp, actorTaskId);
                    final int index = names.size() > 1 ? p + 1 : 0;
                    final Map<String, Object> record = archiveByTask.computeIfAbsent(key, k -> {
                        final Map<String, Object> made = activity(sourceKey(played.path(), played.row(), index, 0),
                                s, sp, actorTaskId, "plays " + played.character() + ": " + name);

                        records.computeIfAbsent(s.getId(), id -> new ArrayList<>()).add(made);
                        return made;
                    });
                    @SuppressWarnings("unchecked") final List<Map<String, Object>> list =
                            (List<Map<String, Object>>) record.computeIfAbsent("actors", k -> new ArrayList<Map<String, Object>>());
                    final Map<String, Object> actor = new LinkedHashMap<>();

                    actor.put("vocal", UNKNOWN_VOCAL);
                    actor.put("role", character.name());
                    actor.put("characterId", character.id());
                    list.add(actor);
                    outcome = "a new actor, vocal unknown";
                }
                characters++;
                playedBy.add(row + "\t" + name + "\t" + s.getId() + "\t" + character.id() + "\t" + outcome + " (" + person.how() + ")");
            }
        }

        final List<String> people = new ArrayList<>();

        unresolved.forEach((key, u) -> people.add(key + "\t\t" + u.rows + "\t" + String.join("; ", u.what) + "\t" + u.why + "\t"
                                                  + u.candidates.stream().map(this::describe).collect(Collectors.joining("; "))));

        final List<String> tasks = new ArrayList<>();

        spellings.forEach((spelling, s) -> tasks.add(spelling + "\t" + s.rows + "\t" + String.join("; ", s.resolved) + "\t" + String.join("; ", s.problems)));

        final long unmatchedSpellings = spellings.values().stream().filter(s -> !s.problems.isEmpty()).count();

        notes.add("archive: %d new activities, %d rows already in the register, %d characters for actors; %d names to resolve (work/archive-people.tsv), %d task spellings not matched everywhere (work/archive-tasks.tsv)"
                .formatted(created, known, characters, people.size(), unmatchedSpellings));
        return new Result(records, links, posts, playedBy, people, tasks, notes);
    }

    /** Spexipedia's original for a spex folder. */
    private Optional<String> spex(final String folder) {
        return folderSpex.computeIfAbsent(folder, f -> {
            final String rule = rules.spex().get(f);

            if (rule != null) {
                if (spexById.containsKey(rule)) {
                    return Optional.of(rule);
                }
                notes.add("rules/archive-spex.tsv names " + rule + " for " + f + ", which Spexipedia does not have");
                return Optional.empty();
            }

            final Matcher m = FOLDER.matcher(f);

            if (!m.matches()) {
                return Optional.empty();
            }

            final List<SpexInfo> ofYear = originalsByYear.getOrDefault(m.group(1), List.of());
            final List<SpexInfo> byTitle = ofYear.stream().filter(s -> normalize(s.title()).equals(normalize(m.group(2)))).toList();

            if (byTitle.size() == 1) {
                return Optional.of(byTitle.getFirst().id());
            }
            if (ofYear.size() == 1) {
                return Optional.of(ofYear.getFirst().id());
            }
            notes.add("archive: the folder " + f + " matches none of Spexipedia's " + ofYear.size()
                      + " spex of the year; add a line to rules/archive-spex.tsv");
            return Optional.empty();
        });
    }

    private Optional<String> revival(final String original, final String value) {
        final Matcher year = YEAR.matcher(value);

        if (!year.find()) {
            return Optional.empty();
        }
        return spexById.values().stream()
                .filter(s -> s.revival() && original.equals(s.parentId()) && s.year().equals(year.group()))
                .map(SpexInfo::id)
                .findFirst();
    }

    private Tasks tasks(final String spelling, final String sp) {
        final String rule = rules.tasks().get(normalize(spelling));

        if (rule != null && rule.strip().equalsIgnoreCase("skip")) {
            return new Tasks(List.of(), "rule", null, true);
        }

        final List<String> ids = new ArrayList<>();

        for (final String target : (rule == null ? spelling : rule).split("\\s+\\+\\s+")) {
            final String t = target.strip();

            if (UUID.matcher(t).matches()) {
                if (!taskById.containsKey(t)) {
                    return new Tasks(List.of(), null, "Spexipedia has no task " + t, false);
                }
                ids.add(t);
                continue;
            }

            final int slash = t.indexOf(" / ");
            final List<TaskInfo> named = tasksByName.getOrDefault(normalize(slash < 0 ? t : t.substring(slash + 3)), List.of()).stream()
                    .filter(task -> slash < 0 || normalize(task.category()).equals(normalize(t.substring(0, slash))))
                    .toList();
            final Set<String> used = categoriesInSpex.getOrDefault(sp, Set.of());
            final List<TaskInfo> inSpex = named.stream().filter(task -> used.contains(normalize(task.category()))).toList();

            if (named.size() == 1) {
                ids.add(named.getFirst().id());
            } else if (named.isEmpty()) {
                return new Tasks(List.of(), null, "no task " + t + "; add a line to rules/archive-tasks.tsv", false);
            } else if (inSpex.size() == 1) {
                ids.add(inSpex.getFirst().id());
            } else {
                return new Tasks(List.of(), null, t + " is one of " + named.stream().map(task -> task.category() + " / " + task.name()).collect(Collectors.joining(", "))
                                                  + "; add a line to rules/archive-tasks.tsv", false);
            }
        }
        return new Tasks(ids, rule == null ? "name" : "rule", null, false);
    }

    /** The spexare of a name; {@code actors}, when given, are looked in first. */
    private Found find(final String folder, final String name, final String sp, final Collection<Spexare> actors) {
        final String rule = rules.people().get(folder + "\t" + normalize(name));

        if (rule != null) {
            if (rule.strip().equalsIgnoreCase("skip")) {
                return Found.skip();
            }

            final Spexare s = spexareById.get(rule.strip());

            return s == null ? Found.none(List.of(), "archive-people.tsv names " + rule + ", which the old database does not have") : Found.of(s, "rule");
        }

        final String k = normalize(name);
        final Predicate<Spexare> exact = s -> !k.isEmpty() && (k.equals(keys.get(s).nick()) || k.equals(keys.get(s).full()));
        final Predicate<Spexare> loose = s -> !k.isEmpty() && (k.equals(keys.get(s).first()) || k.equals(keys.get(s).firstInitial()));
        final List<Map.Entry<String, Collection<Spexare>>> pools = new ArrayList<>();

        if (actors != null) {
            pools.add(Map.entry("the spex' actors", actors));
        }
        pools.add(Map.entry("the spex", members.getOrDefault(sp, Set.of())));
        pools.add(Map.entry("the spex within two years", neighbours(sp)));
        for (final Map.Entry<String, Collection<Spexare>> pool : pools) {
            for (final Map.Entry<String, Predicate<Spexare>> tier : List.of(Map.entry("nickname or name", exact), Map.entry("first name", loose))) {
                final List<Spexare> candidates = pool.getValue().stream().filter(tier.getValue())
                        .sorted((x, y) -> Long.compare(x.getId(), y.getId())).toList();

                if (candidates.size() == 1) {
                    return Found.of(candidates.getFirst(), tier.getKey() + " in " + pool.getKey());
                }
                if (candidates.size() > 1) {
                    return Found.none(candidates, "several by " + tier.getKey() + " in " + pool.getKey());
                }
            }
        }
        return Found.none(keys.keySet().stream().filter(exact.or(loose)).sorted((a, b) -> Long.compare(a.getId(), b.getId())).limit(HINTS).toList(),
                "nobody in the spex or within two years");
    }

    private Set<Spexare> neighbours(final String sp) {
        return neighbours.computeIfAbsent(sp, id -> {
            final int year = Integer.parseInt(spexById.get(id).year());

            return spexById.values().stream()
                    .filter(s -> !s.id().equals(id) && Math.abs(Integer.parseInt(s.year()) - year) <= NEIGHBOUR_YEARS)
                    .flatMap(s -> members.getOrDefault(s.id(), Set.of()).stream())
                    .collect(Collectors.toCollection(ArchiveMatcher::identitySet));
        });
    }

    private static Set<Spexare> identitySet() {
        return java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    }

    private static void unresolved(final Map<String, Unresolved> unresolved, final String folder, final String name, final String what, final Found found) {
        final Unresolved u = unresolved.computeIfAbsent(folder + "\t" + name, k -> new Unresolved());

        u.rows++;
        u.what.add(what);
        u.candidates = found.candidates();
        u.why = found.why();
    }

    private static Map<String, Object> activity(final String sourceKey, final Spexare s, final String sp, final String task, final String note) {
        final Map<String, Object> record = new LinkedHashMap<>();

        record.put("sourceKey", sourceKey);
        record.put("spexare", nu.fgv.register.migration.propose.SpexregisterProposer.spexareKey(s.getId()));
        record.put("spexId", sp);
        record.put("taskId", task);
        record.put("_archive", note);
        return record;
    }

    /** {@code archive:<path>#<row>}, with the person and task in the cell when it has several. */
    static String sourceKey(final String path, final int row, final int person, final int task) {
        return KEY_PREFIX + path + "#" + row + (person > 0 ? ".p" + person : "") + (task > 0 ? ".t" + task : "");
    }

    private static String key(final Spexare s, final String sp, final String task) {
        return s.getId() + "|" + sp + "|" + task;
    }

    private static String vocal(final Actor actor) {
        return actor.getVocal() == null ? UNKNOWN_VOCAL : actor.getVocal().getId();
    }

    private String label(final String task) {
        final TaskInfo t = taskById.get(task);

        return t == null ? task : t.category() + " / " + t.name();
    }

    private String describe(final Spexare s) {
        final Set<String> years = Objects.requireNonNullElse(s.getActivities(), List.<Activity>of()).stream()
                .filter(a -> a.getSpexActivity() != null)
                .map(a -> a.getSpexActivity().getSpex().getYear())
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(TreeSet::new));

        return s.getId() + " " + Objects.requireNonNullElse(s.getFirstName(), "") + " " + Objects.requireNonNullElse(s.getLastName(), "")
               + (s.getNickName() == null || s.getNickName().isBlank() ? "" : " \"" + s.getNickName().strip() + "\"")
               + (years.isEmpty() ? "" : " " + String.join(",", years));
    }

    private static Keys keys(final Spexare s) {
        final String first = normalize(s.getFirstName());
        final String last = normalize(s.getLastName());

        return new Keys(normalize(s.getNickName()), first + last, first, last.isEmpty() ? first : first + last.charAt(0));
    }
}
