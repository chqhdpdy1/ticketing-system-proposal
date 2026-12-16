package com.ticketing.bootstrap;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public final class InstalledSite {
    private final String slug;

    public InstalledSite(@Value("${site.slug:}") String slug,
            @Value("${ticketing.allow-legacy-fixtures:false}") boolean legacyFixtures) {
        if (slug.isEmpty() && !legacyFixtures)
            throw new IllegalArgumentException("Set SITE_SLUG and the installation settings before starting the site.");
        this.slug = slug;
    }

    public String slug() { return slug; }
    public boolean active() { return !slug.isEmpty(); }
}
