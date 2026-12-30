package io.tus.java.client;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.security.KeyStore;
import java.util.Random;
import java.util.concurrent.CountDownLatch;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

import org.junit.Test;

/**
 * Test class for {@link TusClient#setWriteTimeout(int)}.
 */
public class TestWriteTimeout {
    private static final int TIMEOUT = 700;
    private static final int MIB = 1024 * 1024;
    // More than the buffers of both sockets can hold.
    private static final int SIZE = 10 * MIB;

    private final byte[] content = new byte[SIZE];

    /**
     * Fill the content with bytes which are different at every offset.
     */
    public TestWriteTimeout() {
        new Random(1).nextBytes(content);
    }

    /**
     * Verifies, that the timeout is off by default.
     */
    @Test
    public void testDefault() {
        TusClient client = new TusClient();
        assertEquals(0, client.getWriteTimeout());
        client.setWriteTimeout(TIMEOUT);
        assertEquals(TIMEOUT, client.getWriteTimeout());
    }

    /**
     * Verifies, that the upload continues at the server's offset after the server has stopped reading.
     * @throws Exception
     */
    @Test(timeout = 20000)
    public void testServerStopsReading() throws Exception {
        try (Server server = new Server(null)) {
            assertContinues(server, client(null));
            assertNoThreadLeft();
        }
    }

    /**
     * Verifies the same with TLS, where {@link HttpURLConnection#disconnect()} waits for the blocked write.
     * @throws Exception
     */
    @Test(timeout = 20000)
    public void testServerStopsReadingWithTLS() throws Exception {
        SSLContext context = createSSLContext();
        try (Server server = new Server(context)) {
            assertContinues(server, client(context));
        }
        // Java can not close a blocked TLS connection. The threads end when the server closes it.
        assertNoThreadLeft();
    }

    private void assertContinues(Server server, TusClient client) throws Exception {
        server.stallAfter = MIB;
        TusUpload upload = upload(new ByteArrayInputStream(content));
        int[] attempts = {0};
        TusExecutor executor = new TusExecutor() {
            @Override
            protected void makeAttempt() throws ProtocolException, IOException {
                attempts[0]++;
                TusUploader uploader = client.beginOrResumeUploadFromURL(upload, server.url());
                if (attempts[0] > 1) {
                    assertEquals(MIB, uploader.getOffset());
                    uploadAll(uploader);
                    return;
                }
                SocketTimeoutException e = assertThrows(SocketTimeoutException.class, () -> uploadAll(uploader));
                // Neither of these may wait again or send another request.
                assertThrows(SocketTimeoutException.class, uploader::uploadChunk);
                assertThrows(SocketTimeoutException.class, uploader::finish);
                throw e;
            }
        };
        executor.setDelays(new int[]{1});

        assertTrue(executor.makeAttempts());
        assertEquals(2, attempts[0]);
        assertEquals(2, server.patches);
        assertArrayEquals(content, server.received.toByteArray());
    }

    /**
     * Verifies, that a server which keeps reading slowly is fine, even if a single chunk takes longer than the timeout.
     * @throws Exception
     */
    @Test(timeout = 20000)
    public void testSlowServer() throws Exception {
        try (Server server = new Server(null)) {
            server.pausePerMiB = TIMEOUT / 4;
            TusUploader uploader = client(null).beginOrResumeUploadFromURL(
                    upload(new ByteArrayInputStream(content)), server.url());
            uploader.setChunkSize(SIZE);
            long start = System.nanoTime();
            uploadAll(uploader);
            assertTrue((System.nanoTime() - start) / 1000000 > 2 * TIMEOUT);
            assertEquals(1, server.patches);
            assertArrayEquals(content, server.received.toByteArray());
        }
    }

    /**
     * Verifies, that interrupting the additional thread or the one of the app does not end an upload.
     * @throws Exception
     */
    @Test(timeout = 20000)
    public void testInterruptedThread() throws Exception {
        try (Server server = new Server(null)) {
            server.pausePerMiB = TIMEOUT / 4;
            TusUploader uploader = client(null).beginOrResumeUploadFromURL(
                    upload(new ByteArrayInputStream(content)), server.url());
            int[] interrupts = {0};
            Thread uploading = Thread.currentThread();
            Thread interrupter = new Thread(() -> {
                while (!Thread.currentThread().isInterrupted()) {
                    for (Thread thread : Thread.getAllStackTraces().keySet()) {
                        if (thread.getName().equals("tus-write-timeout")) {
                            thread.interrupt();
                            uploading.interrupt();
                            interrupts[0]++;
                        }
                    }
                }
            });
            interrupter.start();
            try {
                uploadAll(uploader);
            } finally {
                interrupter.interrupt();
                while (interrupter.isAlive()) {
                    Thread.yield();
                }
            }
            // The app still learns about it.
            assertTrue(Thread.interrupted());
            assertTrue(interrupts[0] > 0);
            assertArrayEquals(content, server.received.toByteArray());
        }
    }

    /**
     * Verifies, that neither a slow input nor a paused upload triggers the timeout, and that it still works afterwards.
     * @throws Exception
     */
    @Test(timeout = 20000)
    public void testSlowInputAndPause() throws Exception {
        try (Server server = new Server(null)) {
            server.stallAfter = MIB;
            int[] reads = {0};
            InputStream slow = new ByteArrayInputStream(content) {
                @Override
                public synchronized int read(byte[] target, int offset, int length) {
                    reads[0]++;
                    if (reads[0] == 2) {
                        sleep(TIMEOUT * 3 / 2);
                    }
                    return super.read(target, offset, length);
                }
            };
            TusUploader uploader = client(null).beginOrResumeUploadFromURL(upload(slow), server.url());
            uploader.setChunkSize(1024);
            assertEquals(1024, uploader.uploadChunk());
            assertEquals(1024, uploader.uploadChunk());
            sleep(TIMEOUT * 3 / 2);
            // A paused upload does not keep the thread.
            assertNoThreadLeft();
            assertEquals(1024, uploader.uploadChunk());

            uploader.setChunkSize(SIZE);
            assertThrows(SocketTimeoutException.class, uploader::uploadChunk);
            assertEquals(1, server.patches);
        }
    }

    /**
     * Verifies, that the timeout also applies to the end of the body, which is sent when the stream is closed.
     * @throws Exception
     */
    @Test(timeout = 20000)
    public void testClose() throws Exception {
        CountDownLatch disconnected = new CountDownLatch(1);
        OutputStream output = new ByteArrayOutputStream() {
            @Override
            public void close() throws IOException {
                try {
                    disconnected.await();
                } catch (InterruptedException e) {
                    throw new IOException(e);
                }
            }
        };
        assertThrows(SocketTimeoutException.class,
                new WriteTimeoutStream(connection(output, disconnected), 50)::close);
    }

    /**
     * Verifies, that errors are the same as without a timeout, and that the stream does not keep a thread after them.
     * @throws Exception
     */
    @Test(timeout = 20000)
    public void testErrors() throws Exception {
        Throwable[] errors = {new IOException("test"), new IllegalStateException("test"), new AssertionError("test")};
        for (Throwable error : errors) {
            OutputStream output = new OutputStream() {
                @Override
                public void write(int b) throws IOException {
                    if (error instanceof IOException) {
                        throw (IOException) error;
                    }
                    if (error instanceof Error) {
                        throw (Error) error;
                    }
                    throw (RuntimeException) error;
                }
            };
            OutputStream stream = new WriteTimeoutStream(connection(output, new CountDownLatch(1)), 10000);
            assertSame(error, assertThrows(Throwable.class, () -> stream.write(1)));
            stream.close();
            // The original stream decides what happens after it has been closed.
            assertSame(error, assertThrows(Throwable.class, () -> stream.write(1)));
        }
        assertNoThreadLeft();
        assertThrows(IllegalArgumentException.class, () -> new TusClient().setWriteTimeout(-1));
    }

    /**
     * Verifies, that interrupting the app's thread still ends a write if the connection supports this, as on Android,
     * and that repeated interrupts do not extend the timeout if it does not.
     * @throws Exception
     */
    @Test(timeout = 20000)
    public void testInterruptedWrite() throws Exception {
        for (boolean supported : new boolean[]{true, false}) {
            CountDownLatch disconnected = new CountDownLatch(1);
            OutputStream output = new OutputStream() {
                @Override
                public void write(int b) throws IOException {
                    while (disconnected.getCount() > 0) {
                        try {
                            disconnected.await();
                        } catch (InterruptedException e) {
                            if (supported) {
                                throw new InterruptedIOException();
                            }
                        }
                    }
                }
            };
            OutputStream stream = new WriteTimeoutStream(connection(output, disconnected), supported ? 10000 : 200);
            Thread uploading = Thread.currentThread();
            Thread interrupter = new Thread(() -> {
                while (disconnected.getCount() > 0) {
                    uploading.interrupt();
                }
            });
            interrupter.start();
            try {
                Class<?> expected = supported ? InterruptedIOException.class : SocketTimeoutException.class;
                assertSame(expected, assertThrows(IOException.class, () -> stream.write(1)).getClass());
            } finally {
                disconnected.countDown();
                while (interrupter.isAlive()) {
                    Thread.yield();
                }
            }
            assertTrue(Thread.interrupted());
        }
    }

    /**
     * Verifies, that many small requests do not collect threads.
     * @throws Exception
     */
    @Test(timeout = 20000)
    public void testThreadEndsWithRequest() throws Exception {
        long most = 0;
        for (int i = 0; i < 200; i++) {
            OutputStream stream = new WriteTimeoutStream(
                    connection(new ByteArrayOutputStream(), new CountDownLatch(1)), 10000);
            stream.write(1);
            stream.close();
            sleep(1);
            most = Math.max(most, countThreads());
        }
        assertTrue("threads: " + most, most < 20);
    }

    /**
     * Verifies, that the write learns about an interrupt which happened before it.
     * @throws Exception
     */
    @Test(timeout = 20000)
    public void testInterruptBeforeWrite() throws Exception {
        OutputStream output = new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                if (Thread.interrupted()) {
                    throw new InterruptedIOException();
                }
            }
        };
        for (int i = 0; i < 1000; i++) {
            OutputStream stream = new WriteTimeoutStream(connection(output, new CountDownLatch(1)), 10000);
            Thread.currentThread().interrupt();
            assertThrows(InterruptedIOException.class, () -> stream.write(1));
            assertTrue(Thread.interrupted());
            stream.write(1);
            stream.close();
        }
    }

    private static HttpURLConnection connection(OutputStream output, CountDownLatch disconnected) throws IOException {
        return new HttpURLConnection(new URL("http://127.0.0.1/")) {
            @Override
            public OutputStream getOutputStream() {
                return output;
            }

            @Override
            public void disconnect() {
                disconnected.countDown();
            }

            @Override
            public boolean usingProxy() {
                return false;
            }

            @Override
            public void connect() {
            }
        };
    }

    private static void uploadAll(TusUploader uploader) throws ProtocolException, IOException {
        int uploaded;
        do {
            uploaded = uploader.uploadChunk();
        } while (uploaded > -1);
        uploader.finish();
    }

    private static TusUpload upload(InputStream input) {
        TusUpload upload = new TusUpload();
        upload.setSize(SIZE);
        upload.setInputStream(input);
        return upload;
    }

    private static TusClient client(SSLContext context) {
        TusClient client = new TusClient() {
            @Override
            public void prepareConnection(HttpURLConnection connection) {
                super.prepareConnection(connection);
                if (context != null) {
                    ((HttpsURLConnection) connection).setSSLSocketFactory(context.getSocketFactory());
                }
            }
        };
        client.setWriteTimeout(TIMEOUT);
        client.setReadTimeout(5000);
        return client;
    }

    private static void sleep(long milliseconds) {
        try {
            Thread.sleep(milliseconds);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void assertNoThreadLeft() {
        // It may need a moment to end.
        for (int i = 0; i < 100 && isThreadRunning(); i++) {
            sleep(10);
        }
        assertFalse(isThreadRunning());
    }

    private static boolean isThreadRunning() {
        return countThreads() > 0;
    }

    private static long countThreads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> thread.getName().equals("tus-write-timeout")).count();
    }

    // Creates a new certificate, so that the repository does not have to contain a private key.
    private static SSLContext createSSLContext() throws Exception {
        File file = File.createTempFile("tus-java-client", ".p12");
        try {
            assertTrue(file.delete());
            String keytool = new File(System.getProperty("java.home"), "bin/keytool").getPath();
            assertEquals(0, new ProcessBuilder(keytool, "-genkeypair", "-alias", "tus", "-keyalg", "RSA",
                    "-storetype", "PKCS12", "-keystore", file.getPath(), "-storepass", "password",
                    "-dname", "CN=localhost", "-ext", "san=ip:127.0.0.1")
                    .redirectErrorStream(true).redirectOutput(new File(file.getPath() + ".log")).start().waitFor());
            KeyStore keys = KeyStore.getInstance("PKCS12");
            try (InputStream input = new FileInputStream(file)) {
                keys.load(input, "password".toCharArray());
            }
            KeyManagerFactory keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keyManagers.init(keys, "password".toCharArray());
            KeyStore trusted = KeyStore.getInstance("PKCS12");
            trusted.load(null, null);
            trusted.setCertificateEntry("tus", keys.getCertificate("tus"));
            TrustManagerFactory trustManagers = TrustManagerFactory.getInstance(
                    TrustManagerFactory.getDefaultAlgorithm());
            trustManagers.init(trusted);
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(keyManagers.getKeyManagers(), trustManagers.getTrustManagers(), null);
            return context;
        } finally {
            file.delete();
            new File(file.getPath() + ".log").delete();
        }
    }

    // A minimal tus server for a single upload. The first PATCH request can stop reading after some bytes.
    private static final class Server implements AutoCloseable {
        private final ServerSocket serverSocket;
        private final boolean tls;
        private final ByteArrayOutputStream received = new ByteArrayOutputStream();
        private final CountDownLatch closed = new CountDownLatch(1);
        private volatile int stallAfter = -1;
        private volatile int pausePerMiB;
        private volatile int patches;

        Server(SSLContext context) throws IOException {
            tls = context != null;
            serverSocket = tls ? context.getServerSocketFactory().createServerSocket() : new ServerSocket();
            // The buffer must be small, or it would accept the whole upload.
            serverSocket.setReceiveBufferSize(64 * 1024);
            serverSocket.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
            startDaemon(() -> {
                while (true) {
                    Socket socket = serverSocket.accept();
                    startDaemon(() -> serve(socket));
                }
            });
        }

        URL url() throws IOException {
            return new URL(tls ? "https" : "http", "127.0.0.1", serverSocket.getLocalPort(), "/files/foo");
        }

        @Override
        public void close() throws IOException {
            closed.countDown();
            serverSocket.close();
        }

        private void serve(Socket socket) throws Exception {
            try (Socket s = socket) {
                DataInputStream input = new DataInputStream(s.getInputStream());
                String request = readLine(input);
                while (!request.isEmpty()) {
                    boolean head = request.startsWith("HEAD");
                    String header;
                    do {
                        header = readLine(input);
                    } while (!header.isEmpty());
                    if (!head) {
                        patches++;
                        respond(s, "100 Continue");
                        receive(input);
                    }
                    respond(s, (head ? "200 OK" : "204 No Content") + "\r\nUpload-Offset: " + received.size());
                    request = readLine(input);
                }
            }
        }

        private void receive(DataInputStream input) throws Exception {
            int length = Integer.parseInt(readLine(input).trim(), 16);
            while (length > 0) {
                byte[] data = new byte[length];
                input.readFully(data);
                readLine(input);
                int before = received.size();
                received.write(data, 0, patches == 1 && stallAfter > -1
                        ? Math.min(length, stallAfter - before) : length);
                if (patches == 1 && received.size() == stallAfter) {
                    closed.await();
                }
                if (received.size() / MIB > before / MIB) {
                    Thread.sleep(pausePerMiB);
                }
                length = Integer.parseInt(readLine(input).trim(), 16);
            }
            readLine(input);
        }

        private static void respond(Socket socket, String response) throws IOException {
            socket.getOutputStream().write(("HTTP/1.1 " + response + "\r\n\r\n").getBytes());
            socket.getOutputStream().flush();
        }

        private static String readLine(InputStream input) throws IOException {
            StringBuilder line = new StringBuilder();
            int c;
            while ((c = input.read()) != -1 && c != '\n') {
                if (c != '\r') {
                    line.append((char) c);
                }
            }
            return line.toString();
        }

        private static void startDaemon(Task task) {
            Thread thread = new Thread(() -> {
                try {
                    task.run();
                } catch (Exception ignored) {
                    // The client or the test has closed the connection.
                }
            });
            thread.setDaemon(true);
            thread.start();
        }

        private interface Task {
            void run() throws Exception;
        }
    }
}
