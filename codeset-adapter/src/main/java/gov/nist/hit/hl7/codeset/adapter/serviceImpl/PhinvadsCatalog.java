package gov.nist.hit.hl7.codeset.adapter.serviceImpl;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import gov.nist.hit.hl7.codeset.adapter.model.Codeset;
import gov.nist.hit.hl7.codeset.adapter.model.CodesetVersion;
import gov.nist.hit.hl7.codeset.adapter.model.VersionMetadata;
import gov.nist.hit.hl7.codeset.adapter.model.response.CodesetMetadataResponse;
import org.bson.types.ObjectId;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * The list of PHIN VADS code sets and their versions as it stood when CDC
 * retired the service (2026-11-16). The adapter used to rebuild this list
 * from PHIN VADS at every start; it now ships with it, in the same shape the
 * code set list of the API has.
 */
public final class PhinvadsCatalog {

    static final String RESOURCE = "data/phinvads-export/catalog.json";

    private PhinvadsCatalog() {
    }

    public static List<CodesetMetadataResponse> bundled() throws IOException {
        ObjectMapper mapper = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        try (InputStream in = new ClassPathResource(RESOURCE).getInputStream()) {
            return mapper.readValue(in, new TypeReference<List<CodesetMetadataResponse>>() { });
        }
    }

    /**
     * Brings a store in line with the catalog and returns how many code sets
     * were written. Only what is missing is added: a code set, a version row,
     * the link from a set to one of its versions. Nothing the store already
     * has is changed or removed, so versions imported while PHIN VADS still
     * answered keep their codes, and a start that was cut short is finished
     * by the next one.
     *
     * A row written here gets an id worked out from what it stands for, so
     * two instances that start on an empty store at the same moment write
     * each code set and each version once: the second insert is refused and
     * the row that is there is used.
     */
    public static int reconcile(MongoOperations mongo, List<CodesetMetadataResponse> catalog) {
        Map<String, Codeset> stored = new HashMap<>();
        Map<String, String> identifierById = new HashMap<>();
        List<String> twice = new ArrayList<>();
        for (Codeset codeset : mongo.find(Query.query(Criteria.where("provider").is("phinvads")), Codeset.class)) {
            if (stored.putIfAbsent(codeset.getIdentifier(), codeset) != null) {
                twice.add(codeset.getIdentifier());
            }
            identifierById.put(codeset.getId(), codeset.getIdentifier());
        }
        Map<String, Map<String, CodesetVersion>> rows = new HashMap<>();
        for (CodesetVersion row : mongo.find(new Query(), CodesetVersion.class)) {
            if (row.getCodesetId() != null) {
                boolean again = rows.computeIfAbsent(row.getCodesetId(), k -> new HashMap<>()).putIfAbsent(row.getVersion(), row) != null;
                if (again && row.getVersion() != null && identifierById.containsKey(row.getCodesetId())) {
                    twice.add(identifierById.get(row.getCodesetId()) + " version " + row.getVersion());
                }
            }
        }
        if (!twice.isEmpty()) {
            // Every request for such a code set fails on the second row, so
            // starting would mean serving errors. Nothing is removed here:
            // which of two rows carries imported codes is for a person to see.
            throw new IllegalStateException(twice.size() + " PHIN VADS code sets or versions are stored more than once ("
                    + String.join("; ", twice.subList(0, Math.min(5, twice.size()))) + (twice.size() > 5 ? "; ..." : "")
                    + "). Remove the extra rows from the codeset and codesetVersion collections and start again.");
        }

        int written = 0;
        for (CodesetMetadataResponse entry : catalog) {
            boolean changed = false;
            Codeset codeset = stored.get(entry.getId());
            if (codeset == null) {
                codeset = new Codeset();
                codeset.setId(stableId("set|" + entry.getId()));
                codeset.setIdentifier(entry.getId());
                codeset.setName(entry.getName());
                codeset.setProvider("phinvads");
                codeset.setDateUpdated(entry.getLatestStableVersion() == null ? null : entry.getLatestStableVersion().getDate());
                // Stored first: the version rows carry its id.
                codeset = insertOrFetch(mongo, codeset, codeset.getId(), Codeset.class);
                changed = true;
            }
            if (codeset.getVersions() == null) {
                codeset.setVersions(new ArrayList<>());
            }
            if (codeset.getCodeSetVersions() == null) {
                // In the order they are added, so the same catalog always gives the same document.
                codeset.setCodeSetVersions(new LinkedHashSet<>());
            }
            Map<String, CodesetVersion> known = rows.getOrDefault(codeset.getId(), Map.of());
            for (VersionMetadata v : entry.getVersions()) {
                CodesetVersion row = known.get(v.getVersion());
                if (row == null) {
                    row = new CodesetVersion();
                    row.setId(stableId("version|" + entry.getId() + "|" + v.getVersion()));
                    row.setCodesetId(codeset.getId());
                    row.setVersion(v.getVersion());
                    row.setDateUpdated(v.getDate());
                    row.setCodesStatus(CodesetVersion.CodesStatus.PENDING);
                    row = insertOrFetch(mongo, row, row.getId(), CodesetVersion.class);
                }
                String rowId = row.getId();
                if (codeset.getCodeSetVersions().stream().noneMatch(linked -> linked != null && rowId != null && rowId.equals(linked.getId()))) {
                    codeset.getCodeSetVersions().add(row);
                    changed = true;
                }
                if (codeset.getVersions().stream().noneMatch(listed -> v.getVersion().equals(listed.getVersion()))) {
                    codeset.getVersions().add(v);
                    changed = true;
                }
            }
            if (codeset.getLatestVersion() == null && entry.getLatestStableVersion() != null) {
                codeset.setLatestVersion(entry.getLatestStableVersion());
                changed = true;
            }
            if (changed) {
                mongo.save(codeset);
                written++;
            }
        }
        return written;
    }

    /** Stores a new row, or gives back the one another instance stored under the same id a moment earlier. */
    private static <T> T insertOrFetch(MongoOperations mongo, T fresh, String id, Class<T> type) {
        try {
            return mongo.insert(fresh);
        } catch (DuplicateKeyException e) {
            T there = mongo.findById(id, type);
            return there != null ? there : fresh;
        }
    }

    /** The same 24 hex digits for the same key at every start, in the form MongoDB uses for its own ids. */
    static String stableId(String key) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(("phinvads|" + key).getBytes(StandardCharsets.UTF_8));
            return new ObjectId(Arrays.copyOf(digest, 12)).toHexString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
