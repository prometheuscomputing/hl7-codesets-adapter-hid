package gov.nist.hit.hl7.codeset.adapter.serviceImpl;

import gov.nist.hit.hl7.codeset.adapter.controller.ExportController;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The export copied PHIN VADS to files while the service existed. With the
 * service retired there is nothing to copy, and the job must say so instead
 * of grinding through four thousand versions that can only fail.
 */
public class PhinvadsExportServiceRetiredTest {

    @Test
    public void theExportRefusesToStartOnceThePhinvadsServiceIsRetired() {
        LocalCodeSets local = new LocalCodeSets(Map::of, Map::of, Map::of);
        PhinvadsServiceImpl retired = new PhinvadsServiceImpl(null, null, null, 24, local, null, null);
        PhinvadsExportService export = new PhinvadsExportService(null, null, null, retired);

        assertEquals("RETIRED", export.runFullExport(true, 0).get("status"));
        // Asked again it refuses again: no run was left marked as in progress.
        assertEquals("RETIRED", export.runFullExport(true, 0).get("status"));
    }

    @Test
    public void theExportEndpointSaysSoInsteadOfReportingAStart() {
        LocalCodeSets local = new LocalCodeSets(Map::of, Map::of, Map::of);
        PhinvadsServiceImpl retired = new PhinvadsServiceImpl(null, null, null, 24, local, null, null);
        ExportController endpoint = new ExportController(new PhinvadsExportService(null, null, null, retired));

        assertEquals("RETIRED", endpoint.startExport(null, null).getBody().get("status"));
    }
}
