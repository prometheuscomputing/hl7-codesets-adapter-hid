package gov.nist.hit.hl7.codeset.adapter.serviceImpl;

import gov.nist.hit.hl7.codeset.adapter.model.Code;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The copy of PHIN VADS that ships inside the adapter. CDC switched the
 * service off on 2026-11-16, so what these tests name is all there is.
 */
public class PhinvadsExportBundleTest {

    private static void write(Path dir, String oid, String version, String json) throws Exception {
        Path d = Files.createDirectories(dir.resolve(oid));
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(d.resolve(version + ".json.gz")))) {
            out.write(json.getBytes(StandardCharsets.UTF_8));
        }
    }

    @Test
    public void versionsOnDiskAreListedPerCodeSet(@TempDir Path dir) throws Exception {
        String two = "[{\"value\":\"A\",\"description\":\"a\",\"comments\":null,\"codeSystem\":\"X\"},"
                + "{\"value\":\"B\",\"description\":\"b\",\"comments\":null,\"codeSystem\":\"X\"}]";
        write(dir, "9.9.1", "3", two);
        write(dir, "9.9.1", "4", two);
        Files.writeString(dir.resolve("9.9.1").resolve("notes.txt"), "not an export");

        PhinvadsFallbackService files = new PhinvadsFallbackService(dir.toString());

        assertEquals(Set.of("3", "4"), files.exportedVersions().get("9.9.1"));
        assertEquals(2, files.countCodes("9.9.1", "4"));
    }

    @Test
    public void theBundleCarriesEveryCodeSetOfTheCatalog(@TempDir Path empty) {
        Map<String, Set<String>> bundled = new PhinvadsFallbackService(empty.toString()).exportedVersions();

        assertEquals(1999, bundled.size());
        assertTrue(bundled.values().stream().noneMatch(Set::isEmpty));
    }

    @Test
    public void theBundleCarriesTheOlderVersionsTheToolsPin(@TempDir Path empty) {
        Map<String, Set<String>> bundled = new PhinvadsFallbackService(empty.toString()).exportedVersions();

        // County FIPS 6 is pinned by the syndromic profiles; ICD-10-PCS 7 by three guides.
        assertEquals(Set.of("6", "7"), bundled.get("2.16.840.1.114222.4.11.829"));
        assertEquals(Set.of("7", "11"), bundled.get("2.16.840.1.114222.4.11.7371"));
        // The last medication versions CDC published before the export.
        assertEquals(Set.of("15"), bundled.get("2.16.840.1.113883.3.88.12.80.16"));
        assertEquals(Set.of("15"), bundled.get("2.16.840.1.113883.3.88.12.80.17"));
    }

    @Test
    public void aBundledSetReadsBackWithItsCodes(@TempDir Path empty) throws Exception {
        PhinvadsFallbackService files = new PhinvadsFallbackService(empty.toString());

        assertEquals(3301, files.countCodes("2.16.840.1.114222.4.11.829", "6"));
        List<Code> hit = files.readCodes("2.16.840.1.113883.3.88.12.80.17", "15", "477391");
        assertEquals(1, hit.size());
        assertEquals("RXNORM", hit.get(0).getCodeSystem());
    }

    @Test
    public void aCodeSetWhoseOidCarriesAStraySpaceIsFoundInTheBundle(@TempDir Path empty) throws Exception {
        PhinvadsFallbackService files = new PhinvadsFallbackService(empty.toString());

        assertEquals(Set.of("1"), files.exportedVersions().get("2.16.840.1.114222.4.11.7527"));
        assertTrue(files.hasFallbackData("2.16.840.1.114222.4.11.7527 ", "1"));
        assertTrue(files.countCodes("2.16.840.1.114222.4.11.7527 ", "1") > 0);
    }

    @Test
    public void aStubLeftOnDiskDoesNotHideTheBundledCopy(@TempDir Path dir) throws Exception {
        // An export that died mid-write leaves a file of a few bytes. It is
        // not counted as held, so it must not be what gets read either.
        Path d = Files.createDirectories(dir.resolve("2.16.840.1.114222.4.11.829"));
        Files.writeString(d.resolve("6.json.gz"), "x");
        PhinvadsFallbackService files = new PhinvadsFallbackService(dir.toString());

        assertTrue(files.hasFallbackData("2.16.840.1.114222.4.11.829", "6"));
        assertEquals(3301, files.readCodes("2.16.840.1.114222.4.11.829", "6", null).size());
    }
}
