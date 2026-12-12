package gov.nist.hit.hl7.codeset.adapter.serviceImpl;

import gov.nist.hit.hl7.codeset.adapter.model.Codeset;
import gov.nist.hit.hl7.codeset.adapter.model.CodesetVersion;
import gov.nist.hit.hl7.codeset.adapter.model.VersionMetadata;
import gov.nist.hit.hl7.codeset.adapter.model.response.CodesetMetadataResponse;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Query;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
            // New rows are inserted; a code set that gained something is saved.
            when(mongo.insert(any(Codeset.class))).thenAnswer(invocation -> {
                Codeset c = invocation.getArgument(0);
                createdSets.add(c);
                return c;
            });
            when(mongo.insert(any(CodesetVersion.class))).thenAnswer(invocation -> {
                CodesetVersion v = invocation.getArgument(0);
                createdVersions.add(v);
                return v;
            });
            when(mongo.save(any())).thenAnswer(invocation -> {
                Object o = invocation.getArgument(0);
                if (o instanceof Codeset c) {
                    savedSets.add(c);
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
        assertEquals(one.getId(), store.createdVersions.get(0).getCodesetId());
    }

    @Test
    public void aStoreThatHasTheCatalogIsLeftAlone() {
        CodesetVersion v1 = row("cv-1", "cs-1", "1");
        Store store = new Store(List.of(stored("cs-1", "9.9.1", v1)), List.of(v1));

        int written = PhinvadsCatalog.reconcile(store.mongo, List.of(entry("9.9.1", "PHVS_One", "1")));

        assertEquals(0, written);
        verify(store.mongo, never()).save(any());
        verify(store.mongo, never()).insert(any(Codeset.class));
        verify(store.mongo, never()).insert(any(CodesetVersion.class));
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

    /**
     * One database that two starting instances write to. Each of them listed
     * it while it was still empty, so neither sees what the other writes
     * unless it asks for a row by its id. It behaves as MongoDB does: a
     * document saved without an id is given a new one, and an insert under
     * an id that is taken is refused.
     */
    private static final class SharedStore {
        final MongoOperations mongo = mock(MongoOperations.class);
        final Map<String, Codeset> sets = new LinkedHashMap<>();
        final Map<String, CodesetVersion> versions = new LinkedHashMap<>();
        private int generated;

        SharedStore() {
            when(mongo.find(any(Query.class), eq(Codeset.class))).thenReturn(List.of());
            when(mongo.find(any(Query.class), eq(CodesetVersion.class))).thenReturn(List.of());
            when(mongo.save(any())).thenAnswer(invocation -> write(invocation.getArgument(0), false));
            when(mongo.insert(any(Codeset.class))).thenAnswer(invocation -> write(invocation.getArgument(0), true));
            when(mongo.insert(any(CodesetVersion.class))).thenAnswer(invocation -> write(invocation.getArgument(0), true));
            when(mongo.findById(any(), eq(Codeset.class))).thenAnswer(invocation -> sets.get(invocation.getArgument(0)));
            when(mongo.findById(any(), eq(CodesetVersion.class))).thenAnswer(invocation -> versions.get(invocation.getArgument(0)));
        }

        private Object write(Object o, boolean insert) {
            if (o instanceof Codeset c) {
                if (c.getId() == null) {
                    c.setId("generated-" + (++generated));
                } else if (insert && sets.containsKey(c.getId())) {
                    throw new DuplicateKeyException("E11000 duplicate key: " + c.getId());
                }
                sets.put(c.getId(), c);
            } else if (o instanceof CodesetVersion v) {
                if (v.getId() == null) {
                    v.setId("generated-" + (++generated));
                } else if (insert && versions.containsKey(v.getId())) {
                    throw new DuplicateKeyException("E11000 duplicate key: " + v.getId());
                }
                versions.put(v.getId(), v);
            }
            return o;
        }
    }

    @Test
    public void twoInstancesStartingOnAnEmptyStoreWriteEachCodeSetOnce() {
        // A deployment that overlaps two tasks, or a second task started
        // while the first is still writing: both found the store empty.
        SharedStore store = new SharedStore();
        List<CodesetMetadataResponse> catalog = List.of(entry("9.9.1", "PHVS_One", "1", "2"), entry("9.9.2", "PHVS_Two", "4"));

        PhinvadsCatalog.reconcile(store.mongo, catalog);
        PhinvadsCatalog.reconcile(store.mongo, catalog);

        assertEquals(List.of("9.9.1", "9.9.2"), store.sets.values().stream().map(Codeset::getIdentifier).sorted().toList());
        assertEquals(3, store.versions.size());
        Codeset one = store.sets.values().stream().filter(c -> "9.9.1".equals(c.getIdentifier())).findFirst().orElseThrow();
        assertEquals(List.of("1", "2"), one.getVersions().stream().map(VersionMetadata::getVersion).sorted().toList());
        assertEquals(2, one.getCodeSetVersions().size());
        assertTrue(store.versions.values().stream().allMatch(v -> store.sets.containsKey(v.getCodesetId())));
    }

    @Test
    public void aNewRowGetsTheSameIdAtEveryStart() {
        String set = PhinvadsCatalog.stableId("set|2.16.840.1.114222.4.11.829");

        assertEquals(set, PhinvadsCatalog.stableId("set|2.16.840.1.114222.4.11.829"));
        assertTrue(set.matches("[0-9a-f]{24}"));
        // a code set, one of its versions, and the code set whose identifier
        // only differs by a trailing space are three different rows
        assertTrue(!set.equals(PhinvadsCatalog.stableId("version|2.16.840.1.114222.4.11.829|6")));
        assertTrue(!set.equals(PhinvadsCatalog.stableId("set|2.16.840.1.114222.4.11.829 ")));
    }

    @Test
    public void aStoreThatHoldsACodeSetTwiceIsRefusedWithItsName() {
        // What two instances of an earlier build left behind when they both
        // filled an empty store: every request for such a code set fails, so
        // the adapter says so at start instead of serving errors.
        CodesetVersion a = row("cv-a", "cs-a", "1");
        CodesetVersion b = row("cv-b", "cs-b", "1");
        Store store = new Store(List.of(stored("cs-a", "9.9.1", a), stored("cs-b", "9.9.1", b)), List.of(a, b));

        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> PhinvadsCatalog.reconcile(store.mongo, List.of(entry("9.9.1", "PHVS_One", "1"))));

        assertTrue(refused.getMessage().contains("9.9.1"), refused.getMessage());
        assertTrue(refused.getMessage().contains("stored more than once"), refused.getMessage());
        verify(store.mongo, never()).save(any());
        verify(store.mongo, never()).insert(any(Codeset.class));
        verify(store.mongo, never()).remove(any());
    }

    @Test
    public void aStoreThatHoldsAVersionOfACodeSetTwiceIsRefused() {
        CodesetVersion first = row("cv-1", "cs-1", "1");
        CodesetVersion again = row("cv-1b", "cs-1", "1");
        Store store = new Store(List.of(stored("cs-1", "9.9.1", first)), List.of(first, again));

        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> PhinvadsCatalog.reconcile(store.mongo, List.of(entry("9.9.1", "PHVS_One", "1"))));

        assertTrue(refused.getMessage().contains("9.9.1 version 1"), refused.getMessage());
        verify(store.mongo, never()).save(any());
    }

    @Test
    public void aCodeSetOfAnotherProviderStoredTwiceIsNotThisProvidersConcern() {
        // Only PHIN VADS rows are read; version rows of anything else are ignored.
        CodesetVersion v1 = row("cv-1", "cs-1", "1");
        CodesetVersion x1 = row("cv-x1", "cs-other", "1");
        CodesetVersion x2 = row("cv-x2", "cs-other", "1");
        Store store = new Store(List.of(stored("cs-1", "9.9.1", v1)), List.of(v1, x1, x2));

        assertEquals(0, PhinvadsCatalog.reconcile(store.mongo, List.of(entry("9.9.1", "PHVS_One", "1"))));
    }

    @Test
    public void theLinksOfANewCodeSetFollowTheOrderOfTheCatalog() {
        Store store = new Store(List.of(), List.of());

        PhinvadsCatalog.reconcile(store.mongo, List.of(entry("9.9.1", "PHVS_One", "3", "1", "2", "7", "5")));

        assertEquals(List.of("3", "1", "2", "7", "5"),
                store.createdSets.get(0).getCodeSetVersions().stream().map(CodesetVersion::getVersion).toList());
    }
}
