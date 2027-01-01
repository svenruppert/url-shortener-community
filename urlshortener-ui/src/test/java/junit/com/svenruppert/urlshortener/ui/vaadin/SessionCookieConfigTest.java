package junit.com.svenruppert.urlshortener.ui.vaadin;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * V00.24.00 — the UI must not fall back to the container default session cookie
 * {@code JSESSIONID}. Cookies are stored per host, not per port, so a second web
 * application on the same host would silently overwrite the UI session id.
 */
class SessionCookieConfigTest {

  private static final String NAMESPACE = "https://jakarta.ee/xml/ns/jakartaee";

  private Document webXml;

  @BeforeEach
  void parseDeploymentDescriptor()
      throws Exception {
    Path descriptor = Path.of(System.getProperty("user.dir"),
        "src", "main", "webapp", "WEB-INF", "web.xml");
    DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
    factory.setNamespaceAware(true);
    factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
    webXml = factory.newDocumentBuilder().parse(descriptor.toFile());
  }

  @Test
  void sessionCookieHasApplicationSpecificName() {
    assertEquals("URLSHORTENER_SESSION", cookieConfigValue("name"));
  }

  @Test
  void sessionCookieIsNotReadableByScripts() {
    assertEquals("true", cookieConfigValue("http-only"));
  }

  private String cookieConfigValue(String element) {
    NodeList configs = webXml.getElementsByTagNameNS(NAMESPACE, "cookie-config");
    assertEquals(1, configs.getLength(), "web.xml must declare exactly one cookie-config");
    NodeList values = ((Element) configs.item(0)).getElementsByTagNameNS(NAMESPACE, element);
    assertEquals(1, values.getLength(), "cookie-config must declare exactly one <" + element + ">");
    return values.item(0).getTextContent().trim();
  }
}
