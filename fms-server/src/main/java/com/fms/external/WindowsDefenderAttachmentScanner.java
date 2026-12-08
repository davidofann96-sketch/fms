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
@Profile("test")
class WindowsDefenderAttachmentScanner implements AttachmentScanner {
    private final Path executable;

    WindowsDefenderAttachmentScanner(
        @Value("${fms.external.defender.executable:C:/Program Files/Windows Defender/MpCmdRun.exe}") String executable
    ) {
        this.executable = Path.of(executable).toAbsolutePath().normalize();
    }

    @Override
    public ScanResult scan(String objectKey, byte[] content) {
        if (!Files.isRegularFile(executable)) {
            return ScanResult.UNAVAILABLE;
        }
        Path temporary = null;
        try {
            temporary = Files.createTempFile("fms-external-scan-", ".bin");
            Files.write(temporary, content);
            Process process = new ProcessBuilder(
                executable.toString(), "-Scan", "-ScanType", "3", "-File", temporary.toString(), "-DisableRemediation"
            ).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            if (!process.waitFor(Duration.ofMinutes(2).toSeconds(), TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return ScanResult.UNAVAILABLE;
            }
            return switch (process.exitValue()) {
                case 0 -> ScanResult.CLEAN;
                case 2 -> ScanResult.MALICIOUS;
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
                    // Best-effort cleanup; no file content or path is logged.
                }
            }
        }
    }
}
