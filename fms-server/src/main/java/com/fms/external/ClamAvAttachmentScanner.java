package com.fms.external;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("!test")
class ClamAvAttachmentScanner implements AttachmentScanner {
    private final String executable;

    ClamAvAttachmentScanner(@Value("${fms.external.clamav.executable:}") String executable) {
        this.executable = executable == null ? "" : executable.trim();
    }

    @Override
    public ScanResult scan(String objectKey, byte[] content) {
        if (executable.isBlank()) {
            return ScanResult.UNAVAILABLE;
        }
        Path temporary = null;
        try {
            temporary = Files.createTempFile("fms-external-scan-", ".bin");
            Files.write(temporary, content);
            Process process = new ProcessBuilder(executable, "--no-summary", temporary.toString())
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start();
            if (!process.waitFor(Duration.ofMinutes(2).toSeconds(), TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return ScanResult.UNAVAILABLE;
            }
            return switch (process.exitValue()) {
                case 0 -> ScanResult.CLEAN;
                case 1 -> ScanResult.MALICIOUS;
                default -> ScanResult.UNAVAILABLE;
            };
        } catch (IOException | InterruptedException exception) {
            if (exception instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return ScanResult.UNAVAILABLE;
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ignored) {
                    // Temporary scanner input contains only a copy; cleanup is retried by the OS.
                }
            }
        }
    }
}
