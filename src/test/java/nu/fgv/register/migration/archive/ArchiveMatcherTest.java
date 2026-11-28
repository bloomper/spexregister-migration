package nu.fgv.register.migration.archive;

import nu.fgv.register.migration.basedata.BaseDataMapping;
import nu.fgv.register.migration.model.Activity;
import nu.fgv.register.migration.model.Actor;
import nu.fgv.register.migration.model.Spex;
import nu.fgv.register.migration.model.SpexActivity;
import nu.fgv.register.migration.model.Spexare;
import nu.fgv.register.migration.model.Task;
import nu.fgv.register.migration.model.TaskActivity;
import nu.fgv.register.migration.model.Type;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ArchiveMatcherTest {

    private static final String SP85 = "00000000-0000-0000-0000-000000000085";
    private static final String SP86 = "00000000-0000-0000-0000-000000000086";
    private static final String CASSEUR = "00000000-0000-0000-0000-00000000000a";
    private static final String ENSEMBLIST = "00000000-0000-0000-0000-00000000000b";
    private static final String TRUMMOR_ORKESTER = "00000000-0000-0000-0000-00000000000c";
    private static final String TRUMMOR_BANDET = "00000000-0000-0000-0000-00000000000d";
    private static final String KAPELLMASTARE = "00000000-0000-0000-0000-00000000000e";
    private static final String FOLDER = "1985 Olof Skötkonung";
    private static final String POSTS = FOLDER + "/Allmänt/Poster i Spexet/Poster i Spexet - Olof Skötkonung.xlsx";
    private static final String CHARACTERS = FOLDER + "/Karaktärer/Karaktärsbeskrivningar/Primär Karaktärer/Karaktärer - Olof Skötkonung.xlsx";

    private final List<ArchiveMatcher.SpexInfo> spex = List.of(
            new ArchiveMatcher.SpexInfo(SP85, "1985", "Olof Skötkonung", false, null, List.of(
                    new ArchiveMatcher.CharacterInfo("c1", "Olof Skötkonung"),
                    new ArchiveMatcher.CharacterInfo("c2", "Sigrid Storråda"))),
            new ArchiveMatcher.SpexInfo(SP86, "1986", "Något annat", false, null, List.of()));
    private final List<ArchiveMatcher.TaskInfo> tasks = List.of(
            new ArchiveMatcher.TaskInfo(CASSEUR, "Casseur", "Kommitté"),
            new ArchiveMatcher.TaskInfo(ENSEMBLIST, "Ensemblist", "Ensemble"),
            new ArchiveMatcher.TaskInfo(TRUMMOR_ORKESTER, "Trummor", "Orkester"),
            new ArchiveMatcher.TaskInfo(TRUMMOR_BANDET, "Trummor", "Bandet"),
            new ArchiveMatcher.TaskInfo(KAPELLMASTARE, "Kapellmästare", "Orkester"));
    private final Spex old85 = Spex.builder().id(1L).year("1985").build();
    private final Spex old86 = Spex.builder().id(2L).year("1986").build();
    private final Task oldCasseur = Task.builder().id(10L).name("Casseur").build();
    private final Task oldActor = Task.builder().id(11L).name("Aktör").build();
    private final Task oldDrums = Task.builder().id(12L).name("Trummor").build();
    private final BaseDataMapping.Result mapping = new BaseDataMapping.Result(Map.of(1L, SP85, 2L, SP86),
            Map.of(10L, CASSEUR, 11L, ENSEMBLIST, 12L, TRUMMOR_ORKESTER), List.of());

    private final Spexare birgit = spexare(100L, "Birgit", "Andersson", null);
    private final Spexare bob = spexare(101L, "Bo", "Ek", "Bob");
    private final Spexare nylon = spexare(102L, "Anna", "Berg", "Nylon");
    private final Spexare johanX = spexare(103L, "Johan", "Xsson", null);
    private final Spexare johanY = spexare(104L, "Johan", "Ysson", null);

    {
        activity(birgit, old85, oldCasseur);
        activity(bob, old85, oldActor).getActors().add(Actor.builder().id(500L).role("Olof").vocal(Type.builder().id("B1").build()).build());
        activity(nylon, old86, oldCasseur);
        activity(johanX, old85, oldDrums);
        activity(johanY, old85, oldCasseur);
    }

    @Test
    void rowsBecomeActivitiesOfTheSpexareTheyMatch() {
        final ArchiveMatcher.Result result = match(Map.of(), List.of(
                post(2, "Casseur", "Birgit och Nylon"),
                post(3, "Kapellmästare", "Nylon"),
                post(4, "Trummor", "Bob"),
                post(5, "stämma", "Bob"),
                post(6, "Ensemble", "Johan")), List.of());

        // Birgit is in the register as Casseur already; Nylon is found in 1986, within two years
        assertThat(result.records()).containsOnlyKeys(102L, 101L);
        assertThat(result.records().get(102L)).extracting(r -> r.get("sourceKey"), r -> r.get("taskId")).containsExactly(
                org.assertj.core.groups.Tuple.tuple("archive:" + POSTS + "#2.p2", CASSEUR),
                org.assertj.core.groups.Tuple.tuple("archive:" + POSTS + "#3", KAPELLMASTARE));
        // Trummor is the orchestra's, the one the register has in the spex
        assertThat(result.records().get(101L)).singleElement().satisfies(r -> {
            assertThat(r.get("taskId")).isEqualTo(TRUMMOR_ORKESTER);
            assertThat(r.get("spexare")).isEqualTo("spexregister1:spexare:101");
            assertThat(r.get("spexId")).isEqualTo(SP85);
        });
        assertThat(result.posts()).anySatisfy(line -> assertThat(line).contains("Birgit", "in the register"));
        assertThat(result.posts()).anySatisfy(line -> assertThat(line).contains("stämma", "task skipped"));
        // Two Johans in the spex: for a person to resolve
        assertThat(result.people()).singleElement().satisfies(line -> assertThat(line).startsWith(FOLDER + "\tJohan\t\t1\t").contains("103 Johan Xsson", "104 Johan Ysson"));
    }

    @Test
    void aRuleResolvesAName() {
        final ArchiveMatcher.Result result = match(Map.of(FOLDER + "\tjohan", "104"), List.of(post(6, "Ensemble", "Johan")), List.of());

        assertThat(result.people()).isEmpty();
        assertThat(result.records().get(104L)).singleElement().satisfies(r -> assertThat(r.get("taskId")).isEqualTo(ENSEMBLIST));
    }

    @Test
    void anActorOfTheRegisterGetsTheCharacterAndOneItDoesNotHaveIsAdded() {
        final ArchiveMatcher.Result result = match(Map.of(), List.of(), List.of(
                new ArchiveSheets.Played(FOLDER, CHARACTERS, 2, "Olof Skötkonung", "Bob", ""),
                new ArchiveSheets.Played(FOLDER, CHARACTERS, 3, "Sigrid Storråda", "Nylon", ""),
                new ArchiveSheets.Played(FOLDER, CHARACTERS, 4, "Blot-Sven", "Bob", "")));

        assertThat(result.links()).hasSize(1);
        assertThat(result.links().values().iterator().next()).containsExactly(new ArchiveMatcher.CharacterLink(500L, null, null, "c1"));
        assertThat(result.records().get(102L)).singleElement().satisfies(r -> {
            assertThat(r.get("taskId")).isEqualTo(ENSEMBLIST);
            assertThat(r.get("actors")).isEqualTo(List.of(Map.of("vocal", "UNKNOWN", "role", "Sigrid Storråda", "characterId", "c2")));
        });
        assertThat(result.playedBy()).anySatisfy(line -> assertThat(line).contains("Blot-Sven", "no character of that name"));
    }

    @Test
    void aFolderMatchingNoSpexIsReported() {
        final ArchiveMatcher.Result result = match(Map.of(), List.of(
                new ArchiveSheets.Post("1999 Okänt spex", "1999 Okänt spex/x.xlsx", 2, "Casseur", "Birgit", "")), List.of());

        assertThat(result.records()).isEmpty();
        assertThat(result.notes()).anySatisfy(note -> assertThat(note).contains("1999 Okänt spex", "rules/archive-spex.tsv"));
    }

    @Test
    void namesAreSplitAndUnknownsLeftOut() {
        assertThat(ArchiveSheets.names("Pelle, Kalle och \"Lisa\"")).containsExactly("Pelle", "Kalle", "Lisa");
        assertThat(ArchiveSheets.names("Lasse L")).containsExactly("Lasse L");
        assertThat(ArchiveSheets.names("?")).isEmpty();
        assertThat(ArchiveSheets.names("okänd")).isEmpty();
    }

    private ArchiveMatcher.Result match(final Map<String, String> people, final List<ArchiveSheets.Post> posts, final List<ArchiveSheets.Played> played) {
        final ArchiveMatcher.Rules rules = new ArchiveMatcher.Rules(Map.of(), Map.of("stamma", "skip", "ensemble", "Ensemble / Ensemblist"), people);

        return new ArchiveMatcher(spex, tasks, List.of(birgit, bob, nylon, johanX, johanY), mapping, rules, ENSEMBLIST)
                .match(new ArchiveSheets.Contents(posts, played, List.of()));
    }

    private static ArchiveSheets.Post post(final int row, final String post, final String person) {
        return new ArchiveSheets.Post(FOLDER, POSTS, row, post, person, "");
    }

    private static Spexare spexare(final long id, final String first, final String last, final String nick) {
        return Spexare.builder().id(id).firstName(first).lastName(last).nickName(nick).activities(new ArrayList<>()).build();
    }

    private static TaskActivity activity(final Spexare s, final Spex spex, final Task task) {
        final Activity activity = Activity.builder().id(s.getId() * 10 + spex.getId()).spexare(s).taskActivities(new ArrayList<>()).build();
        final TaskActivity ta = TaskActivity.builder().id(activity.getId() * 10).activity(activity).task(task).actors(new ArrayList<>()).build();

        activity.setSpexActivity(SpexActivity.builder().activity(activity).spex(spex).build());
        activity.getTaskActivities().add(ta);
        s.getActivities().add(activity);
        return ta;
    }
}
