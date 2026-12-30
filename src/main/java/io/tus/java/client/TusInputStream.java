package io.tus.java.client;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * TusInputStream is an internal abstraction above an InputStream which allows seeking to a
 * position relative to the beginning of the stream. In comparision {@link InputStream#skip(long)}
 * only supports skipping bytes relative to the current position.
 */
class TusInputStream {
    private InputStream stream;
    private long bytesRead;
    private long lastMark = -1;

    /**
     * Create a new TusInputStream which reads from and operates on the supplied stream.
     *
     * @param stream The stream to read from
     */
    TusInputStream(InputStream stream) {
        if (!stream.markSupported()) {
            stream = new BufferedInputStream(stream);
        }

        this.stream = stream;
    }

    /**
     * Read a specific amount of bytes from the stream and write them to the start of the supplied
     * buffer.
     * See {@link InputStream#read(byte[], int, int)} for more details.
     *
     * @param buffer The array to write the bytes to
     * @param length Number of bytes to read at most
     * @return Actual number of bytes read
     * @throws IOException
     */
    public int read(byte[] buffer, int length) throws IOException {
        int bytesReadNow = stream.read(buffer, 0, length);
        if (bytesReadNow > 0) {
            bytesRead += bytesReadNow;
        }
        return bytesReadNow;
    }

    /**
     * Seek to the position relative to the start of the stream.
     *
     * @param position Absolute position to seek to
     * @throws IOException Thrown if the position cannot be reached, because it is after the end of the stream or
     *                     before the data which the stream can still provide.
     */
    public void seekTo(long position) throws IOException {
        checkSeekBack(position);

        if (lastMark != -1) {
            stream.reset();
            bytesRead = lastMark;
            lastMark = -1;
        }

        // InputStream#skip may skip fewer bytes than requested, or none at all, before the end of the stream.
        while (bytesRead < position) {
            long skipped = stream.skip(position - bytesRead);
            if (skipped <= 0) {
                if (stream.read() == -1) {
                    throw new InputTooShortException("cannot seek to position " + position
                            + " because the stream ends at position " + bytesRead);
                }
                skipped = 1;
            }
            bytesRead += skipped;
        }
    }

    /**
     * Check whether the position is before the last mark, without moving the stream. Going back can still fail if the
     * mark has been invalidated, because too much has been read since then.
     *
     * @param position Absolute position to seek to
     * @throws IOException Thrown if the position is before the last mark, or before the current position without one.
     */
    void checkSeekBack(long position) throws IOException {
        long earliest = lastMark != -1 ? lastMark : bytesRead;
        if (position < earliest) {
            throw new IOException("cannot seek back to position " + position + " because the stream can only go back "
                    + "to position " + earliest);
        }
    }

    /**
     * Mark the current position to allow seeking to a position after this mark.
     * See {@link InputStream#mark(int)} for details.
     *
     * @param readLimit Number of bytes to read before this mark gets invalidated
     */
    public void mark(int readLimit) {
        lastMark = bytesRead;
        stream.mark(readLimit);
    }

    /**
     * Check whether the stream has no more data, without changing the position. This blocks until data is available or
     * the end is reached, and replaces a previous mark.
     *
     * @return Whether the end of the stream has been reached
     * @throws IOException
     */
    public boolean isAtEnd() throws IOException {
        mark(1);
        boolean atEnd = stream.read() == -1;
        stream.reset();
        return atEnd;
    }

    /**
     * Close the underlying instance of InputStream.
     *
     * @throws IOException
     */
    public void close() throws IOException {
        stream.close();
    }
}
