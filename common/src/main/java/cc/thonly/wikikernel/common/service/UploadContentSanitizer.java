package cc.thonly.wikikernel.common.service;

/** Validates and sanitizes untrusted upload bytes before temporary or permanent storage. */
public interface UploadContentSanitizer {
    byte[] sanitize(String fileName, byte[] content);
}
