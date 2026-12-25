package cc.thonly.wikikernel.plugin.aiagent.service;

import cc.thonly.wikikernel.plugin.aiagent.model.AiAgentException;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Stream final prose only. Never emit partial tool calls. */
public final class TurnStream {
    private static final Pattern FINAL = Pattern.compile(
            "^\\s*(?:\\x60{3}(?:json)?\\s*)?\\{\\s*\"action\"\\s*:\\s*\"final\"\\s*,\\s*\"message\"\\s*:\\s*\"");
    private final BiConsumer<String, String> emit;
    private final Consumer<java.util.Map<String, Object>> activity;
    private final String id;
    private Thread owner = Thread.currentThread();
    private volatile boolean cancelled;

    public TurnStream(String id, BiConsumer<String, String> emit) {
        this(id, emit, ignored -> {});
    }

    public TurnStream(String id, BiConsumer<String, String> emit, Consumer<java.util.Map<String, Object>> activity) {
        this.activity = activity;
        this.id = id;
        this.emit = emit;
    }

    public synchronized boolean cancel(String requestId) {
        if (owner == null || !id.equals(requestId)) return false;
        cancelled = true;
        owner.interrupt();
        return true;
    }

    public synchronized boolean finish() {
        owner = null;
        if (cancelled) Thread.interrupted();
        return cancelled;
    }

    public void check() {
        if (cancelled) throw new AiAgentException("aiAgent.stopped");
    }

    void activity(java.util.Map<String, Object> row) {
        check();
        activity.accept(row);
    }

    public void progress(String type) {
        check();
        emit.accept("step", type);
    }

    public Consumer<String> newReply() {
        return new Consumer<>() {
            final StringBuilder buffer = new StringBuilder();
            int offset = -1;
            boolean done;

            public void accept(String chunk) {
                check();
                if (done) return;
                buffer.append(chunk);
                if (offset < 0) {
                    var match = FINAL.matcher(buffer);
                    if (!match.find()) {
                        done = buffer.length() > 256;
                        return;
                    }
                    offset = match.end();
                }
                var text = new StringBuilder();
                while (offset < buffer.length()) {
                    char ch = buffer.charAt(offset++);
                    if (ch == '"') { done = true; break; }
                    if (ch == '\\') {
                        if (offset == buffer.length()) { offset--; break; }
                        ch = buffer.charAt(offset++);
                        if (ch == 'u') {
                            if (offset + 4 > buffer.length()) { offset -= 2; break; }
                            ch = (char) Integer.parseInt(buffer.substring(offset, offset + 4), 16);
                            offset += 4;
                        } else {
                            ch = switch (ch) {
                                case 'n' -> '\n';
                                case 'r' -> '\r';
                                case 't' -> '\t';
                                default -> ch;
                            };
                        }
                    }
                    text.append(ch);
                }
                if (!text.isEmpty()) emit.accept("delta", text.toString());
            }
        };
    }
}
