package cc.thonly.wikikernel.config;

import io.lettuce.core.RedisURI;
import org.springframework.core.env.Environment;

/** Resolves standalone Redis settings using the same URL precedence as Spring Boot. */
public final class RedisConnectionSettings {
    private RedisConnectionSettings() { }

    public static io.lettuce.core.RedisCredentials credentials(RedisURI uri) {
        var provider = uri.getCredentialsProvider();
        if (provider == null) return io.lettuce.core.RedisCredentials.just("", "");
        return provider.resolveCredentials().block(java.time.Duration.ofSeconds(1));
    }

    public static RedisURI read(Environment environment) {
        String url = environment.getProperty("spring.data.redis.url", "");
        if (!url.isBlank()) return RedisURI.create(url);
        var builder = RedisURI.builder()
                .withHost(environment.getProperty("spring.data.redis.host", "localhost"))
                .withPort(environment.getProperty("spring.data.redis.port", Integer.class, 6379))
                .withDatabase(environment.getProperty("spring.data.redis.database", Integer.class, 0))
                .withSsl(environment.getProperty("spring.data.redis.ssl.enabled", Boolean.class, false));
        String username = environment.getProperty("spring.data.redis.username", "");
        String password = environment.getProperty("spring.data.redis.password", "");
        if (!username.isBlank()) builder.withAuthentication(username, password);
        else if (!password.isEmpty()) builder.withPassword(password.toCharArray());
        return builder.build();
    }
}
