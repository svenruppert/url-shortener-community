package junit.com.svenruppert.urlshortener.api.security;

import com.svenruppert.urlshortener.api.security.AppPasswordHashing;
import com.svenruppert.urlshortener.api.security.model.ApiUser;
import com.svenruppert.urlshortener.api.security.model.EclipseStoreUserDirectoryPersistence;
import com.svenruppert.urlshortener.api.security.model.EclipseStoreUserDirectoryPersistence.AppUsersRoot;
import com.svenruppert.urlshortener.api.security.model.PersistentUserDirectory;
import com.svenruppert.urlshortener.api.security.model.StoredUser;
import com.svenruppert.urlshortener.api.security.roles.AuthorizationRole;
import org.eclipse.store.storage.embedded.types.EmbeddedStorage;
import org.eclipse.store.storage.embedded.types.EmbeddedStorageManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.EnumSet;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * No-mocks proof that a user id is never issued twice. Ids used to come from
 * an in-memory counter, so the first user created after a restart received the
 * id, and with it the links, of an existing user.
 */
class UserIdAllocationTest {

  private static final String PASSWORD = "Tulip-Harbor-4471";
  private static final Set<AuthorizationRole> USER = EnumSet.of(AuthorizationRole.USER);

  /** Opens the store, runs the action and shuts down: one server run. */
  private static <T> T serverRun(Path dir, Function<PersistentUserDirectory, T> action) {
    try (EmbeddedStorageManager manager = EmbeddedStorage.start(dir)) {
      return action.apply(new PersistentUserDirectory(
          new EclipseStoreUserDirectoryPersistence(manager), AppPasswordHashing.hasher()));
    }
  }

  private static long create(PersistentUserDirectory directory, String name) {
    return directory.createUser(name, PASSWORD, USER).id();
  }

  @Test
  void newUserAfterRestartGetsAnUnusedId(@TempDir Path dir) {
    long erin = serverRun(dir, d -> create(d, "erin"));
    long carol = serverRun(dir, d -> create(d, "carol"));

    assertNotEquals(erin, carol);
    serverRun(dir, d -> {
      assertEquals("erin", d.findById(erin).orElseThrow().name());
      assertEquals("carol", d.findById(carol).orElseThrow().name());
      return null;
    });
  }

  @Test
  void idOfADeletedUserIsNotIssuedAgain(@TempDir Path dir) {
    long erin = serverRun(dir, d -> create(d, "erin"));
    serverRun(dir, d -> {
      d.deleteUser(erin);
      return null;
    });

    long carol = serverRun(dir, d -> create(d, "carol"));

    assertTrue(carol > erin, "id " + carol + " must be higher than the deleted id " + erin);
  }

  @Test
  void storeWithoutRecordedIdKeepsDistanceFromFormerIds(@TempDir Path dir) {
    try (EmbeddedStorageManager manager = EmbeddedStorage.start(dir)) {
      AppUsersRoot legacy = new AppUsersRoot();
      legacy.byUsername.put("erin", new StoredUser(new ApiUser(2001L, "erin", USER), "hash"));
      manager.setRoot(legacy);
      manager.storeRoot();
    }

    long carol = serverRun(dir, d -> create(d, "carol"));
    long dave = serverRun(dir, d -> create(d, "dave"));

    assertEquals(3002L, carol, "ids just above 2001 may have belonged to deleted users");
    assertEquals(3003L, dave, "the distance applies once");
  }

  @Test
  void idsAndNamesOfOtherUsersAreRejected(@TempDir Path dir) {
    serverRun(dir, d -> {
      long erin = create(d, "erin");
      assertThrows(IllegalStateException.class, () -> create(d, "erin"));
      assertThrows(IllegalStateException.class,
          () -> d.addUser("carol", PASSWORD, new ApiUser(erin, "carol", USER)));
      assertThrows(IllegalStateException.class,
          () -> d.registerWithHashedPassword("carol", "hash", new ApiUser(erin, "carol", USER)));
      assertTrue(d.findByUsername("carol").isEmpty());
      return null;
    });
  }
}
