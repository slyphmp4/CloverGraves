package com.slyph.clovergraves.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class MySqlGraveStorageTest {
    @Test
    @EnabledIfEnvironmentVariable(named = "CLOVERGRAVES_MYSQL_PORT", matches = "[0-9]+")
    void mysqlPoolSupportsTlsRetentionAndTransactionalRestore() throws SQLException {
        int port = Integer.parseInt(System.getenv("CLOVERGRAVES_MYSQL_PORT"));
        var config = new JdbcConfig(JdbcConfig.Type.MYSQL,
                "jdbc:mysql://127.0.0.1:" + port + "/graves?sslMode=REQUIRED&allowPublicKeyRetrieval=false"
                        + "&connectTimeout=5000&socketTimeout=10000&serverTimezone=UTC",
                "clover", System.getenv("MYSQL_PASSWORD"), "cg_test_");
        SqlGraveStorage storage = new SqlGraveStorage(config, true, 2, 14);
        try {
            storage.init();
            storage.init();
            try (var connection = config.open(); var statement = connection.createStatement();
                 var result = statement.executeQuery("SHOW STATUS LIKE 'Ssl_version'")) {
                assertTrue(result.next());
                assertTrue(result.getString(2).startsWith("TLS"));
            }
            UUID owner = UUID.randomUUID();
            GraveRecord grave = new GraveRecord(-1, owner, "Test", "world;0;64;0;0;0",
                    new byte[]{1, 2, 3}, 1, 160, 1, null, null);
            var ids = storage.saveAll(List.of(grave, grave, grave));
            assertEquals(3, ids.size());
            for (long id : ids) storage.remove(id, EndReason.EXPIRED, grave.withId(id));
            var history = storage.history(owner, 5);
            assertEquals(2, history.size());
            GraveRecord entry = history.getFirst();
            long live = storage.restore(entry, 500);
            assertTrue(live > 0);
            assertEquals(-1, storage.restore(entry, 501));
            assertEquals(1, storage.loadAll().size());
            storage.rollbackRestore(entry, live, 500);
            assertTrue(storage.loadAll().isEmpty());
            assertFalse(storage.historyEntry(entry.id()).orElseThrow().restored());
        } finally {
            storage.close();
        }
    }
}
