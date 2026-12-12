package gov.nist.hit.hl7.codeset.adapter.serviceImpl;

import gov.nist.hit.hl7.codeset.adapter.exception.NotFoundException;
import gov.nist.hit.hl7.codeset.adapter.model.Code;
import gov.nist.hit.hl7.codeset.adapter.model.Codeset;
import gov.nist.hit.hl7.codeset.adapter.model.CodesetVersion;
import gov.nist.hit.hl7.codeset.adapter.model.Provider;
import gov.nist.hit.hl7.codeset.adapter.model.VersionDetails;
import gov.nist.hit.hl7.codeset.adapter.model.VersionMetadata;
import gov.nist.hit.hl7.codeset.adapter.model.request.CodesetSearchCriteria;
import gov.nist.hit.hl7.codeset.adapter.model.response.CodesetMetadataResponse;
import gov.nist.hit.hl7.codeset.adapter.model.response.CodesetResponse;
import gov.nist.hit.hl7.codeset.adapter.model.response.CodesetVersionMetadataResponse;
import gov.nist.hit.hl7.codeset.adapter.repository.CodesetRepository;
import gov.nist.hit.hl7.codeset.adapter.repository.CodesetVersionRepository;
import gov.nist.hit.hl7.codeset.adapter.service.CodeIndexCache;
import gov.nist.hit.hl7.codeset.adapter.service.ProviderService;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.aggregation.Aggregation;
import org.springframework.data.mongodb.core.aggregation.AggregationResults;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A provider that can only serve what it holds must say so. An empty answer
 * for a version it does not have makes a validator report every code of a
 * correct message as wrong; a clear "not found" does not.
 */
public class CodesetServiceImplHeldVersionsTest {

    private static final String BRAND = "2.16.840.1.113883.3.88.12.80.16";
    private static final String GONE = "1.2.3";
    // The store spells this one with the trailing space PHIN VADS gave it.
    private static final String SPACED = "2.16.840.1.114222.4.11.7527 ";
    private static final Date D14 = new Date(1_000L), D15 = new Date(2_000L), D16 = new Date(3_000L);

    /** A provider that holds version 15 of one set and nothing of another. */
    private static final class HoldingProvider implements ProviderService {
        int codeLoads = 0;
        List<String> held = List.of("15");
        List<Code> codes = List.of(new Code("477391", "levofloxacin", "RXNORM", null));

        public List<CodesetMetadataResponse> getCodesets(CodesetSearchCriteria c) { return null; }
        public Provider getProvider() { return new Provider("phinvads", "Phinvads"); }
        public void getCodesetAndSave(String id, String version) { }
        public String getLatestVersion(String id) {
            if (SPACED.trim().equals(id.trim())) {
                return "1";
            }
            return BRAND.equals(id) ? "15" : null;
        }
        public List<Code> getCodes(String id, String version, String match) {
            codeLoads++;
            return codes;
        }
        public CodesetMetadataResponse getCodesetMetadata(String id) throws IOException {
            throw new IOException("the provider's service is gone");
        }
        String versionMetadataAskedFor;
        public CodesetVersionMetadataResponse getCodesetVersionMetadata(String id, String version) {
            versionMetadataAskedFor = id;
            return null;
        }
        @Override
        public List<String> heldVersions(String id) {
            if (SPACED.trim().equals(id.trim())) {
                return List.of("1");
            }
            return BRAND.equals(id) ? held : List.of();
        }
        @Override
        public String storedIdentifier(String id) { return SPACED.trim().equals(id.trim()) ? SPACED : id; }
    }

    private static List<VersionMetadata> catalogVersions() {
        return new ArrayList<>(List.of(new VersionMetadata("14", D14), new VersionMetadata("15", D15), new VersionMetadata("16", D16)));
    }

    private static CodesetMetadataResponse catalogEntry(String oid, String name) {
        CodesetMetadataResponse entry = new CodesetMetadataResponse(oid, name, catalogVersions());
        entry.setLatestStableVersion(new VersionMetadata("16", D16));
        return entry;
    }

    private static final class Fixture {
        final HoldingProvider provider = new HoldingProvider();
        final MongoTemplate mongo = mock(MongoTemplate.class);
        final CodesetServiceImpl service;
        final CodesetVersion cv = new CodesetVersion();
        final Codeset codeset = new Codeset();

        Fixture() {
            CodesetRepository codesets = mock(CodesetRepository.class);
            CodesetVersionRepository versions = mock(CodesetVersionRepository.class);

            when(mongo.aggregate(any(Aggregation.class), eq("codeset"), eq(CodesetResponse.class)))
                    .thenAnswer(invocation -> {
                        CodesetResponse fromAggregation = new CodesetResponse();
                        fromAggregation.setId(BRAND);
                        fromAggregation.setName("PHVS_MedicationBrandName_HITSP");
                        fromAggregation.setLatestStableVersion(new VersionMetadata("16", D16));
                        VersionDetails details = new VersionDetails("15", D15);
                        details.setId("cv-15");
                        fromAggregation.setVersion(details);
                        return new AggregationResults<>(List.of(fromAggregation), new Document());
                    });
            when(mongo.aggregate(any(Aggregation.class), eq("codeset"), eq(CodesetMetadataResponse.class)))
                    .thenAnswer(invocation -> new AggregationResults<>(
                            List.of(catalogEntry(BRAND, "PHVS_MedicationBrandName_HITSP"), catalogEntry(GONE, "PHVS_Gone")),
                            new Document()));

            codeset.setId("cs-brand");
            codeset.setIdentifier(BRAND);
            codeset.setVersions(catalogVersions());
            when(codesets.findByIdentifier(BRAND)).thenReturn(Optional.of(codeset));

            cv.setId("cv-15");
            cv.setCodesetId("cs-brand");
            cv.setVersion("15");
            cv.setCodesStatus(CodesetVersion.CodesStatus.NOT_NEEDED);
            when(versions.findByCodesetIdAndVersion("cs-brand", "15")).thenReturn(Optional.of(cv));

            Codeset spaced = new Codeset();
            spaced.setId("cs-spaced");
            spaced.setIdentifier(SPACED);
            spaced.setVersions(new ArrayList<>(List.of(new VersionMetadata("1", D14))));
            when(codesets.findByIdentifier(SPACED)).thenReturn(Optional.of(spaced));
            CodesetVersion spacedVersion = new CodesetVersion();
            spacedVersion.setId("cv-spaced-1");
            spacedVersion.setCodesetId("cs-spaced");
            spacedVersion.setVersion("1");
            spacedVersion.setCodesStatus(CodesetVersion.CodesStatus.PENDING);
            when(versions.findByCodesetIdAndVersion("cs-spaced", "1")).thenReturn(Optional.of(spacedVersion));

            service = new CodesetServiceImpl(codesets, versions, mongo, List.of(provider), new CodeIndexCache(3_600_000L));
        }
    }

    private static CodesetSearchCriteria version(String version) {
        CodesetSearchCriteria c = new CodesetSearchCriteria();
        c.setVersion(version);
        return c;
    }

    @Test
    public void aVersionThatIsNotHeldIsNotFoundRatherThanEmpty() {
        Fixture f = new Fixture();

        assertThrows(NotFoundException.class, () -> f.service.getCodeset("phinvads", BRAND, version("16")));
        assertEquals(0, f.provider.codeLoads);
    }

    @Test
    public void theNewestHeldVersionIsServedAndNamedAsTheLatest() throws Exception {
        Fixture f = new Fixture();

        CodesetResponse latest = f.service.getCodeset("phinvads", BRAND, version(null));

        assertEquals("15", latest.getVersion().getVersion());
        assertEquals(1, latest.getCodes().size());
        assertEquals("15", latest.getLatestStableVersion().getVersion());
        assertEquals(D15, latest.getLatestStableVersion().getDate());
    }

    @Test
    public void theCatalogListsOnlyHeldVersionsAndOnlySetsWithOne() throws Exception {
        Fixture f = new Fixture();

        List<CodesetMetadataResponse> list = f.service.getCodesets("phinvads", new CodesetSearchCriteria());

        assertEquals(1, list.size());
        assertEquals(BRAND, list.get(0).getId());
        assertEquals(List.of("15"), list.get(0).getVersions().stream().map(VersionMetadata::getVersion).toList());
        assertEquals("15", list.get(0).getLatestStableVersion().getVersion());
    }

    @Test
    public void codeSetMetadataListsOnlyHeldVersions() throws Exception {
        Fixture f = new Fixture();
        when(f.mongo.aggregate(any(Aggregation.class), eq("codeset"), eq(CodesetMetadataResponse.class)))
                .thenAnswer(invocation -> new AggregationResults<>(
                        List.of(catalogEntry(BRAND, "PHVS_MedicationBrandName_HITSP")), new Document()));

        CodesetMetadataResponse meta = f.service.getCodesetMetadata("phinvads", BRAND);

        assertEquals(List.of("15"), meta.getVersions().stream().map(VersionMetadata::getVersion).toList());
        assertEquals("15", meta.getLatestStableVersion().getVersion());
    }

    @Test
    public void aCodeSetWithNothingHeldIsNotFound() {
        Fixture f = new Fixture();

        assertThrows(NotFoundException.class, () -> f.service.getCodeset("phinvads", GONE, version(null)));
    }

    @Test
    public void aHeldVersionTheCatalogDoesNotKnowIsNotOffered() throws Exception {
        Fixture f = new Fixture();
        f.provider.held = List.of("15", "17");

        List<CodesetMetadataResponse> list = f.service.getCodesets("phinvads", new CodesetSearchCriteria());

        assertEquals(List.of("15"), list.get(0).getVersions().stream().map(VersionMetadata::getVersion).toList());
        assertEquals("15", list.get(0).getLatestStableVersion().getVersion());
    }

    @Test
    public void aHeldVersionThatLoadsNoCodesIsAnErrorNotAnEmptySet() {
        Fixture f = new Fixture();
        f.provider.codes = List.of();

        assertThrows(IOException.class, () -> f.service.getCodeset("phinvads", BRAND, version("15")));
    }

    @Test
    public void anImportThatWasNeverFinishedIsNotServedInPlaceOfTheHeldCopy() throws Exception {
        // The store has part of the version from an import that was cut
        // short; the provider holds all of it.
        Fixture f = new Fixture();
        f.cv.setCodesStatus(CodesetVersion.CodesStatus.PENDING);
        when(f.mongo.find(any(Query.class), eq(Code.class)))
                .thenReturn(List.of(new Code("477391", "levofloxacin", "RXNORM", null)));
        f.provider.codes = List.of(new Code("477391", "levofloxacin", "RXNORM", null),
                new Code("311989", "nitrofurantoin", "RXNORM", null));

        CodesetResponse served = f.service.getCodeset("phinvads", BRAND, version("15"));

        assertEquals(2, served.getCodes().size());
    }

    @Test
    public void aFinishedImportIsServedFromTheStore() throws Exception {
        Fixture f = new Fixture();
        f.cv.setCodesStatus(CodesetVersion.CodesStatus.SAVED);
        when(f.mongo.find(any(Query.class), eq(Code.class)))
                .thenReturn(List.of(new Code("477391", "levofloxacin", "RXNORM", null)));

        CodesetResponse served = f.service.getCodeset("phinvads", BRAND, version("15"));

        assertEquals(1, served.getCodes().size());
        assertEquals(0, f.provider.codeLoads);
    }

    @Test
    public void anUnknownProviderStillListsNothing() throws Exception {
        Fixture f = new Fixture();
        when(f.mongo.aggregate(any(Aggregation.class), eq("codeset"), eq(CodesetMetadataResponse.class)))
                .thenAnswer(invocation -> new AggregationResults<>(List.<CodesetMetadataResponse>of(), new Document()));

        assertEquals(List.of(), f.service.getCodesets("nobody", new CodesetSearchCriteria()));
    }

    @Test
    public void aHeldVersionWhoseCatalogRowHasNoDateIsStillServed() throws Exception {
        Fixture f = new Fixture();
        f.codeset.setVersions(new ArrayList<>(List.of(new VersionMetadata("15", null))));

        CodesetResponse latest = f.service.getCodeset("phinvads", BRAND, version(null));

        assertEquals("15", latest.getLatestStableVersion().getVersion());
        assertNull(latest.getLatestStableVersion().getDate());
        assertEquals(1, latest.getCodes().size());
    }

    /** Answers only when the pipeline asks the store for the identifier as the store spells it. */
    private static void storeKnowsOnlyTheSpacedSpelling(Fixture f) {
        when(f.mongo.aggregate(any(Aggregation.class), eq("codeset"), eq(CodesetResponse.class)))
                .thenAnswer(invocation -> {
                    if (!invocation.getArgument(0).toString().contains("\"" + SPACED + "\"")) {
                        return new AggregationResults<>(List.<CodesetResponse>of(), new Document());
                    }
                    CodesetResponse fromAggregation = new CodesetResponse();
                    fromAggregation.setId(SPACED);
                    fromAggregation.setName("PHVS_MethodOfDeliveryCesareanFinding_NCHS");
                    fromAggregation.setLatestStableVersion(new VersionMetadata("1", D14));
                    VersionDetails details = new VersionDetails("1", D14);
                    details.setId("cv-spaced-1");
                    fromAggregation.setVersion(details);
                    return new AggregationResults<>(List.of(fromAggregation), new Document());
                });
        when(f.mongo.aggregate(any(Aggregation.class), eq("codeset"), eq(CodesetMetadataResponse.class)))
                .thenAnswer(invocation -> invocation.getArgument(0).toString().contains("\"" + SPACED + "\"")
                        ? new AggregationResults<>(List.of(new CodesetMetadataResponse(SPACED, "PHVS_MethodOfDeliveryCesareanFinding_NCHS",
                                new ArrayList<>(List.of(new VersionMetadata("1", D14))))), new Document())
                        : new AggregationResults<>(List.<CodesetMetadataResponse>of(), new Document()));
    }

    @Test
    public void aCodeSetStoredWithATrailingSpaceIsServedWhenAskedForWithoutIt() throws Exception {
        // Browsers and the authoring tool's server drop a space at the end of
        // a URL, so the identifier arrives trimmed.
        Fixture f = new Fixture();
        storeKnowsOnlyTheSpacedSpelling(f);

        CodesetResponse trimmed = f.service.getCodeset("phinvads", SPACED.trim(), version(null));
        CodesetResponse asStored = f.service.getCodeset("phinvads", SPACED, version("1"));

        assertEquals(SPACED, trimmed.getId());
        assertEquals("1", trimmed.getVersion().getVersion());
        assertEquals(1, trimmed.getCodes().size());
        assertEquals(SPACED, asStored.getId());
    }

    @Test
    public void metadataOfACodeSetStoredWithATrailingSpaceIsFoundWithoutIt() throws Exception {
        Fixture f = new Fixture();
        storeKnowsOnlyTheSpacedSpelling(f);

        CodesetMetadataResponse meta = f.service.getCodesetMetadata("phinvads", SPACED.trim());
        f.service.getCodesetVersionMetadata("phinvads", SPACED.trim(), "1");

        assertEquals(SPACED, meta.getId());
        assertEquals(List.of("1"), meta.getVersions().stream().map(VersionMetadata::getVersion).toList());
        assertEquals(SPACED, f.provider.versionMetadataAskedFor);
    }
}
