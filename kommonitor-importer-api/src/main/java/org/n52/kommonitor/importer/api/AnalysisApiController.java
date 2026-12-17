package org.n52.kommonitor.importer.api;

import java.security.Principal;
import java.util.List;
import java.util.Map;

import org.n52.kommonitor.importer.analysis.AnalysisModels.Preview;
import org.n52.kommonitor.importer.analysis.AnalysisModels.PreviewRequest;
import org.n52.kommonitor.importer.analysis.AnalysisModels.Request;
import org.n52.kommonitor.importer.analysis.AnalysisModels;
import org.n52.kommonitor.importer.analysis.AnalysisRejectedException;
import org.n52.kommonitor.importer.api.analysis.AnalysisSessionService;
import org.n52.kommonitor.importer.exceptions.WebSourceFetchException;
import org.n52.kommonitor.importer.io.file.ReleaseQuotaExceededException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

/** Additive authenticated analysis surface. Final imports remain on the existing API. */
@BaseController
public class AnalysisApiController {

    @Value("${kommonitor.importer.analysis.enabled:true}")
    private boolean enabled = true;

    private final AnalysisSessionService sessions;

    public AnalysisApiController(AnalysisSessionService sessions) {
        this.sessions = sessions;
    }

    @PostMapping(
            value = "/analysis",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> analyzeUpload(
            @RequestPart("request") Request request,
            @RequestPart(value = "file", required = false) MultipartFile file,
            Principal principal)
            throws Exception {
        return ResponseEntity.status(HttpStatus.CREATED).body(sessions.analyze(owner(principal), request, file));
    }

    @PostMapping(
            value = "/analysis",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> analyze(@RequestBody Request request, Principal principal)
            throws Exception {
        return ResponseEntity.status(HttpStatus.CREATED).body(sessions.analyze(owner(principal), request, null));
    }

    @PostMapping(
            value = "/analysis/{id}/preview",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public Preview preview(@PathVariable("id") String id, @RequestBody PreviewRequest request, Principal principal)
            throws Exception {
        return sessions.preview(owner(principal), id, request);
    }

    @DeleteMapping("/analysis/{id}")
    public ResponseEntity<Void> delete(@PathVariable("id") String id, Principal principal) throws Exception {
        sessions.delete(owner(principal), id);
        return ResponseEntity.noContent().build();
    }

    private String owner(Principal principal) {
        if (!enabled) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Analysis is disabled.");
        }
        if (principal == null
                || principal.getName() == null
                || principal.getName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sign in to use analysis.");
        }
        return principal.getName();
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> failure(Exception failure) {
        if (failure instanceof ResponseStatusException status) {
            String code =
                    status instanceof ReleaseQuotaExceededException ? "RELEASE_QUOTA_EXCEEDED" : "ANALYSIS_REJECTED";
            return ResponseEntity.status(status.getStatusCode())
                    .body(Map.of(
                            "code",
                            code,
                            "message",
                            status.getReason() == null ? "Analysis rejected." : status.getReason()));
        }
        if (failure instanceof AnalysisRejectedException rejected) {
            return ResponseEntity.status(rejected.getStatus())
                    .body(Map.of(
                            "code",
                            rejected.getCode(),
                            "message",
                            rejected.getMessage(),
                            "findings",
                            List.of(AnalysisModels.finding(
                                    "ERROR",
                                    "TECHNICAL",
                                    rejected.getCode(),
                                    rejected.getMessage(),
                                    null,
                                    "Analysis stopped"))));
        }
        if (failure instanceof WebSourceFetchException) {
            return ResponseEntity.badRequest()
                    .body(
                            Map.of(
                                    "code", "WEB_SOURCE_FETCH_FAILED",
                                    "message",
                                            "Could not retrieve the web source. Check the URL, availability, and operator approval."));
        }
        // Never expose URLs, source values, local paths or transport exception chains.
        return ResponseEntity.badRequest()
                .body(
                        Map.of(
                                "code",
                                "ANALYSIS_FAILED",
                                "message",
                                "Could not process the source or mapping. Check the format, structure, and required parameters."));
    }
}
