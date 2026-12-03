package cc.thonly.wikikernel.config;

import cc.thonly.wikikernel.controller.WikiPageController;
import cc.thonly.wikikernel.service.MediaWikiEditMappings;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.servlet.HandlerMapping;

import java.util.Map;

@ControllerAdvice(assignableTypes = WikiPageController.class)
public class NamespaceEditAdvice {
    private final MediaWikiEditMappings mappings;

    public NamespaceEditAdvice(MediaWikiEditMappings mappings) {
        this.mappings = mappings;
    }

    @ModelAttribute("namespaceEditTarget")
    public MediaWikiEditMappings.Target destination(HttpServletRequest request) {
        if (!"edit".equals(request.getParameter("action")) && !"edit".equals(request.getParameter("veaction"))
                && !"POST".equals(request.getMethod())) return null;
        Object attribute = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        if (!(attribute instanceof Map<?, ?> variables) || variables.get("title") == null) return null;
        Object rest = variables.get("rest");
        return mappings.find(variables.get("title") + (rest == null ? "" : rest.toString())).orElse(null);
    }
}
