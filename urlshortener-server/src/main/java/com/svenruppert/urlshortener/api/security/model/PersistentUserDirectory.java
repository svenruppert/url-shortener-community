package com.svenruppert.urlshortener.api.security.model;

import com.svenruppert.dependencies.core.logger.HasLogger;
import eu.jsentinel.jcustos.audit.AuditEvent;
import eu.jsentinel.jcustos.audit.JCustosAuditService;
import eu.jsentinel.jcustos.audit.RoleAssigned;
import eu.jsentinel.jcustos.audit.RoleRevoked;
import eu.jsentinel.jcustos.audit.UserCreated;
import eu.jsentinel.jcustos.audit.UserDeleted;
import eu.jsentinel.jcustos.authentication.PasswordHasher;
import eu.jsentinel.jcustos.authorization.api.JCustosServiceResolver;
import com.svenruppert.urlshortener.api.security.roles.AuthorizationRole;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * Persistent {@link UserDirectory} backed by an injected
 * {@link UserDirectoryPersistence} (Eclipse-Store in production,
 * in-memory in tests). Keeps an in-memory working copy for fast
 * reads; every mutation pushes a fresh snapshot to the persistence
 * layer. Failures are logged at {@code ERROR} before propagating so
 * callers that catch blanket {@code RuntimeException} still leave a
 * diagnostic trail.
 *
 * <p>Unlike the previous plaintext-seeded {@link InMemoryUserDirectory}
 * this directory ships EMPTY — the first admin is created through the
 * token-based bootstrap flow.
 */
public final class PersistentUserDirectory implements UserDirectory, HasLogger {

  /**
   * Distance kept from the highest known id when the store has no high-water
   * mark yet. Before V00.24.00 ids restarted at every server start, so ids of
   * deleted users may lie just above the highest remaining one, and links or
   * API keys may still refer to them.
   */
  private static final long LEGACY_ID_GAP = 1000L;

  private final UserDirectoryPersistence persistence;
  private final PasswordHasher hasher;
  private final Map<String, StoredUser> byUsername = new ConcurrentHashMap<>();
  private final Map<Long, ApiUser> byId = new ConcurrentHashMap<>();
  private long lastUserId;

  public PersistentUserDirectory(UserDirectoryPersistence persistence,
                                 PasswordHasher hasher) {
    this.persistence = Objects.requireNonNull(persistence, "persistence");
    this.hasher = Objects.requireNonNull(hasher, "hasher");
    Map<String, StoredUser> snapshot = persistence.load();
    snapshot.forEach((username, stored) -> {
      byUsername.put(username, stored);
      ApiUser other = byId.putIfAbsent(stored.user().id(), stored.user());
      if (other != null) {
        logger().error("User id {} is shared by '{}' and '{}': both can access the same links. "
                + "Delete one of the accounts and create it again.",
            stored.user().id(), other.name(), username);
      }
    });
    this.lastUserId = initialLastUserId(persistence.lastUserId());
    logger().info("PersistentUserDirectory loaded {} user(s)", snapshot.size());
  }

  @Override
  public Optional<ApiUser> findByCredentials(Credentials credentials) {
    if (credentials == null
        || credentials.username() == null
        || credentials.password() == null) {
      return Optional.empty();
    }
    StoredUser stored = byUsername.get(credentials.username());
    if (stored == null) return Optional.empty();
    char[] raw = credentials.password().toCharArray();
    if (!hasher.verify(raw, stored.passwordHash())) return Optional.empty();
    if (hasher.needsRehash(stored.passwordHash())) {
      try {
        String fresh = hasher.hash(raw);
        byUsername.put(credentials.username(), new StoredUser(stored.user(), fresh));
        save();
      } catch (RuntimeException ignored) {
        // login already succeeded against the existing hash;
        // failure to upgrade is not a security failure
      }
    }
    return Optional.of(stored.user());
  }

  @Override
  public Optional<ApiUser> findById(Long id) {
    return Optional.ofNullable(byId.get(id));
  }

  @Override
  public Optional<ApiUser> findByUsername(String username) {
    if (username == null) return Optional.empty();
    StoredUser stored = byUsername.get(username);
    return stored == null ? Optional.empty() : Optional.of(stored.user());
  }

  @Override
  public Stream<ApiUser> all() {
    return byUsername.values().stream().map(StoredUser::user);
  }

  @Override
  public boolean hasAnyAdministrator() {
    return byUsername.values().stream()
        .anyMatch(stored -> stored.user().roles().contains(AuthorizationRole.ADMIN));
  }

  @Override
  public synchronized ApiUser createUser(String username, String plaintextPassword,
                                         Set<AuthorizationRole> roles) {
    Objects.requireNonNull(username);
    if (byUsername.containsKey(username)) {
      throw new IllegalStateException("user already exists: " + username);
    }
    ApiUser user = new ApiUser(lastUserId + 1, username, roleSetOf(roles));
    addUser(username, plaintextPassword, user);
    return user;
  }

  @Override
  public synchronized void addUser(String username, String plaintextPassword, ApiUser user) {
    Objects.requireNonNull(username);
    Objects.requireNonNull(plaintextPassword);
    Objects.requireNonNull(user);
    requireIdAvailable(username, user);
    String hash = hasher.hash(plaintextPassword.toCharArray());
    byUsername.put(username, new StoredUser(user, hash));
    byId.put(user.id(), user);
    lastUserId = Math.max(lastUserId, user.id());
    save();
    audit(new UserCreated(Instant.now(Clock.systemUTC()), username, firstRoleOf(user), null));
  }

  @Override
  public synchronized void registerWithHashedPassword(String username, String passwordHash, ApiUser user) {
    if (byUsername.containsKey(username)) {
      throw new IllegalStateException("user already exists: " + username);
    }
    requireIdAvailable(username, user);
    byUsername.put(username, new StoredUser(user, passwordHash));
    byId.put(user.id(), user);
    lastUserId = Math.max(lastUserId, user.id());
    save();
  }

  @Override
  public synchronized void deleteUser(Long id) {
    ApiUser removed = byId.remove(id);
    if (removed == null) return;
    String username = byUsername.entrySet().stream()
        .filter(e -> e.getValue().user().equals(removed))
        .map(Map.Entry::getKey).findFirst().orElse(null);
    byUsername.values().removeIf(stored -> stored.user().equals(removed));
    save();
    if (username != null) {
      audit(new UserDeleted(Instant.now(Clock.systemUTC()), username, null));
    }
  }

  @Override
  public synchronized void assignRole(Long id, AuthorizationRole role) {
    Objects.requireNonNull(role, "role");
    if (id == null) return;
    ApiUser current = byId.get(id);
    if (current == null || current.roles().contains(role)) return;
    EnumSet<AuthorizationRole> next = roleSetOf(current);
    next.add(role);
    replace(current, new ApiUser(current.id(), current.name(), next));
    save();
    audit(new RoleAssigned(Instant.now(Clock.systemUTC()),
        current.id().toString(), role.name(), null));
  }

  @Override
  public synchronized void revokeRole(Long id, AuthorizationRole role) {
    Objects.requireNonNull(role, "role");
    if (id == null) return;
    ApiUser current = byId.get(id);
    if (current == null || !current.roles().contains(role)) return;
    EnumSet<AuthorizationRole> next = roleSetOf(current);
    next.remove(role);
    replace(current, new ApiUser(current.id(), current.name(), next));
    save();
    audit(new RoleRevoked(Instant.now(Clock.systemUTC()),
        current.id().toString(), role.name(), null));
  }

  @Override
  public synchronized void updatePassword(Long id, String newPlaintextPassword) {
    Objects.requireNonNull(newPlaintextPassword, "newPlaintextPassword");
    if (id == null) return;
    ApiUser current = byId.get(id);
    if (current == null) return;
    String username = byUsername.entrySet().stream()
        .filter(e -> e.getValue().user().equals(current))
        .map(Map.Entry::getKey).findFirst().orElse(null);
    if (username == null) return;
    String hash = hasher.hash(newPlaintextPassword.toCharArray());
    byUsername.put(username, new StoredUser(current, hash));
    save();
  }

  @Override
  public PasswordHasher passwordHasher() {
    return hasher;
  }

  private long initialLastUserId(long recorded) {
    long highestKnown = byId.keySet().stream().mapToLong(Long::longValue).max().orElse(0L);
    if (recorded == 0L && highestKnown > 0L) {
      return Math.max(highestKnown, RESERVED_USER_IDS) + LEGACY_ID_GAP;
    }
    return Math.max(Math.max(recorded, highestKnown), RESERVED_USER_IDS);
  }

  private void requireIdAvailable(String username, ApiUser user) {
    boolean taken = byUsername.entrySet().stream()
        .anyMatch(e -> !e.getKey().equals(username)
            && e.getValue().user().id().equals(user.id()));
    if (taken) {
      throw new IllegalStateException("user id already in use: " + user.id());
    }
  }

  private void save() {
    try {
      Map<String, StoredUser> snapshot = new LinkedHashMap<>(byUsername);
      persistence.save(snapshot, lastUserId);
    } catch (RuntimeException failure) {
      logger().error("Failed to persist user directory ({} user(s) in memory): {}",
          byUsername.size(), failure.toString(), failure);
      throw failure;
    }
  }

  private void replace(ApiUser oldUser, ApiUser newUser) {
    byId.put(newUser.id(), newUser);
    byUsername.replaceAll((username, stored) ->
        stored.user().equals(oldUser) ? new StoredUser(newUser, stored.passwordHash()) : stored);
  }

  private static EnumSet<AuthorizationRole> roleSetOf(ApiUser user) {
    return roleSetOf(user.roles());
  }

  private static EnumSet<AuthorizationRole> roleSetOf(Collection<AuthorizationRole> roles) {
    EnumSet<AuthorizationRole> set = EnumSet.noneOf(AuthorizationRole.class);
    set.addAll(roles);
    return set;
  }

  private static String firstRoleOf(ApiUser user) {
    if (user.roles().contains(AuthorizationRole.ADMIN)) return AuthorizationRole.ADMIN.name();
    if (user.roles().contains(AuthorizationRole.USER)) return AuthorizationRole.USER.name();
    return "USER";
  }

  private static void audit(AuditEvent event) {
    try {
      JCustosAuditService sink = JCustosServiceResolver.securityAuditService();
      sink.publish(event);
    } catch (RuntimeException ignored) {
      // audit must never block user-management calls
    }
  }
}
