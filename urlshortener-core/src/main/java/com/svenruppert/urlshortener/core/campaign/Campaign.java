package com.svenruppert.urlshortener.core.campaign;

import java.io.Serializable;
import java.time.Instant;
import java.time.LocalDate;

/**
 * A named group of short links (1:many — a link belongs to at most one campaign).
 * {@code from}/{@code to} are an optional default reporting window; {@code type}
 * classifies the vehicle (PDF, magazine, …). Persistable via EclipseStore.
 *
 * <p>Persistence-compatibility type (V00.18.00 P085, D4): the campaign FEATURE
 * lives in the enterprise link-meta plug-in, but this record stays in the
 * community edition under its original FQN so a pre-split {@code DataRoot}
 * with stored campaigns keeps loading — the data lies dormant without a
 * plug-in and re-awakens with a licensed one. No community code uses it.
 */
public record Campaign(
    String id,
    String name,
    String description,
    CampaignType type,
    LocalDate from,
    LocalDate to,
    Long ownerUserId,
    Instant createdAt,
    String utmSource,
    String utmMedium,
    String utmCampaign,
    String utmTerm,
    String utmContent
) implements Serializable {

  /**
   * Normalizes blank UTM values to {@code null} so {@link #hasUtm()} and the
   * UTM tagger need only a null check. Runs for every construction, including
   * stored pre-UTM data loaded via EclipseStore legacy mapping (new components
   * arrive {@code null}).
   */
  public Campaign {
    utmSource = blankToNull(utmSource);
    utmMedium = blankToNull(utmMedium);
    utmCampaign = blankToNull(utmCampaign);
    utmTerm = blankToNull(utmTerm);
    utmContent = blankToNull(utmContent);
  }

  /**
   * Convenience constructor for a campaign without UTM parameters (all
   * {@code utm*} components {@code null}). Pre-UTM call sites map onto this
   * shape; UTM is set later via
   * {@link #withUtm(String, String, String, String, String)}.
   */
  public Campaign(String id, String name, String description, CampaignType type,
                  LocalDate from, LocalDate to, Long ownerUserId, Instant createdAt) {
    this(id, name, description, type, from, to, ownerUserId, createdAt,
        null, null, null, null, null);
  }

  /**
   * @return a copy of this campaign with the given UTM parameters; a
   *         {@code null} or blank value clears that parameter
   */
  public Campaign withUtm(String utmSource, String utmMedium, String utmCampaign,
                          String utmTerm, String utmContent) {
    return new Campaign(id, name, description, type, from, to, ownerUserId, createdAt,
        utmSource, utmMedium, utmCampaign, utmTerm, utmContent);
  }

  /** @return {@code true} when at least one UTM parameter is set (non-blank). */
  public boolean hasUtm() {
    return utmSource != null || utmMedium != null || utmCampaign != null
        || utmTerm != null || utmContent != null;
  }

  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value;
  }
}
