package com.fms.external;

interface AttachmentScanner {
    ScanResult scan(String objectKey, byte[] content);

    enum ScanResult {
        CLEAN,
        MALICIOUS,
        UNAVAILABLE
    }
}
