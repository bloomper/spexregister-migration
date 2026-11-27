package nu.fgv.register.migration.apps;

import java.util.List;
import java.util.Map;

/**
 * What one application would receive: groups of records, each sent whole in one batch, by the list they go in
 * ({@code spexare}, {@code activities}, ...). Keys of a record starting with {@code _} are notes and never sent; a record
 * with {@code "_skip": true} is left out. A value {@code ref:<app>:<source key>} is replaced by the id that application
 * gave the record of that source key in an earlier apply.
 *
 * @param name   the proposal's name, also its file name
 * @param app    the application it goes to
 * @param groups the records, in the order they are sent
 * @param files  the files the records refer to by hash, and where they are under the work folder
 * @param notes  what a person should look at before applying
 */
public record Proposal(String name, String app, List<Group> groups, Map<String, String> files, List<String> notes) {

    public int recordCount() {
        return groups.stream().mapToInt(g -> g.records().values().stream().mapToInt(List::size).sum()).sum();
    }

    /**
     * @param key     what the group is, e.g. a spexare's source key
     * @param records the records by list
     * @param skip    whether to leave the group out
     */
    public record Group(String key, Map<String, List<Map<String, Object>>> records, Boolean skip) {
    }
}
