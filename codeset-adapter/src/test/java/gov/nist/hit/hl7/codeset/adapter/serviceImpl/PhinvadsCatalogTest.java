package gov.nist.hit.hl7.codeset.adapter.serviceImpl;

import gov.nist.hit.hl7.codeset.adapter.model.Codeset;
import gov.nist.hit.hl7.codeset.adapter.model.CodesetVersion;
import gov.nist.hit.hl7.codeset.adapter.model.VersionMetadata;
import gov.nist.hit.hl7.codeset.adapter.model.response.CodesetMetadataResponse;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The list of code sets used to be rebuilt from PHIN VADS at every start.
 * It now ships with the adapter, so an empty database is not a dead adapter,
 * and a database a crash left half written is completed at the next start.
 */
public class PhinvadsCatalogTest {

    private static CodesetMetadataResponse entry(String oid, String name, String... versions) {
        List<VersionMetadata> list = new ArrayList<>();
        for (String v : versions) {
            list.add(new VersionMetadata(v, new Date(Long.parseLong(v) * 1000)));
        }
        CodesetMetadataResponse e = new CodesetMetadataResponse(oid, name, list);
        e.setLatestStableVersion(list.get(list.size() - 1));
        return e;
    }

    /** A store that holds the given rows and records what is written to it. */
    private static final class Store {
        final MongoOperations mongo = mock(MongoOperations.class);
        final List<Codeset> createdSets = new ArrayList<>();
        final List<Codeset> savedSets = new ArrayList<>();
        final List<CodesetVersion> createdVersions = new ArrayList<>();

        Store(List<Codeset> sets, List<CodesetVersion> versions) {
            when(mongo.find(any(Query.class), eq(Codeset.class))).thenReturn(sets);
            when(mongo.find(any(Query.class), eq(CodesetVersion.class))).thenReturn(versions);
            when(mongo.save(any())).thenAnswer(invocation -> {
                Object o = invocation.getArgument(0);
                if (o instanceof Codeset c) {
                    if (c.getId() == null) {
                        c.setId("cs-" + c.getIdentifier());
                        createdSets.add(c);
                    }
                    savedSets.add(c);
                } else if (o instanceof CodesetVersion v) {
                    v.setId("cv-" + v.getCodesetId() + "-" + v.getVersion());
                    createdVersions.add(v);
                }
                return o;
            });
        }
    }

    private static CodesetVersion row(String id, String codesetId, String version) {
        CodesetVersion v = new CodesetVersion();
        v.setId(id);
        v.setCodesetId(codesetId);
        v.setVersion(version);
        v.setCodesStatus(CodesetVersion.CodesStatus.SAVED);
        return v;
    }

    private static Codeset stored(String id, String oid, CodesetVersion... rows) {
        Codeset c = new Codeset();
        c.setId(id);
        c.setIdentifier(oid);
        c.setProvider("phinvads");
        c.setVersions(new ArrayList<>());
        c.setCodeSetVersions(new HashSet<>());
        for (CodesetVersion r : rows) {
            c.getVersions().add(new VersionMetadata(r.getVersion(), new Date(Long.parseLong(r.getVersion()) * 1000)));
            c.getCodeSetVersions().add(r);
        }
        if (rows.length > 0) {
            c.setLatestVersion(c.getVersions().get(c.getVersions().size() - 1));
        }
        return c;
    }

    @Test
    public void theBundledCatalogNamesEveryCodeSetAndVersion() throws Exception {
        List<CodesetMetadataResponse> catalog = PhinvadsCatalog.bundled();

        assertEquals(1999, catalog.size());
        assertEquals(4345, catalog.stream().mapToInt(c -> c.getVersions().size()).sum());
        CodesetMetadataResponse fips = catalog.stream()
                .filter(c -> "2.16.840.1.114222.4.11.829".equals(c.getId())).findFirst().orElseThrow();
        assertEquals("PHVS_County_FIPS_6-4", fips.getName());
        assertEquals("7", fips.getLatestStableVersion().getVersion());
    }

    @Test
    public void anEmptyStoreReceivesTheCatalog() {
        Store store = new Store(List.of(), List.of());

        int written = PhinvadsCatalog.reconcile(store.mongo, List.of(entry("9.9.1", "PHVS_One", "1", "2"), entry("9.9.2", "PHVS_Two", "4")));

        assertEquals(2, written);
        assertEquals(List.of("9.9.1", "9.9.2"), store.createdSets.stream().map(Codeset::getIdentifier).toList());
        Codeset one = store.createdSets.get(0);
        assertEquals("PHVS_One", one.getName());
        assertEquals("phinvads", one.getProvider());
        assertEquals("2", one.getLatestVersion().getVersion());
        assertEquals(2, one.getVersions().size());
        assertEquals(2, one.getCodeSetVersions().size());
        assertEquals(3, store.createdVersions.size());
        assertTrue(store.createdVersions.stream().allMatch(v -> v.getCodesStatus() == CodesetVersion.CodesStatus.PENDING));
        assertEquals("cs-9.9.1", store.createdVersions.get(0).getCodesetId());
    }

    @Test
    public void aStoreThatHasTheCatalogIsLeftAlone() {
        CodesetVersion v1 = row("cv-1", "cs-1", "1");
        Store store = new Store(List.of(stored("cs-1", "9.9.1", v1)), List.of(v1));

        int written = PhinvadsCatalog.reconcile(store.mongo, List.of(entry("9.9.1", "PHVS_One", "1")));

        assertEquals(0, written);
        verify(store.mongo, never()).save(any());
    }

    @Test
    public void aCodeSetLeftHalfWrittenIsCompleted() {
        // The set and its first version made it; the second version did not,
        // and a third was stored without being linked to the set.
        CodesetVersion v1 = row("cv-1", "cs-1", "1");
        CodesetVersion v3 = row("cv-3", "cs-1", "3");
        Codeset half = stored("cs-1", "9.9.1", v1);
        Store store = new Store(List.of(half), List.of(v1, v3));

        int written = PhinvadsCatalog.reconcile(store.mongo, List.of(entry("9.9.1", "PHVS_One", "1", "2", "3")));

        assertEquals(1, written);
        assertEquals(List.of("2"), store.createdVersions.stream().map(CodesetVersion::getVersion).toList());
        assertEquals(List.of("1", "2", "3"), half.getVersions().stream().map(VersionMetadata::getVersion).sorted().toList());
        assertEquals(3, half.getCodeSetVersions().size());
        assertTrue(half.getCodeSetVersions().contains(v3));
        assertEquals(CodesetVersion.CodesStatus.SAVED, v1.getCodesStatus());
        assertEquals(1, store.savedSets.size());
    }

    @Test
    public void codeSetsOfTheStoreThatTheCatalogDoesNotNameAreKept() {
        CodesetVersion v1 = row("cv-x", "cs-x", "1");
        Store store = new Store(List.of(stored("cs-x", "7.7.7", v1)), List.of(v1));

        PhinvadsCatalog.reconcile(store.mongo, List.of(entry("9.9.1", "PHVS_One", "1")));

        verify(store.mongo, never()).remove(any());
        assertEquals(List.of("9.9.1"), store.createdSets.stream().map(Codeset::getIdentifier).toList());
    }
}
