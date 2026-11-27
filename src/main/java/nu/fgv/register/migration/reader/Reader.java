package nu.fgv.register.migration.reader;

import nu.fgv.register.migration.MigrationContext;

public interface Reader {

    void read(MigrationContext context);

    /** Readers run in this order, since later ones look up what earlier ones read. */
    int order();
}
