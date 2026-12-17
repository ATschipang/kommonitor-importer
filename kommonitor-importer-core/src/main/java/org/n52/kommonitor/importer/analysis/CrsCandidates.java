package org.n52.kommonitor.importer.analysis;

import static org.n52.kommonitor.importer.analysis.AnalysisModels.CrsCandidate;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.Document;
import static org.n52.kommonitor.importer.analysis.AnalysisModels.finding;

import java.util.List;

import org.geotools.api.referencing.FactoryException;
import org.geotools.api.referencing.crs.CoordinateReferenceSystem;
import org.geotools.api.referencing.operation.TransformException;
import org.geotools.geometry.jts.ReferencedEnvelope;
import org.geotools.referencing.CRS;

/** Advisory CRS plausibility check. Never sets the converter's CRS or transforms source data. */
public final class CrsCandidates {

    private static final List<String> CODES =
            List.of("EPSG:25832", "EPSG:4326", "EPSG:3857", "EPSG:31466", "EPSG:31467");

    private CrsCandidates() {}

    public static void evaluate(Document doc, double[] targetExtent) {
        if (doc.declaredCrs != null && fits(doc.extent, doc.declaredCrs, targetExtent)) {
            return;
        }
        for (String code : CODES) {
            AnalysisBudget.check();
            boolean matches = fits(doc.extent, code, targetExtent);
            String reason = targetExtent == null
                    ? "Cannot suggest a CRS without a readable target extent."
                    : doc.extent == null
                            ? "Cannot suggest a CRS without source coordinates."
                            : matches
                                    ? "With " + code
                                            + " as the source CRS, the extent transformed to EPSG:4326 falls within the target extent."
                                    : "With " + code
                                            + " as the source CRS, the source extent does not fit within the target extent in EPSG:4326.";
            doc.crsCandidates.add(new CrsCandidate(code, matches, reason));
        }
        List<CrsCandidate> matches =
                doc.crsCandidates.stream().filter(CrsCandidate::fits).toList();
        doc.crsSuggestion = matches.size() == 1 ? matches.get(0).code() : null;
        doc.findings.add(finding(
                "DECISION",
                "CRS",
                "CRS_CANDIDATE",
                (doc.declaredCrs == null
                                ? "The .prj file does not provide a reliable CRS. "
                                : "The target extent does not support the CRS declared in the .prj file. ")
                        + (doc.crsSuggestion == null
                                ? "Choose a CRS from the fixed candidate list and confirm it."
                                : "The only matching candidate is " + doc.crsSuggestion
                                        + ". Explicit confirmation is required."),
                null,
                "Full source extent compared with the Data Management target extent using a fixed candidate list"));
    }

    private static boolean fits(double[] source, String code, double[] target) {
        if (source == null || target == null) {
            return false;
        }
        for (double value : source) {
            if (!Double.isFinite(value)) {
                return false;
            }
        }
        for (double value : target) {
            if (!Double.isFinite(value)) {
                return false;
            }
        }
        try {
            // Coordinates and GeoJSON extents are x/y (longitude/latitude in EPSG:4326).
            CoordinateReferenceSystem from = CRS.decode(code, true);
            CoordinateReferenceSystem wgs84 = CRS.decode("EPSG:4326", true);
            if (CRS.equalsIgnoreMetadata(from, wgs84)
                    && (source[0] < -180 || source[2] > 180 || source[1] < -90 || source[3] > 90)) {
                return false;
            }
            ReferencedEnvelope bounds =
                    new ReferencedEnvelope(source[0], source[2], source[1], source[3], from).transform(wgs84, true, 20);
            double[] projected = {bounds.getMinX(), bounds.getMinY(), bounds.getMaxX(), bounds.getMaxY()};
            for (double value : projected) {
                if (!Double.isFinite(value)) {
                    return false;
                }
            }
            if (projected[0] < -180 || projected[2] > 180 || projected[1] < -90 || projected[3] > 90) {
                return false;
            }
            // A tiny angular tolerance avoids rejecting identical envelopes on round trips.
            double epsilon = 1e-6;
            return projected[0] >= target[0] - epsilon
                    && projected[1] >= target[1] - epsilon
                    && projected[2] <= target[2] + epsilon
                    && projected[3] <= target[3] + epsilon;
        } catch (FactoryException
                | TransformException
                | IllegalArgumentException invalid) {
            return false;
        } catch (RuntimeException failure) {
            // GeoTools wraps TransformException when envelope stack traces are disabled.
            // Invalid candidates are expected; unrelated runtime failures must still abort.
            if (failure.getCause() instanceof TransformException) {
                return false;
            }
            throw failure;
        }
    }
}
