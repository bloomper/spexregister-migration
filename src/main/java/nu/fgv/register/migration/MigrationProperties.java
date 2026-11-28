package nu.fgv.register.migration;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Where the migration reads and writes, and how it reaches the applications.
 *
 * @param sourceEncryptionKey     the key Spexregister 1.x encrypted personal identity numbers with
 * @param sourceFilesUrl          where Spexregister 1.x served its uploaded pictures
 * @param archiveRoot             the copy of FGV's file archive, for its Poster i Spexet and character sheets; blank to
 *                                leave them out
 * @param actorTaskId             Spexipedia's task for actors
 * @param workRoot                the mapping, proposals, images, results and ids; holds personal data
 * @param tokenUrl                Keycloak's token endpoint
 * @param clientId                the client {@code fgv-spexregister-migration}
 * @param clientSecret            its secret
 * @param apps                    the applications' API addresses by name: spexipedia, spexregister, medlemskap
 * @param batchSize               records per call of {@code importBatch}
 * @param internalMembershipTypes the membership types that are Medlemskap's
 * @param keycloak                Keycloak's admin API, for the users' accounts
 */
@ConfigurationProperties("migration")
public record MigrationProperties(String sourceEncryptionKey, String sourceFilesUrl, String archiveRoot,
                                  String actorTaskId, Path workRoot, String tokenUrl,
                                  String clientId, String clientSecret, Map<String, String> apps, int batchSize,
                                  List<String> internalMembershipTypes, Keycloak keycloak) {

    public static final String SPEXIPEDIA = "spexipedia";
    public static final String SPEXREGISTER = "spexregister";
    public static final String MEDLEMSKAP = "medlemskap";

    /**
     * @param url                  Keycloak's base address, with {@code /auth}
     * @param realm                the realm
     * @param adminClientId        the admin client {@code fgv-admin}
     * @param adminClientSecret    its secret
     * @param clientId             Spexregister's client, whose roles the users get
     * @param pendingApprovalGroup the group of users waiting for approval
     * @param notificationListener the event listener that emails about new users, turned off while accounts are made
     */
    public record Keycloak(String url, String realm, String adminClientId, String adminClientSecret, String clientId,
                           String pendingApprovalGroup, String notificationListener) {
    }

    public Path work(final String... parts) {
        return workRoot.resolve(Path.of("", parts));
    }

    public boolean isInternal(final String membershipType) {
        return internalMembershipTypes.contains(membershipType);
    }
}
