package com.example.jobwatch.source;

// A job site could not be read: bad status, unreadable response, or too many failed retries.
public class SourceException extends RuntimeException {

    public SourceException(String message) {
        super(message);
    }

    public SourceException(String message, Throwable cause) {
        super(message, cause);
    }
}
