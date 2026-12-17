package org.n52.kommonitor.importer.exceptions;

import java.io.IOException;

/** A web response could not be fetched. Its content has not been inspected. */
public class WebSourceFetchException extends DataSourceRetrieverException {

    public WebSourceFetchException(String message, IOException cause) {
        super(message, cause);
    }
}
