package com.afs.config;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Counts the HTTP operations this application actually exposes.
 *
 * <p>Everything is derived from {@link RequestMappingHandlerMapping}, so the numbers always match
 * what the dispatcher serves (no hand-maintained list). One operation = one (HTTP method, path
 * pattern) pair; a handler mapped to several methods or paths counts once per combination.
 * Springdoc's own endpoints and Spring's error handler are excluded so the total describes the
 * business surface, not the documentation plumbing.</p>
 */
@Component
public class ApiStatistics {
    private static final List<String> IGNORED_PREFIXES = List.of("/v3/", "/swagger-ui", "/webjars/", "/error");

    private final ObjectProvider<RequestMappingHandlerMapping> mappings;

    ApiStatistics(ObjectProvider<RequestMappingHandlerMapping> mappings) {
        this.mappings = mappings;
    }

    public Snapshot compute() {
        RequestMappingHandlerMapping mapping = mappings.getIfAvailable();
        if (mapping == null) {
            return new Snapshot(0, 0, Map.of(), Map.of(), Map.of(), List.of());
        }
        int operations = 0;
        Set<String> distinctPaths = new TreeSet<>();
        Map<String, Integer> byMethod = new TreeMap<>();
        Map<String, Integer> byGroup = new TreeMap<>();
        Map<String, Integer> byController = new TreeMap<>();
        List<Endpoint> endpoints = new ArrayList<>();

        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry : mapping.getHandlerMethods().entrySet()) {
            RequestMappingInfo info = entry.getKey();
            Set<String> patterns = patternsOf(info);
            Set<String> methods = new TreeSet<>();
            if (info.getMethodsCondition() != null && !info.getMethodsCondition().getMethods().isEmpty()) {
                info.getMethodsCondition().getMethods().forEach(method -> methods.add(method.name()));
            } else {
                methods.add("ANY");
            }
            String controller = entry.getValue().getBeanType().getSimpleName();
            for (String pattern : patterns) {
                if (ignored(pattern)) continue;
                distinctPaths.add(pattern);
                for (String method : methods) {
                    operations++;
                    byMethod.merge(method, 1, Integer::sum);
                    byGroup.merge(group(pattern), 1, Integer::sum);
                    byController.merge(controller, 1, Integer::sum);
                    endpoints.add(new Endpoint(method, pattern, controller));
                }
            }
        }
        endpoints.sort(Comparator.comparing(Endpoint::path).thenComparing(Endpoint::method));
        return new Snapshot(operations, distinctPaths.size(), byMethod, byGroup, byController, endpoints);
    }

    /**
     * Path patterns of a mapping. Boot 2.6+ defaults to the {@code PathPatternParser} strategy,
     * where {@code getPatternsCondition()} is null and the patterns live in
     * {@code getPathPatternsCondition()}; both strategies are handled here.
     */
    private Set<String> patternsOf(RequestMappingInfo info) {
        if (info.getPatternsCondition() != null && !info.getPatternsCondition().getPatterns().isEmpty()) {
            return info.getPatternsCondition().getPatterns();
        }
        if (info.getPathPatternsCondition() != null) {
            Set<String> strings = info.getPathPatternsCondition().getPatterns().stream()
                    .map(org.springframework.web.util.pattern.PathPattern::getPatternString)
                    .collect(java.util.stream.Collectors.toCollection(TreeSet::new));
            if (!strings.isEmpty()) return strings;
        }
        return Set.of();
    }

    private boolean ignored(String pattern) {
        return IGNORED_PREFIXES.stream().anyMatch(pattern::startsWith);
    }

    /** Groups a path by its first two segments, which is how this project separates its modules. */
    private String group(String pattern) {
        String path = pattern.startsWith("/") ? pattern.substring(1) : pattern;
        String[] parts = path.split("/");
        if (parts.length == 0 || parts[0].isEmpty()) return "/";
        if (parts.length == 1) return "/" + parts[0];
        return "/" + parts[0] + "/" + parts[1];
    }

    public record Endpoint(String method, String path, String controller) {}

    public record Snapshot(int totalOperations, int distinctPaths, Map<String, Integer> byMethod,
                           Map<String, Integer> byGroup, Map<String, Integer> byController,
                           List<Endpoint> endpoints) {
        /** Human-readable one-liner used in the OpenAPI description. */
        public String summary() {
            StringBuilder text = new StringBuilder("接口总数 ").append(totalOperations)
                    .append(" 个，覆盖 ").append(distinctPaths).append(" 个路径");
            if (!byMethod.isEmpty()) {
                text.append("（");
                text.append(String.join(" / ", byMethod.entrySet().stream()
                        .map(entry -> entry.getKey() + " " + entry.getValue()).toList()));
                text.append("）");
            }
            return text.toString();
        }

        public Map<String, Object> toMap() {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("totalOperations", totalOperations);
            payload.put("distinctPaths", distinctPaths);
            payload.put("byMethod", byMethod);
            payload.put("byGroup", byGroup);
            payload.put("byController", byController);
            payload.put("endpoints", endpoints);
            payload.put("summary", summary());
            return payload;
        }
    }
}
