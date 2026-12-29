package com.svenruppert.urlshortener.api.extension;

/**
 * Open-core SPI: a plug-in jar rewrites a short link's target URL on the
 * redirect hot path, after all guards have allowed it and immediately before
 * the {@code Location} header is built. The community edition ships no
 * implementation (no rewriter registered = the target is returned unchanged),
 * so the base behavior is identical; an enterprise plug-in (e.g. campaign UTM
 * tagging) registers one via
 * {@code META-INF/services/com.svenruppert.urlshortener.api.extension.LinkTargetRewriter}.
 *
 * <p>Unlike {@link LinkTargetGuard#veto(String)}, a rewriter also receives the
 * short code, because the rewrite is resolved per link (for example the link's
 * campaign). Implementations must be side-effect free and fast — this runs on
 * every redirect — and must never rely on throwing to block a redirect; a
 * thrown exception is treated as "no rewrite" by {@link LinkTargetRewriters}.
 *
 * <p>Experimental open-core SPI — shape may still change.
 *
 * @since 00.24.00
 */
public interface LinkTargetRewriter {

  /**
   * @param shortCode the short code being redirected
   * @param targetUrl the link's current target URL (possibly already rewritten
   *                  by an earlier rewriter in the chain)
   * @return the URL to redirect to; return {@code targetUrl} unchanged to opt
   *         out. Returning {@code null} or a blank value is treated as
   *         "no rewrite".
   */
  String rewrite(String shortCode, String targetUrl);
}
