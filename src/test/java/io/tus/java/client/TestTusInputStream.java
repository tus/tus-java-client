package io.tus.java.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;

import org.junit.Test;

/**
 * Test class for {@link TusInputStream}.
 */
public class TestTusInputStream {
    /**
     * A stream which skips fewer bytes than requested, as permitted by {@link java.io.InputStream#skip(long)}.
     */
    private static class ShortSkipInputStream extends ByteArrayInputStream {
        private final long maxSkip;

        ShortSkipInputStream(byte[] content, long maxSkip) {
            super(content);
            this.maxSkip = maxSkip;
        }

        @Override
        public synchronized long skip(long n) {
            return super.skip(Math.min(n, maxSkip));
        }
    }

    /**
     * Verifies, that seeking reaches the position if the stream skips fewer bytes at once or none at all.
     * @throws IOException
     */
    @Test
    public void testSeekToWithShortSkips() throws IOException {
        for (int maxSkip = 0; maxSkip <= 2; maxSkip++) {
            TusInputStream input = new TusInputStream(new ShortSkipInputStream("abcdef".getBytes(), maxSkip));
            byte[] buffer = new byte[1];

            input.seekTo(3);
            input.mark(10);
            assertEquals(1, input.read(buffer, 1));
            assertEquals('d', buffer[0]);

            // Seek relative to the mark
            input.seekTo(5);
            assertEquals(1, input.read(buffer, 1));
            assertEquals('f', buffer[0]);
        }
    }

    /**
     * Verifies, that seeking to the end of the stream is possible, but seeking past it is an error.
     * @throws IOException
     */
    @Test
    public void testSeekToEnd() throws IOException {
        byte[] content = "abcdef".getBytes();

        TusInputStream input = new TusInputStream(new ByteArrayInputStream(content));
        input.seekTo(6);
        assertEquals(-1, input.read(new byte[1], 1));

        assertThrows(EOFException.class, () -> new TusInputStream(new ByteArrayInputStream(content)).seekTo(7));
    }

    /**
     * Verifies, that a position before the mark is an error which does not move the stream.
     * @throws IOException
     */
    @Test
    public void testSeekBeforeMark() throws IOException {
        TusInputStream input = new TusInputStream(new ByteArrayInputStream("abcdef".getBytes()));
        byte[] buffer = new byte[1];
        input.seekTo(2);
        input.mark(10);
        assertEquals(1, input.read(buffer, 1));

        assertThrows(IOException.class, () -> input.seekTo(1));
        assertEquals(1, input.read(buffer, 1));
        assertEquals('d', buffer[0]);

        input.seekTo(2);
        assertEquals(1, input.read(buffer, 1));
        assertEquals('c', buffer[0]);
    }

    /**
     * Verifies, that seeking to the same position again does not move the stream, also after its end was reached.
     * @throws IOException
     */
    @Test
    public void testSeekToSamePosition() throws IOException {
        TusInputStream input = new TusInputStream(new ByteArrayInputStream("abcdef".getBytes()));
        input.seekTo(6);
        assertEquals(-1, input.read(new byte[1], 1));
        input.seekTo(6);
        input.mark(10);
        input.seekTo(6);
        assertEquals(-1, input.read(new byte[1], 1));
    }

    /**
     * Verifies, that seeking to a position before the mark is an error instead of continuing at the wrong position.
     * @throws IOException
     */
    @Test
    public void testSeekToBeforeMark() throws IOException {
        TusInputStream input = new TusInputStream(new ByteArrayInputStream("abcdef".getBytes()));
        input.seekTo(3);
        input.mark(10);
        assertThrows(IOException.class, () -> input.seekTo(2));
    }
}
