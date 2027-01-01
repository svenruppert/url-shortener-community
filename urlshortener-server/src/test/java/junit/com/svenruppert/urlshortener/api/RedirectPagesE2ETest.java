package junit.com.svenruppert.urlshortener.api;

import com.svenruppert.dependencies.core.net.MediaType;
import com.svenruppert.urlshortener.api.ShortenerServer;
import com.svenruppert.urlshortener.api.handler.RedirectPagesConfig;
import com.svenruppert.urlshortener.api.security.model.InMemoryUserDirectory;
import com.svenruppert.urlshortener.api.security.model.UserDirectoryProvider;
import com.svenruppert.urlshortener.core.JsonUtils;
import com.svenruppert.urlshortener.core.urlmapping.ShortUrlMapping;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;

import static com.svenruppert.dependencies.core.net.HttpStatus.CREATED;
import static com.svenruppert.dependencies.core.net.HttpStatus.GONE;
import static com.svenruppert.dependencies.core.net.HttpStatus.METHOD_NOT_ALLOWED;
import static com.svenruppert.dependencies.core.net.HttpStatus.NOT_FOUND;
import static com.svenruppert.dependencies.core.net.HttpStatus.OK;
import static com.svenruppert.urlshortener.core.DefaultValues.ACCEPT;
import static com.svenruppert.urlshortener.core.DefaultValues.ADMIN_SERVER_HOST;
import static com.svenruppert.urlshortener.core.DefaultValues.ADMIN_SERVER_PROTOCOL;
import static com.svenruppert.urlshortener.core.DefaultValues.AUTHORIZATION_HEADER;
import static com.svenruppert.urlshortener.core.DefaultValues.BEARER_PREFIX;
import static com.svenruppert.urlshortener.core.DefaultValues.CONTENT_TYPE;
import static com.svenruppert.urlshortener.core.DefaultValues.DEFAULT_SERVER_HOST;
import static com.svenruppert.urlshortener.core.DefaultValues.DEFAULT_SERVER_PROTOCOL;
import static com.svenruppert.urlshortener.core.DefaultValues.PATH_ADMIN_SHORTEN;
import static com.svenruppert.urlshortener.core.DefaultValues.PATH_AUTH_LOGIN;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The public pages of the redirect origin against a real in-process server
 * (V00.24.00): the landing page for the bare domain and the page for short
 * links that lead nowhere.
 */
class RedirectPagesE2ETest {

  private static final String TARGET = "https://example.org/pages-check";
  /** What a browser sends when somebody opens an address. */
  private static final String BROWSER_ACCEPT = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8";

  private static ShortenerServer server;
  private static String baseUrlRedirect;
  private static String baseUrlAdmin;
  private static HttpClient http;
  private static String adminToken;

  @BeforeAll
  static void startServer()
      throws Exception {
    System.setProperty(RedirectPagesConfig.PROPERTY_OPERATOR, "Example <Org> & Co");
    System.setProperty(RedirectPagesConfig.PROPERTY_CONTACT, "abuse@example.org");
    System.setProperty(RedirectPagesConfig.PROPERTY_LEGAL_URL, "https://example.org/legal?a=1&b=2");
    System.setProperty(RedirectPagesConfig.PROPERTY_PRIVACY_URL, "https://example.org/privacy");

    UserDirectoryProvider.setDirectorySupplier(InMemoryUserDirectory::new);
    server = new ShortenerServer();
    server.init(DEFAULT_SERVER_HOST, 0);
    baseUrlRedirect = DEFAULT_SERVER_PROTOCOL + "://" + DEFAULT_SERVER_HOST + ":" + server.getPortRedirect();
    baseUrlAdmin = ADMIN_SERVER_PROTOCOL + "://" + ADMIN_SERVER_HOST + ":" + server.getPortAdmin();
    http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(3))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build();
    adminToken = login();
  }

  @AfterAll
  static void stopServer() {
    System.clearProperty(RedirectPagesConfig.PROPERTY_OPERATOR);
    System.clearProperty(RedirectPagesConfig.PROPERTY_CONTACT);
    System.clearProperty(RedirectPagesConfig.PROPERTY_LEGAL_URL);
    System.clearProperty(RedirectPagesConfig.PROPERTY_PRIVACY_URL);
    if (server != null) server.shutdown();
  }

  // --- landing page -----------------------------------------------------------

  @Test
  void landingPageExplainsTheServiceAndLinksToTheProject()
      throws Exception {
    var res = get("/", BROWSER_ACCEPT);
    assertEquals(OK.code(), res.statusCode());
    assertEquals(MediaType.TEXT_HTML.withCharsetUtf8(), header(res, CONTENT_TYPE));
    assertTrue(res.body().contains("<html lang=\"en\">"), res.body());
    assertTrue(res.body().contains("localhost:" + server.getPortRedirect() + " is a URL&nbsp;shortener."),
        "the page names the host the visitor used: " + res.body());
    assertTrue(res.body().contains("href=\"" + RedirectPagesConfig.DEFAULT_PROJECT_URL + "\""), res.body());
    assertFalse(res.body().contains("{{"), "unresolved placeholder: " + res.body());
  }

  @Test
  void landingPageShowsTheConfiguredOperatorDetailsEscaped()
      throws Exception {
    String body = get("/", BROWSER_ACCEPT).body();
    assertTrue(body.contains("Operated by Example &lt;Org&gt; &amp; Co"), body);
    assertTrue(body.contains("href=\"mailto:abuse@example.org\""), body);
    assertTrue(body.contains("href=\"https://example.org/legal?a=1&amp;b=2\""), body);
    assertTrue(body.contains("href=\"https://example.org/privacy\""), body);
  }

  @Test
  void landingPageIsServedToClientsWithoutAnAcceptHeader()
      throws Exception {
    assertTrue(get("/", null).body().contains("URL&nbsp;shortener"));
  }

  @Test
  void postToTheBareOriginNamesTheAllowedMethods()
      throws Exception {
    var res = send(HttpRequest.newBuilder(URI.create(baseUrlRedirect + "/"))
        .POST(HttpRequest.BodyPublishers.noBody()).build());
    assertEquals(METHOD_NOT_ALLOWED.code(), res.statusCode());
    assertEquals("GET, HEAD", header(res, "Allow"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"evil.example/phish", "<script>alert(1)</script>", "a\"onmouseover=x"})
  void anImplausibleHostHeaderIsNotEchoed(String host)
      throws Exception {
    String response = rawGet("/", host);
    assertFalse(response.contains(host), response);
    assertTrue(response.contains("8g8.eu is a URL&nbsp;shortener."), response);
  }

  // --- content security policy ------------------------------------------------

  @ParameterizedTest
  @ValueSource(strings = {"/", "/unknown1"})
  void thePolicyAllowsExactlyTheInlineStyleBlock(String path)
      throws Exception {
    var res = get(path, BROWSER_ACCEPT);
    String style = res.body().substring(
        res.body().indexOf("<style>") + "<style>".length(), res.body().indexOf("</style>"));
    String hash = Base64.getEncoder().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(style.getBytes(StandardCharsets.UTF_8)));

    String policy = header(res, "Content-Security-Policy");
    assertTrue(policy.contains("style-src 'sha256-" + hash + "'"), policy);
    assertTrue(policy.startsWith("default-src 'none'"), policy);
    assertTrue(policy.contains("frame-ancestors 'none'"), policy);
    assertFalse(policy.contains("unsafe"), policy);
    assertFalse(res.body().contains(" style=\""), "style attributes are blocked by the policy");
    assertFalse(res.body().contains("<script"), "the pages must work without scripts");
  }

  // --- short links that lead nowhere ------------------------------------------

  @Test
  void unknownShortLinkAnswersAPageToABrowser()
      throws Exception {
    var res = get("/unknown1", BROWSER_ACCEPT);
    assertEquals(NOT_FOUND.code(), res.statusCode());
    assertNotFoundPage(res.body(), "/unknown1");
    assertTrue(res.body().contains("href=\"mailto:abuse@example.org\""), res.body());
  }

  @Test
  void expiredShortLinkKeepsItsStatus()
      throws Exception {
    String code = create(Map.of("url", TARGET, "expiresAt", "2020-01-01T00:00:00Z"));
    var res = get("/" + code, BROWSER_ACCEPT);
    assertEquals(GONE.code(), res.statusCode());
    assertNotFoundPage(res.body(), "/" + code);
  }

  @Test
  void inactiveShortLinkAnswersThePageWithoutRevealingTheTarget()
      throws Exception {
    String code = create(Map.of("url", TARGET, "active", false));
    var res = get("/" + code, BROWSER_ACCEPT);
    assertEquals(NOT_FOUND.code(), res.statusCode());
    assertNotFoundPage(res.body(), "/" + code);
    assertFalse(res.body().contains(TARGET), "the target must not leak");
  }

  @ParameterizedTest
  @ValueSource(strings = {"/%3Cscript%3Ealert(1)%3C%2Fscript%3E", "/some/deeper/path", "/call%20this%20number",
      "/aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"})
  void onlyPlausibleShortCodesAreEchoed(String path)
      throws Exception {
    var res = get(path, BROWSER_ACCEPT);
    assertEquals(NOT_FOUND.code(), res.statusCode());
    assertNotFoundPage(res.body(), "/…");
  }

  @Test
  void otherClientsKeepTheEmptyAnswer()
      throws Exception {
    for (String accept : new String[]{null, "*/*", MediaType.APPLICATION_JSON.mime(), "image/avif,image/webp,*/*"}) {
      var res = get("/unknown1", accept);
      assertEquals(NOT_FOUND.code(), res.statusCode());
      assertEquals("", res.body(), "no page for Accept: " + accept);
      assertEquals(ACCEPT, header(res, "Vary"), "caches must tell both answers apart");
    }
  }

  // --- helpers ----------------------------------------------------------------

  private static void assertNotFoundPage(String body, String shownPath) {
    assertTrue(body.contains("This short link does not exist."), body);
    assertTrue(body.contains("localhost:" + server.getPortRedirect() + shownPath + "</div>"), body);
    assertFalse(body.contains("{{"), "unresolved placeholder: " + body);
  }

  private static String create(Map<String, Object> request)
      throws Exception {
    var created = send(HttpRequest.newBuilder(URI.create(baseUrlAdmin + PATH_ADMIN_SHORTEN))
        .header(CONTENT_TYPE, MediaType.APPLICATION_JSON.withCharsetUtf8())
        .header(AUTHORIZATION_HEADER, BEARER_PREFIX + adminToken)
        .POST(HttpRequest.BodyPublishers.ofString(JsonUtils.toJson(request), StandardCharsets.UTF_8))
        .build());
    assertEquals(CREATED.code(), created.statusCode(), created.body());
    return JsonUtils.fromJson(created.body(), ShortUrlMapping.class).shortCode();
  }

  private static HttpResponse<String> get(String path, String accept)
      throws Exception {
    var builder = HttpRequest.newBuilder(URI.create(baseUrlRedirect + path)).GET();
    if (accept != null) {
      builder.header(ACCEPT, accept);
    }
    return send(builder.build());
  }

  /** {@link HttpClient} does not let a caller choose the Host header. */
  private static String rawGet(String path, String host)
      throws IOException {
    try (Socket socket = new Socket(DEFAULT_SERVER_HOST, server.getPortRedirect())) {
      socket.setSoTimeout(5_000);
      socket.getOutputStream().write(
          ("GET " + path + " HTTP/1.1\r\nHost: " + host + "\r\nConnection: close\r\n\r\n")
              .getBytes(StandardCharsets.US_ASCII));
      socket.getOutputStream().flush();
      return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private static String header(HttpResponse<?> response, String name) {
    return response.headers().firstValue(name).orElse("");
  }

  private static String login()
      throws Exception {
    var body = JsonUtils.toJson(Map.of("username", "admin", "password", "admin"));
    var res = send(HttpRequest.newBuilder(URI.create(baseUrlAdmin + PATH_AUTH_LOGIN))
        .header(CONTENT_TYPE, MediaType.APPLICATION_JSON.withCharsetUtf8())
        .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
        .build());
    assertEquals(OK.code(), res.statusCode(), "admin login failed: " + res.body());
    return JsonUtils.parseJson(res.body()).get("token");
  }

  private static HttpResponse<String> send(HttpRequest request)
      throws Exception {
    return http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
  }
}
