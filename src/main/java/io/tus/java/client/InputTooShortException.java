package io.tus.java.client;

import java.io.EOFException;

/**
 * Thrown if the input has ended before all data of an upload was read. Unlike other I/O errors, such as an interrupted
 * connection, {@link TusExecutor} does not retry it: The missing data is not coming back, and if the file has been
 * replaced in the meantime, the upload would end up with parts of both files.
 */
class InputTooShortException extends EOFException {
    InputTooShortException(String message) {
        super(message);
    }
}
