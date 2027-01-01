package com.svenruppert.urlshortener.api.handler;

import com.svenruppert.dependencies.core.logger.HasLogger;

import java.net.URI;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Operator details shown on the public pages of the redirect origin (landing
 * page and "short link not found"). Every value is optional: what is not
 * configured is left off the page, so a self-hosted instance never points its
 * visitors to somebody else's contact or legal notice.
 *
 * @param projectUrl website describing the software
 * @param operator   name of whoever runs this instance
 * @param contact    mail address for reports about broken or suspicious links
 * @param legalUrl   legal notice of the operator
 * @param privacyUrl privacy notice of the operator
 */
public record RedirectPagesConfig(
    String projectUrl,
    Optional<String> operator,
    Optional<String> contact,
    Optional<String> legalUrl,
    Optional<String> privacyUrl) {

  public static final String PROPERTY_PROJECT_URL = "app.landing.project-url";
  public static final String PROPERTY_OPERATOR = "app.landing.operator";
  public static final String PROPERTY_CONTACT = "app.landing.contact";
  public static final String PROPERTY_LEGAL_URL = "app.landing.legal-url";
  public static final String PROPERTY_PRIVACY_URL = "app.landing.privacy-url";

  public static final String DEFAULT_PROJECT_URL = "https://jsentinel.eu/url-shortener/";

  private static final Pattern MAIL_ADDRESS =
      Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+");

  public static RedirectPagesConfig fromSystemProperties() {
    return new RedirectPagesConfig(
        property(PROPERTY_PROJECT_URL, RedirectPagesConfig::isWebUrl).orElse(DEFAULT_PROJECT_URL),
        property(PROPERTY_OPERATOR, _ -> true),
        property(PROPERTY_CONTACT, value -> MAIL_ADDRESS.matcher(value).matches()),
        property(PROPERTY_LEGAL_URL, RedirectPagesConfig::isWebUrl),
        property(PROPERTY_PRIVACY_URL, RedirectPagesConfig::isWebUrl));
  }

  private static Optional<String> property(String name, Predicate<String> valid) {
    final String raw = System.getProperty(name);
    if (raw == null || raw.isBlank()) {
      return Optional.empty();
    }
    final String value = raw.trim();
    if (!valid.test(value)) {
      HasLogger.staticLogger().warn("Ignoring invalid value of system property {}", name);
      return Optional.empty();
    }
    return Optional.of(value);
  }

  /** Only absolute http(s) addresses may become a link on a public page. */
  private static boolean isWebUrl(String value) {
    try {
      final URI uri = URI.create(value);
      final String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
      return uri.getHost() != null && ("https".equals(scheme) || "http".equals(scheme));
    } catch (IllegalArgumentException malformed) {
      return false;
    }
  }
}
