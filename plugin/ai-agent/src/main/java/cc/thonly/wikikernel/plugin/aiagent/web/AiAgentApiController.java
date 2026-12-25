package cc.thonly.wikikernel.plugin.aiagent.web;

import cc.thonly.wikikernel.common.extension.Viewer;
import cc.thonly.wikikernel.common.service.CurrentUser;
import cc.thonly.wikikernel.common.service.RateLimit;
import cc.thonly.wikikernel.common.util.AjaxCode;
import cc.thonly.wikikernel.common.util.AjaxResult;
import cc.thonly.wikikernel.plugin.aiagent.AiAgentSupport;
import cc.thonly.wikikernel.plugin.aiagent.model.AiAgentException;
import cc.thonly.wikikernel.common.ai.AiException;
import cc.thonly.wikikernel.plugin.aiagent.service.AiAgentService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import cc.thonly.wikikernel.plugin.aiagent.service.TurnStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * AI 代理 API（插件自己的 {@code @RestController}，由 core 动态挂载到 MVC）：
 * <ul>
 *     <li>{@code GET  /api/ai-agent/state} —— 权限、厂商列表（不含密钥）与配置；</li>
 *     <li>{@code GET  /api/ai-agent/session} —— 还原界面：最近一次会话的对话记录 / 步骤 / 待确认提案（刷新不丢）；</li>
 *     <li>{@code POST /api/ai-agent/chat} —— 对话一轮（模型可多次调用只读工具，最后可能给出待确认提案）；</li>
 *     <li>{@code POST /api/ai-agent/apply} —— 用户确认后提交（复查权限与基准版本后走
 *         {@code common.service.EditSubmitter}：先跑平台保存前钩子，再以用户名义**直接保存**，不进审核队列）；</li>
 *     <li>{@code POST /api/ai-agent/apply-all} —— 一键确认提交**多个条目**（如正文 + 它引用的模板），逐个复查、失败的返回原因；</li>
 *     <li>{@code POST /api/ai-agent/discard} —— 放弃提案。</li>
 * </ul>
 * 公共接口对话按用户限流（{@code wikikernel.rate-limit.ai-agent}，默认 300 次/小时；限流实现走
 * {@code common.service.RateLimit} 桥，与 core 的登录 / 安装向导共用同一套滑动窗口）。
 */
@RestController
@RequestMapping("/api/ai-agent")
public class AiAgentApiController {

    /** 限流分类（core 的 {@code RateLimiterService.AI_AGENT}）。 */
    public static final String RATE_LIMIT_CATEGORY = "ai-agent";

    private final AiAgentService agentService;
    private final AiAgentSupport support;
    private final CurrentUser currentUser;
    private final RateLimit rateLimit;

    public AiAgentApiController(AiAgentService agentService, AiAgentSupport support,
                                CurrentUser currentUser, RateLimit rateLimit) {
        this.agentService = agentService;
        this.support = support;
        this.currentUser = currentUser;
        this.rateLimit = rateLimit;
    }

    /** 界面初始化：功能开关、当前用户是否有权、可用的 AI 厂商与默认厂商。 */
    @GetMapping("/state")
    public AjaxResult<Map<String, Object>> state() {
        return AjaxResult.success(agentService.state(viewer()));
    }

    /** 还原界面（刷新页面不丢）：最近一次会话的对话记录、步骤轨迹与待确认提案。 */
    @GetMapping("/session")
    public AjaxResult<Map<String, Object>> session(@RequestParam(value = "session", required = false) String session) {
        Viewer viewer = viewer();
        AjaxResult<Map<String, Object>> denied = denyAnonymous(viewer);
        if (denied != null) {
            return denied;
        }
        return execute(viewer, () -> agentService.sessionView(viewer, session));
    }

    // Serialize per principal without blocking unrelated users or queuing duplicate submissions.
    private final Set<Long> active = ConcurrentHashMap.newKeySet();

    private AjaxResult<Map<String, Object>> execute(Viewer viewer, Supplier<Map<String, Object>> operation) {
        var denied = denyAnonymous(viewer);
        if (denied != null) return denied;
        if (!active.add(viewer.id())) {
            return AjaxResult.error(AjaxCode.TOO_MANY_REQUESTS, message("aiAgent.busy"));
        }
        try {
            return AjaxResult.success(operation.get());
        } catch (AiAgentException exception) {
            return agentError(exception);
        } catch (AiException exception) {
            return AjaxResult.error(exception.status() == 429 ? AjaxCode.TOO_MANY_REQUESTS
                    : AjaxCode.SERVICE_UNAVAILABLE, exception.getMessage());
        } finally {
            active.remove(viewer.id());
        }
    }

    @GetMapping("/sessions")
    public AjaxResult<Map<String, Object>> history() {
        Viewer viewer = viewer();
        return execute(viewer, () -> agentService.history(viewer));
    }

    @PostMapping(value = "/delete-session", headers = "X-Requested-With=XMLHttpRequest")
    public AjaxResult<Map<String, Object>> delete(@RequestParam("session") String id) {
        Viewer viewer = viewer();
        return execute(viewer, () -> agentService.deleteSession(viewer, id));
    }

    public AjaxResult<Map<String, Object>> chat(String session, String provider, String message) {
        return chat(session, provider, message, "", "", "");
    }

    private final Map<Long, TurnStream> turns = new ConcurrentHashMap<>();
    private final ObjectMapper json = new ObjectMapper();

    @PostMapping(value = "/stop", headers = "X-Requested-With=XMLHttpRequest")
    public AjaxResult<Map<String, Object>> stop(@RequestParam("requestId") String requestId) {
        Viewer viewer = viewer();
        var denied = denyAnonymous(viewer);
        if (denied != null) return denied;
        var turn = turns.get(viewer.id());
        return AjaxResult.success(Map.of("stopped", turn != null && turn.cancel(requestId)));
    }

    @PostMapping(value = "/stream", consumes = "application/json", headers = "X-Requested-With=XMLHttpRequest")
    public void stream(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setContentType("application/x-ndjson;charset=UTF-8");
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Accel-Buffering", "no");
        var writer = response.getWriter();
        Viewer actor = viewer();
        var result = execute(actor, () -> {
            if (!agentService.allowed(actor)) throw new AiAgentException("aiAgent.notAllowed");
            final int max = 24 * 1024 * 1024;
            tools.jackson.databind.JsonNode body;
            try {
                byte[] bytes = request.getInputStream().readNBytes(max + 1);
                if (bytes.length > max) throw new IOException();
                body = json.readTree(bytes);
            } catch (IOException | RuntimeException invalid) {
                throw new AiAgentException("aiAgent.invalidImages");
            }
            String id = body.path("requestId").asText("");
            if (!id.matches("[a-f0-9]{32}")) throw new AiAgentException("aiAgent.sessionExpired");
            var turn = new TurnStream(id, (kind, value) -> {
                writer.println(json.writeValueAsString(Map.of(kind, value)));
                if (writer.checkError()) throw new AiAgentException("aiAgent.stopped");
            }, activity -> {
                writer.println(json.writeValueAsString(Map.of("activity", activity)));
                if (writer.checkError()) throw new AiAgentException("aiAgent.stopped");
            });
            turns.put(actor.id(), turn);
            try {
                turn.progress("start");
                return agentService.chat(actor, body.path("session").asText(""), body.path("provider").asText(""),
                        body.path("message").asText(""), body.path("tool").asText(""), body.path("term").asText(""),
                        body.has("images") ? body.path("images").toString() : "", body.path("files"), turn,
                        body.path("model").asText(""), body.path("effort").asText(""), () -> charge(actor), body);
            } finally {
                turns.remove(actor.id(), turn);
                if (turn.finish()) throw new AiAgentException("aiAgent.stopped");
            }
        });
        writer.println(json.writeValueAsString(Map.of("result", result)));
        writer.flush();
    }

    /** 对话一轮。 */
    @PostMapping(value = "/chat", headers = "X-Requested-With=XMLHttpRequest")
    public AjaxResult<Map<String, Object>> chat(@RequestParam(value = "session", required = false) String session,
                                                @RequestParam(value = "provider", required = false) String provider,
                                                @RequestParam(value = "message", required = false) String message,
                                                @RequestParam(value = "tool", defaultValue = "") String tool,
                                                @RequestParam(value = "term", defaultValue = "") String term,
                                                @RequestParam(value = "images", defaultValue = "") String images) {
        Viewer viewer = viewer();
        AjaxResult<Map<String, Object>> denied = denyAnonymous(viewer);
        if (denied != null) {
            return denied;
        }
        return execute(viewer, () -> agentService.chat(viewer, session, provider, message, tool, term, images,
                null, null, "", "", () -> charge(viewer)));
    }

    private void charge(Viewer viewer) {
        String key = "chat-" + viewer.id();
        RateLimit.Decision decision = rateLimit.check(RATE_LIMIT_CATEGORY, key);
        if (decision.limited()) {
            throw new AiException(429, message("aiAgent.rateLimited", decision.retryAfterSeconds()));
        }
        rateLimit.hit(RATE_LIMIT_CATEGORY, key);
    }

    /** 用户确认后提交（可带编辑摘要与用户在「Wikitext」里改过的正文）。 */
    @PostMapping(value = "/insert-file", headers = "X-Requested-With=XMLHttpRequest")
    public AjaxResult<Map<String, Object>> insertFile(@RequestParam("session") String session,
            @RequestParam("name") String name, @RequestParam("page") String page) {
        var actor = viewer();
        return execute(actor, () -> agentService.insertFile(actor, session, name, page));
    }

    @PostMapping(value = "/apply", headers = "X-Requested-With=XMLHttpRequest")
    public AjaxResult<Map<String, Object>> apply(@RequestParam(value = "session", required = false) String session,
                                                 @RequestParam(value = "proposal", required = false) String proposal,
                                                 @RequestParam(value = "comment", required = false) String comment,
                                                 @RequestParam(value = "content", required = false) String content) {
        Viewer viewer = viewer();
        AjaxResult<Map<String, Object>> denied = denyAnonymous(viewer);
        if (denied != null) {
            return denied;
        }
        return execute(viewer, () -> agentService.apply(viewer, session, proposal, comment, content));
    }

    AjaxResult<Map<String, Object>> applyAll(String session, String comment) {
        return applyAll(session, comment, null);
    }

    /** 一键确认提交：会话里**全部**待确认提案（多条目，如正文 + 模板）逐个提交，失败的返回原因。 */
    @PostMapping(value = "/apply-all", headers = "X-Requested-With=XMLHttpRequest")
    public AjaxResult<Map<String, Object>> applyAll(@RequestParam(value = "session", required = false) String session,
                                                    @RequestParam(value = "comment", required = false) String comment,
                                                    @RequestParam(value = "reviewed", required = false) java.util.List<String> reviewed) {
        Viewer viewer = viewer();
        AjaxResult<Map<String, Object>> denied = denyAnonymous(viewer);
        if (denied != null) {
            return denied;
        }
        return execute(viewer, () -> agentService.applyAll(viewer, session, comment, reviewed));
    }

    /** 放弃提案。 */
    @PostMapping(value = "/discard", headers = "X-Requested-With=XMLHttpRequest")
    public AjaxResult<Map<String, Object>> discard(@RequestParam(value = "session", required = false) String session,
                                                   @RequestParam(value = "proposal", required = false) String proposal) {
        Viewer viewer = viewer();
        AjaxResult<Map<String, Object>> denied = denyAnonymous(viewer);
        if (denied != null) {
            return denied;
        }
        return execute(viewer, () -> agentService.discard(viewer, session, proposal));
    }

    private Viewer viewer() {
        return currentUser.viewer();
    }

    private AjaxResult<Map<String, Object>> denyAnonymous(Viewer viewer) {
        if (viewer == null || !viewer.loggedIn()) {
            return AjaxResult.error(AjaxCode.UNAUTHORIZED, message("permissions.loginRequired"));
        }
        return null;
    }

    /** 业务异常 → 合适的 HTTP 语义码（403 / 400）。 */
    private AjaxResult<Map<String, Object>> agentError(AiAgentException exception) {
        AjaxCode code = switch (exception.messageKey()) {
            case "permissions.loginRequired" -> AjaxCode.UNAUTHORIZED;
            case "aiAgent.mcpDenied", "aiAgent.disabled", "aiAgent.notAllowed", "aiAgent.editForbidden", "aiAgent.createForbidden" ->
                    AjaxCode.FORBIDDEN;
            default -> AjaxCode.BAD_REQUEST;
        };
        return AjaxResult.error(code, message(exception.messageKey()));
    }

    private String message(String key, Object... args) {
        return support.message(key, key, args);
    }
}
