package gov.nist.hit.hl7.codeset.adapter.serviceImpl;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import gov.nist.hit.hl7.codeset.adapter.model.Codeset;
import gov.nist.hit.hl7.codeset.adapter.model.CodesetVersion;
import gov.nist.hit.hl7.codeset.adapter.model.VersionMetadata;
import gov.nist.hit.hl7.codeset.adapter.model.response.CodesetMetadataResponse;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.mongodb.core.MongoOperations;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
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
     */
    public static int reconcile(MongoOperations mongo, List<CodesetMetadataResponse> catalog) {
        Map<String, Codeset> stored = new HashMap<>();
        for (Codeset codeset : mongo.find(Query.query(Criteria.where("provider").is("phinvads")), Codeset.class)) {
            stored.putIfAbsent(codeset.getIdentifier(), codeset);
        }
        Map<String, Map<String, CodesetVersion>> rows = new HashMap<>();
        for (CodesetVersion row : mongo.find(new Query(), CodesetVersion.class)) {
            if (row.getCodesetId() != null) {
                rows.computeIfAbsent(row.getCodesetId(), k -> new HashMap<>()).putIfAbsent(row.getVersion(), row);
            }
        }

        int written = 0;
        for (CodesetMetadataResponse entry : catalog) {
            boolean changed = false;
            Codeset codeset = stored.get(entry.getId());
            if (codeset == null) {
                codeset = new Codeset();
                codeset.setIdentifier(entry.getId());
                codeset.setName(entry.getName());
                codeset.setProvider("phinvads");
                codeset.setDateUpdated(entry.getLatestStableVersion() == null ? null : entry.getLatestStableVersion().getDate());
                // Saved first: the version rows carry the id Mongo gives it.
                codeset = mongo.save(codeset);
                changed = true;
            }
            if (codeset.getVersions() == null) {
                codeset.setVersions(new ArrayList<>());
            }
            if (codeset.getCodeSetVersions() == null) {
                codeset.setCodeSetVersions(new HashSet<>());
            }
            Map<String, CodesetVersion> known = rows.getOrDefault(codeset.getId(), Map.of());
            for (VersionMetadata v : entry.getVersions()) {
                CodesetVersion row = known.get(v.getVersion());
                if (row == null) {
                    row = new CodesetVersion();
                    row.setCodesetId(codeset.getId());
                    row.setVersion(v.getVersion());
                    row.setDateUpdated(v.getDate());
                    row.setCodesStatus(CodesetVersion.CodesStatus.PENDING);
                    row = mongo.save(row);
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
}
