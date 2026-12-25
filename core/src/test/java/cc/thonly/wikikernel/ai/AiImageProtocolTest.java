package cc.thonly.wikikernel.ai;

import cc.thonly.wikikernel.common.ai.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class AiImageProtocolTest {
    static final String PNG = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a9i8AAAAASUVORK5CYII=";
    @Test void openAiStreamsDeltasAndRejectsTruncation() throws Exception {
        var http = new AiHttp(new ObjectMapper(), 5);
        var data = "data: {\"choices\":[{\"delta\":{\"content\":\"词条\"}}]}\n\n";
        var bytes = (data + "data: [DONE]\n\n").getBytes(StandardCharsets.UTF_8);
        var out = new StringBuilder();
        assertEquals("词条", http.readCompletion(new java.io.ByteArrayInputStream(bytes), true, out::append));
        assertEquals("词条", out.toString());
        assertThrows(java.io.IOException.class, () -> http.readCompletion(
                new java.io.ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8)), true, out::append));
    }

    @Test void sendsInlineImagesUsingEachConfiguredProtocol() throws Exception {
        var mapper = new ObjectMapper(); var body = new AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String path = exchange.getRequestURI().getPath();
            String reply = path.endsWith("messages") ? "{\"content\":[{\"type\":\"text\",\"text\":\"OK\"}]}"
                    : path.contains("generateContent") ? "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"OK\"}]}}]}"
                    : "{\"choices\":[{\"message\":{\"content\":\"OK\"}}]}";
            byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length); exchange.getResponseBody().write(bytes); exchange.close();
        });
        server.start();
        try {
            for (String type : List.of("openai", "anthropic", "gemini")) {
                var options = new AiProviderConfig(type, "http://127.0.0.1:" + server.getAddress().getPort(), "key", "model", "test", 0.2, 100, "");
                var http = new AiHttp(mapper, 10);
                AiProvider provider = switch (type) {
                    case "openai" -> new OpenAiProvider(type, options, http);
                    case "anthropic" -> new AnthropicProvider(type, options, http);
                    default -> new GeminiProvider(type, options, http);
                };
                var image = new AiImage("image/png", PNG);
                assertEquals("OK", provider.complete(List.of(AiMessage.system("rules"), new AiMessage("user", "poster", List.of(image)))));
                var json = mapper.readTree(body.get());
                switch (type) {
                    case "openai" -> assertEquals(image.dataUrl(), json.at("/messages/1/content/1/image_url/url").asText());
                    case "anthropic" -> {
                        assertEquals(PNG, json.at("/messages/0/content/1/source/data").asText());
                        assertEquals("image/png", json.at("/messages/0/content/1/source/media_type").asText());
                    }
                    default -> assertEquals(PNG, json.at("/contents/0/parts/1/inlineData/data").asText());
                }
            }
        } finally { server.stop(0); }
    }
    @Test void rejectsMislabeledMalformedAndOversizedImages() {
        assertThrows(IllegalArgumentException.class, () -> new AiImage("image/jpeg", PNG));
        assertThrows(IllegalArgumentException.class, () -> new AiImage("image/svg+xml", PNG));
        assertThrows(IllegalArgumentException.class, () -> new AiImage("image/png", "not-base64"));
        assertThrows(IllegalArgumentException.class, () -> new AiImage("image/png", "A".repeat(3_000_000)));
        assertThrows(IllegalArgumentException.class, () -> new AiMessage("assistant", "", List.of(new AiImage("image/png", PNG))));
    }
}
