package io.tus.java.client;

import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Sends the body of a single request and fails if the network accepts no data for too long, because
 * {@link HttpURLConnection} has no timeout for this. A blocked write can not be ended from its own thread. Hence, another
 * thread writes, and the caller only waits for it until the time is over.
 */
final class WriteTimeoutStream extends OutputStream {
    // The timeout applies to each of these parts, so that a slow connection is not mistaken for a blocked one.
    private static final int PART_SIZE = 16 * 1024;
    // The thread ends after this time without a write, and the next write starts another one.
    private static final int IDLE_TIME = 100;

    private final HttpURLConnection connection;
    private final OutputStream output;
    private final int timeout;
    private final ThreadPoolExecutor writer;
    // A blocked write can still read its data after the timeout, when the caller may already use its own array again.
    private final byte[] part = new byte[PART_SIZE];
    private volatile Thread writerThread;
    private boolean timedOut;

    /**
     * Create a new stream for a request's body.
     *
     * @param connection Connection of the request
     * @param timeout Timeout in milliseconds, greater than 0
     * @throws IOException Thrown if {@link HttpURLConnection#getOutputStream()} fails.
     */
    WriteTimeoutStream(HttpURLConnection connection, int timeout) throws IOException {
        this.connection = connection;
        this.output = connection.getOutputStream();
        this.timeout = timeout;
        this.writer = new ThreadPoolExecutor(1, 1, IDLE_TIME, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<Runnable>(), task -> {
            writerThread = createThread(task);
            return writerThread;
        });
        this.writer.allowCoreThreadTimeOut(true);
    }

    @Override
    public void write(int b) throws IOException {
        write(new byte[]{(byte) b}, 0, 1);
    }

    @Override
    public void write(byte[] source, int offset, int length) throws IOException {
        int position = offset;
        int remaining = length;
        while (remaining > 0) {
            int partLength = Math.min(PART_SIZE, remaining);
            failIfTimedOut();
            System.arraycopy(source, position, part, 0, partLength);
            run(() -> {
                output.write(part, 0, partLength);
                return null;
            });
            position += partLength;
            remaining -= partLength;
        }
    }

    @Override
    public void flush() throws IOException {
        run(() -> {
            output.flush();
            return null;
        });
    }

    @Override
    public void close() throws IOException {
        try {
            // This sends the end of the body.
            run(() -> {
                output.close();
                return null;
            });
        } finally {
            // End the idle thread now. Another call can still start a new one.
            writer.setKeepAliveTime(1, TimeUnit.NANOSECONDS);
        }
    }

    private void run(Callable<Void> write) throws IOException {
        failIfTimedOut();
        boolean interruptedBefore = Thread.interrupted();
        boolean interrupted = interruptedBefore;
        Future<Void> result = writer.submit(() -> {
            if (interruptedBefore) {
                Thread.currentThread().interrupt();
            }
            return write.call();
        });
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout);
        try {
            while (true) {
                try {
                    result.get(end - System.nanoTime(), TimeUnit.NANOSECONDS);
                    return;
                } catch (InterruptedException e) {
                    // Let the write decide whether it ends, as without a timeout. It does on Android, but not in Java.
                    interrupted = true;
                    writerThread.interrupt();
                    if (System.nanoTime() - end >= 0 && !result.isDone()) {
                        throw new TimeoutException();
                    }
                }
            }
        } catch (TimeoutException e) {
            timedOut = true;
            // With TLS, Java waits here until the blocked write has ended, so the caller must not do this.
            createThread(connection::disconnect).start();
            failIfTimedOut();
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof IOException) {
                throw (IOException) cause;
            }
            if (cause instanceof Error) {
                throw (Error) cause;
            }
            // The callables above can not throw any other checked exception.
            throw (RuntimeException) cause;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void failIfTimedOut() throws IOException {
        if (timedOut) {
            throw new SocketTimeoutException("no data could be sent for " + timeout + " ms");
        }
    }

    private static Thread createThread(Runnable task) {
        Thread thread = new Thread(task, "tus-write-timeout");
        thread.setDaemon(true);
        return thread;
    }
}
