package org.moera.android.download;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class LegacyDownloadFileTest {

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void keepsLegacyFilesInsideTheirDirectoryAndPreservesExistingDownloads() throws Exception {
        File directory = temporary.newFolder("Download");
        File first = DownloadFile.createLegacyFile(directory, "../sample.txt");
        Files.write(first.toPath(), "first".getBytes(StandardCharsets.UTF_8));
        File second = DownloadFile.createLegacyFile(directory, "../sample.txt");
        Files.write(second.toPath(), "second".getBytes(StandardCharsets.UTF_8));

        assertEquals(new File(directory, "sample.txt").getCanonicalFile(), first.getCanonicalFile());
        assertEquals(directory.getCanonicalFile(), second.getCanonicalFile().getParentFile());
        assertNotEquals(first, second);
        assertEquals("first", new String(Files.readAllBytes(first.toPath()), StandardCharsets.UTF_8));
    }

}
