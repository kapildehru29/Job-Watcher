package com.example.jobwatch.workday;

public class WorkdayException extends RuntimeException{

    public WorkdayException(String message) {
        super(message);
    }

    public WorkdayException(String message, Throwable cause) {
        super(message, cause);
    }
}