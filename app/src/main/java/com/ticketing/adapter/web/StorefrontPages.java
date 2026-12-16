package com.ticketing.adapter.web;

import jakarta.servlet.http.HttpServletResponse;
import com.ticketing.bootstrap.InstalledSite;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@Controller
public class StorefrontPages {
    private final InstalledSite installed;

    public StorefrontPages(InstalledSite installed) { this.installed = installed; }

    @GetMapping("/")
    String home() { return installed.active() ? "redirect:/s/" + installed.slug() : "redirect:/cinema"; }

    @GetMapping("/s/cinema")
    String defaultSite() { return installed.active() ? site("cinema") : "redirect:/cinema"; }

    @GetMapping("/s/cinema/{movieSlug}")
    String defaultMovie() {
        return installed.active() ? site("cinema") : "redirect:/cinema/{movieSlug}";
    }

    @GetMapping("/admin/preview/{siteId}")
    String preview(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        return "forward:/index.html";
    }

    @GetMapping({"/s/{siteSlug}", "/s/{siteSlug}/{movieSlug}"})
    String site(@PathVariable String siteSlug) {
        if (installed.active() && !installed.slug().equals(siteSlug)) throw SiteAccess.missing();
        return storefront();
    }

    @GetMapping({"/cinema", "/cinema/{movieSlug}"})
    String cinema(@PathVariable(required = false) String movieSlug) {
        if (!installed.active()) return storefront();
        if (!"cinema".equals(installed.slug())) throw SiteAccess.missing();
        return movieSlug == null ? "redirect:/s/cinema" : "redirect:/s/cinema/{movieSlug}";
    }

    @GetMapping("/platform")
    String platform() {
        if (installed.active()) throw SiteAccess.missing();
        return storefront();
    }

    @GetMapping("/admin")
    String storefront() { return "forward:/index.html"; }
}
