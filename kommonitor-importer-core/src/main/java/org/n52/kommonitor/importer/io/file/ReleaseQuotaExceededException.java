package org.n52.kommonitor.importer.io.file;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public final class ReleaseQuotaExceededException extends ResponseStatusException {

    public ReleaseQuotaExceededException() {
        super(
                HttpStatus.TOO_MANY_REQUESTS,
                "Release quota reached. Try again after released files expire.");
    }
}
