package cc.thonly.wikikernel.common.ai;

import cc.thonly.wikikernel.common.extension.Viewer;

/** Named site tasks use site credentials, never an editor's personal credentials. */
public interface AiTasks {
    String complete(String scene, Viewer actor, String system, String input);
    default String complete(String scene, Viewer actor, String system, String input, java.util.List<AiImage> images) {
        if (!images.isEmpty()) throw new IllegalArgumentException("此模型尚未启用图片输入。");
        return complete(scene, actor, system, input);
    }
    default boolean supportsImages(String scene) { return false; }
    boolean configured(String scene);
    default boolean allowed(String scene, Viewer actor) { return actor != null && actor.loggedIn(); }
    String model(String scene);
}
