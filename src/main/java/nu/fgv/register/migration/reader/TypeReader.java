package nu.fgv.register.migration.reader;

import nu.fgv.register.migration.MigrationContext;
import nu.fgv.register.migration.model.Type;
import nu.fgv.register.migration.model.TypeType;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * The type ids the other readers use (Spexregister's {@code type} table, its migration {@code V1_23}). They are given
 * here rather than read, since the migration has no access to Spexregister's database.
 */
@Service
public class TypeReader implements Reader {

    private static final Map<String, TypeType> TYPES = Map.ofEntries(
            Map.entry("HOME", TypeType.ADDRESS), Map.entry("WORK", TypeType.ADDRESS), Map.entry("OTHER", TypeType.ADDRESS),
            Map.entry("CIRCULARS", TypeType.CONSENT), Map.entry("EMAIL_CIRCULARS", TypeType.CONSENT),
            Map.entry("FGV", TypeType.MEMBERSHIP), Map.entry("CING", TypeType.MEMBERSHIP),
            Map.entry("UNKNOWN", TypeType.VOCAL), Map.entry("B1", TypeType.VOCAL), Map.entry("B2", TypeType.VOCAL),
            Map.entry("T1", TypeType.VOCAL), Map.entry("T2", TypeType.VOCAL), Map.entry("S1", TypeType.VOCAL),
            Map.entry("S2", TypeType.VOCAL), Map.entry("A1", TypeType.VOCAL), Map.entry("A2", TypeType.VOCAL),
            Map.entry("CHALMERS_STUDENT", TypeType.TOGGLE));

    @Override
    public void read(final MigrationContext context) {
        TYPES.forEach((id, type) -> context.getTypes().add(Type.builder().id(id).type(type).build()));
    }

    @Override
    public int order() {
        return 0;
    }
}
