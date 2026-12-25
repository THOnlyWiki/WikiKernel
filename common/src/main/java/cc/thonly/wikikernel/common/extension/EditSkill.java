package cc.thonly.wikikernel.common.extension;

import cc.thonly.wikikernel.common.plugin.Extension;
import java.util.List;

/** Optional domain editor. Planning must be read-only. Only server-stored drafts may be applied. */
public interface EditSkill extends Extension {
    String id();
    String instructions(Viewer viewer);
    default boolean ownsPage(String title) { return false; }
    record Draft(String key, String title, String before, String after, String payload) {}
    record Plan(List<Draft> drafts, Object result) {}
    Plan plan(Viewer viewer, String json, List<Draft> pending);
    /** Recheck permission, identity and baseline before writing. Return a reason on rejection. */
    String apply(Viewer viewer, Draft draft, String comment);
}
