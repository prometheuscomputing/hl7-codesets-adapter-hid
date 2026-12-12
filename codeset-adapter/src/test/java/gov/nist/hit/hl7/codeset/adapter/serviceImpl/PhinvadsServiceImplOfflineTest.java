package gov.nist.hit.hl7.codeset.adapter.serviceImpl;

import gov.cdc.vocab.service.VocabService;
import gov.nist.hit.hl7.codeset.adapter.exception.NotFoundException;
import gov.nist.hit.hl7.codeset.adapter.model.Code;
import gov.nist.hit.hl7.codeset.adapter.model.Codeset;
import gov.nist.hit.hl7.codeset.adapter.model.CodesetVersion;
import gov.nist.hit.hl7.codeset.adapter.model.VersionMetadata;
import gov.nist.hit.hl7.codeset.adapter.model.response.CodesetVersionMetadataResponse;
import gov.nist.hit.hl7.codeset.adapter.repository.CodesetRepository;
import gov.nist.hit.hl7.codeset.adapter.repository.CodesetVersionRepository;
import org.junit.jupiter.api.BeforeEach;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * CDC switched PHIN VADS off on 2026-11-16. The adapter then answers from
 * what it holds and never dials the service that is gone.
 */
public class PhinvadsServiceImplOfflineTest {

    private static final String OID = "9.9.1";
    private static final Date V3 = new Date(1_000_000_000_000L);
    private static final Date V4 = new Date(1_100_000_000_000L);
    private static final Date V5 = new Date(1_200_000_000_000L);

    @TempDir
    Path dir;

    private final VocabService cdc = mock(VocabService.class);
    private final CodesetRepository codesets = mock(CodesetRepository.class);
    private final CodesetVersionRepository versions = mock(CodesetVersionRepository.class);
    private final MongoOperations mongo = mock(MongoOperations.class);
    private PhinvadsFallbackService files;

    private static String codes(String... values) {
        List<String> items = new ArrayList<>();
        for (String v : values) {
            items.add("{\"value\":\"" + v + "\",\"description\":\"d " + v + "\",\"comments\":null,\"codeSystem\":\"X\"}");
        }
        return "[" + String.join(",", items) + "]";
    }

    private void export(String version, String json) throws Exception {
        Path d = Files.createDirectories(dir.resolve(OID));
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(d.resolve(version + ".json.gz")))) {
            out.write(json.getBytes(StandardCharsets.UTF_8));
        }
    }

    @BeforeEach
    public void aCodeSetWhoseNewestVersionWasNeverExported() throws Exception {
        export("3", codes("A", "B"));
        export("4", codes("A", "B", "C"));
        files = new PhinvadsFallbackService(dir.toString());

        Codeset codeset = new Codeset();
        codeset.setId("cs-1");
        codeset.setIdentifier(OID);
        codeset.setName("PHVS_Test");
        codeset.setVersions(new ArrayList<>(List.of(
                new VersionMetadata("2", V3), new VersionMetadata("3", V3),
                new VersionMetadata("4", V4), new VersionMetadata("5", V5))));
        codeset.setLatestVersion(new VersionMetadata("5", V5));
        when(codesets.findByIdentifier(OID)).thenReturn(Optional.of(codeset));
    }

    private PhinvadsServiceImpl offline(Map<String, Set<String>> stored) {
        LocalCodeSets local = new LocalCodeSets(files::exportedVersions, () -> stored, () -> Map.of(OID, Set.of("2", "3", "4", "5")));
        return new PhinvadsServiceImpl(codesets, versions, cdc, 24, local, files, mongo);
    }

    @Test
    public void theLatestVersionIsTheNewestOneHeld() throws Exception {
        assertEquals("4", offline(Map.of()).getLatestVersion(OID));
    }

    @Test
    public void codesComeFromTheLocalFiles() throws Exception {
        PhinvadsServiceImpl svc = offline(Map.of());

        assertEquals(3, svc.getCodes(OID, "4", null).size());
        List<Code> hit = svc.getCodes(OID, "4", "B");
        assertEquals(1, hit.size());
        assertEquals("d B", hit.get(0).getDescription());
    }

    @Test
    public void versionMetadataIsAnsweredFromTheLocalCopy() throws Exception {
        CodesetVersionMetadataResponse meta = offline(Map.of()).getCodesetVersionMetadata(OID, "4");

        assertEquals(OID, meta.getId());
        assertEquals("PHVS_Test", meta.getName());
        assertEquals("4", meta.getVersion());
        assertEquals(V4, meta.getDate());
        assertEquals(3, meta.getNumberOfCodes());
    }

    @Test
    public void versionMetadataOfAVersionThatIsNotHeldIsNotFound() {
        PhinvadsServiceImpl svc = offline(Map.of());

        assertThrows(NotFoundException.class, () -> svc.getCodesetVersionMetadata(OID, "5"));
        assertThrows(NotFoundException.class, () -> svc.getCodesetVersionMetadata("1.2.3", "1"));
    }

    @Test
    public void versionMetadataOfAStoredVersionCountsTheStoredCodes() throws Exception {
        CodesetVersion stored = new CodesetVersion();
        stored.setId("cv-2");
        when(versions.findByCodesetIdAndVersion("cs-1", "2")).thenReturn(Optional.of(stored));
        when(mongo.count(any(Query.class), eq(Code.class))).thenReturn(7L);

        CodesetVersionMetadataResponse meta = offline(Map.of(OID, Set.of("2"))).getCodesetVersionMetadata(OID, "2");

        assertEquals(7, meta.getNumberOfCodes());
    }

    @Test
    public void theHeldVersionsAreReportedOldestFirst() {
        assertEquals(List.of("2", "3", "4"), offline(Map.of(OID, Set.of("2"))).heldVersions(OID));
    }

    @Test
    public void theRetiredServiceIsNeverCalled() throws Exception {
        PhinvadsServiceImpl svc = offline(Map.of());

        svc.getLatestVersion(OID);
        svc.getCodesetAndSave(OID, "4");
        svc.getCodes(OID, "4", "A");
        svc.getCodesetVersionMetadata(OID, "4");

        verifyNoInteractions(cdc);
    }

    @Test
    public void codeSetMetadataIsLeftToTheLocalCatalog() {
        // No client at all: nothing may reach for the retired service.
        LocalCodeSets local = new LocalCodeSets(files::exportedVersions, Map::of, () -> Map.of(OID, Set.of("2", "3", "4", "5")));
        PhinvadsServiceImpl svc = new PhinvadsServiceImpl(codesets, versions, null, 24, local, files, mongo);

        IOException thrown = assertThrows(IOException.class, () -> svc.getCodesetMetadata(OID));
        assertTrue(thrown.getMessage().contains("retired"));
    }

    @Test
    public void theIdentifierIsGivenBackAsTheStoreSpellsIt() {
        LocalCodeSets local = new LocalCodeSets(files::exportedVersions, Map::of, () -> Map.of(OID + " ", Set.of("3", "4")));
        PhinvadsServiceImpl svc = new PhinvadsServiceImpl(codesets, versions, null, 24, local, files, mongo);

        assertEquals(OID + " ", svc.storedIdentifier(OID));
        assertEquals("1.2.3", svc.storedIdentifier("1.2.3"));
    }

    @Test
    public void whilePhinVadsIsConsultedLiveTheIdentifierIsLeftAlone() {
        PhinvadsServiceImpl live = new PhinvadsServiceImpl(codesets, versions, cdc, 24);

        assertEquals(OID + " ", live.storedIdentifier(OID + " "));
        assertEquals(OID, live.storedIdentifier(OID));
    }
}
