package nu.fgv.register.migration.propose;

import nu.fgv.register.migration.MigrationContext;
import nu.fgv.register.migration.MigrationProperties;
import nu.fgv.register.migration.apps.Proposal;
import nu.fgv.register.migration.model.Membership;
import nu.fgv.register.migration.model.Spexare;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static nu.fgv.register.migration.propose.SpexregisterProposer.PREFIX;
import static nu.fgv.register.migration.propose.SpexregisterProposer.record;
import static nu.fgv.register.migration.propose.SpexregisterProposer.spexareKey;

/**
 * Spexregister 1.x's FGV memberships as records for Medlemskap's import API (spexregister-spec, docs/migration.md, 4):
 * one per spexare and year, the spexare by the id Spexregister gave it ({@code ref:spexregister:...}), so this proposal
 * is applied after Spexregister's. Never written into Spexregister: it gets them from Medlemskap's feed.
 */
@Component
public class MedlemskapProposer {

    public static final String NAME = "medlemskap";

    private final MigrationProperties properties;

    public MedlemskapProposer(final MigrationProperties properties) {
        this.properties = properties;
    }

    public Proposal propose(final MigrationContext context) {
        final List<Proposal.Group> groups = new ArrayList<>();
        final List<String> notes = new ArrayList<>();

        for (final Spexare s : context.getSpexare()) {
            // One per year, even where the old data has the same year twice
            final Map<Integer, Membership> byYear = new TreeMap<>();

            for (final Membership m : s.getMemberships()) {
                if (!properties.isInternal(m.getType().getId())) {
                    continue;
                }
                try {
                    byYear.putIfAbsent(Integer.parseInt(m.getYear().strip()), m);
                } catch (final NumberFormatException e) {
                    notes.add(spexareKey(s.getId()) + ": membership " + m.getId() + " has the year \"" + m.getYear() + "\", left out");
                }
            }
            if (byYear.isEmpty()) {
                continue;
            }

            final List<Map<String, Object>> records = byYear.entrySet().stream()
                    .map(e -> record(PREFIX + "membership:" + s.getId() + ":" + e.getKey(),
                            "spexareId", "ref:" + MigrationProperties.SPEXREGISTER + ":" + spexareKey(s.getId()),
                            "year", e.getKey()))
                    .toList();

            groups.add(new Proposal.Group(spexareKey(s.getId()), Map.of("memberships", records), null));
        }
        return new Proposal(NAME, MigrationProperties.MEDLEMSKAP, groups, Map.of(), notes);
    }
}
