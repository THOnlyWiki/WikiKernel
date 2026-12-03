package cc.thonly.wikikernel.service.impl;

import cc.thonly.wikikernel.common.service.UploadContentSanitizer;
import cc.thonly.wikikernel.web.SvgSanitizer;
import org.springframework.stereotype.Service;

@Service
public class UploadContentSanitizerImpl implements UploadContentSanitizer {
    @Override
    public byte[] sanitize(String fileName, byte[] content) {
        byte[] bytes = content == null ? new byte[0] : content;
        return fileName != null && fileName.toLowerCase(java.util.Locale.ROOT).endsWith(".svg")
                ? SvgSanitizer.sanitize(bytes) : bytes;
    }
}
