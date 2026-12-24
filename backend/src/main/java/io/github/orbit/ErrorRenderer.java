package io.github.orbit;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Locale;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class ErrorRenderer {
  private static final String LANGUAGE_ATTRIBUTE = ErrorRenderer.class.getName() + ".language";
  private final ResourceBundleMessageSource messages;

  public ErrorRenderer() {
    messages = new ResourceBundleMessageSource();
    messages.setBasename("messages");
    messages.setDefaultEncoding("UTF-8");
    messages.setFallbackToSystemLocale(false);
  }

  public String safeDetail(int status, HttpServletRequest request, HttpServletResponse response) {
    String language = language(request);
    response.setHeader(HttpHeaders.CONTENT_LANGUAGE, language);
    if (!response.getHeaders(HttpHeaders.VARY).contains(HttpHeaders.ACCEPT_LANGUAGE)) {
      response.addHeader(HttpHeaders.VARY, HttpHeaders.ACCEPT_LANGUAGE);
    }
    String key = status == 422 ? "invalid_request" : "http_" + status;
    HttpStatus known = HttpStatus.resolve(status);
    String fallback = known == null ? "Request failed" : known.getReasonPhrase();
    return messages.getMessage(key, null, fallback, Locale.forLanguageTag(language));
  }

  private String language(HttpServletRequest request) {
    Object cached = request.getAttribute(LANGUAGE_ATTRIBUTE);
    if (cached instanceof String language) return language;
    String selected = "id";
    double weight = -1;
    String header = request.getHeader(HttpHeaders.ACCEPT_LANGUAGE);
    if (header != null) {
      for (String candidate : header.split(",")) {
        String[] parts = candidate.trim().split(";", -1);
        String tag = parts[0].trim().toLowerCase(Locale.ROOT);
        if (!tag.matches("[a-z]+(-[a-z0-9]+)*")) continue;
        String base = tag.split("-")[0];
        if (!List.of("zh", "id", "en").contains(base) || parts.length > 2) continue;
        double quality = 1;
        if (parts.length == 2) {
          String parameter = parts[1].trim();
          if (!parameter.matches("q=(0(\\.[0-9]{1,3})?|1(\\.0{1,3})?)")) continue;
          quality = Double.parseDouble(parameter.substring(2));
        }
        if (quality > 0 && quality > weight) {
          selected = base;
          weight = quality;
        }
      }
    }
    request.setAttribute(LANGUAGE_ATTRIBUTE, selected);
    return selected;
  }
}
