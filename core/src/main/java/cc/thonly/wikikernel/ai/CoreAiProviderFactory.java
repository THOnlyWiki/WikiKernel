package cc.thonly.wikikernel.ai;

import cc.thonly.wikikernel.common.ai.*;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class CoreAiProviderFactory implements AiProviderFactory {
    private final AiConfig config;
    private final ObjectMapper mapper;
    private final cc.thonly.wikikernel.common.service.SiteConfig settings;
    private final AiProperties properties;
    private final cc.thonly.wikikernel.common.service.PluginDatabase database;
    private final java.util.concurrent.atomic.AtomicInteger running = new java.util.concurrent.atomic.AtomicInteger();
    private final ConcurrentHashMap<String, AiHttp> clients = new ConcurrentHashMap<>();
    private final java.util.Map<Long, Integer> userRunning = new java.util.HashMap<>();
    @org.springframework.beans.factory.annotation.Autowired
    private cc.thonly.wikikernel.common.service.CurrentUser current;
    @org.springframework.beans.factory.annotation.Autowired
    private cc.thonly.wikikernel.common.service.AccessCheck access;

    public CoreAiProviderFactory(AiConfig config, ObjectMapper mapper,
                                cc.thonly.wikikernel.common.service.SiteConfig settings, AiProperties properties,
                                cc.thonly.wikikernel.common.service.PluginDatabase database) {
        this.config = config;
        this.mapper = mapper;
        this.settings = settings;
        this.properties = properties;
        this.database = database;
    }

    @Override
    public AiProvider create(String id, AiProviderConfig options) {
        if ("mock".equals(options.type())) return new MockProvider(id, options);
        String proxy = options.proxy().isBlank() ? config.settings().proxy() : options.proxy();
        String clientKey = config.settings().timeoutSeconds() + "|" + proxy;
        if (clients.size() > 32) clients.clear();
        AiHttp http = clients.computeIfAbsent(clientKey,
                key -> new AiHttp(mapper, config.settings().timeoutSeconds(), proxy));
        AiProvider provider = switch (options.type()) {
            case "anthropic" -> new AnthropicProvider(id, options, http);
            case "gemini" -> new GeminiProvider(id, options, http);
            case "openai" -> new OpenAiProvider(id, options, http);
            default -> throw new IllegalArgumentException("Unsupported AI protocol");
        };
        return new GuardedProvider(provider, options.baseUrl());
    }

    @Override
    public boolean isPublicUrl(String url) {
        return AiEndpointPolicy.isPublicHttpUrl(url);
    }

    private final class GuardedProvider implements AiProvider {
        private final AiProvider delegate;
        private final String endpoint;
        private GuardedProvider(AiProvider delegate, String endpoint) { this.delegate = delegate; this.endpoint = endpoint; }
        public String id() { return delegate.id(); }
        public String label() { return delegate.label(); }
        public String model() { return delegate.model(); }
        public String type() { return delegate.type(); }
        public boolean available() { return delegate.available(); }
        public String complete(java.util.List<AiMessage> messages) {
            var actor = current.viewer();
            boolean httpRequest = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes() != null;
            if (httpRequest && (!actor.loggedIn() || access.blockNotice(actor).isPresent())) {
                throw new AiException(401, "请登录后使用站点 AI 服务。");
            }
            long actorId = actor.id();
            boolean protectedUser = actorId > 0;
            int max = Math.max(1, Math.min(4, settings.getInt("ai.max-concurrency", 1)));
            if (running.incrementAndGet() > max) {
                running.decrementAndGet(); throw new AiBusyException();
            }
            long callId = 0, started = System.nanoTime();
            boolean userSlot = false;
            String outcome = "FAILED", answer = "";
            try {
                if (!endpoint.isBlank()) {
                    AiEndpointPolicy.validate(endpoint, settings.getBoolean("ai.provider." + id() + ".private", false)
                            || (properties.getProviders().containsKey(id())
                            && endpoint.equals(properties.getProviders().get(id()).getBaseUrl())));
                }
                synchronized (CoreAiProviderFactory.this) {
                    if (protectedUser) {
                        int count = userRunning.getOrDefault(actorId, 0);
                        if (count >= Math.max(1, settings.getInt("ai.user-concurrency", 1))) throw new AiBusyException();
                        quota(actorId, java.time.Instant.now().minusSeconds(60).toString(),
                                Math.max(1, settings.getInt("ai.user-minute-limit", 6)), "本账号每分钟的 AI 请求额度已用完，请稍后再试。");
                        quota(actorId, java.time.Instant.now().toString().substring(0, 10),
                                Math.max(1, settings.getInt("ai.user-daily-limit", 30)), "本账号今天的 AI 请求额度已用完。");
                    }
                    String day = java.time.Instant.now().toString().substring(0, 10);
                    long used = database.queryOne("SELECT COUNT(*) AS total FROM wiki_ai_call WHERE created_at >= ?", day)
                            .orElseThrow().longValue("total", 0);
                    if (used >= settings.getInt("ai.daily-call-limit", 100)) {
                        throw new AiException(429, "今天的站点 AI 请求额度已用完。");
                    }
                    long chars = messages.stream().mapToLong(m -> m.content().length()).sum();
                    callId = database.insert("INSERT INTO wiki_ai_call (provider, model, actor_user_id, outcome, duration_ms, input_chars, output_chars, created_at)"
                            + " VALUES (?, ?, ?, 'RUNNING', 0, ?, 0, ?)", id(), model(), actorId, chars, java.time.Instant.now().toString());
                    if (protectedUser) {
                        userRunning.merge(actorId, 1, Integer::sum);
                        userSlot = true;
                    }
                }
                answer = java.util.Objects.requireNonNullElse(delegate.complete(messages), "");
                outcome = "SUCCESS";
                return answer;
            } finally {
                running.decrementAndGet();
                if (userSlot) synchronized (CoreAiProviderFactory.this) {
                    userRunning.computeIfPresent(actorId, (key, count) -> count <= 1 ? null : count - 1);
                }
                if (callId > 0) database.update("UPDATE wiki_ai_call SET outcome = ?, duration_ms = ?, output_chars = ? WHERE id = ?",
                        outcome, (System.nanoTime() - started) / 1000000, answer.length(), callId);
            }
        }
        private void quota(long actorId, String since, int limit, String message) {
            long used = database.queryOne("SELECT COUNT(*) AS total FROM wiki_ai_call WHERE actor_user_id = ? AND created_at >= ?", actorId, since)
                    .orElseThrow().longValue("total", 0);
            if (used >= limit) throw new AiException(429, message);
        }
    }
}
