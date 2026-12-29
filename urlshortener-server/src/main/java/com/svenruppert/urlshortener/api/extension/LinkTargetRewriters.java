package com.svenruppert.urlshortener.api.extension;

import com.svenruppert.dependencies.core.logger.HasLogger;

import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;

/**
 * Registry for {@link LinkTargetRewriter}s discovered via {@link ServiceLoader}.
 * Consulted on the redirect path ({@code RedirectHandler}) after every
 * {@link LinkTargetGuard} has allowed the target and just before the
 * {@code Location} header is built. With no rewriter on the classpath
 * (community-only) {@link #rewrite} returns the target unchanged, so there is
 * no behavior change.
 *
 * @since 00.24.00
 */
public final class LinkTargetRewriters
    implements HasLogger {

  private static volatile List<LinkTargetRewriter> rewriters;

  private LinkTargetRewriters() {
  }

  private static List<LinkTargetRewriter> rewriters() {
    List<LinkTargetRewriter> local = rewriters;
    if (local != null) return local;
    synchronized (LinkTargetRewriters.class) {
      if (rewriters == null) {
        List<LinkTargetRewriter> found = new ArrayList<>();
        for (LinkTargetRewriter r : ServiceLoader.load(
            LinkTargetRewriter.class, Thread.currentThread().getContextClassLoader())) {
          found.add(r);
        }
        rewriters = List.copyOf(found);
      }
      return rewriters;
    }
  }

  /**
   * Applies every registered rewriter in discovery order, chaining the output
   * of one into the next. A rewriter that throws, or returns {@code null} or a
   * blank value, is skipped and the current target is kept.
   *
   * @param shortCode the short code being redirected
   * @param targetUrl the link's stored target URL
   * @return the (possibly) rewritten target URL; {@code null} only when
   *         {@code targetUrl} was {@code null} or blank
   */
  public static String rewrite(String shortCode, String targetUrl) {
    if (targetUrl == null || targetUrl.isBlank()) return targetUrl;
    String current = targetUrl;
    for (LinkTargetRewriter rewriter : rewriters()) {
      try {
        String rewritten = rewriter.rewrite(shortCode, current);
        if (rewritten != null && !rewritten.isBlank()) {
          current = rewritten;
        }
      } catch (RuntimeException rewriterFailed) {
        HasLogger.staticLogger().warn("link-target rewriter {} failed, keeping target: {}",
            rewriter.getClass().getName(), rewriterFailed.toString());
      }
    }
    return current;
  }

  /** Test seam: drop the cached rewriters so the next call re-discovers them. */
  public static void reload() {
    synchronized (LinkTargetRewriters.class) {
      rewriters = null;
    }
  }
}
