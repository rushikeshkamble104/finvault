package com.finvault.analytics;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api")
public class AnalyticsController {

    private final AnalyticsService analyticsService;

    public AnalyticsController(AnalyticsService analyticsService) {
        this.analyticsService = analyticsService;
    }

    @GetMapping("/portfolio/summary")
    public Map<String, Object> portfolioSummary() {
        return analyticsService.getPortfolioSummary();
    }

    @GetMapping("/trends/overview")
    public Map<String, Object> trendsOverview() {
        return analyticsService.getTrendsOverview();
    }
}
