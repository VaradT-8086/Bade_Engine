package edu.mitwpu.bade.binary;

/** The file cannot be loaded; the message is shown to the user as-is. */
public class InvalidBinaryException extends Exception {
    public InvalidBinaryException(String userMessage) {
        super(userMessage);
    }

    public InvalidBinaryException(String userMessage, Throwable cause) {
        super(userMessage, cause);
    }
}
