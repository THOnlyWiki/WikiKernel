package cc.thonly.wikikernel.plugin.aiagent.service;

import cc.thonly.wikikernel.plugin.aiagent.model.AiAgentException;
import tools.jackson.databind.JsonNode;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Pattern;

/** Text evidence for a conversation. Names are labels only, never filesystem paths. */
record AgentFiles(List<Document> documents) {
    record Document(String name, String text) {}
    private static final Pattern NAME = Pattern.compile(
            "(?iu)[^/\\\\:\\p{Cc}\\p{Cf}]{1,140}\\.(txt|md|markdown|wiki|wikitext|csv|tsv|json|yaml|yml|log|xml|html|css|js|ts|java|py|lua)");
    private static final int MAX_BYTES = 64 * 1024;

    static AgentFiles parse(JsonNode files, int imageCount) {
        if (files == null || files.isMissingNode()) return new AgentFiles(List.of());
        if (!files.isArray() || files.size() + imageCount > 8) throw invalid();
        List<Document> result = new ArrayList<>();
        int remaining = MAX_BYTES;
        for (JsonNode file : files) {
            String name = file.path("name").asText("");
            String data = file.path("data").asText("");
            if (!NAME.matcher(name).matches() || data.length() > (remaining + 2) / 3 * 4) throw invalid();
            try {
                byte[] bytes = Base64.getDecoder().decode(data);
                remaining -= bytes.length;
                if (remaining < 0) throw invalid();
                String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                if (text.startsWith("\uFEFF")) text = text.substring(1);
                if (text.isBlank() || text.chars().anyMatch(c -> Character.isISOControl(c)
                        && c != '\n' && c != '\r' && c != '\t')) throw invalid();
                result.add(new Document(name, text));
            } catch (IllegalArgumentException | CharacterCodingException malformed) {
                throw invalid();
            }
        }
        return new AgentFiles(List.copyOf(result));
    }

    private static AiAgentException invalid() {
        return new AiAgentException("aiAgent.invalidFiles");
    }
}
