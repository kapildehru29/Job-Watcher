package com.example.jobwatch.config;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "jobwatch")
public record JobWatchProperties(
    Duration pollInterval,
    long requestDelayMs,
    int maxPagesPerPortal,
    Filter filter,
    List<Portal> portals) {

        public record Filter(
            List<String> locationKeywords,
            List<String> titleExcludeKeywords){
        }

        public record Portal(
            String name,
            String host,
            String tenant,
            String site,
            List<String> searchTexts) {

            // No search-texts configured means one empty search: all jobs.
            public Portal {
                if (searchTexts == null || searchTexts.isEmpty()) {
                    searchTexts = List.of("");
                }
            }

            public String apiUrl() {
                return host + "/wday/cxs/" + tenant + "/" + site + "/jobs";
            }

            public String publicJobUrl(String externalPath) {
                return host + "/en-US/" + site + externalPath;
            }
        }
    }