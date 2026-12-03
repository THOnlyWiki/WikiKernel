package cc.thonly.wikikernel.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.*;

class RedisConnectionSettingsTest {
    @Test
    void standaloneSettingsAndUrlPrecedenceKeepCredentialsOutOfVisibleFields() {
        var environment = new MockEnvironment()
                .withProperty("spring.data.redis.host", "configured-host")
                .withProperty("spring.data.redis.port", "6380")
                .withProperty("spring.data.redis.username", "configured-user")
                .withProperty("spring.data.redis.password", "configured-password")
                .withProperty("spring.data.redis.database", "2");
        var configured = RedisConnectionSettings.read(environment);
        assertEquals("configured-host", configured.getHost());
        assertEquals(6380, configured.getPort());
        assertEquals(2, configured.getDatabase());
        assertEquals("configured-user", RedisConnectionSettings.credentials(configured).getUsername());
        assertArrayEquals("configured-password".toCharArray(), RedisConnectionSettings.credentials(configured).getPassword());
        environment.withProperty("spring.data.redis.url", "rediss://url-user:url%3Apassword@localhost:6381/3");
        var fromUrl = RedisConnectionSettings.read(environment);
        assertEquals("localhost", fromUrl.getHost());
        assertEquals(6381, fromUrl.getPort());
        assertEquals(3, fromUrl.getDatabase());
        assertTrue(fromUrl.isSsl());
        assertEquals("url-user", RedisConnectionSettings.credentials(fromUrl).getUsername());
        assertArrayEquals("url:password".toCharArray(), RedisConnectionSettings.credentials(fromUrl).getPassword());
        var defaults = RedisConnectionSettings.read(new MockEnvironment());
        assertEquals("localhost", defaults.getHost());
        assertFalse(RedisConnectionSettings.credentials(defaults).hasPassword());
    }
}
