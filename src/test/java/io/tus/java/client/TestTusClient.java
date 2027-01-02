package io.tus.java.client;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.MalformedURLException;
import java.net.Proxy;
import java.net.Proxy.Type;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;
import org.mockserver.matchers.Times;
import org.mockserver.model.HttpRequest;
import org.mockserver.model.HttpResponse;
import org.mockserver.verify.VerificationTimes;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Class to test the tus-Client.
 */
public class TestTusClient extends MockServerProvider {

    /**
     * Tests if the client object is set up correctly.
     */
    @Test
    public void testTusClient() {
        TusClient client = new TusClient();
        assertNull(client.getUploadCreationURL());
    }

    /**
     * Checks if upload URLS are set correctly.
     * @throws MalformedURLException if the provided URL is malformed.
     */
    @Test
    public void testTusClientURL() throws MalformedURLException {
        TusClient client = new TusClient();
        client.setUploadCreationURL(creationUrl);
        assertEquals(client.getUploadCreationURL(), creationUrl);
    }

    /**
     * Checks if upload URLS are set correctly.
     * @throws MalformedURLException if the provided URL is malformed.
     */
    @Test
    public void testSetUploadCreationURL() throws MalformedURLException {
        TusClient client = new TusClient();
        client.setUploadCreationURL(new URL("http://tusd.tusdemo.net"));
        assertEquals(client.getUploadCreationURL(), new URL("http://tusd.tusdemo.net"));
    }

    /**
     * Tests if resumable uploads can be turned off and on.
     */
    @Test
    public void testEnableResuming() {
        TusClient client = new TusClient();
        assertFalse(client.resumingEnabled());

        TusURLStore store = new TusURLMemoryStore();
        client.enableResuming(store);
        assertTrue(client.resumingEnabled());

        client.disableResuming();
        assertFalse(client.resumingEnabled());
    }

    /**
     * Verifies if uploads can be created with the tus client.
     * @throws IOException if upload data cannot be read.
     * @throws ProtocolException if the upload cannot be constructed.
     */
    @Test
    public void testCreateUpload() throws IOException, ProtocolException {
        mockServer.when(new HttpRequest()
                .withMethod("POST")
                .withPath("/files")
                .withHeader("Connection", "keep-alive")
                .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                .withHeader("Upload-Metadata", "foo aGVsbG8=,bar d29ybGQ=")
                .withHeader("Upload-Length", "10"))
                .respond(new HttpResponse()
                        .withStatusCode(201)
                        .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                        .withHeader("Location", mockServerURL + "/foo"));

        Map<String, String> metadata = new LinkedHashMap<String, String>();
        metadata.put("foo", "hello");
        metadata.put("bar", "world");

        TusClient client = new TusClient();
        client.setUploadCreationURL(mockServerURL);
        TusUpload upload = new TusUpload();
        upload.setSize(10);
        upload.setInputStream(new ByteArrayInputStream(new byte[10]));
        upload.setMetadata(metadata);
        TusUploader uploader = client.createUpload(upload);

        assertEquals(uploader.getUploadURL(), new URL(mockServerURL + "/foo"));
    }
    /**
     * Verifies if uploads can be created with the tus client through a proxy.
     * @throws IOException if upload data cannot be read.
     * @throws ProtocolException if the upload cannot be constructed.
     */
    @Test
    public void testCreateUploadWithProxy() throws IOException, ProtocolException {
        mockServer.when(new HttpRequest()
                .withMethod("POST")
                .withPath("/files")
                .withHeader("Proxy-Connection", "keep-alive")
                .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                .withHeader("Upload-Metadata", "foo aGVsbG8=,bar d29ybGQ=")
                .withHeader("Upload-Length", "11"))
                .respond(new HttpResponse()
                        .withStatusCode(201)
                        .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                        .withHeader("Location", mockServerURL + "/foo"));

        Map<String, String> metadata = new LinkedHashMap<String, String>();
        metadata.put("foo", "hello");
        metadata.put("bar", "world");

        TusClient client = new TusClient();
        client.setUploadCreationURL(mockServerURL);
        client.setProxy(new Proxy(Type.HTTP, new InetSocketAddress("localhost", mockServer.getPort())));
        TusUpload upload = new TusUpload();
        upload.setSize(11);
        upload.setInputStream(new ByteArrayInputStream(new byte[11]));
        upload.setMetadata(metadata);
        TusUploader uploader = client.createUpload(upload);

        assertEquals(uploader.getUploadURL(), new URL(mockServerURL + "/foo"));
    }

    /**
     * Verifies that the error says what is missing if there is no URL for creating an upload.
     */
    @Test
    public void testCreateUploadWithoutURL() {
        NullPointerException error = assertThrows(NullPointerException.class,
                () -> new TusClient().createUpload(new TusUpload()));
        assertTrue(error.getMessage().contains("setUploadCreationURL()"));
    }

    /**
     * Tests if a missing location header causes an exception as expected.
     * @throws Exception if unreachable code has been reached.
     */
    @Test
    public void testCreateUploadWithMissingLocationHeader() throws Exception {
        mockServer.when(new HttpRequest()
                .withMethod("POST")
                .withPath("/files")
                .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                .withHeader("Upload-Length", "10"))
                .respond(new HttpResponse()
                        .withStatusCode(201)
                        .withHeader("Tus-Resumable", TusClient.TUS_VERSION));

        TusClient client = new TusClient();
        client.setUploadCreationURL(mockServerURL);
        TusUpload upload = new TusUpload();
        upload.setSize(10);
        upload.setInputStream(new ByteArrayInputStream(new byte[10]));
        try {
            TusUploader uploader = client.createUpload(upload);
            throw new Exception("unreachable code reached");
        } catch (ProtocolException e) {
            assertEquals(e.getMessage(), "missing upload URL in response for creating upload");
        }
    }

    /**
     * Tests if uploads with relative upload destinations are working.
     * @throws Exception
     */
    @Test
    public void testCreateUploadWithRelativeLocation() throws Exception {
        // We need to enable strict following for POST requests first
        System.setProperty("http.strictPostRedirect", "true");

        // Attempt a real redirect
        mockServer.when(new HttpRequest()
                .withMethod("POST")
                .withPath("/filesRedirect")
                .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                .withHeader("Upload-Length", "10"))
                .respond(new HttpResponse()
                        .withStatusCode(301)
                        .withHeader("Location", mockServerURL + "Redirected/"));

        mockServer.when(new HttpRequest()
                .withMethod("POST")
                .withPath("/filesRedirected/")
                .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                .withHeader("Upload-Length", "10"))
                .respond(new HttpResponse()
                        .withStatusCode(201)
                        .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                        .withHeader("Location", "foo"));

        TusClient client = new TusClient();
        client.setUploadCreationURL(new URL(mockServerURL + "Redirect"));
        TusUpload upload = new TusUpload();
        upload.setSize(10);
        upload.setInputStream(new ByteArrayInputStream(new byte[10]));
        TusUploader uploader = client.createUpload(upload);

        // The upload URL must be relative to the URL of the request by which it was returned,
        // not the upload creation URL. In most cases, there is no difference between those two,
        // but it's still important to be correct here.
        assertEquals(uploader.getUploadURL(), new URL(mockServerURL + "Redirected/foo"));
    }

    /**
     * Tests if {@link TusClient#resumeUpload(TusUpload)} works.
     * @throws ResumingNotEnabledException
     * @throws FingerprintNotFoundException
     * @throws IOException
     * @throws ProtocolException
     */
    @Test
    public void testResumeUpload() throws ResumingNotEnabledException, FingerprintNotFoundException, IOException,
            ProtocolException {
        mockServer.when(new HttpRequest()
                .withMethod("HEAD")
                .withPath("/files/foo")
                .withHeader("Tus-Resumable", TusClient.TUS_VERSION))
                .respond(new HttpResponse()
                        .withStatusCode(204)
                        .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                        .withHeader("Upload-Offset", "3"));

        TusClient client = new TusClient();
        client.setUploadCreationURL(mockServerURL);
        client.enableResuming(new TestResumeUploadStore());

        TusUpload upload = new TusUpload();
        upload.setSize(10);
        upload.setInputStream(new ByteArrayInputStream(new byte[10]));
        upload.setFingerprint("test-fingerprint");

        TusUploader uploader = client.resumeUpload(upload);

        assertEquals(uploader.getUploadURL(), new URL(mockServerURL.toString() + "/foo"));
        assertEquals(uploader.getOffset(), 3);
    }

    /**
     * Test Implementation for a {@link TusURLStore}.
     */
    private final class TestResumeUploadStore implements TusURLStore {
        public void set(String fingerprint, URL url) {
            fail("set method must not be called");
        }

        public URL get(String fingerprint) {
            assertEquals(fingerprint, "test-fingerprint");

            try {
                return new URL(mockServerURL.toString() + "/foo");
            } catch (Exception ignored) { }
            return null;
        }

        public void remove(String fingerprint) {
            fail("remove method must not be called");
        }
    }

    /**
     * Tests if an upload gets started if {@link TusClient#resumeOrCreateUpload(TusUpload)} gets called.
     * @throws IOException
     * @throws ProtocolException
     */
    @Test
    public void testResumeOrCreateUpload() throws IOException, ProtocolException {
        mockServer.when(new HttpRequest()
                .withMethod("POST")
                .withPath("/files")
                .withHeader("Connection", "keep-alive")
                .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                .withHeader("Upload-Length", "10"))
                .respond(new HttpResponse()
                        .withStatusCode(201)
                        .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                        .withHeader("Location", mockServerURL + "/foo"));

        TusClient client = new TusClient();
        client.setUploadCreationURL(mockServerURL);
        TusUpload upload = new TusUpload();
        upload.setSize(10);
        upload.setInputStream(new ByteArrayInputStream(new byte[10]));
        TusUploader uploader = client.resumeOrCreateUpload(upload);

        assertEquals(uploader.getUploadURL(), new URL(mockServerURL + "/foo"));
    }

    /**
     * Tests if an upload gets started when {@link TusClient#resumeOrCreateUpload(TusUpload)} gets called with
     * a proxy set.
     * @throws IOException
     * @throws ProtocolException
     */
    @Test
    public void testResumeOrCreateUploadWithProxy() throws IOException, ProtocolException {
        mockServer.when(new HttpRequest()
                .withMethod("POST")
                .withPath("/files")
                .withHeader("Proxy-Connection", "keep-alive")
                .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                .withHeader("Upload-Length", "11"))
                .respond(new HttpResponse()
                        .withStatusCode(201)
                        .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                        .withHeader("Location", mockServerURL + "/foo"));

        TusClient client = new TusClient();
        client.setUploadCreationURL(mockServerURL);
        Proxy proxy = new Proxy(Type.HTTP, new InetSocketAddress("localhost", mockServer.getPort()));
        client.setProxy(proxy);
        TusUpload upload = new TusUpload();
        upload.setSize(11);
        upload.setInputStream(new ByteArrayInputStream(new byte[11]));
        TusUploader uploader = client.resumeOrCreateUpload(upload);

        assertEquals(proxy, client.getProxy());
        assertEquals(uploader.getUploadURL(), new URL(mockServerURL + "/foo"));
    }

    /**
     * Checks if a new upload attempt is started in case of a serverside 404-error, without having an Exception thrown.
     * @throws IOException
     * @throws ProtocolException
     */
    @Test
    public void testResumeOrCreateUploadNotFound() throws IOException, ProtocolException {
        testResumeOrCreateRemovedUpload(404);
    }

    /**
     * Checks if a new upload is also started if the server answers that the old one is gone.
     * @throws IOException
     * @throws ProtocolException
     */
    @Test
    public void testResumeOrCreateUploadGone() throws IOException, ProtocolException {
        testResumeOrCreateRemovedUpload(410);
    }

    private void testResumeOrCreateRemovedUpload(int statusCode) throws IOException, ProtocolException {
        mockServer.when(new HttpRequest()
                .withMethod("HEAD")
                .withPath("/files/not_found")
                .withHeader("Tus-Resumable", TusClient.TUS_VERSION))
                .respond(new HttpResponse()
                        .withStatusCode(statusCode));

        mockServer.when(new HttpRequest()
                .withMethod("POST")
                .withPath("/files")
                .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                .withHeader("Upload-Length", "10"))
                .respond(new HttpResponse()
                        .withStatusCode(201)
                        .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                        .withHeader("Location", mockServerURL + "/foo"));

        TusClient client = new TusClient();
        client.setUploadCreationURL(mockServerURL);

        TusURLStore store = new TusURLMemoryStore();
        store.set("fingerprint", new URL(mockServerURL + "/not_found"));
        client.enableResuming(store);

        TusUpload upload = new TusUpload();
        upload.setSize(10);
        upload.setInputStream(new ByteArrayInputStream(new byte[10]));
        upload.setFingerprint("fingerprint");
        TusUploader uploader = client.resumeOrCreateUpload(upload);

        assertEquals(uploader.getUploadURL(), new URL(mockServerURL + "/foo"));
    }

    /**
     * Verifies, that requests fail after the read timeout if the server accepts the connection but never answers.
     * @throws Exception
     */
    @Test(timeout = 10000)
    public void testReadTimeout() throws Exception {
        // Connections are accepted by the operating system, but nothing ever answers.
        try (ServerSocket silentServer = new ServerSocket(0)) {
            URL url = new URL("http://localhost:" + silentServer.getLocalPort() + "/files");
            TusClient client = new TusClient();
            client.setUploadCreationURL(url);
            client.setReadTimeout(100);
            assertEquals(100, client.getReadTimeout());

            TusUpload upload = new TusUpload();
            upload.setSize(5);
            upload.setInputStream(new ByteArrayInputStream("hello".getBytes()));

            assertThrows(SocketTimeoutException.class, () -> client.createUpload(upload));
            assertThrows(SocketTimeoutException.class, () -> client.beginOrResumeUploadFromURL(upload, url));

            TusUploader uploader = new TusUploader(client, upload, url, upload.getTusInputStream(), 0);
            // Depending on the Java version, waiting for the 100 Continue response already fails the first call.
            assertThrows(SocketTimeoutException.class, () -> {
                uploader.uploadChunk();
                uploader.finish();
            });
        }
    }

    /**
     * Verifies, that there is no read timeout by default and that one set on the connection itself is kept.
     * @throws IOException
     */
    @Test
    public void testDefaultReadTimeout() throws IOException {
        TusClient client = new TusClient();
        assertEquals(0, client.getReadTimeout());

        HttpURLConnection connection = (HttpURLConnection) mockServerURL.openConnection();
        connection.setReadTimeout(1234);
        client.prepareConnection(connection);
        assertEquals(1234, connection.getReadTimeout());
    }

    /**
     * Verifies, that an upload is not resumed if the server expects more data than the upload's size.
     * @throws Exception
     */
    @Test
    public void testResumeWithSmallerSize() throws Exception {
        mockServer.when(new HttpRequest()
                .withMethod("HEAD")
                .withPath("/files/smaller"))
                .respond(new HttpResponse()
                        .withStatusCode(204)
                        .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                        .withHeader("Upload-Offset", "3")
                        .withHeader("Upload-Length", "10"));

        TusClient client = new TusClient();
        URL uploadURL = new URL(mockServerURL.toString() + "/smaller");

        TusUpload upload = new TusUpload();
        upload.setInputStream(new ByteArrayInputStream(new byte[3]));

        // The size has never been set.
        assertEquals(3, client.beginOrResumeUploadFromURL(upload, uploadURL).getOffset());

        upload.setSize(10);
        assertEquals(3, client.beginOrResumeUploadFromURL(upload, uploadURL).getOffset());

        upload.setSize(3);
        try {
            client.beginOrResumeUploadFromURL(upload, uploadURL);
            fail();
        } catch (ProtocolException e) {
            assertTrue(e.getMessage().contains("upload length (10)"));
            assertFalse(e.shouldRetry());
        }
    }

    /**
     * Verifies, that no other upload is created if the input can not go back to the start, but that a new input
     * stream can be used.
     * @throws Exception
     */
    @Test
    public void testNoNewUploadIfInputCannotGoBack() throws Exception {
        mockServer.when(new HttpRequest().withMethod("POST").withPath("/files"))
                .respond(new HttpResponse().withStatusCode(201).withHeader("Location", mockServerURL + "/back"));
        mockServer.when(new HttpRequest().withPath("/files/back").withHeader("Upload-Offset", "0"))
                .respond(new HttpResponse().withStatusCode(204).withHeader("Upload-Offset", "5"));
        mockServer.when(new HttpRequest().withPath("/files/back").withHeader("Upload-Offset", "5"))
                .respond(new HttpResponse().withStatusCode(204).withHeader("Upload-Offset", "10"));

        TusClient client = new TusClient();
        client.setUploadCreationURL(mockServerURL);
        TusUpload upload = new TusUpload();
        upload.setSize(10);
        upload.setInputStream(new ByteArrayInputStream(new byte[10]));

        TusUploader uploader = client.createUpload(upload);
        uploader.setRequestPayloadSize(5);
        assertEquals(5, uploader.uploadChunk());
        // The second request can not be repeated from the start of the input.
        assertEquals(5, uploader.uploadChunk());

        IOException e = assertThrows(IOException.class, () -> client.createUpload(upload));
        assertTrue(e.getMessage().contains("cannot seek back"));
        mockServer.verify(new HttpRequest().withMethod("POST").withPath("/files"), VerificationTimes.once());

        upload.setInputStream(new ByteArrayInputStream(new byte[10]));
        assertEquals(0, client.createUpload(upload).getOffset());
    }

    /**
     * Verifies, that a failed creation of another upload does not move the input of the current one.
     * @throws Exception
     */
    @Test
    public void testFailedCreationKeepsInput() throws Exception {
        mockServer.when(new HttpRequest().withMethod("POST").withPath("/files"), Times.once())
                .respond(new HttpResponse().withStatusCode(201).withHeader("Location", mockServerURL + "/keep"));
        mockServer.when(new HttpRequest().withMethod("POST").withPath("/files"))
                .respond(new HttpResponse().withStatusCode(503));
        mockServer.when(new HttpRequest().withPath("/files/keep").withHeader("Upload-Offset", "0"))
                .respond(new HttpResponse().withStatusCode(204).withHeader("Upload-Offset", "5"));
        mockServer.when(new HttpRequest().withPath("/files/keep").withHeader("Upload-Offset", "5"))
                .respond(new HttpResponse().withStatusCode(204).withHeader("Upload-Offset", "10"));

        TusClient client = new TusClient();
        client.setUploadCreationURL(mockServerURL);
        TusUpload upload = new TusUpload();
        upload.setSize(10);
        upload.setInputStream(new ByteArrayInputStream("abcdefghij".getBytes()));

        TusUploader uploader = client.createUpload(upload);
        uploader.setRequestPayloadSize(5);
        assertEquals(5, uploader.uploadChunk());
        assertThrows(ProtocolException.class, () -> client.createUpload(upload));
        assertEquals(5, uploader.uploadChunk());
        uploader.finish();

        mockServer.verify(new HttpRequest().withPath("/files/keep").withHeader("Upload-Offset", "5")
                .withBody("fghij".getBytes()));
    }

    /**
     * Verifies, that an upload is neither resumed nor considered complete if the server's offset is invalid.
     * @throws Exception
     */
    @Test
    public void testResumeWithInvalidOffset() throws Exception {
        File file = File.createTempFile("tus-offset", null);
        Files.write(file.toPath(), new byte[10]);
        TusUpload upload = new TusUpload(file);
        try {
            for (String offset : new String[] {"abc", "-1", "-5", "11", "99999999999999999999"}) {
                String path = "/files/offset" + offset;
                mockServer.when(new HttpRequest()
                        .withPath(path))
                        .respond(new HttpResponse()
                                .withStatusCode(204)
                                .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                                .withHeader("Upload-Offset", offset));

                ProtocolException e = assertThrows(ProtocolException.class,
                        () -> new TusClient().beginOrResumeUploadFromURL(upload, new URL(mockServerURL, path)));
                assertTrue(e.getMessage().contains("invalid upload offset (" + offset + ")"));
                assertFalse(e.shouldRetry());
            }
        } finally {
            upload.getInputStream().close();
            file.delete();
        }
    }

    /**
     * Verifies, that an empty file does not complete an upload for which the server expects more data.
     * @throws Exception
     */
    @Test
    public void testResumeWithEmptyFile() throws Exception {
        for (long offset : new long[] {0, 3}) {
            String path = "/files/notEmpty" + offset;
            mockServer.when(new HttpRequest()
                    .withMethod("HEAD")
                    .withPath(path))
                    .respond(new HttpResponse()
                            .withStatusCode(204)
                            .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                            .withHeader("Upload-Offset", Long.toString(offset))
                            .withHeader("Upload-Length", "10"));

            File file = File.createTempFile("tus-empty", null);
            TusUpload upload = new TusUpload(file);
            TusURLStore store = new TusURLMemoryStore();
            store.set(upload.getFingerprint(), new URL(mockServerURL, path));
            TusClient client = new TusClient();
            client.enableResuming(store);
            client.enableRemoveFingerprintOnSuccess();
            try {
                TusUploader uploader;
                try {
                    uploader = client.resumeUpload(upload);
                } catch (InputTooShortException e) {
                    // It depends on the platform whether a file can be skipped beyond its end.
                    assertEquals(3, offset);
                    continue;
                }
                InputTooShortException e = assertThrows(InputTooShortException.class, uploader::uploadChunk);
                assertEquals("input ended after " + offset + " of 10 bytes", e.getMessage());
                // No request without data was sent, and the upload is not considered finished.
                uploader.finish();
                mockServer.verify(new HttpRequest().withPath(path), VerificationTimes.once());
                assertNotNull(store.get(upload.getFingerprint()));
            } finally {
                upload.getInputStream().close();
                file.delete();
            }
        }
    }

    /**
     * Verifies, that no request is sent for a complete upload if its size has never been set.
     * @throws Exception
     */
    @Test
    public void testResumeCompleteUploadWithoutSize() throws Exception {
        mockServer.when(new HttpRequest()
                .withMethod("HEAD")
                .withPath("/files/complete"))
                .respond(new HttpResponse()
                        .withStatusCode(204)
                        .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                        .withHeader("Upload-Offset", "3")
                        .withHeader("Upload-Length", "3"));

        TusUpload upload = new TusUpload();
        upload.setInputStream(new ByteArrayInputStream(new byte[3]));
        URL uploadURL = new URL(mockServerURL.toString() + "/complete");
        TusUploader uploader = new TusClient().beginOrResumeUploadFromURL(upload, uploadURL);
        assertEquals(-1, uploader.uploadChunk());
        uploader.finish();
        mockServer.verify(new HttpRequest().withMethod("HEAD").withPath("/files/complete"), VerificationTimes.once());
        mockServer.verify(new HttpRequest().withPath("/files/complete"), VerificationTimes.once());

        // If the input has more data, the server must get the chance to reject it.
        upload.setInputStream(new ByteArrayInputStream(new byte[4]));
        mockServer.when(new HttpRequest()
                .withPath("/files/complete"))
                .respond(new HttpResponse().withStatusCode(413));
        TusUploader longerUploader = new TusClient().beginOrResumeUploadFromURL(upload, uploadURL);
        assertEquals(1, longerUploader.uploadChunk());
        ProtocolException e = assertThrows(ProtocolException.class, longerUploader::finish);
        assertTrue(e.getMessage().contains("413"));
    }

    /**
     * Verifies, that resuming does not wait for the input if its size has never been set.
     * @throws Exception
     */
    @Test(timeout = 10000)
    public void testResumeDoesNotWaitForInput() throws Exception {
        mockServer.when(new HttpRequest()
                .withMethod("HEAD")
                .withPath("/files/pipe"))
                .respond(new HttpResponse()
                        .withStatusCode(204)
                        .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                        .withHeader("Upload-Offset", "0")
                        .withHeader("Upload-Length", "10"));

        try (PipedOutputStream output = new PipedOutputStream()) {
            TusUpload upload = new TusUpload();
            upload.setInputStream(new PipedInputStream(output));
            assertEquals(0, new TusClient().beginOrResumeUploadFromURL(upload,
                    new URL(mockServerURL.toString() + "/pipe")).getOffset());
        }
    }

    /**
     * Tests if {@link TusClient#beginOrResumeUploadFromURL(TusUpload, URL)} works.
     * @throws IOException
     * @throws ProtocolException
     */
    @Test
    public void testBeginOrResumeUploadFromURL() throws IOException, ProtocolException {
        mockServer.when(new HttpRequest()
                .withMethod("HEAD")
                .withPath("/files/fooFromURL")
                .withHeader("Tus-Resumable", TusClient.TUS_VERSION))
                .respond(new HttpResponse()
                        .withStatusCode(204)
                        .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                        .withHeader("Upload-Offset", "3"));

        TusClient client = new TusClient();
        URL uploadURL = new URL(mockServerURL.toString() + "/fooFromURL");

        TusUpload upload = new TusUpload();
        upload.setSize(10);
        upload.setInputStream(new ByteArrayInputStream(new byte[10]));

        TusUploader uploader = client.beginOrResumeUploadFromURL(upload, uploadURL);

        assertEquals(uploader.getUploadURL(), uploadURL);
        assertEquals(uploader.getOffset(), 3);
    }

    /**
     * Tests if connections are prepared correctly, which means all header are getting set.
     * @throws IOException
     */
    @Test
    public void testPrepareConnection() throws IOException {
        HttpURLConnection connection = (HttpURLConnection) mockServerURL.openConnection();
        TusClient client = new TusClient();
        client.prepareConnection(connection);

        assertEquals(connection.getRequestProperty("Tus-Resumable"), TusClient.TUS_VERSION);
    }

    /**
     * Tests if HTTP - Headers are set correctly.
     * @throws IOException
     */
    @Test
    public void testSetHeaders() throws IOException {
        HttpURLConnection connection = (HttpURLConnection) mockServerURL.openConnection();
        TusClient client = new TusClient();

        Map<String, String> headers = new HashMap<String, String>();
        headers.put("Greeting", "Hello");
        headers.put("Important", "yes");
        headers.put("Tus-Resumable", "evil");

        assertNull(client.getHeaders());
        client.setHeaders(headers);
        assertEquals(headers, client.getHeaders());

        client.prepareConnection(connection);

        assertEquals(connection.getRequestProperty("Greeting"), "Hello");
        assertEquals(connection.getRequestProperty("Important"), "yes");
    }

    /**
     * Tests if connection timeouts are set correctly.
     * @throws IOException
     */
    @Test
    public void testSetConnectionTimeout() throws IOException {
        HttpURLConnection connection = (HttpURLConnection) mockServerURL.openConnection();
        TusClient client = new TusClient();

        assertEquals(client.getConnectTimeout(), 5000);
        client.setConnectTimeout(3000);
        assertEquals(client.getConnectTimeout(), 3000);

        client.prepareConnection(connection);

        assertEquals(connection.getConnectTimeout(), 3000);
    }

    /**
     * Tests whether the connection follows redirects only after explicitly enabling this feature.
     * @throws Exception
     */
    @Test
    public void testFollowRedirects() throws Exception {
        HttpURLConnection connection = (HttpURLConnection) mockServerURL.openConnection();
        TusClient client = new TusClient();

        // Should not follow by default
        client.prepareConnection(connection);
        assertFalse(connection.getInstanceFollowRedirects());

        // Only follow if we enable strict redirects
        System.setProperty("http.strictPostRedirect", "true");
        client.prepareConnection(connection);
        assertTrue(connection.getInstanceFollowRedirects());

        // Attempt a real redirect
        mockServer.when(new HttpRequest()
                .withMethod("POST")
                .withPath("/filesRedirect")
                .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                .withHeader("Upload-Length", "10"))
                .respond(new HttpResponse()
                        .withStatusCode(301)
                        .withHeader("Location", mockServerURL + "Redirected"));

        mockServer.when(new HttpRequest()
                .withMethod("POST")
                .withPath("/filesRedirected")
                .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                .withHeader("Upload-Length", "10"))
                .respond(new HttpResponse()
                        .withStatusCode(201)
                        .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                        .withHeader("Location", mockServerURL + "/foo"));

        client.setUploadCreationURL(new URL(mockServerURL + "Redirect"));
        TusUpload upload = new TusUpload();
        upload.setSize(10);
        upload.setInputStream(new ByteArrayInputStream(new byte[10]));
        TusUploader uploader = client.createUpload(upload);

        assertEquals(uploader.getUploadURL(), new URL(mockServerURL + "/foo"));
    }

    /**
     * Tests if the fingerprint in the {@link TusURLStore} does not get removed after upload success.
     * @throws IOException
     * @throws ProtocolException
     */
    @Test
    public void testRemoveFingerprintOnSuccessDisabled() throws IOException, ProtocolException {

        TusClient client = new TusClient();

        TusURLStore store = new TusURLMemoryStore();
        URL dummyURL = new URL("http://dummy-url/files/dummy");
        store.set("fingerprint", dummyURL);
        client.enableResuming(store);

        assertFalse(client.removeFingerprintOnSuccessEnabled());

        TusUpload upload = new TusUpload();
        upload.setFingerprint("fingerprint");

        client.uploadFinished(upload);

        assertEquals(dummyURL, store.get("fingerprint"));

    }

    /**
     * Tests if the fingerprint in the {@link TusURLStore} does get removed after upload success,
     * after this feature has been enabled via the {@link TusClient#enableRemoveFingerprintOnSuccess()} - method.
     * @throws IOException
     * @throws ProtocolException
     */
    @Test
    public void testRemoveFingerprintOnSuccessEnabled() throws IOException, ProtocolException {

        TusClient client = new TusClient();

        TusURLStore store = new TusURLMemoryStore();
        URL dummyURL = new URL("http://dummy-url/files/dummy");
        store.set("fingerprint", dummyURL);
        client.enableResuming(store);
        client.enableRemoveFingerprintOnSuccess();

        assertTrue(client.removeFingerprintOnSuccessEnabled());

        TusUpload upload = new TusUpload();
        upload.setFingerprint("fingerprint");

        client.uploadFinished(upload);

        assertNull(store.get("fingerprint"));

    }

    /**
     * Verifies, that uploads without a fingerprint are not mistaken for each other, but can still be resumed using the
     * same object.
     * @throws Exception
     */
    @Test
    public void testUploadsWithoutFingerprint() throws Exception {
        mockServer.when(new HttpRequest().withMethod("POST").withPath("/files"), Times.once())
                .respond(new HttpResponse().withStatusCode(201).withHeader("Location", mockServerURL + "/first"));
        mockServer.when(new HttpRequest().withMethod("POST").withPath("/files"))
                .respond(new HttpResponse().withStatusCode(201).withHeader("Location", mockServerURL + "/second"));
        mockServer.when(new HttpRequest().withMethod("HEAD"))
                .respond(new HttpResponse().withStatusCode(200).withHeader("Upload-Offset", "5"));

        TusClient client = new TusClient();
        client.setUploadCreationURL(mockServerURL);
        client.enableResuming(new TusURLMemoryStore());

        TusUpload first = new TusUpload();
        first.setSize(5);
        first.setInputStream(new ByteArrayInputStream("hello".getBytes()));
        TusUpload second = new TusUpload();
        second.setSize(5);
        second.setInputStream(new ByteArrayInputStream("world".getBytes()));

        assertEquals(new URL(mockServerURL + "/first"), client.resumeOrCreateUpload(first).getUploadURL());

        TusUploader uploader = client.resumeOrCreateUpload(second);
        assertEquals(new URL(mockServerURL + "/second"), uploader.getUploadURL());
        assertEquals(0, uploader.getOffset());

        uploader = client.resumeOrCreateUpload(first);
        assertEquals(new URL(mockServerURL + "/first"), uploader.getUploadURL());
        assertEquals(5, uploader.getOffset());

        // The object is used again for other content.
        first.setInputStream(new ByteArrayInputStream("other".getBytes()));
        assertEquals(0, client.resumeOrCreateUpload(first).getOffset());

        // Another store does not know the upload, even if both are equal.
        TusURLStore store = new MapStore();
        TusURLStore otherStore = new MapStore();
        assertEquals(store, otherStore);
        client.enableResuming(store);
        assertEquals(0, client.resumeOrCreateUpload(second).getOffset());
        client.enableResuming(otherStore);
        assertEquals(0, client.resumeOrCreateUpload(second).getOffset());

        // The store can change in between.
        otherStore.set("unrelated", mockServerURL);
        assertEquals(5, client.resumeOrCreateUpload(second).getOffset());

        // A client with another store does not remove the URL.
        client.enableRemoveFingerprintOnSuccess();
        client.enableResuming(store);
        client.uploadFinished(second);
        client.enableResuming(otherStore);
        assertEquals(5, client.resumeOrCreateUpload(second).getOffset());
        client.uploadFinished(second);
        assertThrows(FingerprintNotFoundException.class, () -> client.resumeUpload(second));
    }

    // A store whose equality depends on its content.
    private static final class MapStore extends LinkedHashMap<String, URL> implements TusURLStore {
        @Override
        public void set(String fingerprint, URL url) {
            put(fingerprint, url);
        }

        @Override
        public URL get(String fingerprint) {
            return super.get(fingerprint);
        }

        @Override
        public void remove(String fingerprint) {
            super.remove(fingerprint);
        }
    }
}
