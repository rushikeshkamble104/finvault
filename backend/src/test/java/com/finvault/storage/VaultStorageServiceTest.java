package com.finvault.storage;

import com.finvault.config.AppProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class VaultStorageServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void resolvesSanitizedStatementDirectoryInsideRoot() throws IOException {
        AppProperties props = new AppProperties(
                tempDir.toString(),
                "http://127.0.0.1:8001",
                "http://127.0.0.1:8002",
                "http://127.0.0.1:11434",
                "qwen2.5:1.5b",
                "2m",
                new AppProperties.GmailOAuthProperties("", "", "")
        );
        VaultStorageService service = new VaultStorageService(props);

        Path dir = service.resolveStatementDir("HDFC Bank", "Regalia Gold", "2026_12");

        assertThat(Files.isDirectory(dir)).isTrue();
        assertThat(dir).startsWith(tempDir.toAbsolutePath().normalize());
        assertThat(dir.getFileName().toString()).isEqualTo("2026_12");
    }
}
