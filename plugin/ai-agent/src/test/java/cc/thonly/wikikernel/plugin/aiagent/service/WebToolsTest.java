package cc.thonly.wikikernel.plugin.aiagent.service;

import cc.thonly.wikikernel.plugin.aiagent.AiAgentFakes;
import cc.thonly.wikikernel.plugin.aiagent.model.AiAgentException;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WebToolsTest {
    private static final String RSS = """
            <rss><channel>
            <item><title>Example</title><link>https://example.org/news</link><description>Details</description></item>
            <item><title>Repeat</title><link>https://example.org/news</link></item>
            <item><title>Unsafe</title><link>javascript:alert(1)</link></item>
            </channel></rss>
            """;

    @Test void restrictDestinationsAndRedirects() throws Exception {
        for (String ip : List.of("127.0.0.1", "10.0.0.2", "169.254.169.254", "100.64.0.1", "192.168.0.1",
                "::1", "::ffff:127.0.0.1", "fd00::1", "64:ff9b::7f00:1", "2002:7f00:1::")) {
            assertFalse(WebTools.publicAddress(InetAddress.getByName(ip)), ip);
        }
        assertTrue(WebTools.publicAddress(InetAddress.getByName("8.8.8.8")));
        var calls = new ArrayList<String>();
        var web = new WebTools(true, url -> {
            calls.add(url.toString());
            return new WebTools.Response("", new byte[0], "https://other.example.org/private");
        });
        for (var url : List.of("file:///etc", "http://example.com", "https://localhost", "https://127.0.0.1",
                "https://x@example.org", "https://example.org:1234", "https://[::1]")) {
            assertThrows(AiAgentException.class, () -> web.lookup(WebTools.READ, url));
        }
        assertThrows(AiAgentException.class, () -> web.lookup(WebTools.READ, "https://example.org"));
        assertEquals(List.of("https://example.org"), calls);
    }

    @Test void readsTextWithoutActiveElementsAndRejectsLargeOrBinaryBodies() {
        var web = new WebTools(true, url -> WebTools.decode(("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n\r\n"
                + "<nav>Menu</nav><main>Hello<script>bad()</script></main>").getBytes(StandardCharsets.UTF_8)));
        assertEquals("Hello", web.lookup(WebTools.READ, "https://example.org").getFirst().text());
        assertThrows(IOException.class, () -> WebTools.decode("HTTP/1.1 500 Error\r\n\r\n".getBytes()));
        for (var response : List.of(new WebTools.Response("text/html", new byte[1048577]),
                new WebTools.Response("image/png", new byte[]{1}))) {
            assertThrows(AiAgentException.class, () -> new WebTools(true, u -> response).lookup(WebTools.READ, "https://example.org"));
        }
    }

    @Test void searchIsExplicitScopedAndCited() {
        var f = new AiAgentFakes.Fixture();
        var viewer = f.agent("Alice");
        var calls = new ArrayList<String>();
        f.service.web = new WebTools(true, url -> {
            calls.add(url.toString());
            return new WebTools.Response("text/xml", RSS.getBytes(StandardCharsets.UTF_8));
        });
        assertThrows(AiAgentException.class, () -> f.service.chat(viewer, null, null, "demo", WebTools.SEARCH, "Wiki"));
        f.useScriptedProvider();
        var result = f.service.chat(viewer, null, null, "private instructions", WebTools.SEARCH, "Wiki & Java");
        assertTrue(result.get("messageHtml").toString().contains("href=\"https://example.org/news\""));
        assertFalse(result.get("messageHtml").toString().contains("javascript:"));
        assertTrue(result.get("steps").toString().contains("websearch"));
        f.service.chat(viewer, result.get("session").toString(), null, "next");
        assertEquals(List.of("https://www.bing.com/search?format=rss&q=Wiki+%26+Java"), calls);
        assertTrue(f.editSubmitter.requests.isEmpty());
        f.service.web = new WebTools(false, null);
        assertThrows(AiAgentException.class, () -> f.service.chat(viewer, null, null, "query", WebTools.SEARCH, "Wiki"));
    }

    @Test void calculatorIsBoundedAndDecimal() {
        assertEquals("0.3", Calculator.calculate("0.1 + 0.2"));
        assertEquals("-12", Calculator.calculate("-(2+4) × 6/3"));
        for (String input : List.of("1/0", "1e99", "2+(", "x", "1".repeat(201), "4 5"))
            assertThrows(RuntimeException.class, () -> Calculator.calculate(input));
    }
}
