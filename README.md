# spexregister-migration

The one-time migration of Spexregister 1.x (the old MySQL database) into Spexregister, and of its FGV memberships into
Medlemskap, while their first databases are built. Design: `spexregister-spec/docs/migration.md`.

It reads only the old database directly. Everything is written through the applications' **import APIs** as the
service account `fgv-spexregister-migration` (`IMPORT` on `fgv-spexregister` and `fgv-membership`), so no code here
knows their tables, like `fgv-content-migration` and `fgv-revival-migration`. Keycloak accounts for the old users are
made with the admin client `fgv-admin`, with their legacy password hashes.

It also reads the two kinds of sheet in FGV's file archive that `fgv-content-migration` leaves to it: *Poster i Spexet*
(who held which task) and the characters' *Spelades av* (who played whom). They add activities and actors' characters
to the spexare the old database has; nobody is created from them.

Base data (spex, revivals, categories, tasks) is not migrated: Spexipedia starts with it, with fixed ids, and
Spexregister gets it from Spexipedia's feed. The old spex and tasks are only **mapped** to Spexipedia's.

Archive this repo when the migration is done.

## Steps

```
map                           match the old spex, revivals and tasks to Spexipedia's     → work/mapping.tsv
propose                       the records for Spexregister and Medlemskap                 → work/proposals/<app>.json
                              and what became of the archive's rows                         → work/archive-*.tsv
(by hand)                     read the mapping, the proposals' notes and work/archive-*.tsv, add rules, propose again
try spexregister              a dry run through Spexregister's import API                  → work/results/spexregister-dry-run.json
apply spexregister            Keycloak accounts, then tags, spexare, partners, activities, news, users
                                                                                             → work/results/spexregister.json, work/ids/spexregister.json
try medlemskap                a dry run of the FGV memberships
apply medlemskap              the FGV memberships, for the spexare Spexregister made       → work/results/medlemskap.json
check                         the old database's counts against what was applied          → work/check.md
forget <app> <source prefix>  remove what an import made that nobody changed, to start again
```

Before `map`: Spexipedia runs with its base data, and Spexregister runs and has pulled Spexipedia's feed (*Admin →
Maintenance*). After `apply medlemskap`, Spexregister pulls Medlemskap's feed; compare its `medlemskapFgvMemberships`
with Medlemskap's members.

Every step can be run again. Source keys (`spexregister1:spexare:<old id>`, ...) make the applications update what they
made and leave alone what someone has changed since (`KEPT`). A spexare in the proposal that should not be migrated:
set `"_skip": true` on its record. Keys starting with `_` are notes and are never sent.

## Rules

`src/main/resources/rules/spex.tsv` and `tasks.tsv` (old id, Spexipedia id, note) say what the names cannot: a spex
whose year and title, or a revival whose parent and year, match nothing or more than one in Spexipedia, and a task
whose category and name do. A file of the same name in `work/rules/` replaces the built-in one without a build.
`propose` stops while a spex or task that an activity uses maps to nothing.

### The archive

`propose` writes what became of every row of the archive's sheets:

| File                        | What                                                                                   |
|-----------------------------|----------------------------------------------------------------------------------------|
| `work/archive-posts.tsv`    | Every *Poster i Spexet* row: the spexare and task it matched, and whether it is new, already in the register, or why it was left out |
| `work/archive-played-by.tsv`| Every character with an actor: the spexare and Spexipedia's character, and how it was set |
| `work/archive-people.tsv`   | The names nobody or several matched, with candidates                                  |
| `work/archive-tasks.tsv`    | Every spelling of a task and what it became                                            |

- **A spex folder** `<year> <title>` is Spexipedia's original of that year and title, or the only one of that year.
  `rules/archive-spex.tsv` (folder, Spexipedia id) says the rest.
- **A task** is Spexipedia's task of that name. `rules/archive-tasks.tsv` (spelling, task) says what the spellings
  cannot: an id, `Category / Name` or a name, several joined by ` + `, or `skip`. A name several categories have (an
  instrument) is the one in the orchestra the old database has in that spex.
- **A person** is a spexare whose nickname or full name, else first name or first name and initial, is the name:
  first among those the old database has in that spex (for *Spelades av*: its actors there), then in the spex of the two
  years around it. Exactly one must match. The rest are in `work/archive-people.tsv`: fill in the old spexare id, or
  `skip`, and save it as `work/rules/archive-people.tsv`. That file names people, so it lives only in `work/`.
- A row the old database already has gives nothing new. Only rows that match are sent.
- **Played by** needs Spexipedia's characters, which `fgv-content-migration` makes: run it first. An actor the old
  database has gets the character on its actor; a spexare it has no actor for in that spex gets an actor of
  `migration.actor-task-id` (Ensemble / Ensemblist) with vocal *unknown*. *Spelades av i nyupps.* does not say which
  revival, so it is not migrated.

## Running

Locally, against the local stack (`fgv-infra-deploy`) and a copy of the old database on port 3307:

```shell
SOURCE_DATABASE_PASSWORD=… SOURCE_ENCRYPTION_KEY=… \
KEYCLOAK_CLIENT_SECRET=… KEYCLOAK_ADMIN_CLIENT_SECRET=… \
./gradlew bootRun --args='map'
```

| Variable                                   | What                                                                    |
|--------------------------------------------|-------------------------------------------------------------------------|
| `SOURCE_DATABASE_URL`, `_USERNAME`, `_PASSWORD` | The old database                                                   |
| `SOURCE_ENCRYPTION_KEY`                    | The key the old database encrypted personal identity numbers with      |
| `SOURCE_FILES_URL`                         | Where the old pictures are served (default `https://register.fgv.nu/system`) |
| `ARCHIVE_ROOT`                             | The copy of FGV's file archive that `fgv-content-migration` reads; the archive's sheets are left out when not set |
| `KEYCLOAK_TOKEN_URL`, `KEYCLOAK_CLIENT_SECRET` | `fgv-spexregister-migration`                                         |
| `KEYCLOAK_URL`, `KEYCLOAK_REALM`, `KEYCLOAK_ADMIN_CLIENT_SECRET` | `fgv-admin`, for the users' accounts                  |
| `SPEXIPEDIA_API_URL`, `SPEXREGISTER_API_URL`, `MEMBERSHIP_API_URL` | The applications' APIs                             |
| `WORK_ROOT`                                | Where the work files go (default `./work`)                             |

On a server that has Docker but no Java: `./gradlew bootJar`, copy the repo (or just `bin/` and `build/libs/`) there,
fill in `bin/migrate.env` from `bin/migrate.env.example`, and run `bin/migrate.sh map`, `bin/migrate.sh propose`, …
The work files go to `work/` next to `bin/` (`WORK_HOST_PATH` to put them elsewhere); `ARCHIVE_HOST_PATH` mounts the
archive read-only, and the archive's sheets are left out without it.

Against staging, where Cloudflare Access is in front of every hostname: run `bin/migrate.sh` on the staging server, on
its Docker network, so that it reaches Keycloak and the applications by their container names (a FUSE mount of the
archive such as sshfs needs `-o allow_other` for Docker to read it):

```shell
DOCKER_NETWORK=fgv-staging ARCHIVE_HOST_PATH=/mnt/archive bin/migrate.sh map
```

`bin/migrate.env.example` has the containers' URLs; use the staging clients' secrets. The old database is a dump of
it, loaded into a MySQL 5.7 container `spexregister1-mysql` on the same network, with the user and password of
`SOURCE_DATABASE_USERNAME` and `SOURCE_DATABASE_PASSWORD` in `bin/migrate.env` (no port is published on the host):

```shell
DOCKER_NETWORK=fgv-staging bin/source-db.sh load /path/to/spexregister1.sql.gz
```

It loads only into an empty database; `bin/source-db.sh remove` deletes the container and its volume, to load again or
when the migration is done.

For the run:

- Spexregister and Medlemskap must accept the client's tokens: add `fgv-spexregister-migration` to their
  `API_SECURITY_AUTHORIZED_PARTIES`.
- `fgv-admin` needs `realm-management: manage-events` to turn the notification listener off while accounts are made,
  so that nobody is emailed; `apply spexregister` says how when it is missing.

`work/` holds personal data (names, addresses, personal identity numbers, password hashes): it is never committed,
and is deleted from the machine when the migration is done.

## Tests

`./gradlew test`.

## When the migration is done

Disable the client `fgv-spexregister-migration` in Keycloak (*Clients → fgv-spexregister-migration*, *Enabled* off),
take it out of the applications' `API_SECURITY_AUTHORIZED_PARTIES`, remove `manage-events` from `fgv-admin` again, and
delete `work/`. On the server, also `bin/source-db.sh remove` and delete the dump.
