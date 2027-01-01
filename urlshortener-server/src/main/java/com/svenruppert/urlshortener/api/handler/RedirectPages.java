package com.svenruppert.urlshortener.api.handler;

import com.sun.net.httpserver.HttpExchange;
import com.svenruppert.dependencies.core.net.HttpStatus;
import com.svenruppert.dependencies.core.net.MediaType;
import com.svenruppert.urlshortener.core.AliasPolicy;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

import static com.svenruppert.urlshortener.core.DefaultValues.CONTENT_TYPE;
import static com.svenruppert.urlshortener.core.DefaultValues.SHORTCODE_BASE_URL;

/**
 * The public pages of the redirect origin (V00.24.00): the landing page for
 * people who enter only the domain, and the page for a short link that is
 * unknown, inactive or expired. English only, in line with the project website.
 *
 * <p>The pages are self-contained. The global policy {@code default-src 'none'}
 * would discard their inline style block, so they send their own policy, which
 * allows exactly this one block by its hash and nothing else.
 */
public final class RedirectPages {

  static final String SOURCE_URL = "https://github.com/svenruppert/url-shortener-community";

  private static final String STYLE = resource("redirect-pages.css");
  private static final String LANDING = resource("landing.html");
  private static final String NOT_FOUND = resource("not-found.html");

  private static final String CONTENT_SECURITY_POLICY =
      "default-src 'none'; style-src 'sha256-" + sha256(STYLE) + "'; img-src data:; "
          + "base-uri 'none'; form-action 'none'; frame-ancestors 'none'";

  /** Host name with an optional port. Anything else in the Host header is not echoed. */
  private static final Pattern HOST =
      Pattern.compile("[A-Za-z0-9](?:[A-Za-z0-9.-]{0,251}[A-Za-z0-9])?(?::[0-9]{1,5})?");
  private static final String FALLBACK_SITE = URI.create(SHORTCODE_BASE_URL).getHost();

  private static final Pattern SHORT_CODE = Pattern.compile(AliasPolicy.REGEX_ALLOWED);
  private static final String ELLIPSIS = "…";

  private final RedirectPagesConfig config;

  public RedirectPages(RedirectPagesConfig config) {
    this.config = Objects.requireNonNull(config, "config");
  }

  /** Answers the bare origin. HEAD gets the same status and headers without a body. */
  public void sendLanding(HttpExchange exchange)
      throws IOException {
    final String html = common(LANDING, exchange)
        .replace("{{SOURCE_URL}}", escape(SOURCE_URL))
        .replace("{{REPORT_QUESTION}}", config.contact().map(RedirectPages::reportQuestion).orElse(""));
    send(exchange, HttpStatus.OK, html);
  }

  /**
   * Answers a request that leads to no target. Browsers get a page; every other
   * client (link checkers, scripts, asset requests) keeps the empty answer.
   */
  public void sendNotFound(HttpExchange exchange, String code, HttpStatus status)
      throws IOException {
    exchange.getResponseHeaders().set("Vary", "Accept");
    if (!acceptsHtml(exchange)) {
      exchange.sendResponseHeaders(status.code(), -1);
      return;
    }
    final String shownCode =
        code.length() <= AliasPolicy.MAX && SHORT_CODE.matcher(code).matches() ? code : ELLIPSIS;
    final String html = common(NOT_FOUND, exchange)
        .replace("{{REPORT_LINK}}", config.contact().map(RedirectPages::reportLink).orElse(""))
        .replace("{{SHORT_LINK}}", escape(site(exchange) + "/" + shownCode));
    send(exchange, status, html);
  }

  private String common(String template, HttpExchange exchange) {
    return template
        .replace("{{STYLE}}", STYLE)
        .replace("{{SITE}}", escape(site(exchange)))
        .replace("{{PROJECT_URL}}", escape(config.projectUrl()))
        .replace("{{OPERATOR}}",
            config.operator().map(name -> "<span>Operated by " + escape(name) + "</span>").orElse(""))
        .replace("{{LEGAL_LINKS}}",
            config.legalUrl().map(url -> link(url, "Legal notice")).orElse("")
                + config.privacyUrl().map(url -> link(url, "Privacy")).orElse(""));
  }

  private static void send(HttpExchange exchange, HttpStatus status, String html)
      throws IOException {
    exchange.getResponseHeaders().set(CONTENT_TYPE, MediaType.TEXT_HTML.withCharsetUtf8());
    exchange.getResponseHeaders().set("Content-Security-Policy", CONTENT_SECURITY_POLICY);
    if ("HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
      exchange.sendResponseHeaders(status.code(), -1);
      return;
    }
    final byte[] body = html.getBytes(StandardCharsets.UTF_8);
    exchange.sendResponseHeaders(status.code(), body.length);
    try (OutputStream os = exchange.getResponseBody()) {
      os.write(body);
    }
  }

  private static boolean acceptsHtml(HttpExchange exchange) {
    final List<String> accept = exchange.getRequestHeaders().getOrDefault("Accept", List.of());
    return accept.stream()
        .anyMatch(value -> value.toLowerCase(Locale.ROOT).contains(MediaType.TEXT_HTML.mime()));
  }

  /** The name visitors typed: one server may answer for several domains. */
  private static String site(HttpExchange exchange) {
    final String host = exchange.getRequestHeaders().getFirst("Host");
    return host != null && HOST.matcher(host).matches() ? host.toLowerCase(Locale.ROOT) : FALLBACK_SITE;
  }

  private static String reportQuestion(String contact) {
    return """
        <div class="qa">
        <h3>Is a link broken or suspicious?</h3>
        <p>Please send the full short link to <a class="nowrap" href="mailto:%1$s">%1$s</a>. \
        We check it and block it if necessary.</p>
        </div>""".formatted(escape(contact));
  }

  private static String reportLink(String contact) {
    return "<a class=\"more\" href=\"mailto:" + escape(contact) + "\">Report a broken link</a>";
  }

  private static String link(String url, String label) {
    return "<a href=\"" + escape(url) + "\">" + label + "</a>\n";
  }

  private static String escape(String value) {
    return value
        .replace("&", "&amp;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")
        .replace("<", "&lt;")
        .replace(">", "&gt;");
  }

  private static String resource(String name) {
    try (InputStream in = RedirectPages.class.getResourceAsStream("/pages/" + name)) {
      if (in == null) {
        throw new IllegalStateException("missing page resource " + name);
      }
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException("cannot read page resource " + name, e);
    }
  }

  private static String sha256(String content) {
    try {
      final MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return Base64.getEncoder().encodeToString(digest.digest(content.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }
}
