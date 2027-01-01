package com.svenruppert.urlshortener.api.security.model;

import eu.jsentinel.jcustos.audit.AuditEvent;
import eu.jsentinel.jcustos.audit.JCustosAuditService;
import eu.jsentinel.jcustos.audit.RoleAssigned;
import eu.jsentinel.jcustos.audit.RoleRevoked;
import eu.jsentinel.jcustos.audit.UserCreated;
import eu.jsentinel.jcustos.audit.UserDeleted;
import eu.jsentinel.jcustos.authentication.PasswordHasher;
import eu.jsentinel.jcustos.authorization.api.JCustosServiceResolver;
import com.svenruppert.urlshortener.api.security.AppPasswordHashing;
import com.svenruppert.urlshortener.api.security.roles.AuthorizationRole;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * Pre-seeded in-memory {@link UserDirectory}.
 *
 * <ul>
 *   <li>{@code admin / admin} — ADMIN + USER roles</li>
 *   <li>{@code user / user} — USER role only</li>
 * </ul>
 *
 * <p>Passwords are hashed at storage time through
 * {@code JCustosServiceResolver.passwordHashingService()} — the
 * plaintext literals are visible in this file but never make it to
 * the store. <strong>Demo-only seeding strategy; replaced by the
 * token-based first-admin bootstrap in Stage E.</strong>
 */
public final class InMemoryUserDirectory implements UserDirectory {

  private final PasswordHasher hasher;
  private final Map<String, StoredUser> byUsername = new ConcurrentHashMap<>();
  private final Map<Long, ApiUser> byId = new ConcurrentHashMap<>();
  private long lastUserId = RESERVED_USER_IDS;

  public InMemoryUserDirectory() {
    this(AppPasswordHashing.hasher());
  }

  public InMemoryUserDirectory(PasswordHasher hasher) {
    this.hasher = Objects.requireNonNull(hasher, "hasher");
    // NOTE replaced by InitialAdminBootstrapService in Stage E.
    addUser("admin", "admin",
        new ApiUser(1L, "Administrator",
            EnumSet.of(AuthorizationRole.ADMIN, AuthorizationRole.USER)));
    addUser("user", "user",
        new ApiUser(2L, "Regular User",
            EnumSet.of(AuthorizationRole.USER)));
  }

  @Override
  public Optional<ApiUser> findByCredentials(Credentials credentials) {
    if (credentials == null
        || credentials.username() == null
        || credentials.password() == null) {
      return Optional.empty();
    }
    StoredUser stored = byUsername.get(credentials.username());
    if (stored == null) {
      return Optional.empty();
    }
    char[] raw = credentials.password().toCharArray();
    if (!hasher.verify(raw, stored.passwordHash)) {
      return Optional.empty();
    }
    if (hasher.needsRehash(stored.passwordHash)) {
      try {
        String freshHash = hasher.hash(raw);
        byUsername.put(credentials.username(), new StoredUser(stored.user, freshHash));
      } catch (RuntimeException ignored) {
        // login already succeeded; failure to upgrade the hash is not a security failure
      }
    }
    return Optional.of(stored.user);
  }

  @Override
  public Optional<ApiUser> findById(Long id) {
    return Optional.ofNullable(byId.get(id));
  }

  @Override
  public Optional<ApiUser> findByUsername(String username) {
    if (username == null) return Optional.empty();
    StoredUser stored = byUsername.get(username);
    return stored == null ? Optional.empty() : Optional.of(stored.user);
  }

  @Override
  public Stream<ApiUser> all() {
    return byUsername.values().stream().map(stored -> stored.user);
  }

  @Override
  public boolean hasAnyAdministrator() {
    return byUsername.values().stream()
        .anyMatch(stored -> stored.user.roles().contains(AuthorizationRole.ADMIN));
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
    audit(new UserCreated(Instant.now(Clock.systemUTC()), username, firstRoleOf(user), null));
  }

  @Override
  public synchronized void deleteUser(Long id) {
    ApiUser removed = byId.remove(id);
    if (removed == null) return;
    String username = byUsername.entrySet().stream()
        .filter(e -> e.getValue().user.equals(removed))
        .map(Map.Entry::getKey)
        .findFirst().orElse(null);
    byUsername.values().removeIf(stored -> stored.user.equals(removed));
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
  }

  @Override
  public PasswordHasher passwordHasher() {
    return hasher;
  }

  private void requireIdAvailable(String username, ApiUser user) {
    boolean taken = byUsername.entrySet().stream()
        .anyMatch(e -> !e.getKey().equals(username)
            && e.getValue().user.id().equals(user.id()));
    if (taken) {
      throw new IllegalStateException("user id already in use: " + user.id());
    }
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

  private void replace(ApiUser oldUser, ApiUser newUser) {
    byId.put(newUser.id(), newUser);
    byUsername.replaceAll((username, stored) ->
        stored.user.equals(oldUser) ? new StoredUser(newUser, stored.passwordHash) : stored);
  }

  private static void audit(AuditEvent event) {
    try {
      JCustosAuditService sink = JCustosServiceResolver.securityAuditService();
      sink.publish(event);
    } catch (RuntimeException ignored) {
      // audit must never block user-management calls
    }
  }

  private record StoredUser(ApiUser user, String passwordHash) {
  }
}
