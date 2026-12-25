package cc.thonly.wikikernel.ai;

import cc.thonly.wikikernel.common.extension.Viewer;
import cc.thonly.wikikernel.common.ai.AiConfig;
import cc.thonly.wikikernel.common.service.CurrentUser;
import cc.thonly.wikikernel.common.util.AjaxCode;
import cc.thonly.wikikernel.common.util.AjaxResult;
import cc.thonly.wikikernel.common.util.Strings;
import cc.thonly.wikikernel.ai.AiManagementSupport;
import cc.thonly.wikikernel.common.ai.AiVendorCatalog;
import cc.thonly.wikikernel.common.ai.AiProviderRegistry;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * AI 厂商密钥 API（插件自己的 {@code @RestController}）：网页填密钥，即时生效、不用改 yaml / 不用重启。
 * <ul>
 *     <li>{@code POST /api/ai-keys} —— {@code scope=user}（任意登录用户）存「我的密钥」，只用于自己的 AI 对话；
 *         {@code scope=site}（管理员 / 行政员）存站点密钥，全站共用；传 {@code clear=1} 清空该厂商配置。
 *         响应只回传尾号掩码（密钥绝不回传）；</li>
 *     <li>{@code POST /api/ai-keys/allow-normal} —— 管理员 / 行政员：站点是否放开普通用户使用
 *         （站点设置 {@code ai-agent.allow-normal-users}，即 {@code AiConfig.ALLOW_NORMAL_KEY}）。</li>
 * </ul>
 * 迁移前这是 core 的 {@code AiProviderKeysApiController}（{@code /api/ai-provider-keys} + 站点设置里的
 * 「允许普通用户使用」复选框）；密钥读写与优先级判断走 {@code common.service.AiConfig} 桥。
 */
@RestController
@RequestMapping("/api/ai-keys")
public class AiKeysApiController {

    private final AiProviderRegistry registry;
    private final AiConfig aiConfig;
    private final AiManagementSupport support;
    private final CurrentUser currentUser;
    private final cc.thonly.wikikernel.common.service.RateLimit limits;
    private final tools.jackson.databind.ObjectMapper mapper;

    public AiKeysApiController(AiProviderRegistry registry, AiConfig aiConfig, AiManagementSupport support,
                               CurrentUser currentUser, cc.thonly.wikikernel.common.service.RateLimit limits,
                               tools.jackson.databind.ObjectMapper mapper) {
        this.limits = limits;
        this.mapper = mapper;
        this.registry = registry;
        this.aiConfig = aiConfig;
        this.support = support;
        this.currentUser = currentUser;
    }

    /** 保存 / 清除某厂商的密钥（{@code scope=user} 或 {@code scope=site}）。 */
    // New credentials can be tried before saving. Stored secrets are bound to their saved endpoint.
    @PostMapping(value = "/models", headers = "X-Requested-With=XMLHttpRequest")
    public AjaxResult<Map<String, Object>> models(@RequestParam Map<String, String> form) {
        Viewer actor = currentUser.viewer();
        if (actor == null || !actor.loggedIn()) return AjaxResult.error(AjaxCode.UNAUTHORIZED, message("permissions.loginRequired"));
        boolean site = "site".equals(form.get("scope"));
        if (site && !AiManagementSupport.isManager(actor)) return AjaxResult.error(AjaxCode.FORBIDDEN, message("aiAgent.keys.siteForbidden"));
        String bucket = "models-" + actor.id();
        var decision = limits.check("ai-agent", bucket);
        if (decision.limited()) return AjaxResult.error(AjaxCode.TOO_MANY_REQUESTS, message("aiAgent.rateLimited", decision.retryAfterSeconds()));
        limits.hit("ai-agent", bucket);
        String id = form.getOrDefault("provider", "").trim();
        var vendor = registry.vendors().stream().filter(v -> v.id().equals(id)).findFirst().orElse(null);
        String supplied = form.getOrDefault("apiKey", "").trim();
        boolean preview = !supplied.isBlank();
        String failure = message("ai.management.modelsError");
        if (supplied.length() > 1024 || (vendor == null && !(site && preview))) {
            return AjaxResult.error(AjaxCode.BAD_REQUEST, failure);
        }
        try {
            var saved = vendor == null ? new AiConfig.Entry("", "", "", "", "") :
                    (site ? aiConfig.site(id) : aiConfig.user(actor.id(), id));
            String type = site && preview ? form.getOrDefault("type", "openai") : vendor.type();
            String key = preview ? supplied : saved.apiKey();
            String base = form.getOrDefault("baseUrl", "").trim();
            if (!preview) {
                if (!base.isBlank() && !base.equals(saved.baseUrl()) &&
                        !(saved.baseUrl().isBlank() && base.equals(vendor.baseUrl()))) throw new IllegalArgumentException();
                base = saved.baseUrl();
            }
            if (base.isBlank() && vendor != null) base = vendor.baseUrl();
            if (base.isBlank()) base = switch (type) {
                case "gemini" -> "https://generativelanguage.googleapis.com";
                case "anthropic" -> "https://api.anthropic.com";
                default -> "";
            };
            if (key.isBlank() && (!site || vendor.needsKey())) throw new IllegalArgumentException();
            AiEndpointPolicy.validate(base, site && "true".equals(form.get("allowPrivate")));
            String proxy = site && preview ? form.getOrDefault("proxy", "") : (site ? saved.proxy() : "");
            var ids = AiModelList.fetch(new AiHttp(mapper, 15, proxy), type, base, key);
            if (!ids.models().isEmpty()) return AjaxResult.success("", Map.of("models", ids.models(), "efforts", ids.efforts(), "vision", ids.vision()));
        } catch (RuntimeException ignored) {
            // Never forward authentication errors, endpoint details or upstream response bodies.
        }
        return AjaxResult.error(AjaxCode.BAD_REQUEST, failure);
    }

    @PostMapping
    public AjaxResult<Map<String, Object>> save(@RequestParam(value = "scope", required = false) String scope,
                                                @RequestParam(value = "provider", required = false) String provider,
                                                @RequestParam(value = "apiKey", required = false) String apiKey,
                                                @RequestParam(value = "baseUrl", required = false) String baseUrl,
                                                @RequestParam(value = "model", required = false) String model,
                                                @RequestParam(value = "proxy", required = false) String proxy,
                                                @RequestParam(value = "clear", required = false) String clear) {
        Viewer viewer = currentUser.viewer();
        if (viewer == null || !viewer.loggedIn()) {
            return AjaxResult.error(AjaxCode.UNAUTHORIZED, message("permissions.loginRequired"));
        }
        boolean siteScope = "site".equalsIgnoreCase(Strings.trimToEmpty(scope));
        if (siteScope && !AiManagementSupport.isManager(viewer)) {
            return AjaxResult.error(AjaxCode.FORBIDDEN, message("aiAgent.keys.siteForbidden"));
        }
        String vendorId = Strings.trimToEmpty(provider);
        Optional<AiVendorCatalog.Vendor> vendor = registry.vendors().stream().filter(v -> v.id().equals(vendorId)).findFirst();
        if (vendor.isEmpty()) {
            return AjaxResult.error(AjaxCode.BAD_REQUEST, message("aiAgent.keys.unknownVendor", vendorId));
        }
        boolean clearKey = "1".equals(Strings.trimToEmpty(clear)) || "true".equalsIgnoreCase(Strings.trimToEmpty(clear));
        String key = apiKey == null ? null : apiKey.trim();
        if (key != null && key.isEmpty() && !clearKey) {
            key = null; // 留空 = 不修改（要清空请点「清除」）
        }
        String baseValue = baseUrl == null ? null : baseUrl.trim();
        String modelValue = model == null ? null : model.trim();
        String proxyValue = proxy == null ? null : proxy.trim();
        if (!siteScope && proxyValue != null && !proxyValue.isBlank()) {
            return AjaxResult.error(AjaxCode.FORBIDDEN, message("aiAgent.keys.siteForbidden"));
        }
        if (!siteScope) proxyValue = "";
        if (!siteScope && baseValue != null && !baseValue.isBlank()
                && !AiEndpointPolicy.isPublicHttpUrl(baseValue)) {
            return AjaxResult.error(AjaxCode.BAD_REQUEST, message("aiAgent.keys.baseUrlPrivate"));
        }

        if (siteScope) {
            aiConfig.saveSite(vendorId, key, baseValue, modelValue, proxyValue, clearKey);
        } else {
            aiConfig.saveUser(viewer.id(), vendorId, key, baseValue, modelValue, proxyValue, clearKey);
        }

        AiConfig.Entry entry = siteScope ? aiConfig.site(vendorId) : aiConfig.user(viewer.id(), vendorId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("scope", siteScope ? "site" : "user");
        data.put("provider", vendorId);
        data.put("configured", entry.configured());
        data.put("mask", AiConfig.mask(entry.apiKey()));
        data.put("baseUrl", entry.baseUrl());
        data.put("model", entry.model());
        data.put("proxy", entry.proxy());
        data.put("source", aiConfig.sourceOf(viewer.id(), vendorId));
        // 提示语里的厂商名走插件 i18n（缺键回退成厂商 id），不要用目录里的消息键
        String label = registry.vendorLabel(vendorId);
        String text = clearKey ? message("aiAgent.keys.cleared", label)
                : message("aiAgent.keys.saved", label);
        return AjaxResult.success(text, data);
    }

    /**
     * 站点是否放开普通用户（管理员 / 行政员）：写站点设置，与迁移前站点设置里的「允许普通用户使用」
     * 复选框、{@code /init} 的同一项是同一个键，保存即生效。
     */
    @PostMapping("/allow-normal")
    public AjaxResult<Map<String, Object>> allowNormal(@RequestParam(value = "allow", required = false) String allow) {
        Viewer viewer = currentUser.viewer();
        if (viewer == null || !viewer.loggedIn()) {
            return AjaxResult.error(AjaxCode.UNAUTHORIZED, message("permissions.loginRequired"));
        }
        if (!AiManagementSupport.isManager(viewer)) {
            return AjaxResult.error(AjaxCode.FORBIDDEN, message("aiAgent.keys.siteForbidden"));
        }
        boolean value = "1".equals(Strings.trimToEmpty(allow)) || "true".equalsIgnoreCase(Strings.trimToEmpty(allow));
        aiConfig.saveAllowNormalUsers(value);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("allowNormalUsers", value);
        return AjaxResult.success(message(value ? "aiAgent.keys.allowNormalOn" : "aiAgent.keys.allowNormalOff"), data);
    }

    private String message(String key, Object... args) {
        return support.message(key, key, args);
    }
}
