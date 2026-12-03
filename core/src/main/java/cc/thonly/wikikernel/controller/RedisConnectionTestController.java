package cc.thonly.wikikernel.controller;

import cc.thonly.wikikernel.common.util.AjaxCode;
import cc.thonly.wikikernel.common.util.AjaxResult;
import cc.thonly.wikikernel.service.PermissionService;
import cc.thonly.wikikernel.user.UserSession;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.codec.StringCodec;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.core.env.Environment;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/** Tests a temporary standalone connection without changing the active cache. */
@RestController
public class RedisConnectionTestController {
    private final PermissionService permissions;
    private final Environment environment;
    private final MessageSource messages;

    public RedisConnectionTestController(PermissionService permissions, Environment environment, MessageSource messages) {
        this.permissions = permissions;
        this.environment = environment;
        this.messages = messages;
    }

    @PostMapping("/api/site-settings/redis/test")
    public AjaxResult<Void> test(@RequestParam String host,
                                @RequestParam(defaultValue = "6379") int port,
                                @RequestParam(defaultValue = "0") int database,
                                @RequestParam(defaultValue = "") String username,
                                @RequestParam(defaultValue = "") String password,
                                @RequestParam(defaultValue = "false") boolean useConfiguredPassword,
                                @RequestParam(defaultValue = "false") boolean ssl,
                                HttpServletRequest request) {
        var user = UserSession.current(request);
        if (user == null) return AjaxResult.error(AjaxCode.UNAUTHORIZED, message("permissions.loginRequired"));
        if (!permissions.has(user.getId(), PermissionService.GROUP_BUREAUCRAT)) {
            return AjaxResult.error(AjaxCode.FORBIDDEN, message("access.forbidden"));
        }
        if (host.isBlank() || host.chars().anyMatch(Character::isWhitespace) || host.length() > 253 || port < 1 || port > 65535 || database < 0) {
            return AjaxResult.error(AjaxCode.BAD_REQUEST, message("management.redisInvalid"));
        }
        String secret = password.isEmpty() && useConfiguredPassword
                ? configuredPassword() : password;
        var uri = RedisURI.builder().withHost(host.trim()).withPort(port).withDatabase(database)
                .withSsl(ssl).withTimeout(Duration.ofSeconds(3));
        if (!username.isBlank()) uri.withAuthentication(username, secret);
        else if (!secret.isEmpty()) uri.withPassword(secret.toCharArray());
        long started = System.nanoTime();
        RedisClient client = RedisClient.create();
        client.setOptions(ClientOptions.builder().autoReconnect(false)
                .socketOptions(SocketOptions.builder().connectTimeout(Duration.ofSeconds(3)).build()).build());
        try {
            var pending = client.connectAsync(StringCodec.UTF8, uri.build());
            try (var connection = pending.get(4, TimeUnit.SECONDS)) {
                // Lettuce completes AUTH and SELECT before returning the connection.
                if (!"PONG".equals(connection.async().ping().get(3, TimeUnit.SECONDS))) {
                    return AjaxResult.error(AjaxCode.BAD_REQUEST, message("management.redisFailed"));
                }
                return AjaxResult.success(message("management.redisSuccess", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)), null);
            } finally {
                if (!pending.isDone()) pending.cancel(true);
            }
        } catch (Exception exception) {
            if (exception instanceof InterruptedException) Thread.currentThread().interrupt();
            // Driver errors can include credentials or server text; return a stable message.
            return AjaxResult.error(AjaxCode.BAD_REQUEST, message("management.redisFailed"));
        } finally {
            client.shutdown(Duration.ZERO, Duration.ofMillis(100));
        }
    }

    private String configuredPassword() {
        char[] password = cc.thonly.wikikernel.config.RedisConnectionSettings.credentials(
                cc.thonly.wikikernel.config.RedisConnectionSettings.read(environment)).getPassword();
        return password == null ? "" : new String(password);
    }

    private String message(String key, Object... args) {
        return messages.getMessage(key, args, key, LocaleContextHolder.getLocale());
    }
}
