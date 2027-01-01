package com.svenruppert.urlshortener.api.security.model;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * In-memory {@link UserDirectoryPersistence} for tests and transient
 * setups. State lives in a single map, dropped on {@link #close()};
 * nothing reaches disk.
 */
public final class InMemoryUserDirectoryPersistence implements UserDirectoryPersistence {

  private Map<String, StoredUser> state = new LinkedHashMap<>();
  private long lastUserId;

  @Override
  public Map<String, StoredUser> load() {
    return new LinkedHashMap<>(state);
  }

  @Override
  public long lastUserId() {
    return lastUserId;
  }

  @Override
  public void save(Map<String, StoredUser> snapshot, long lastUserId) {
    state = new LinkedHashMap<>(snapshot);
    this.lastUserId = lastUserId;
  }

  @Override
  public void close() {
    state.clear();
    lastUserId = 0;
  }
}
