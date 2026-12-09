package nu.fgv.register.migration.archive;

import lombok.extern.slf4j.Slf4j;
import nu.fgv.register.migration.basedata.BaseDataMapping;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The two kinds of sheet in FGV's file archive that {@code fgv-content-migration} leaves to this migration
 * (spexregister-spec, docs/migration.md, 6), read from the copy the content migration reads: per spex folder
 * {@code <year> <title>}, {@code Allmänt/Poster i Spexet/*.xlsx} (Post | Person | Nyuppsättning) and
 * {@code Karaktärer/Karaktärsbeskrivningar/Primär …/*.xlsx} (Roll | Beskrivning | Spelades av | Spelades av i nyupps.;
 * the spec's names Spelad av and Spelad av (nyupp) are read too). Columns are found by their headers, so they may be in
 * any order.
 */
@Slf4j
public final class ArchiveSheets {

    /** A row of a Poster i Spexet sheet; {@code row} is the sheet's row number, as a spreadsheet shows it. */
    public record Post(String folder, String path, int row, String post, String person, String revival) {
    }

    /** A character with who played it. */
    public record Played(String folder, String path, int row, String character, String playedBy, String playedByRevival) {
    }

    public record Contents(List<Post> posts, List<Played> played, List<String> notes) {
    }

    private static final Pattern SPEX_FOLDER = Pattern.compile("(19|20)\\d\\d .+");
    private static final Pattern NAME_SEPARATORS = Pattern.compile("\\s*(?:,|/|&|\\+|;|\\boch\\b|\\bsamt\\b)\\s*");
    private static final DataFormatter FORMATTER = new DataFormatter(Locale.ROOT);

    private ArchiveSheets() {
    }

    public static Contents read(final Path root) throws IOException {
        final List<Post> posts = new ArrayList<>();
        final List<Played> played = new ArrayList<>();
        final List<String> notes = new ArrayList<>();

        if (!Files.isDirectory(root)) {
            throw new IOException("The archive is not at " + root);
        }
        for (final Path folder : children(root).filter(Files::isDirectory).filter(f -> SPEX_FOLDER.matcher(name(f)).matches()).toList()) {
            final String spex = name(folder);

            for (final Path xlsx : sheets(child(folder, "Allmänt").flatMap(d -> child(d, "Poster i Spexet")))) {
                final List<List<String>> rows = rows(xlsx);
                final int post = column(rows, "Post");
                final int person = column(rows, "Person");
                final int revival = column(rows, "Nyuppsättning");

                if (post < 0 || person < 0) {
                    notes.add(relative(root, xlsx) + ": no columns Post and Person, left out");
                    continue;
                }
                for (int r = 1; r < rows.size(); r++) {
                    final List<String> cells = rows.get(r);

                    if (!cell(cells, post).isBlank() || !cell(cells, person).isBlank()) {
                        posts.add(new Post(spex, relative(root, xlsx), r + 1, cell(cells, post), cell(cells, person), cell(cells, revival)));
                    }
                }
            }

            final Optional<Path> descriptions = child(folder, "Karaktärer").flatMap(d -> child(d, "Karaktärsbeskrivningar"));

            for (final Path primary : descriptions.map(d -> children(d).filter(Files::isDirectory).filter(p -> name(p).startsWith("Primär")).toList()).orElse(List.of())) {
                for (final Path xlsx : sheets(Optional.of(primary))) {
                    final List<List<String>> rows = rows(xlsx);
                    final int character = column(rows, "Roll");
                    final int playedBy = column(rows, "Spelades av", "Spelad av");
                    final int revival = column(rows, "Spelades av i nyupps.", "Spelad av (nyupp)");

                    if (character < 0 || playedBy < 0) {
                        notes.add(relative(root, xlsx) + ": no columns Roll and Spelades av, left out");
                        continue;
                    }
                    for (int r = 1; r < rows.size(); r++) {
                        final List<String> cells = rows.get(r);

                        if (!cell(cells, character).isBlank() && (!cell(cells, playedBy).isBlank() || !cell(cells, revival).isBlank())) {
                            played.add(new Played(spex, relative(root, xlsx), r + 1, cell(cells, character), cell(cells, playedBy), cell(cells, revival)));
                        }
                    }
                }
            }
        }
        log.info("Read {} Poster i Spexet rows and {} characters with an actor from the archive", posts.size(), played.size());
        return new Contents(posts, played, notes);
    }

    /** The people in a cell: {@code "Pelle, Kalle och Lisa"} is three; question marks and "okänd" are none. */
    public static List<String> names(final String cell) {
        final List<String> names = new ArrayList<>();

        for (final String name : NAME_SEPARATORS.split(cell)) {
            final String clean = name.replaceAll("[\"“”«»]", "").strip().replaceAll("\\s+", " ");

            if (!clean.isEmpty() && !clean.matches("\\?+|(?i)okänd|(?i)okänt|(?i)vet ej|-+")) {
                names.add(clean);
            }
        }
        return names;
    }

    /** The first sheet's rows, each cell as the text it shows; empty rows kept, so that indexes are row numbers. */
    static List<List<String>> rows(final Path xlsx) throws IOException {
        final List<List<String>> rows = new ArrayList<>();

        try (InputStream in = Files.newInputStream(xlsx); Workbook workbook = WorkbookFactory.create(in)) {
            final Sheet sheet = workbook.getSheetAt(0);

            for (final Row row : sheet) {
                final List<String> cells = new ArrayList<>();

                for (int c = 0; c < Math.max(0, row.getLastCellNum()); c++) {
                    final Cell cell = row.getCell(c);

                    cells.add(cell == null ? "" : FORMATTER.formatCellValue(cell).strip());
                }
                while (rows.size() < row.getRowNum()) {
                    rows.add(List.of());
                }
                rows.add(cells);
            }
        }
        return rows;
    }

    /**
     * The column whose header is one of the names, the first name found first, ignoring case, spacing and diacritics;
     * -1 when there is none.
     */
    private static int column(final List<List<String>> rows, final String... names) {
        if (rows.isEmpty()) {
            return -1;
        }

        final List<String> headers = rows.getFirst();

        for (final String name : names) {
            for (int c = 0; c < headers.size(); c++) {
                if (BaseDataMapping.normalize(headers.get(c)).equals(BaseDataMapping.normalize(name))) {
                    return c;
                }
            }
        }
        return -1;
    }

    private static String cell(final List<String> cells, final int column) {
        return column >= 0 && column < cells.size() ? cells.get(column).strip() : "";
    }

    /** The spreadsheets in a folder, without Excel's lock files. */
    private static List<Path> sheets(final Optional<Path> folder) {
        return folder.map(f -> children(f)
                        .filter(Files::isRegularFile)
                        .filter(p -> name(p).toLowerCase(Locale.ROOT).endsWith(".xlsx") && !name(p).startsWith("~$") && !name(p).startsWith("."))
                        .toList())
                .orElse(List.of());
    }

    /** A child by name, whichever Unicode form the file system keeps it in. */
    private static Optional<Path> child(final Path folder, final String name) {
        return children(folder).filter(p -> name(p).equals(name)).findFirst();
    }

    private static Stream<Path> children(final Path folder) {
        try (Stream<Path> list = Files.list(folder)) {
            return list.sorted().toList().stream();
        } catch (final IOException e) {
            return Stream.empty();
        }
    }

    private static String name(final Path path) {
        return Normalizer.normalize(path.getFileName().toString(), Normalizer.Form.NFC);
    }

    private static String relative(final Path root, final Path file) {
        return Normalizer.normalize(root.relativize(file).toString().replace('\\', '/'), Normalizer.Form.NFC);
    }
}
