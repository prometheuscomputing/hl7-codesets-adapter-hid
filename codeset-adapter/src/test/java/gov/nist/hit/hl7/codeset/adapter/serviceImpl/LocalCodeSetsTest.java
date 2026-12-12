package gov.nist.hit.hl7.codeset.adapter.serviceImpl;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * With PHIN VADS gone the adapter can only answer for the versions it holds
 * codes for: the exported files and the versions already stored in Mongo.
 */
public class LocalCodeSetsTest {

    private static final String FIPS = "2.16.840.1.114222.4.11.829";
    private static final String BRAND = "2.16.840.1.113883.3.88.12.80.16";

    private static LocalCodeSets held(Map<String, Set<String>> files, Map<String, Set<String>> stored) {
        return new LocalCodeSets(() -> files, () -> stored, () -> union(files, stored));
    }

    /** A catalog that lists everything the two sources have. */
    private static Map<String, Set<String>> union(Map<String, Set<String>> a, Map<String, Set<String>> b) {
        Map<String, Set<String>> all = new HashMap<>();
        a.forEach((oid, versions) -> all.computeIfAbsent(oid.trim(), k -> new HashSet<>()).addAll(versions));
        b.forEach((oid, versions) -> all.computeIfAbsent(oid.trim(), k -> new HashSet<>()).addAll(versions));
        return all;
    }

    @Test
    public void aVersionIsHeldWhenItIsInTheFilesOrInTheStore() {
        LocalCodeSets held = held(Map.of(FIPS, Set.of("7")), Map.of(FIPS, Set.of("6")));

        assertTrue(held.holds(FIPS, "7"));
        assertTrue(held.holds(FIPS, "6"));
        assertFalse(held.holds(FIPS, "5"));
        assertFalse(held.holds("1.2.3", "1"));
    }

    @Test
    public void versionsAreListedInNumericOrder() {
        LocalCodeSets held = held(Map.of(FIPS, Set.of("10", "9")), Map.of(FIPS, Set.of("2")));

        assertEquals(List.of("2", "9", "10"), held.versions(FIPS));
    }

    @Test
    public void theNewestVersionIsTheHighestOneHeld() {
        // CDC published 16 after the export was taken; 15 is what there is.
        LocalCodeSets held = held(Map.of(BRAND, Set.of("15")), Map.of(BRAND, Set.of("9")));

        assertEquals("15", held.newestVersion(BRAND));
    }

    @Test
    public void aSetWithNothingHeldHasNoNewestVersion() {
        LocalCodeSets held = held(Map.of(), Map.of());

        assertNull(held.newestVersion(BRAND));
        assertEquals(List.of(), held.versions(BRAND));
    }

    @Test
    public void theSourcesAreReadOnce() {
        int[] reads = {0};
        LocalCodeSets held = new LocalCodeSets(() -> { reads[0]++; return Map.of(FIPS, Set.of("7")); }, Map::of, () -> Map.of(FIPS, Set.of("7")));

        held.holds(FIPS, "7");
        held.versions(FIPS);
        held.newestVersion(FIPS);

        assertEquals(1, reads[0]);
    }

    @Test
    public void aVersionTheCatalogDoesNotListIsNotHeld() {
        // A file dropped in for a version the catalog has no entry for must
        // not become "latest": the list would not offer it.
        LocalCodeSets held = new LocalCodeSets(() -> Map.of(BRAND, Set.of("15", "16")), Map::of,
                () -> Map.of(BRAND, Set.of("14", "15")));

        assertEquals(List.of("15"), held.versions(BRAND));
        assertEquals("15", held.newestVersion(BRAND));
        assertFalse(held.holds(BRAND, "16"));
    }

    @Test
    public void aCodeSetTheCatalogDoesNotListIsNotHeld() {
        LocalCodeSets held = new LocalCodeSets(() -> Map.of("1.2.3", Set.of("1")), Map::of, Map::of);

        assertEquals(List.of(), held.versions("1.2.3"));
    }

    @Test
    public void anOidWrittenWithAStraySpaceIsTheSameCodeSet() {
        // Two PHIN VADS code sets carry a trailing space in their OID.
        LocalCodeSets held = held(Map.of("1.2.3", Set.of("1")), Map.of("1.2.3 ", Set.of("2")));

        assertTrue(held.holds("1.2.3 ", "1"));
        assertEquals(List.of("1", "2"), held.versions("1.2.3"));
    }

    @Test
    public void theSpellingTheStoreUsesIsFoundFromTheTrimmedOid() {
        LocalCodeSets held = new LocalCodeSets(() -> Map.of("1.2.3", Set.of("1")), Map::of, () -> Map.of("1.2.3 ", Set.of("1")));

        assertEquals("1.2.3 ", held.identifier("1.2.3"));
        assertEquals("1.2.3 ", held.identifier("1.2.3 "));
        assertEquals("9.9", held.identifier("9.9"));
        assertEquals(List.of("1"), held.versions(held.identifier("1.2.3")));
    }

    @Test
    public void anIdentifierTheStoreHasIsGivenBackUnchanged() {
        LocalCodeSets held = new LocalCodeSets(Map::of, Map::of, () -> Map.of("1.2.3", Set.of("1"), "1.2.3 ", Set.of("1")));

        assertEquals("1.2.3", held.identifier("1.2.3"));
        assertEquals("1.2.3 ", held.identifier("1.2.3 "));
    }

    @Test
    public void onlyAMissingTrailingSpaceIsMadeUpFor() {
        LocalCodeSets held = new LocalCodeSets(Map::of, Map::of,
                () -> Map.of("1.2.3 ", Set.of("1"), "4.5.6", Set.of("1"), " 7.8.9", Set.of("1"), "7.7.7\t", Set.of("1")));

        assertEquals("1.2.3 ", held.identifier("1.2.3"));
        // A space in front, or another character at the end, is a different identifier.
        assertEquals("7.8.9", held.identifier("7.8.9"));
        assertEquals("7.7.7", held.identifier("7.7.7"));
        // Padding that the store does not have is not stripped.
        assertEquals("4.5.6 ", held.identifier("4.5.6 "));
        assertEquals(" 1.2.3", held.identifier(" 1.2.3"));
        assertEquals(" 4.5.6", held.identifier(" 4.5.6"));
    }
}
