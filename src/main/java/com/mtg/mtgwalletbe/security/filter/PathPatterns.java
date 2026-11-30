package com.mtg.mtgwalletbe.security.filter;

import org.springframework.http.server.PathContainer;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.util.Arrays;
import java.util.List;

/** SecurityParams path entries, parsed once and matched with the pattern semantics of Spring Security's matchers. */
record PathPatterns(List<PathPattern> patterns) {
    static PathPatterns of(String... paths) {
        return new PathPatterns(Arrays.stream(paths).map(PathPatternParser.defaultInstance::parse).toList());
    }

    boolean matches(String path) {
        PathContainer container = PathContainer.parsePath(path);
        return patterns.stream().anyMatch(pattern -> pattern.matches(container));
    }
}
