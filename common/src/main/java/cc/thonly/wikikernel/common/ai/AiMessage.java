package cc.thonly.wikikernel.common.ai;

/**
 * 一条对话消息。
 * <p>
 * {@code role} 取 {@code system} / {@code user} / {@code assistant}；**工具结果**以 user 身份回填
 * （这样对 Gemini 这类严格要求角色交替的接口也能直接映射）。
 */
public record AiMessage(String role, String content, java.util.List<AiImage> images) {

    public AiMessage {
        content = content == null ? "" : content;
        images = images == null ? java.util.List.of() : java.util.List.copyOf(images);
        if (images.size() > 8 || (!images.isEmpty() && !USER.equals(role))) {
            throw new IllegalArgumentException("图片仅可作为用户输入，最多 8 张。");
        }
    }

    public AiMessage(String role, String content) { this(role, content, java.util.List.of()); }

    public static final String SYSTEM = "system";
    public static final String USER = "user";
    public static final String ASSISTANT = "assistant";

    public static AiMessage system(String content) {
        return new AiMessage(SYSTEM, content == null ? "" : content);
    }

    public static AiMessage user(String content) {
        return new AiMessage(USER, content == null ? "" : content);
    }

    public static AiMessage assistant(String content) {
        return new AiMessage(ASSISTANT, content == null ? "" : content);
    }
}
