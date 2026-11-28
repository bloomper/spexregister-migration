package nu.fgv.register.migration.archive;

import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class ArchiveSheetsTest {

    @TempDir
    Path root;

    @Test
    void readsBothSheetsByTheirHeaders() throws IOException {
        final Path spex = root.resolve("1985 Olof Skötkonung");

        xlsx(spex.resolve("Allmänt/Poster i Spexet/Poster i Spexet - Olof Skötkonung.xlsx"),
                new String[]{"Person", "Post", "Nyuppsättning"},
                new String[]{"Bob", "Inspextor", ""},
                new String[]{"", "", ""},
                new String[]{"Nylon", "Directeur", ""});
        xlsx(spex.resolve("Allmänt/Poster i Spexet/~$Poster i Spexet - Olof Skötkonung.xlsx"), new String[]{"Post", "Person"});
        xlsx(spex.resolve("Karaktärer/Karaktärsbeskrivningar/Primär Karaktärer/Karaktärer - Olof Skötkonung.xlsx"),
                new String[]{"Roll", "Beskrivning", "Spelad av", "Spelad av (nyupp)"},
                new String[]{"Olof Skötkonung", "Kung", "Bob", ""},
                new String[]{"Ramne", "", "", ""});
        Files.createDirectories(root.resolve("Övrigt"));

        final ArchiveSheets.Contents contents = ArchiveSheets.read(root);

        assertThat(contents.posts()).containsExactly(
                new ArchiveSheets.Post("1985 Olof Skötkonung", "1985 Olof Skötkonung/Allmänt/Poster i Spexet/Poster i Spexet - Olof Skötkonung.xlsx", 2, "Inspextor", "Bob", ""),
                new ArchiveSheets.Post("1985 Olof Skötkonung", "1985 Olof Skötkonung/Allmänt/Poster i Spexet/Poster i Spexet - Olof Skötkonung.xlsx", 4, "Directeur", "Nylon", ""));
        assertThat(contents.played()).containsExactly(new ArchiveSheets.Played("1985 Olof Skötkonung",
                "1985 Olof Skötkonung/Karaktärer/Karaktärsbeskrivningar/Primär Karaktärer/Karaktärer - Olof Skötkonung.xlsx", 2, "Olof Skötkonung", "Bob", ""));
        // Excel's lock file and folders that are no spex are left out
        assertThat(contents.notes()).isEmpty();
    }

    private static void xlsx(final Path file, final String[]... rows) throws IOException {
        Files.createDirectories(file.getParent());
        try (XSSFWorkbook workbook = new XSSFWorkbook(); OutputStream out = Files.newOutputStream(file)) {
            final Sheet sheet = workbook.createSheet();

            for (int r = 0; r < rows.length; r++) {
                final Row row = sheet.createRow(r);

                for (int c = 0; c < rows[r].length; c++) {
                    row.createCell(c).setCellValue(rows[r][c]);
                }
            }
            workbook.write(out);
        }
    }
}
