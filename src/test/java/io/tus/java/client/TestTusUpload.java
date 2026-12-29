package io.tus.java.client;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Test class for {@link TusUpload}.
 */
public class TestTusUpload {
    /**
     * Tests if uploading a file works.
     * @throws IOException
     */
    @Test
    public void testTusUploadFile() throws IOException {
        String content = "hello world";

        File file = File.createTempFile("tus-upload-test", ".tmp");
        OutputStream output = new FileOutputStream(file);
        output.write(content.getBytes());
        output.close();

        TusUpload upload = new TusUpload(file);

        Map<String, String> metadata = new LinkedHashMap<String, String>();
        metadata.put("foo", "hello");
        metadata.put("bar", "world");
        metadata.putAll(upload.getMetadata());

        assertEquals(metadata.get("filename"), file.getName());

        upload.setMetadata(metadata);
        assertEquals(upload.getMetadata(), metadata);
        assertEquals(
                upload.getEncodedMetadata(),
                "foo aGVsbG8=,bar d29ybGQ=,filename " + TusUpload.base64Encode(file.getName().getBytes()));

        assertEquals(upload.getSize(), content.length());
        assertNotSame(upload.getFingerprint(), "");
        byte[] readContent = new byte[content.length()];
        assertEquals(upload.getInputStream().read(readContent), content.length());
        assertEquals(new String(readContent), content);
    }

    /**
     * Verifies, that a file which has been replaced by another one of the same size gets a different fingerprint, so
     * that the upload of the old file is not resumed with the data of the new one.
     * @throws IOException
     */
    @Test
    public void testFingerprintOfReplacedFile() throws IOException {
        File file = File.createTempFile("tus-upload-test", ".tmp");
        try {
            Files.write(file.toPath(), "hello".getBytes());
            assertTrue(file.setLastModified(1000000000000L));
            String fingerprint = fingerprintOf(file);
            assertEquals(fingerprint, fingerprintOf(file));

            Files.write(file.toPath(), "world".getBytes());
            assertTrue(file.setLastModified(1000000060000L));
            assertNotEquals(fingerprint, fingerprintOf(file));
        } finally {
            file.delete();
        }
    }

    /**
     * Verifies, that metadata is encoded as UTF-8 even if this is not the default charset, as on Windows before Java
     * 18. The default can only be set when Java is started, so this needs another process.
     * @throws Exception
     */
    @Test
    public void testMetadataIsEncodedAsUtf8() throws Exception {
        Process process = new ProcessBuilder(
                System.getProperty("java.home") + File.separator + "bin" + File.separator + "java",
                "-Dfile.encoding=ISO-8859-1", "-cp", System.getProperty("java.class.path"),
                PrintEncodedMetadata.class.getName())
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
            assertEquals("ISO-8859-1", reader.readLine());
            assertEquals("filename w7xidW5n5pel", reader.readLine());
        }
        assertEquals(0, process.waitFor());
    }

    /**
     * Prints the default charset and the encoded metadata of a file name with characters outside of ASCII.
     */
    public static class PrintEncodedMetadata {
        /**
         * Entry point of the other process.
         * @param args Not used.
         */
        public static void main(String[] args) {
            TusUpload upload = new TusUpload();
            upload.setMetadata(Collections.singletonMap("filename", "\u00fcbung\u65e5"));
            System.out.println(Charset.defaultCharset());
            System.out.println(upload.getEncodedMetadata());
        }
    }

    private static String fingerprintOf(File file) throws IOException {
        TusUpload upload = new TusUpload(file);
        upload.getInputStream().close();
        return upload.getFingerprint();
    }
}
