package junit.com.svenruppert.urlshortener.api.handler;

import com.svenruppert.urlshortener.api.handler.RedirectPagesConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Optional;

import static com.svenruppert.urlshortener.api.handler.RedirectPagesConfig.DEFAULT_PROJECT_URL;
import static com.svenruppert.urlshortener.api.handler.RedirectPagesConfig.PROPERTY_CONTACT;
import static com.svenruppert.urlshortener.api.handler.RedirectPagesConfig.PROPERTY_LEGAL_URL;
import static com.svenruppert.urlshortener.api.handler.RedirectPagesConfig.PROPERTY_OPERATOR;
import static com.svenruppert.urlshortener.api.handler.RedirectPagesConfig.PROPERTY_PRIVACY_URL;
import static com.svenruppert.urlshortener.api.handler.RedirectPagesConfig.PROPERTY_PROJECT_URL;
import static org.junit.jupiter.api.Assertions.assertEquals;

class RedirectPagesConfigTest {

  @AfterEach
  void clearProperties() {
    System.clearProperty(PROPERTY_PROJECT_URL);
    System.clearProperty(PROPERTY_OPERATOR);
    System.clearProperty(PROPERTY_CONTACT);
    System.clearProperty(PROPERTY_LEGAL_URL);
    System.clearProperty(PROPERTY_PRIVACY_URL);
  }

  @Test
  void withoutConfigurationOnlyTheProjectWebsiteIsKnown() {
    assertEquals(
        new RedirectPagesConfig(DEFAULT_PROJECT_URL,
            Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty()),
        RedirectPagesConfig.fromSystemProperties());
  }

  @Test
  void configuredValuesAreTrimmedAndUsed() {
    System.setProperty(PROPERTY_PROJECT_URL, "https://example.org/shortener");
    System.setProperty(PROPERTY_OPERATOR, " Example Org ");
    System.setProperty(PROPERTY_CONTACT, "abuse@example.org");
    System.setProperty(PROPERTY_LEGAL_URL, "https://example.org/legal");
    System.setProperty(PROPERTY_PRIVACY_URL, "http://example.org/privacy");

    assertEquals(
        new RedirectPagesConfig("https://example.org/shortener",
            Optional.of("Example Org"), Optional.of("abuse@example.org"),
            Optional.of("https://example.org/legal"), Optional.of("http://example.org/privacy")),
        RedirectPagesConfig.fromSystemProperties());
  }

  @ParameterizedTest
  @ValueSource(strings = {"javascript:alert(1)", "/relative", "ftp://example.org/x", "https://", "not a url"})
  void onlyAbsoluteWebAddressesBecomeLinks(String invalid) {
    System.setProperty(PROPERTY_PROJECT_URL, invalid);
    System.setProperty(PROPERTY_LEGAL_URL, invalid);

    var config = RedirectPagesConfig.fromSystemProperties();
    assertEquals(DEFAULT_PROJECT_URL, config.projectUrl());
    assertEquals(Optional.empty(), config.legalUrl());
  }

  @ParameterizedTest
  @ValueSource(strings = {"no-at-sign", "a@b", "a b@example.org", "a@example.org?cc=x@example.org"})
  void anInvalidContactIsIgnored(String invalid) {
    System.setProperty(PROPERTY_CONTACT, invalid);
    assertEquals(Optional.empty(), RedirectPagesConfig.fromSystemProperties().contact());
  }
}
