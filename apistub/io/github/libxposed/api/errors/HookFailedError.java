package io.github.libxposed.api.errors;

/** Compile stub. */
public class HookFailedError extends RuntimeException {
    public HookFailedError(String message) {
        super(message);
    }

    public HookFailedError(String message, Throwable cause) {
        super(message, cause);
    }
}
