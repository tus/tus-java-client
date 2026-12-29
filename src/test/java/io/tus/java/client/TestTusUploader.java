package io.tus.java.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetSocketAddress;
import java.net.MalformedURLException;
import java.net.Proxy;
import java.net.Proxy.Type;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.file.Files;
import java.util.Arrays;

import org.junit.Assume;
import org.junit.Test;
import org.mockserver.matchers.Times;
import org.mockserver.model.HttpRequest;
import org.mockserver.model.HttpResponse;
import org.mockserver.socket.PortFactory;
import org.mockserver.verify.VerificationTimes;

/**
 * Test class for {@link TusUploader}.
 */
public class TestTusUploader extends MockServerProvider {
    private boolean isOpenJDK6 = System.getProperty("java.version").startsWith("1.6")
            && System.getProperty("java.vm.name").contains("OpenJDK");

    /**
     * Tests if the {@link TusUploader} actually uploads files and fixed chunk sizes.
     * @throws IOException
     * @throws ProtocolException
     */
    @Test
    public void testTusUploader() throws IOException, ProtocolException {
        byte[] content = "hello world".getBytes();

        mockServer.when(new HttpRequest()
                .withPath("/files/foo")
                .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                .withHeader("Upload-Offset", "3")
                .withHeader("Content-Type", "application/offset+octet-stream")
                .withHeader("Connection", "keep-alive")
                .withBody(Arrays.copyOfRange(content, 3, 11)))
                .respond(new HttpResponse()
                        .withStatusCode(204)
                        .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                        .withHeader("Upload-Offset", "11"));

        TusClient client = new TusClient();
        URL uploadUrl = new URL(mockServerURL + "/foo");
        TusInputStream input = new TusInputStream(new ByteArrayInputStream(content));
        long offset = 3;

        TusUpload upload = new TusUpload();

        TusUploader uploader = new TusUploader(client, upload, uploadUrl, input, offset);

        uploader.setChunkSize(5);
        assertEquals(uploader.getChunkSize(), 5);

        assertEquals(5, uploader.uploadChunk());
        assertEquals(3, uploader.uploadChunk(5));
        assertEquals(-1, uploader.uploadChunk());
        assertEquals(-1, uploader.uploadChunk(5));
        assertEquals(11, uploader.getOffset());
        uploader.finish();
    }

    /**
     * Tests if the {@link TusUploader} actually uploads files through a proxy.
     * @throws IOException
     * @throws ProtocolException
     */
    @Test
    public void testTusUploaderWithProxy() throws IOException, ProtocolException {
        byte[] content = "hello world with proxy".getBytes();

        mockServer.when(new HttpRequest()
                .withPath("/files/foo")
                .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                .withHeader("Upload-Offset", "0")
                .withHeader("Content-Type", "application/offset+octet-stream")
                .withHeader("Proxy-Connection", "keep-alive")
                .withBody(Arrays.copyOf(content, content.length)))
            .respond(new HttpResponse()
                .withStatusCode(204)
                .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                .withHeader("Upload-Offset", "22"));

        TusClient client = new TusClient();
        URL uploadUrl = new URL(mockServerURL + "/foo");
        Proxy proxy = new Proxy(Type.HTTP, new InetSocketAddress("localhost", mockServer.getPort()));
        TusInputStream input = new TusInputStream(new ByteArrayInputStream(content));
        long offset = 0;

        TusUpload upload = new TusUpload();

        TusUploader uploader = new TusUploader(client, upload, uploadUrl, input, offset);
        uploader.setProxy(proxy);

        assertEquals(proxy, uploader.getProxy());
        assertEquals(22, uploader.uploadChunk());
        uploader.finish();
    }

    /**
     * Verifies, that {@link TusClient#uploadFinished(TusUpload)} gets called after a proper upload has been finished.
     * @throws IOException
     * @throws ProtocolException
     */
    @Test
    public void testTusUploaderClientUploadFinishedCalled() throws IOException, ProtocolException {

        TusClient client = mock(TusClient.class);

        byte[] content = "hello world".getBytes();

        URL uploadUrl = new URL("http://dummy-url/foo");
        TusInputStream input = new TusInputStream(new ByteArrayInputStream(content));
        long offset = 10;

        TusUpload upload = new TusUpload();
        upload.setSize(10);

        TusUploader uploader = new TusUploader(client, upload, uploadUrl, input, offset);
        uploader.finish();

        // size and offset are the same, so uploadfinished() should be called
        verify(client).uploadFinished(upload);
    }

    /**
     * Verifies, that {@link TusClient#uploadFinished(TusUpload)} doesn't get called if the actual upload size is
     * greater than the offset.
     * @throws IOException
     * @throws ProtocolException
     */
    @Test
    public void testTusUploaderClientUploadFinishedNotCalled() throws IOException, ProtocolException {

        TusClient client = mock(TusClient.class);

        byte[] content = "hello world".getBytes();

        URL uploadUrl = new URL("http://dummy-url/foo");
        TusInputStream input = new TusInputStream(new ByteArrayInputStream(content));
        long offset = 0;

        TusUpload upload = new TusUpload();
        upload.setSize(10);

        TusUploader uploader = new TusUploader(client, upload, uploadUrl, input, offset);
        uploader.finish();

        // size is greater than offset, so uploadfinished() should not be called
        verify(client, times(0)).uploadFinished(upload);
    }

    /**
     * Verifies, that an Exception gets thrown, if the upload server isn't satisfied with the client's headers.
     * @throws IOException
     * @throws ProtocolException
     */
    @Test
    public void testTusUploaderFailedExpectation() throws IOException, ProtocolException {
        Assume.assumeFalse(isOpenJDK6);

        FailingExpectationServer server = new FailingExpectationServer();
        server.start();

        byte[] content = "hello world".getBytes();

        TusClient client = new TusClient();
        URL uploadUrl = new URL(server.getURL() + "/expect");
        TusInputStream input = new TusInputStream(new ByteArrayInputStream(content));
        long offset = 3;
        TusUpload upload = new TusUpload();
        boolean exceptionThrown = false;
        TusUploader uploader = new TusUploader(client, upload, uploadUrl, input, offset);
        try {
            uploader.uploadChunk();
        } catch (ProtocolException e) {
            assertTrue(e.getMessage().contains("500"));
            exceptionThrown = true;
        } finally {
            assertTrue(exceptionThrown);
        }
    }

    /**
     * FailingExpectationServer is a HTTP/1.1 server which will always respond with a 500 Internal
     * Error. This is meant to simulate failing expectations when the request contains the
     * expected header. The org.mockserver packages do not support this and will always send the
     * 100 Continue status code. therefore, we built our own stupid mocking server.
     */
    private class FailingExpectationServer extends Thread {
        private final byte[] response = "HTTP/1.1 500 Internal Server Error\r\n\r\n".getBytes();
        private ServerSocket serverSocket;
        private int port;

        FailingExpectationServer() throws IOException {
            port = PortFactory.findFreePort();

            serverSocket = new ServerSocket(port);
        }

        @Override
        public void run() {
            try {
                Socket socket = serverSocket.accept();

                OutputStream output = socket.getOutputStream();
                BufferedReader input = new BufferedReader(new InputStreamReader(socket.getInputStream()));
                while (!input.readLine().isEmpty()) {
                    output.write(response);
                    break;
                }

                socket.close();
            } catch (IOException e) {
                e.printStackTrace();
            }
        }

        public URL getURL() {
            try {
                return new URL("http://localhost:" + port);
            } catch (MalformedURLException e) {
                return null;
            }
        }
    }

    /**
     * Verifies, that {@link TusUploader#setRequestPayloadSize(int)} effectively limits the size  a payload.
     * @throws Exception
     */
    @Test
    public void testSetRequestPayloadSize() throws Exception {
        byte[] content = "hello world".getBytes();

        mockServer.when(new HttpRequest()
                .withPath("/files/payload")
                .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                .withHeader("Upload-Offset", "0")
                .withHeader("Content-Type", "application/offset+octet-stream")
                .withBody(Arrays.copyOfRange(content, 0, 5)))
                .respond(new HttpResponse()
                        .withStatusCode(204)
                        .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                        .withHeader("Upload-Offset", "5"));

        mockServer.when(new HttpRequest()
                .withPath("/files/payload")
                .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                .withHeader("Upload-Offset", "5")
                .withHeader("Content-Type", "application/offset+octet-stream")
                .withBody(Arrays.copyOfRange(content, 5, 10)))
                .respond(new HttpResponse()
                        .withStatusCode(204)
                        .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                        .withHeader("Upload-Offset", "10"));

        mockServer.when(new HttpRequest()
                .withPath("/files/payload")
                .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                .withHeader("Upload-Offset", "10")
                .withHeader("Content-Type", "application/offset+octet-stream")
                .withBody(Arrays.copyOfRange(content, 10, 11)))
                .respond(new HttpResponse()
                        .withStatusCode(204)
                        .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                        .withHeader("Upload-Offset", "11"));

        TusClient client = new TusClient();
        URL uploadUrl = new URL(mockServerURL + "/payload");
        TusInputStream input = new TusInputStream(new ByteArrayInputStream(content));
        TusUpload upload = new TusUpload();

        TusUploader uploader = new TusUploader(client, upload, uploadUrl, input, 0);

        assertEquals(uploader.getRequestPayloadSize(), 10 * 1024 * 1024);
        uploader.setRequestPayloadSize(5);
        assertEquals(uploader.getRequestPayloadSize(), 5);

        uploader.setChunkSize(4);

        // First request
        assertEquals(4, uploader.uploadChunk());
        assertEquals(1, uploader.uploadChunk());

        // Second request
        uploader.setChunkSize(100);
        assertEquals(5, uploader.uploadChunk());

        // Third request
        assertEquals(1, uploader.uploadChunk());
        uploader.finish();
    }


    /**
     * Verifies, that an exception is thrown if {@link TusUploader#setRequestPayloadSize(int)} is called while the
     * client has already an upload connection opened.
     * @throws Exception
     */
    @Test(expected = IllegalStateException.class)
    public void testSetRequestPayloadSizeThrows() throws Exception {
        byte[] content = "hello world".getBytes();

        TusClient client = new TusClient();
        URL uploadUrl = new URL(mockServerURL + "/payloadException");
        TusInputStream input = new TusInputStream(new ByteArrayInputStream(content));
        TusUpload upload = new TusUpload();

        TusUploader uploader = new TusUploader(client, upload, uploadUrl, input, 0);

        uploader.setChunkSize(4);
        uploader.uploadChunk();

        // Throws IllegalStateException
        uploader.setRequestPayloadSize(100);
    }

    /**
     * Verifies, that an Exception is thrown if the UploadOffsetHeader is missing.
     * @throws Exception
     */
    @Test
    public void testMissingUploadOffsetHeader() throws Exception {
        byte[] content = "hello world".getBytes();

        mockServer.when(new HttpRequest()
                .withPath("/files/missingHeader"))
                .respond(new HttpResponse()
                        .withStatusCode(204)
                        .withHeader("Tus-Resumable", TusClient.TUS_VERSION));

        TusClient client = new TusClient();
        URL uploadUrl = new URL(mockServerURL + "/missingHeader");
        TusInputStream input = new TusInputStream(new ByteArrayInputStream(content));
        TusUpload upload = new TusUpload();

        TusUploader uploader = new TusUploader(client, upload, uploadUrl, input, 0);

        boolean exceptionThrown = false;
        try {
            assertEquals(11, uploader.uploadChunk());
            uploader.finish();
        } catch (ProtocolException e) {
            assertTrue(e.getMessage().contains("no or invalid Upload-Offset header"));
            exceptionThrown = true;
        } finally {
            assertTrue(exceptionThrown);
        }
    }

    /**
     * Verifies, that an Exception is thrown if the UploadOffsetHeader of the server's response does not match the
     * clients upload offset value.
     * @throws Exception
     */
    @Test
    public void testUnmatchingUploadOffsetHeader() throws Exception {
        byte[] content = "hello world".getBytes();

        mockServer.when(new HttpRequest()
                .withPath("/files/unmatchingHeader"))
                .respond(new HttpResponse()
                        .withStatusCode(204)
                        .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                        .withHeader("Upload-Offset", "44"));

        TusClient client = new TusClient();
        URL uploadUrl = new URL(mockServerURL + "/unmatchingHeader");
        TusInputStream input = new TusInputStream(new ByteArrayInputStream(content));
        TusUpload upload = new TusUpload();

        TusUploader uploader = new TusUploader(client, upload, uploadUrl, input, 0);

        boolean exceptionThrown = false;
        try {
            assertEquals(11, uploader.uploadChunk());
            uploader.finish();
        } catch (ProtocolException e) {
            assertTrue(e.getMessage().contains("different Upload-Offset value (44) than expected (11)"));
            assertFalse(e.shouldRetry());
            exceptionThrown = true;
        } finally {
            assertTrue(exceptionThrown);
        }
    }

    /**
     * Verifies, that no additional empty PATCH request is sent if the upload's size is an exact multiple of the
     * request payload size.
     * @throws Exception
     */
    @Test
    public void testNoEmptyRequestIfSizeIsMultipleOfPayloadSize() throws Exception {
        byte[] content = "hello".getBytes();

        mockServer.when(new HttpRequest()
                .withPath("/files/multiple")
                .withHeader("Upload-Offset", "0")
                .withBody(content))
                .respond(new HttpResponse()
                        .withStatusCode(204)
                        .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                        .withHeader("Upload-Offset", "5"));

        TusClient client = new TusClient();
        URL uploadUrl = new URL(mockServerURL + "/multiple");
        TusInputStream input = new TusInputStream(new ByteArrayInputStream(content));
        TusUpload upload = new TusUpload();
        upload.setSize(5);

        TusUploader uploader = new TusUploader(client, upload, uploadUrl, input, 0);
        uploader.setRequestPayloadSize(5);

        assertEquals(5, uploader.uploadChunk());
        assertEquals(-1, uploader.uploadChunk());
        uploader.finish();

        mockServer.verify(new HttpRequest().withPath("/files/multiple"), VerificationTimes.exactly(1));
    }

    /**
     * Verifies, that no request is sent by {@link TusUploader#uploadChunk()} if the resumed upload is already complete.
     * @throws Exception
     */
    @Test
    public void testNoRequestIfUploadIsComplete() throws Exception {
        TusUploader uploader = createUploaderAtEnd("/complete", "hello".getBytes(), 5);

        assertEquals(-1, uploader.uploadChunk());
        uploader.finish();

        mockServer.verify(new HttpRequest().withPath("/files/complete"), VerificationTimes.exactly(0));
    }

    /**
     * Verifies, that no request is sent by {@link TusUploader#uploadChunk(int)} if the resumed upload is already
     * complete.
     * @throws Exception
     */
    @Test
    public void testNoRequestIfUploadIsCompleteDeprecated() throws Exception {
        TusUploader uploader = createUploaderAtEnd("/completeDeprecated", "hello".getBytes(), 5);

        assertEquals(-1, uploader.uploadChunk(5));
        uploader.finish();

        mockServer.verify(new HttpRequest().withPath("/files/completeDeprecated"), VerificationTimes.exactly(0));
    }

    /**
     * Verifies, that no request is sent for an empty upload, because it is already complete after its creation.
     * @throws Exception
     */
    @Test
    public void testNoRequestIfUploadIsEmpty() throws Exception {
        TusUploader uploader = createUploaderAtEnd("/empty", new byte[0], 0);

        assertEquals(-1, uploader.uploadChunk());
        assertEquals(-1, uploader.uploadChunk(5));
        uploader.finish();

        mockServer.verify(new HttpRequest().withPath("/files/empty"), VerificationTimes.exactly(0));
    }

    /**
     * Verifies, that the data is still sent if the size is zero although the input is not empty. This is the case if
     * the size has never been set.
     * @throws Exception
     */
    @Test
    public void testRequestIfSizeIsZeroButInputIsNot() throws Exception {
        byte[] content = "hello".getBytes();

        mockServer.when(new HttpRequest()
                .withPath("/files/unknownSize")
                .withHeader("Upload-Offset", "0")
                .withBody(content))
                .respond(new HttpResponse()
                        .withStatusCode(204)
                        .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                        .withHeader("Upload-Offset", "5"));

        TusInputStream input = new TusInputStream(new ByteArrayInputStream(content));
        URL uploadUrl = new URL(mockServerURL + "/unknownSize");
        TusUploader uploader = new TusUploader(new TusClient(), new TusUpload(), uploadUrl, input, 0);

        assertEquals(5, uploader.uploadChunk());
        assertEquals(-1, uploader.uploadChunk());
        uploader.finish();

        mockServer.verify(new HttpRequest().withPath("/files/unknownSize"), VerificationTimes.exactly(1));
    }

    /**
     * Verifies, that an upload fails if the file gets shorter during the upload, and that the sent data is kept.
     * @throws Exception
     */
    @Test
    public void testFileGetsShorter() throws Exception {
        byte[] content = new byte[30000];
        mockOffset("/shorter", 20000);

        File file = File.createTempFile("tus-java-client", null);
        try {
            Files.write(file.toPath(), content);
            TusClient client = mock(TusClient.class);
            TusUpload upload = new TusUpload(file);
            URL uploadUrl = new URL(mockServerURL + "/shorter");
            TusUploader uploader = new TusUploader(client, upload, uploadUrl, upload.getTusInputStream(), 0);
            uploader.setChunkSize(10000);

            assertEquals(10000, uploader.uploadChunk());
            try (RandomAccessFile writer = new RandomAccessFile(file, "rw")) {
                writer.setLength(20000);
            }
            assertEquals(10000, uploader.uploadChunk());
            EOFException e = assertThrows(EOFException.class, uploader::uploadChunk);
            assertTrue(e.getMessage().contains("20000 of 30000"));

            mockServer.verify(new HttpRequest()
                    .withPath("/files/shorter")
                    .withBody(Arrays.copyOf(content, 20000)), VerificationTimes.exactly(1));

            uploader.finish();
            verify(client, times(0)).uploadFinished(upload);
        } finally {
            file.delete();
        }
    }

    /**
     * Verifies, that {@link TusExecutor} does not retry if the input ends before the upload's size.
     * @throws Exception
     */
    @Test
    public void testInputEndsEarlyIsNotRetried() throws Exception {
        mockOffset("/shorterExecutor", 5);
        assertNull(attemptWithShortInput("/shorterExecutor").getCause());
    }

    /**
     * Verifies, that {@link TusExecutor} does not retry either if the server fails to answer the last request.
     * @throws Exception
     */
    @Test
    public void testInputEndsEarlyAndServerFails() throws Exception {
        mockServer.when(new HttpRequest().withPath("/files/shorterFailing"))
                .respond(new HttpResponse().withStatusCode(500));
        assertTrue(attemptWithShortInput("/shorterFailing").getCause() instanceof ProtocolException);
    }

    private EOFException attemptWithShortInput(String path) {
        int[] attempts = {0};
        TusExecutor executor = new TusExecutor() {
            @Override
            protected void makeAttempt() throws ProtocolException, IOException {
                attempts[0]++;
                TusUpload upload = new TusUpload();
                upload.setSize(6);
                TusInputStream input = new TusInputStream(new ByteArrayInputStream("hello".getBytes()));
                TusUploader uploader = new TusUploader(new TusClient(), upload, new URL(mockServerURL + path), input, 0);
                assertEquals(5, uploader.uploadChunk());
                uploader.uploadChunk();
            }
        };
        executor.setDelays(new int[]{1, 1});

        EOFException e = assertThrows(EOFException.class, executor::makeAttempts);
        assertEquals(1, attempts[0]);
        return e;
    }

    /**
     * Verifies, that {@link TusUploader#uploadChunk(int)} fails if the input ends before the upload's size.
     * @throws Exception
     */
    @Test
    public void testInputEndsEarlyDeprecated() throws Exception {
        mockOffset("/shorterDeprecated", 5);
        TusUploader uploader = createUploaderAtEnd("/shorterDeprecated", "hello".getBytes(), 6);

        assertThrows(EOFException.class, () -> uploader.uploadChunk(5));
    }

    /**
     * Verifies, that an upload can still be paused using {@link TusUploader#finish()} before all data has been sent.
     * @throws Exception
     */
    @Test
    public void testFinishBeforeEnd() throws Exception {
        mockOffset("/pause", 3);
        TusUpload upload = new TusUpload();
        upload.setSize(5);
        TusInputStream input = new TusInputStream(new ByteArrayInputStream("hello".getBytes()));
        TusUploader uploader = new TusUploader(new TusClient(), upload, new URL(mockServerURL + "/pause"), input, 0);
        uploader.setChunkSize(3);

        assertEquals(3, uploader.uploadChunk());
        uploader.finish();
        assertEquals(3, uploader.getOffset());
    }

    /**
     * Verifies, that {@link TusExecutor} asks for the offset again after a 409 Conflict and continues from there. The
     * file can only be read again from the start of the last request.
     * @throws Exception
     */
    @Test
    public void testConflictIsRetried() throws Exception {
        mockHead("/conflict", 3);
        mockPatch("/conflict", 3, "lo wo", new HttpResponse().withStatusCode(409));
        mockHead("/conflict", 5);
        mockPatch("/conflict", 5, " worl", offsetResponse(10));
        mockPatch("/conflict", 10, "d", offsetResponse(11));

        assertEquals(2, attemptWithFile("/conflict"));
        mockServer.verify(new HttpRequest().withPath("/files/conflict"), VerificationTimes.exactly(5));
    }

    /**
     * Verifies, that the attempts are limited if every request is answered with 409 Conflict, for example because
     * another program is uploading.
     * @throws Exception
     */
    @Test
    public void testConflictIsNotRetriedForever() throws Exception {
        for (int i = 0; i < 3; i++) {
            mockHead("/conflicts", 3 + i);
            mockPatch("/conflicts", 3 + i, "hello world".substring(3 + i, 8 + i),
                    new HttpResponse().withStatusCode(409));
        }

        ProtocolException e = assertThrows(ProtocolException.class, () -> attemptWithFile("/conflicts"));
        assertTrue(e.getMessage().contains("409"));
        mockServer.verify(new HttpRequest().withPath("/files/conflicts"), VerificationTimes.exactly(6));
    }

    /**
     * Verifies, that no data is sent if the offset on the server is before the data which the input can still provide.
     * @throws Exception
     */
    @Test
    public void testConflictBeforeInput() throws Exception {
        mockHead("/conflictBefore", 3);
        mockPatch("/conflictBefore", 3, "lo wo", new HttpResponse().withStatusCode(409));
        mockHead("/conflictBefore", 2);
        mockHead("/conflictBefore", 2);

        IOException e = assertThrows(IOException.class, () -> attemptWithFile("/conflictBefore"));
        assertTrue(e.getMessage().contains("cannot seek back"));
        mockServer.verify(new HttpRequest().withPath("/files/conflictBefore"), VerificationTimes.exactly(4));
    }

    /**
     * Verifies, that {@link TusExecutor} sends the rest again if the server has accepted only a part of a request.
     * This happens in the first request and in the last one, whose response is only read by
     * {@link TusUploader#finish()}.
     * @throws Exception
     */
    @Test
    public void testPartlyAcceptedRequestIsRetried() throws Exception {
        mockHead("/partly", 0);
        mockPatch("/partly", 0, "hello", offsetResponse(2));
        mockHead("/partly", 2);
        mockPatch("/partly", 2, "llo w", offsetResponse(7));
        mockPatch("/partly", 7, "orld", offsetResponse(9));
        mockHead("/partly", 9);
        mockPatch("/partly", 9, "ld", offsetResponse(11));

        assertEquals(3, attemptWithFile("/partly"));
        mockServer.verify(new HttpRequest().withPath("/files/partly"), VerificationTimes.exactly(7));
    }

    /**
     * Verifies, that the attempts are limited if the server never accepts any data.
     * @throws Exception
     */
    @Test
    public void testPartlyAcceptedRequestIsNotRetriedForever() throws Exception {
        for (int i = 0; i < 3; i++) {
            mockHead("/nothing", 0);
            mockPatch("/nothing", 0, "hello", offsetResponse(0));
        }

        ProtocolException e = assertThrows(ProtocolException.class, () -> attemptWithFile("/nothing"));
        assertTrue(e.getMessage().contains("different Upload-Offset value (0) than expected (5)"));
        mockServer.verify(new HttpRequest().withPath("/files/nothing"), VerificationTimes.exactly(6));
    }

    /**
     * Verifies, that there is no retry if the server names an offset before the data of the request.
     * @throws Exception
     */
    @Test
    public void testOffsetBeforeRequestIsNotRetried() throws Exception {
        mockHead("/before", 3);
        mockPatch("/before", 3, "lo wo", offsetResponse(2));

        ProtocolException e = assertThrows(ProtocolException.class, () -> attemptWithFile("/before"));
        assertTrue(e.getMessage().contains("different Upload-Offset value (2) than expected (8)"));
        assertFalse(e.shouldRetry());
        mockServer.verify(new HttpRequest().withPath("/files/before"), VerificationTimes.exactly(2));
    }

    /**
     * Verifies, that a 409 Conflict is only retried if it is the answer to uploaded data.
     * @throws Exception
     */
    @Test
    public void testOtherConflictIsNotRetried() throws Exception {
        mockServer.when(new HttpRequest().withMethod("HEAD").withPath("/files/otherConflict"))
                .respond(new HttpResponse().withStatusCode(409));

        ProtocolException e = assertThrows(ProtocolException.class, () -> attemptWithFile("/otherConflict"));
        assertFalse(e.shouldRetry());
        mockServer.verify(new HttpRequest().withPath("/files/otherConflict"), VerificationTimes.exactly(1));
    }

    /**
     * Verifies, that the request is finished if the input fails, so that the server does not wait for more data, and
     * that the next attempt continues from there.
     * @throws Exception
     */
    @Test
    public void testRequestIsFinishedIfInputFails() throws Exception {
        mockHead("/inputFails", 0);
        mockPatch("/inputFails", 0, "hello", offsetResponse(5));
        mockHead("/inputFails", 5);
        mockPatch("/inputFails", 5, " world", offsetResponse(11));

        TusUpload upload = new TusUpload();
        upload.setSize(11);
        upload.setInputStream(new FailingOnceInputStream());
        int[] attempts = {0};
        TusExecutor executor = new TusExecutor() {
            @Override
            protected void makeAttempt() throws ProtocolException, IOException {
                attempts[0]++;
                TusUploader uploader = new TusClient().beginOrResumeUploadFromURL(upload,
                        new URL(mockServerURL + "/inputFails"));
                uploader.setChunkSize(5);
                int uploaded;
                do {
                    uploaded = uploader.uploadChunk();
                } while (uploaded > -1);
                uploader.finish();
            }
        };
        executor.setDelays(new int[]{1});

        assertTrue(executor.makeAttempts());
        assertEquals(2, attempts[0]);
        mockServer.verify(new HttpRequest().withPath("/files/inputFails"), VerificationTimes.exactly(4));
    }

    /**
     * Verifies, that the input can still be moved back to the start for a new upload after it has failed.
     * @throws Exception
     */
    @Test
    public void testStartAgainAfterInputFails() throws Exception {
        mockPatch("/inputFailsFirst", 0, "hello", offsetResponse(5));
        mockPatch("/inputFailsSecond", 0, "hello world", offsetResponse(11));

        TusUpload upload = new TusUpload();
        upload.setSize(11);
        TusInputStream input = new TusInputStream(new FailingOnceInputStream());
        TusUploader first = new TusUploader(new TusClient(), upload, new URL(mockServerURL + "/inputFailsFirst"),
                input, 0);
        first.setChunkSize(5);
        assertEquals(5, first.uploadChunk());
        assertThrows(IOException.class, first::uploadChunk);

        TusUploader second = new TusUploader(new TusClient(), upload, new URL(mockServerURL + "/inputFailsSecond"),
                input, 0);
        int uploaded;
        do {
            uploaded = second.uploadChunk();
        } while (uploaded > -1);
        second.finish();
        assertEquals(11, second.getOffset());
    }

    /**
     * Verifies, that no data is skipped or sent twice if the same {@link TusUploader} is used after the input has failed,
     * even if the server rejects the request.
     * @throws Exception
     */
    @Test
    public void testUploaderIsNotUsedAfterInputFails() throws Exception {
        mockPatch("/inputFailsRejected", 0, "hello", new HttpResponse().withStatusCode(500));

        TusUpload upload = new TusUpload();
        upload.setSize(11);
        TusUploader uploader = new TusUploader(new TusClient(), upload,
                new URL(mockServerURL + "/inputFailsRejected"), new TusInputStream(new FailingOnceInputStream()), 0);

        uploader.setChunkSize(5);
        assertEquals(5, uploader.uploadChunk());
        IOException inputError = assertThrows(IOException.class, uploader::uploadChunk);
        assertEquals("input failed", inputError.getMessage());
        assertSame(inputError, assertThrows(IOException.class, uploader::uploadChunk).getCause());
        assertSame(inputError, assertThrows(IOException.class, () -> uploader.uploadChunk(5)).getCause());
        mockServer.verify(new HttpRequest().withPath("/files/inputFailsRejected"), VerificationTimes.exactly(1));
    }

    // Provides "hello world", but fails once after the first five bytes.
    private static class FailingOnceInputStream extends FilterInputStream {
        private int reads;

        FailingOnceInputStream() {
            super(new ByteArrayInputStream("hello world".getBytes()));
        }

        @Override
        public boolean markSupported() {
            return false;
        }

        @Override
        public int read(byte[] target, int offset, int length) throws IOException {
            reads++;
            if (reads == 2) {
                throw new IOException("input failed");
            }
            return super.read(target, offset, reads == 1 ? Math.min(5, length) : length);
        }
    }

    // Uploads a file, which contains "hello world", in requests of five bytes and with at most three attempts.
    private int attemptWithFile(String path) throws Exception {
        File file = File.createTempFile("tus-java-client", null);
        try {
            Files.write(file.toPath(), "hello world".getBytes());
            TusUpload upload = new TusUpload(file);
            int[] attempts = {0};
            TusExecutor executor = new TusExecutor() {
                @Override
                protected void makeAttempt() throws ProtocolException, IOException {
                    attempts[0]++;
                    TusUploader uploader = new TusClient().beginOrResumeUploadFromURL(upload,
                            new URL(mockServerURL + path));
                    uploader.setRequestPayloadSize(5);
                    int uploaded;
                    do {
                        uploaded = uploader.uploadChunk();
                    } while (uploaded > -1);
                    uploader.finish();
                }
            };
            executor.setDelays(new int[]{1, 1});
            try {
                assertTrue(executor.makeAttempts());
            } finally {
                upload.getInputStream().close();
            }
            return attempts[0];
        } finally {
            file.delete();
        }
    }

    private void mockHead(String path, long offset) {
        mockServer.when(new HttpRequest().withMethod("HEAD").withPath("/files" + path), Times.once())
                .respond(offsetResponse(offset));
    }

    private void mockPatch(String path, long offset, String body, HttpResponse response) {
        mockServer.when(new HttpRequest()
                .withPath("/files" + path)
                .withHeader("Upload-Offset", Long.toString(offset))
                .withBody(body.getBytes()), Times.once())
                .respond(response);
    }

    private HttpResponse offsetResponse(long offset) {
        return new HttpResponse()
                .withStatusCode(204)
                .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                .withHeader("Upload-Offset", Long.toString(offset));
    }

    private void mockOffset(String path, long offset) {
        mockServer.when(new HttpRequest()
                .withPath("/files" + path))
                .respond(new HttpResponse()
                        .withStatusCode(204)
                        .withHeader("Tus-Resumable", TusClient.TUS_VERSION)
                        .withHeader("Upload-Offset", Long.toString(offset)));
    }

    private TusUploader createUploaderAtEnd(String path, byte[] content, long size) throws IOException {
        TusUpload upload = new TusUpload();
        upload.setSize(size);
        TusInputStream input = new TusInputStream(new ByteArrayInputStream(content));

        return new TusUploader(new TusClient(), upload, new URL(mockServerURL + path), input, content.length);
    }
}
