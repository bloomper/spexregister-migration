package nu.fgv.register.migration.propose;

import lombok.extern.slf4j.Slf4j;
import nu.fgv.register.migration.MigrationContext;
import nu.fgv.register.migration.MigrationProperties;
import nu.fgv.register.migration.apps.Proposal;
import nu.fgv.register.migration.archive.ArchiveMatcher;
import nu.fgv.register.migration.archive.ArchiveProposer;
import nu.fgv.register.migration.basedata.BaseDataMapping;
import nu.fgv.register.migration.model.Activity;
import nu.fgv.register.migration.model.Actor;
import nu.fgv.register.migration.model.Address;
import nu.fgv.register.migration.model.Spexare;
import nu.fgv.register.migration.model.TaskActivity;
import nu.fgv.register.migration.model.User;
import org.apache.commons.validator.routines.EmailValidator;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.springframework.util.StringUtils.hasText;

/**
 * Spexregister 1.x's people as records for Spexregister's import API (spexregister-spec, docs/migration.md, 3): tags,
 * then one group per spexare with its activities, then partners, news and users. FGV memberships are left to
 * {@link MedlemskapProposer}. The archive's Poster i Spexet rows and characters' actors ({@link ArchiveProposer}) add to
 * the spexare's activities.
 */
@Component
@Slf4j
public class SpexregisterProposer {

    public static final String NAME = "spexregister";
    static final String PREFIX = "spexregister1:";
    private static final String MISSING_NAME = "Okänd";
    private static final Duration DOWNLOAD_TIMEOUT = Duration.ofSeconds(30);

    private final MigrationProperties properties;
    private final ArchiveProposer archive;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    public SpexregisterProposer(final MigrationProperties properties, final ArchiveProposer archive) {
        this.properties = properties;
        this.archive = archive;
    }

    public static String spexareKey(final long id) {
        return PREFIX + "spexare:" + id;
    }

    public Proposal propose(final MigrationContext context, final BaseDataMapping.Result mapping) throws IOException {
        final List<Proposal.Group> groups = new ArrayList<>();
        final Map<String, String> files = new LinkedHashMap<>();
        final List<String> notes = new ArrayList<>();
        final Optional<ArchiveMatcher.Result> archived = archive.propose(context, mapping);
        final Map<Long, List<ArchiveMatcher.CharacterLink>> links = archived.map(ArchiveMatcher.Result::links).orElse(Map.of());

        archived.ifPresent(a -> notes.addAll(a.notes()));
        groups.addAll(groups("tags", "tags", context.getTags().stream()
                .map(t -> record(PREFIX + "tag:" + t.getId(), "name", t.getName()))
                .toList()));

        for (final Spexare s : context.getSpexare()) {
            final Map<String, List<Map<String, Object>>> records = new LinkedHashMap<>();
            final List<Map<String, Object>> activities = activities(s, mapping, links, notes);

            archived.map(a -> a.records().get(s.getId())).ifPresent(activities::addAll);
            records.put("spexare", List.of(spexare(s, files, notes)));
            records.put("activities", activities);
            groups.add(new Proposal.Group(spexareKey(s.getId()), records, null));
        }

        groups.addAll(groups("partners", "partners", context.getSpexare().stream()
                .filter(s -> s.getPartner() != null)
                // A pair that points both ways once, from the spexare with the lower id
                .filter(s -> !isMutual(s) || s.getId() < s.getPartner().getId())
                .map(s -> record(PREFIX + "partner:" + s.getId(), "spexare", spexareKey(s.getId()), "partner", spexareKey(s.getPartner().getId())))
                .toList()));

        groups.addAll(groups("news", "news", context.getNews().stream()
                .map(n -> {
                    final Map<String, Object> record = record(PREFIX + "news:" + n.getId(), "subject", n.getSubject(), "text", n.getText());

                    if (n.getVisibleFrom() != null) {
                        record.put("visibleFrom", n.getVisibleFrom().toString());
                    }
                    if (n.getVisibleTo() != null) {
                        record.put("visibleTo", n.getVisibleTo().toString());
                    }
                    return record;
                })
                .toList()));

        groups.addAll(groups("users", "users", context.getUsers().stream().map(u -> user(u, context)).toList()));

        return new Proposal(NAME, MigrationProperties.SPEXREGISTER, groups, files, notes);
    }

    private Map<String, Object> spexare(final Spexare s, final Map<String, String> files, final List<String> notes) {
        final String key = spexareKey(s.getId());
        final Map<String, Object> record = record(key,
                "firstName", nameOrPlaceholder(s.getFirstName(), key, "first", notes),
                "lastName", nameOrPlaceholder(s.getLastName(), key, "last", notes),
                "deceased", Boolean.TRUE.equals(s.getDeceased()),
                "published", Boolean.TRUE.equals(s.getPublished()));
        final SocialSecurityNumbers.Result ssn = SocialSecurityNumbers.of(s.getBirthDate(), s.getSocialSecurityNumber());

        putIfText(record, "nickName", s.getNickName());
        putIfText(record, "socialSecurityNumber", ssn.value());
        putIfText(record, "graduation", s.getGraduation());
        putIfText(record, "comment", s.getComment());
        if (ssn.note() != null) {
            // Never the number itself in the notes: they are printed
            record.put("_ssn", ssn.note());
            notes.add(key + ": personal identity number " + ssn.note());
        }
        image(s, key, files, notes).ifPresent(image -> record.put("image", image));

        final List<Map<String, Object>> addresses = new ArrayList<>();

        for (final Address a : s.getAddresses()) {
            final Map<String, Object> address = record(null, "type", a.getType().getId());

            putIfText(address, "streetAddress", a.getStreetAddress());
            putIfText(address, "postalCode", a.getPostalCode());
            putIfText(address, "city", a.getCity());
            putIfText(address, "phone", a.getPhone());
            putIfText(address, "phoneMobile", a.getPhoneMobile());
            if (hasText(a.getEmailAddress())) {
                if (EmailValidator.getInstance().isValid(a.getEmailAddress().strip())) {
                    address.put("emailAddress", a.getEmailAddress().strip());
                } else {
                    address.put("_emailAddress", a.getEmailAddress());
                    notes.add(key + ": email address is not valid, left out");
                }
            }
            if (hasText(a.getCountry())) {
                final String code = Countries.code(a.getCountry());

                if (code != null) {
                    address.put("country", code);
                } else {
                    address.put("_country", a.getCountry());
                    notes.add(key + ": country \"" + a.getCountry() + "\" is not known, left out");
                }
            }
            addresses.add(address);
        }
        record.put("addresses", addresses);
        record.put("consents", s.getConsents().stream().map(c -> record(null, "type", c.getType().getId(), "value", Boolean.TRUE.equals(c.getValue()))).toList());
        record.put("toggles", s.getToggles().stream().map(t -> record(null, "type", t.getType().getId(), "value", Boolean.TRUE.equals(t.getValue()))).toList());
        record.put("tags", s.getTaggings().stream().map(t -> PREFIX + "tag:" + t.getTag().getId()).distinct().toList());
        record.put("memberships", s.getMemberships().stream()
                .filter(m -> !properties.isInternal(m.getType().getId()))
                .map(m -> record(null, "type", m.getType().getId(), "year", m.getYear()))
                .toList());
        return record;
    }

    /**
     * One record per task the spexare held in a spex; a spex with no task gives one record for the spex alone. Actors
     * get the characters the archive says they played ({@code links}, by task activity).
     */
    private List<Map<String, Object>> activities(final Spexare s, final BaseDataMapping.Result mapping,
                                                 final Map<Long, List<ArchiveMatcher.CharacterLink>> links, final List<String> notes) {
        final List<Map<String, Object>> records = new ArrayList<>();
        final String spexareKey = spexareKey(s.getId());

        for (final Activity a : s.getActivities()) {
            if (a.getSpexActivity() == null) {
                notes.add(spexareKey + ": activity " + a.getId() + " has no spex, left out");
                continue;
            }

            final long oldSpex = a.getSpexActivity().getSpex().getId();
            final String spexId = mapping.spex().get(oldSpex);

            if (spexId == null) {
                notes.add(spexareKey + ": activity " + a.getId() + " is in spex " + oldSpex + ", which maps to nothing");
                continue;
            }
            if (a.getTaskActivities().isEmpty()) {
                records.add(record(PREFIX + "activity:" + a.getId(), "spexare", spexareKey, "spexId", spexId));
                continue;
            }
            for (final TaskActivity ta : a.getTaskActivities()) {
                final String taskId = mapping.tasks().get(ta.getTask().getId());

                if (taskId == null) {
                    notes.add(spexareKey + ": task activity " + ta.getId() + " has task " + ta.getTask().getId() + ", which maps to nothing");
                    continue;
                }
                records.add(record(PREFIX + "task-activity:" + ta.getId(), "spexare", spexareKey, "spexId", spexId, "taskId", taskId,
                        "actors", actors(ta, links.getOrDefault(ta.getId(), List.of()))));
            }
        }
        return records;
    }

    /** The task activity's actors, with the characters the archive gives them and the further actors it adds. */
    private static List<Map<String, Object>> actors(final TaskActivity ta, final List<ArchiveMatcher.CharacterLink> links) {
        final List<Map<String, Object>> actors = new ArrayList<>();

        for (final Actor actor : ta.getActors()) {
            final Map<String, Object> out = record(null, "vocal", actor.getVocal().getId());

            putIfText(out, "role", actor.getRole());
            links.stream().filter(l -> actor.getId().equals(l.actorId())).findFirst().ifPresent(l -> out.put("characterId", l.characterId()));
            actors.add(out);
        }
        links.stream().filter(l -> l.actorId() == null)
                .forEach(l -> actors.add(record(null, "vocal", l.vocal(), "role", l.role(), "characterId", l.characterId())));
        return actors;
    }

    /**
     * The user as Spexregister 1.x had it. {@code account} is what {@code apply} creates in Keycloak, with the legacy
     * password hash, before it sends the record with the account's subject instead.
     */
    private Map<String, Object> user(final User u, final MigrationContext context) {
        final boolean pending = "pending".equals(u.getState());
        final Map<String, Object> account = new LinkedHashMap<>();

        account.put(EmailValidator.getInstance().isValid(u.getUid()) ? "email" : "username", u.getUid());
        if (u.getSpexareId() != null) {
            context.getSpexare().stream().filter(s -> s.getId() == u.getSpexareId().longValue()).findFirst().ifPresent(s -> {
                putIfText(account, "firstName", s.getFirstName());
                putIfText(account, "lastName", s.getLastName());
            });
        }
        account.put("enabled", pending || "active".equals(u.getState()));
        account.put("pending", pending);
        account.put("roles", pending ? List.of() : u.getGroups().stream().map(SpexregisterProposer::role).toList());
        account.put("passwordHash", u.getPassword());
        account.put("passwordSalt", u.getPasswordSalt());

        // Whether the account is enabled lives in Keycloak (Medlemskap manages it); Spexregister keeps no user state
        final Map<String, Object> record = record(PREFIX + "user:" + u.getId(), "account", account);

        if (u.getSpexareId() != null) {
            record.put("spexare", spexareKey(u.getSpexareId()));
        }
        return record;
    }

    private static String role(final String group) {
        return switch (group) {
            case "Administrators" -> "ADMIN";
            case "Users" -> "USER";
            default -> throw new IllegalArgumentException("Unknown group " + group);
        };
    }

    /** Downloads the spexare's picture into {@code work/files/}, once; the record refers to it by hash. */
    private Optional<Map<String, Object>> image(final Spexare s, final String key, final Map<String, String> files, final List<String> notes) {
        if (!hasText(s.getImageUrl())) {
            return Optional.empty();
        }

        final Path cached = properties.work("files", "spexare-" + s.getId());

        try {
            if (!Files.exists(cached)) {
                final HttpResponse<byte[]> response = http.send(
                        HttpRequest.newBuilder(URI.create(s.getImageUrl())).timeout(DOWNLOAD_TIMEOUT).GET().build(),
                        HttpResponse.BodyHandlers.ofByteArray());

                if (response.statusCode() != 200) {
                    notes.add(key + ": picture not found (HTTP " + response.statusCode() + "), left out");
                    return Optional.empty();
                }
                Files.createDirectories(cached.getParent());
                Files.write(cached, response.body());
            }

            final String sha = sha256(Files.readAllBytes(cached));

            files.put(sha, properties.workRoot().relativize(cached).toString());
            return Optional.of(record(null, "sha256", sha, "name", s.getImageUrl().substring(s.getImageUrl().lastIndexOf('/') + 1)));
        } catch (final IOException e) {
            notes.add(key + ": picture could not be downloaded (" + e.getMessage() + "), left out");
            return Optional.empty();
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static String nameOrPlaceholder(final String name, final String key, final String part, final List<String> notes) {
        if (hasText(name)) {
            return name.strip();
        }
        notes.add(key + ": no " + part + " name, " + MISSING_NAME + " is used");
        return MISSING_NAME;
    }

    private static boolean isMutual(final Spexare s) {
        return s.getPartner().getPartner() != null && s.getPartner().getPartner().getId().equals(s.getId());
    }

    /** Records of one list, in groups small enough for one batch each. */
    private List<Proposal.Group> groups(final String key, final String list, final List<Map<String, Object>> records) {
        final List<Proposal.Group> groups = new ArrayList<>();
        final int size = Math.max(1, properties.batchSize());

        for (int i = 0; i < records.size(); i += size) {
            groups.add(new Proposal.Group(key + "-" + (i / size + 1), Map.of(list, records.subList(i, Math.min(records.size(), i + size))), null));
        }
        return groups;
    }

    /** A record with a source key (unless null) and the given fields, in order. */
    static Map<String, Object> record(final String sourceKey, final Object... fields) {
        final Map<String, Object> record = new LinkedHashMap<>();

        if (sourceKey != null) {
            record.put("sourceKey", sourceKey);
        }
        for (int i = 0; i < fields.length; i += 2) {
            record.put((String) fields[i], fields[i + 1]);
        }
        return record;
    }

    private static void putIfText(final Map<String, Object> record, final String field, final String value) {
        if (hasText(value)) {
            record.put(field, value.strip());
        }
    }

    private static String sha256(final byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
