package cn.edu.nju.legalargument.platform.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/** 本侧数据库配置解析与迁移目录隔离（ISO-01/ISO-02：不得读取或输出跨侧凭据）。 */
class PlatformDatabaseSettingsTest {

  @Test
  void emptyConfigurationSkipsMigrationForBothSides() {
    assertTrue(DatabaseSettings.resolve("FORMAL", k -> null).isEmpty());
    assertTrue(DatabaseSettings.resolve("TEACHING", k -> null).isEmpty());
    assertTrue(
        DatabaseSettings.resolve(
                "FORMAL", k -> "FORMAL_DB_PASSWORD".equals(k) ? "   " : null)
            .isEmpty());
  }

  @Test
  void completeFormalOrTeachingConfigurationResolvesOnlyOwnKeys() {
    Map<String, String> values =
        Map.of(
            "FORMAL_DB_URL", " jdbc:postgresql://localhost:5432/formal ",
            "FORMAL_DB_USER", " formal_app ",
            "FORMAL_DB_PASSWORD", "formal-secret",
            "TEACHING_DB_URL", "jdbc:postgresql://localhost:5433/teaching",
            "TEACHING_DB_USER", "teaching_app",
            "TEACHING_DB_PASSWORD", "teaching-secret");
    for (String side : List.of("FORMAL", "TEACHING")) {
      List<String> requested = new ArrayList<>();
      Function<String, String> lookup =
          key -> {
            requested.add(key);
            return values.get(key);
          };
      Optional<DatabaseSettings.Settings> resolved = DatabaseSettings.resolve(side, lookup);
      assertTrue(resolved.isPresent());
      DatabaseSettings.Settings settings = resolved.get();
      assertEquals(side, settings.side());
      assertEquals(values.get(side + "_DB_URL").trim(), settings.url());
      assertEquals(values.get(side + "_DB_USER").trim(), settings.user());
      assertEquals(values.get(side + "_DB_PASSWORD"), settings.password());
      assertEquals(
          List.of(side + "_DB_URL", side + "_DB_USER", side + "_DB_PASSWORD"), requested);
      assertFalse(settings.toString().contains("secret"), "toString 不得输出口令");
      assertFalse(settings.toString().contains(values.get(side + "_DB_URL")), "toString 不得输出连接串");
    }
  }

  @Test
  void partialConfigurationFailsClosedNamingOnlyMissingKeys() {
    Map<String, String> partial =
        Map.of(
            "FORMAL_DB_URL", "jdbc:postgresql://localhost:5432/formal",
            "FORMAL_DB_PASSWORD", "top-secret-password");
    IllegalStateException e =
        assertThrows(
            IllegalStateException.class, () -> DatabaseSettings.resolve("FORMAL", partial::get));
    assertTrue(e.getMessage().contains("FORMAL_DB_USER"), e.getMessage());
    assertTrue(e.getMessage().contains("FORMAL_DB_URL"), e.getMessage());
    assertFalse(e.getMessage().contains("top-secret-password"), e.getMessage());
    assertFalse(e.getMessage().contains("jdbc:postgresql"), e.getMessage());

    IllegalStateException passwordOnly =
        assertThrows(
            IllegalStateException.class,
            () ->
                DatabaseSettings.resolve(
                    "TEACHING", k -> "TEACHING_DB_PASSWORD".equals(k) ? "secret" : null));
    assertTrue(passwordOnly.getMessage().contains("TEACHING_DB_URL"), passwordOnly.getMessage());
    assertTrue(passwordOnly.getMessage().contains("TEACHING_DB_USER"), passwordOnly.getMessage());
    assertFalse(passwordOnly.getMessage().contains("secret"), passwordOnly.getMessage());
  }

  @Test
  void migrationCatalogSeparatesSidesAndRejectsUnknownSide() {
    List<MigrationCatalog.Script> formal = MigrationCatalog.scriptsFor("FORMAL");
    List<MigrationCatalog.Script> teaching = MigrationCatalog.scriptsFor(" formal ");
    assertEquals(formal, teaching);
    assertEquals(2, formal.size());
    assertEquals("db/migration/formal/V1__formal_core.sql", formal.get(0).resource());
    MigrationCatalog.Script teachingScript = MigrationCatalog.scriptsFor("TEACHING").get(0);
    assertEquals("db/migration/teaching/V1__teaching_core.sql", teachingScript.resource());
    assertEquals(4, MigrationCatalog.scriptsFor("TEACHING").size());
    assertEquals(
        "db/migration/teaching/V4__teaching_comparison_versions.sql",
        MigrationCatalog.scriptsFor("TEACHING").get(3).resource());
    assertTrue(formal.get(0).checksum().matches("^[0-9a-f]{64}$"));
    assertTrue(teachingScript.checksum().matches("^[0-9a-f]{64}$"));
    assertFalse(formal.get(0).checksum().equals(teachingScript.checksum()));
    assertThrows(IllegalArgumentException.class, () -> MigrationCatalog.scriptsFor("BOTH"));
    assertThrows(IllegalArgumentException.class, () -> MigrationCatalog.scriptsFor("  "));
  }
}
