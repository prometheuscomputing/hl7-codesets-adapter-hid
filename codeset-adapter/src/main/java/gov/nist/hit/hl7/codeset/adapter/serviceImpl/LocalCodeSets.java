package gov.nist.hit.hl7.codeset.adapter.serviceImpl;

import gov.nist.hit.hl7.codeset.adapter.model.Codeset;
import gov.nist.hit.hl7.codeset.adapter.model.CodesetVersion;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;

/**
 * The code set versions this adapter holds codes for on its own: the
 * exported files and the versions whose codes were stored in Mongo while
 * PHIN VADS still answered, as far as the stored catalog lists them. CDC
 * switched PHIN VADS off on 2026-11-16, so nothing outside this list can be
 * served.
 */
@Service
public class LocalCodeSets {

    private final Supplier<Map<String, Set<String>>> files;
    private final Supplier<Map<String, Set<String>>> stored;
    private final Supplier<Map<String, Set<String>>> listed;
    private volatile Map<String, List<String>> held;
    // Identifier without its trailing space to the stored identifier, for the
    // code sets the catalog stores only with that space.
    private volatile Map<String, String> spelled = Map.of();

    @Autowired
    public LocalCodeSets(PhinvadsFallbackService files, MongoOperations mongo) {
        this(files::exportedVersions, () -> storedVersions(mongo), () -> listedVersions(mongo));
    }

    LocalCodeSets(Supplier<Map<String, Set<String>>> files, Supplier<Map<String, Set<String>>> stored,
                  Supplier<Map<String, Set<String>>> listed) {
        this.files = files;
        this.stored = stored;
        this.listed = listed;
    }

    public boolean holds(String oid, String version) {
        return versions(oid).contains(version);
    }

    /** The versions held for a code set, oldest first. */
    public List<String> versions(String oid) {
        return held().getOrDefault(oid.trim(), List.of());
    }

    /** The highest version held, or null when there is none. */
    public String newestVersion(String oid) {
        List<String> versions = versions(oid);
        return versions.isEmpty() ? null : versions.get(versions.size() - 1);
    }

    /**
     * The identifier as the stored catalog spells it when the one given only
     * lacks the space the stored one carries; otherwise the one given.
     */
    public String identifier(String oid) {
        held();
        return spelled.getOrDefault(oid, oid);
    }

    /** Reads the held versions now, so the first request does not wait for it. */
    public void load() {
        held();
    }

    private Map<String, List<String>> held() {
        Map<String, List<String>> current = held;
        if (current == null) {
            synchronized (this) {
                current = held;
                if (current == null) {
                    current = read();
                    held = current;
                }
            }
        }
        return current;
    }

    private Map<String, List<String>> read() {
        Map<String, Set<String>> all = new HashMap<>();
        merge(all, files.get());
        merge(all, stored.get());
        // Only what the catalog lists counts: the code set list, "latest",
        // the codes and the version metadata must all name the same versions.
        Map<String, Set<String>> catalog = new HashMap<>();
        Map<String, Set<String>> asStored = listed.get();
        merge(catalog, asStored);
        Map<String, String> spellings = new HashMap<>();
        for (String oid : new TreeSet<>(asStored.keySet())) {
            String trimmed = oid.replaceFirst(" +$", "");
            if (!trimmed.equals(oid) && !asStored.containsKey(trimmed)) {
                spellings.putIfAbsent(trimmed, oid);
            }
        }
        // Set before held is: identifier() reads held first, then this.
        spelled = Map.copyOf(spellings);
        Map<String, List<String>> sorted = new HashMap<>();
        all.forEach((oid, versions) -> {
            List<String> list = new ArrayList<>(versions);
            list.retainAll(catalog.getOrDefault(oid, Set.of()));
            list.removeIf(v -> !v.matches("\\d{1,9}"));
            list.sort(Comparator.comparingInt(Integer::parseInt));
            sorted.put(oid, List.copyOf(list));
        });
        return sorted;
    }

    /** Keyed by the trimmed OID: two PHIN VADS code sets end theirs with a space. */
    private static void merge(Map<String, Set<String>> into, Map<String, Set<String>> from) {
        from.forEach((oid, versions) -> into.computeIfAbsent(oid.trim(), k -> new HashSet<>()).addAll(versions));
    }

    /** The versions the stored catalog lists for each PHIN VADS code set, by its identifier as stored. */
    private static Map<String, Set<String>> listedVersions(MongoOperations mongo) {
        Map<String, Set<String>> out = new HashMap<>();
        // Only the two fields read here: loading whole code sets would also
        // resolve every link to their version rows.
        Query query = Query.query(Criteria.where("provider").is("phinvads"));
        query.fields().include("identifier", "versions");
        for (Codeset codeset : mongo.find(query, Codeset.class)) {
            if (codeset.getIdentifier() == null || codeset.getVersions() == null) {
                continue;
            }
            Set<String> versions = out.computeIfAbsent(codeset.getIdentifier(), k -> new HashSet<>());
            codeset.getVersions().forEach(v -> versions.add(v.getVersion()));
        }
        return out;
    }

    /** Versions whose codes an earlier import stored in Mongo. */
    private static Map<String, Set<String>> storedVersions(MongoOperations mongo) {
        Map<String, Set<String>> out = new HashMap<>();
        List<CodesetVersion> saved = mongo.find(
                Query.query(Criteria.where("codesStatus").is(CodesetVersion.CodesStatus.SAVED)), CodesetVersion.class);
        Map<String, String> oidById = new HashMap<>();
        for (CodesetVersion version : saved) {
            if (version.getCodesetId() == null || version.getVersion() == null) {
                continue;
            }
            String oid = oidById.computeIfAbsent(version.getCodesetId(), id -> {
                Codeset codeset = mongo.findById(id, Codeset.class);
                boolean ours = codeset != null && codeset.getIdentifier() != null && "phinvads".equals(codeset.getProvider());
                return ours ? codeset.getIdentifier() : "";
            });
            if (!oid.isEmpty()) {
                out.computeIfAbsent(oid, k -> new HashSet<>()).add(version.getVersion());
            }
        }
        return out;
    }
}
