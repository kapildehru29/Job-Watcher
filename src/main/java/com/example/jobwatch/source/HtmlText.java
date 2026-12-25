package com.example.jobwatch.source;

import org.springframework.web.util.HtmlUtils;

// Turns the HTML in a job description into plain text for the LLM.
public final class HtmlText {

    public static final int MAX_CHARS = 5000;

    private HtmlText() {
    }

    // null if nothing is left.
    public static String toText(String html) {
        String text = html
                .replaceAll("(?i)<\\s*(br|/p|/li|/h[1-6]|/div)\\s*/?>", "\n")
                .replaceAll("(?i)<\\s*li[^>]*>", "- ")
                .replaceAll("<[^>]+>", " ");
        return clean(HtmlUtils.htmlUnescape(text));
    }

    // Tidies whitespace and cuts the text to MAX_CHARS. null if nothing is left.
    public static String clean(String text) {
        text = text
                .replace('\u00a0', ' ')
                .replaceAll("[ \\t]+", " ")
                .replaceAll("\\s*\\n\\s*", "\n")
                .strip();
        if (text.isEmpty()) {
            return null;
        }
        return text.length() > MAX_CHARS ? text.substring(0, MAX_CHARS) : text;
    }
}
