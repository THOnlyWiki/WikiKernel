package cc.thonly.wikikernel.plugin.aiagent.service;

import cc.thonly.wikikernel.plugin.aiagent.model.AiAgentException;
import org.jsoup.Jsoup;
import org.jsoup.parser.Parser;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** One explicit user-specified lookup. Never accept a destination or query from model output. */
final class WebTools {
    static final String SEARCH = "@websearch";
    static final String READ = "@webread";
    private static final int LIMIT = 1024 * 1024;
    private static final Semaphore SLOTS = new Semaphore(4);
    private final boolean enabled;
    private final Transport transport;

    record Source(String title, String url, String text) {}
    record Response(String type, byte[] body, String location) {
        Response(String type, byte[] body) { this(type, body, null); }
    }
    interface Transport { Response get(URI url) throws IOException; }

    WebTools() {
        this(!"false".equalsIgnoreCase(System.getenv("WIKIKERNEL_AGENT_WEB")), WebTools::get);
    }

    WebTools(boolean enabled, Transport transport) {
        this.enabled = enabled;
        this.transport = transport;
    }

    boolean enabled() { return enabled; }
    static boolean accepts(String tool) { return SEARCH.equals(tool) || READ.equals(tool); }

    List<Source> lookup(String tool, String term) {
        if (!enabled || !accepts(tool) || term == null || term.isBlank() || term.codePoints().anyMatch(Character::isISOControl)
                || term.length() > (SEARCH.equals(tool) ? 240 : 2048)) throw new AiAgentException("aiAgent.webInvalid");
        URI url;
        try {
            url = SEARCH.equals(tool) ? URI.create("https://www.bing.com/search?format=rss&q="
                    + URLEncoder.encode(term, StandardCharsets.UTF_8)) : checked(term);
        } catch (IllegalArgumentException invalid) {
            throw new AiAgentException("aiAgent.webInvalid");
        }
        var task = new FutureTask<>(() -> {
            if (!SLOTS.tryAcquire()) throw new IOException();
            try {
                URI target = url;
                Response response = transport.get(target);
                for (int hop = 0; response.location != null && hop < 3; hop++) {
                    URI next = checked(target.resolve(response.location).toString());
                    boolean regional = SEARCH.equals(tool) && "www.bing.com".equals(target.getHost())
                            && "cn.bing.com".equals(next.getHost());
                    if (!regional && !target.getHost().equalsIgnoreCase(next.getHost())) throw new IOException();
                    target = next;
                    response = transport.get(target);
                }
                if (response.location != null) throw new IOException();
                if (response.body.length > LIMIT) throw new IOException();
                return SEARCH.equals(tool) ? results(response) : page(target, response);
            } finally {
                SLOTS.release();
            }
        });
        Thread.startVirtualThread(task);
        try {
            List<Source> sources = task.get(12, TimeUnit.SECONDS);
            if (sources.isEmpty()) throw new AiAgentException("aiAgent.webEmpty");
            return sources;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AiAgentException("aiAgent.stopped");
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException failure) {
            throw new AiAgentException("aiAgent.webFailed");
        } finally {
            task.cancel(true);
        }
    }

    private static URI checked(String value) {
        URI uri = URI.create(value);
        String host = uri.getHost();
        if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || uri.getRawUserInfo() != null
                || (uri.getPort() != -1 && uri.getPort() != 443) || uri.getRawFragment() != null
                || !host.matches("(?i)[a-z0-9.-]+\\.[a-z]{2,63}") || host.endsWith(".local")
                || host.endsWith(".localhost") || value.length() > 2048) throw new IllegalArgumentException();
        return uri;
    }

    static boolean publicAddress(InetAddress address) {
        if (!AiUrlPolicy.isPublic(address)) return false;
        byte[] ip = address.getAddress();
        if (ip.length == 4) return !((ip[0] & 255) == 192 && (ip[1] & 255) == 88 && (ip[2] & 255) == 99);
        // Global unicast only. Exclude transition, protocol assignment and documentation ranges.
        return (ip[0] & 0xe0) == 0x20 && !(ip[0] == 0x20 && (ip[1] == 2 || (ip[1] == 1 && (ip[2] & 255) < 2)))
                && !(ip[0] == 0x3f && (ip[1] & 0xf0) == 0xf0);
    }

    // Connect to the exact checked address. No ambient proxies, cookie store, redirects or subresource requests.
    static Response get(URI url) throws IOException {
        String host = url.getHost();
        InetAddress[] addresses = InetAddress.getAllByName(host);
        InetAddress selected = addresses[0];
        for (InetAddress address : addresses) {
            if (!publicAddress(address)) throw new IOException();
            if (address.getAddress().length == 4) selected = address;
        }
        try (var socket = new Socket(Proxy.NO_PROXY)) {
            socket.connect(new InetSocketAddress(selected, 443), 4000);
            socket.setSoTimeout(6000);
            var factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            try (var tls = (SSLSocket) factory.createSocket(socket, host, 443, true)) {
                var params = tls.getSSLParameters();
                params.setEndpointIdentificationAlgorithm("HTTPS");
                tls.setSSLParameters(params);
                tls.startHandshake();
                URI ascii = URI.create(url.toASCIIString());
                String path = ascii.getRawPath().isEmpty() ? "/" : ascii.getRawPath();
                if (ascii.getRawQuery() != null) path += "?" + ascii.getRawQuery();
                // HTTP/1.0 close-delimited, identity encoding only.
                String request = "GET " + path + " HTTP/1.0\r\nHost: " + host
                        + "\r\nUser-Agent: WikiKernel/1.0\r\nAccept-Encoding: identity\r\nConnection: close\r\n\r\n";
                tls.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
                return decode(tls.getInputStream().readNBytes(LIMIT + 16385));
            }
        }
    }

    static Response decode(byte[] bytes) throws IOException {
        String prefix = new String(bytes, 0, Math.min(16384, bytes.length), StandardCharsets.ISO_8859_1);
        int end = prefix.indexOf("\r\n\r\n");
        if (end < 0 || bytes.length - end - 4 > LIMIT) throw new IOException();
        String[] lines = prefix.substring(0, end).split("\r\n");
        if (lines[0].matches("HTTP/1\\.[01] 30[12378]( .*)?")) {
            for (String line : lines) {
                if (line.regionMatches(true, 0, "Location:", 0, 9)) return new Response("", new byte[0], line.substring(9).strip());
            }
        }
        if (!lines[0].matches("HTTP/1\\.[01] 200( .*)?")) throw new IOException();
        String type = "";
        for (String line : lines) {
            int split = line.indexOf(':');
            if (split < 0) continue;
            String value = line.substring(split + 1).strip().toLowerCase(Locale.ROOT);
            switch (line.substring(0, split).strip().toLowerCase(Locale.ROOT)) {
                case "content-type" -> type = value.split(";", 2)[0].strip();
                case "transfer-encoding", "content-encoding" -> { if (!value.equals("identity")) throw new IOException(); }
                case "content-length" -> { if (!value.equals(String.valueOf(bytes.length - end - 4))) throw new IOException(); }
            }
        }
        return new Response(type, java.util.Arrays.copyOfRange(bytes, end + 4, bytes.length));
    }

    private static List<Source> results(Response response) throws IOException {
        if (!List.of("text/xml", "application/xml", "application/rss+xml").contains(response.type)) throw new IOException();
        var rss = Jsoup.parse(new String(response.body, StandardCharsets.UTF_8), "", Parser.xmlParser());
        var unique = new LinkedHashMap<String, Source>();
        for (var item : rss.select("rss > channel > item")) {
            try {
                String link = checked(item.select("link").text()).toASCIIString();
                String title = item.select("title").text();
                if (title.isBlank()) continue;
                String summary = Jsoup.parse(item.select("description").text()).text();
                unique.putIfAbsent(link, new Source(clip(title, 160), link, clip(summary, 500)));
                if (unique.size() == 5) break;
            } catch (IllegalArgumentException ignored) { /* Ignore unsafe or malformed links. */ }
        }
        return List.copyOf(unique.values());
    }

    private static List<Source> page(URI url, Response response) throws IOException {
        if (!List.of("text/html", "text/plain", "application/xhtml+xml").contains(response.type)) throw new IOException();
        var doc = Jsoup.parse(new ByteArrayInputStream(response.body), null, url.toString());
        doc.select("script,style,noscript,iframe,form,nav,footer,svg,template,[hidden]").remove();
        var main = doc.selectFirst("main,article");
        String text = main == null || main.text().length() < 250 ? doc.body().text() : main.text();
        if (text.isBlank()) return List.of();
        return List.of(new Source(clip(doc.title(), 160), url.toASCIIString(), clip(text, 12000)));
    }

    private static String clip(String text, int size) {
        return text.length() <= size ? text : text.substring(0, size) + "…";
    }
}
