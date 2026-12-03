package cc.thonly.wikikernel.common.ai;

import java.util.Base64;
import java.util.Set;

/** Inline image input; remote URLs are never fetched on behalf of a caller. */
public record AiImage(String mediaType, String data) {
    public static final int MAX_BYTES = 2 * 1024 * 1024;

    public AiImage {
        if (!Set.of("image/png", "image/jpeg").contains(mediaType == null ? "" : mediaType)
                || data == null || data.length() > (MAX_BYTES + 2) / 3 * 4) {
            throw new IllegalArgumentException("图片须为 PNG 或 JPEG，单张不超过 2 MiB。");
        }
        byte[] bytes;
        try { bytes = Base64.getDecoder().decode(data); }
        catch (IllegalArgumentException exception) { throw new IllegalArgumentException("图片数据无效。"); }
        boolean png = bytes.length > 8 && bytes[0] == (byte) 0x89 && bytes[1] == 0x50
                && bytes[2] == 0x4e && bytes[3] == 0x47 && bytes[4] == 13 && bytes[5] == 10
                && bytes[6] == 26 && bytes[7] == 10;
        boolean jpeg = bytes.length > 3 && bytes[0] == (byte) 0xff && bytes[1] == (byte) 0xd8
                && bytes[2] == (byte) 0xff;
        if (bytes.length > MAX_BYTES || !("image/png".equals(mediaType) ? png : jpeg)) {
            throw new IllegalArgumentException("图片内容与格式不符。");
        }
        try (var stream = new javax.imageio.stream.MemoryCacheImageInputStream(new java.io.ByteArrayInputStream(bytes))) {
            var readers = javax.imageio.ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) throw new IllegalArgumentException("图片无法读取。");
            var reader = readers.next();
            try {
                reader.setInput(stream);
                int width = reader.getWidth(0), height = reader.getHeight(0);
                if (width < 1 || height < 1 || (long) width * height > 20_000_000)
                    throw new IllegalArgumentException("图片最多 2000 万像素。");
            } finally { reader.dispose(); }
        } catch (java.io.IOException exception) { throw new IllegalArgumentException("图片无法读取。"); }
    }

    public String dataUrl() { return "data:" + mediaType + ";base64," + data; }
}
