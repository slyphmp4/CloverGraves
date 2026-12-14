package com.slyph.clovergraves.storage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SqlGraveStorageTest {
    private String jdbcUrl;
    private SqlGraveStorage storage;

    @BeforeEach
    void setUp() {
        jdbcUrl = "jdbc:h2:mem:clovergraves-test-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        JdbcConfig config = new JdbcConfig(JdbcConfig.Type.H2, jdbcUrl, "", "", "axgraves_");
        storage = new SqlGraveStorage(config, this::openConnection, true, 2, 30);
        storage.init();
    }

    @AfterEach
    void tearDown() {
        storage.close();
    }

    private Connection openConnection() {
        try {
            return DriverManager.getConnection(jdbcUrl);
        } catch (SQLException ex) {
            throw new RuntimeException(ex);
        }
    }

    private GraveRecord newRecord(UUID owner) {
        return new GraveRecord(-1, owner, "Steve", "world;0.0;64.0;0.0;0.0;0.0",
                new byte[]{1, 2, 3}, 3465, 42, System.currentTimeMillis(), null, null);
    }

    @Test
    void savingANewRecordAssignsAnIdAndReloadsIt() {
        UUID owner = UUID.randomUUID();
        long id = storage.save(newRecord(owner));
        assertTrue(id > 0);
        List<GraveRecord> all = storage.loadAll();
        assertEquals(1, all.size());
        assertEquals(owner, all.getFirst().owner());
        assertEquals(42, all.getFirst().storedXP());
    }

    @Test
    void savingWithAnExistingIdUpdatesInPlace() {
        UUID owner = UUID.randomUUID();
        long id = storage.save(newRecord(owner));
        GraveRecord updated = new GraveRecord(id, owner, "Steve", "world;1.0;65.0;1.0;0.0;0.0",
                new byte[]{9}, 3465, 99, System.currentTimeMillis(), null, null);
        assertEquals(id, storage.save(updated));
        List<GraveRecord> all = storage.loadAll();
        assertEquals(1, all.size());
        assertEquals(99, all.getFirst().storedXP());
    }

    @Test
    void batchSaveHandlesOneThousandRecordsAndUpdatesThemInPlace() {
        UUID owner = UUID.randomUUID();
        List<GraveRecord> initial = new ArrayList<>();
        for (int i = 0; i < 1_000; i++) {
            initial.add(new GraveRecord(
                    -1,
                    owner,
                    "Player-" + i,
                    "world;" + i + ";64.0;0.0;0.0;0.0",
                    new byte[]{(byte) i},
                    3465,
                    i,
                    1_000L + i,
                    null,
                    null
            ));
        }

        List<Long> ids = storage.saveAll(initial);
        assertEquals(1_000, ids.size());
        assertTrue(ids.stream().allMatch(id -> id > 0));
        assertEquals(1_000, storage.loadAll().size());

        List<GraveRecord> updates = new ArrayList<>();
        for (int i = 0; i < initial.size(); i++) {
            GraveRecord record = initial.get(i);
            updates.add(new GraveRecord(
                    ids.get(i),
                    record.owner(),
                    record.ownerName(),
                    record.location(),
                    new byte[]{(byte) (i + 1)},
                    record.dataVersion(),
                    10_000 + i,
                    record.createdAt(),
                    null,
                    null
            ));
        }

        assertEquals(ids, storage.saveAll(updates));
        List<GraveRecord> reloaded = storage.loadAll();
        assertEquals(1_000, reloaded.size());
        assertEquals(10_000, reloaded.getFirst().storedXP());
        assertEquals(10_999, reloaded.getLast().storedXP());
    }

    @Test
    void removingALiveGraveDeletesItAndArchivesToHistory() {
        UUID owner = UUID.randomUUID();
        long id = storage.save(newRecord(owner));
        storage.remove(id, EndReason.LOOTED);
        assertTrue(storage.loadAll().isEmpty());
        List<GraveRecord> history = storage.history(owner, 10);
        assertEquals(1, history.size());
        assertEquals(EndReason.LOOTED, history.getFirst().endReason());
        assertFalse(history.getFirst().restored());
    }

    @Test
    void claimForRestoreIsAtomicPerEntry() {
        UUID owner = UUID.randomUUID();
        long id = storage.save(newRecord(owner));
        storage.remove(id, EndReason.EXPIRED);
        long historyId = storage.history(owner, 1).getFirst().id();
        assertTrue(storage.claimForRestore(historyId));
        assertFalse(storage.claimForRestore(historyId));
        Optional<GraveRecord> entry = storage.historyEntry(historyId);
        assertTrue(entry.isPresent());
        assertTrue(entry.get().restored());
    }

    @Test
    void historyRetentionKeepsOnlyTheConfiguredCountPerPlayer() {
        UUID owner = UUID.randomUUID();
        for (int i = 0; i < 4; i++) {
            long id = storage.save(newRecord(owner));
            storage.remove(id, EndReason.EXPIRED);
        }
        assertEquals(2, storage.history(owner, 100).size());
    }

    @Test
    void historyIsIsolatedPerOwner() {
        UUID ownerA = UUID.randomUUID();
        UUID ownerB = UUID.randomUUID();
        long idA = storage.save(newRecord(ownerA));
        storage.remove(idA, EndReason.EXPIRED);
        assertEquals(1, storage.history(ownerA, 10).size());
        assertTrue(storage.history(ownerB, 10).isEmpty());
    }

    @Test
    void failedArchiveRollsBackAndReportsFailureForRetry() throws Exception {
        long id = storage.save(newRecord(UUID.randomUUID()));
        try (Connection connection = openConnection(); var statement = connection.createStatement()) {
            statement.executeUpdate("DROP TABLE axgraves_grave_history");
        }
        assertThrows(IllegalStateException.class, () -> storage.remove(id, EndReason.LOOTED));
        assertEquals(id, storage.loadAll().getFirst().id());
        storage.init();
        storage.remove(id, EndReason.LOOTED);
        assertTrue(storage.loadAll().isEmpty());
    }

    @Test
    void failedLoadIsNotReportedAsAnEmptyDatabase() throws Exception {
        try (Connection connection = openConnection(); var statement = connection.createStatement()) {
            statement.executeUpdate("DROP TABLE axgraves_graves");
        }
        assertThrows(IllegalStateException.class, storage::loadAll);
    }

    @Test
    void failedRestoreCanReleaseItsClaimAndBeRetried() {
        UUID owner = UUID.randomUUID();
        storage.remove(storage.save(newRecord(owner)), EndReason.EXPIRED);
        long historyId = storage.history(owner, 1).getFirst().id();
        assertTrue(storage.claimForRestore(historyId));
        storage.releaseRestoreClaim(historyId);
        assertFalse(storage.historyEntry(historyId).orElseThrow().restored());
        assertTrue(storage.claimForRestore(historyId));
        assertFalse(storage.claimForRestore(historyId));
    }

    @Test
    void onlyTheLastUnissuedContentsCanBeRestored() {
        UUID owner = UUID.randomUUID();
        long id = storage.save(newRecord(owner));
        GraveRecord last = new GraveRecord(id, owner, "Steve", "world;0;64;0;0;0", new byte[]{9},
                5000, 0, 0, null, null);
        storage.remove(id, EndReason.EXPIRED, last);
        GraveRecord entry = storage.history(owner, 1).getFirst();
        assertArrayEquals(last.items(), entry.items());
        assertEquals(0, entry.storedXP());
        assertEquals(5000, entry.dataVersion());
        long restoredId = storage.restore(entry, 500);
        assertTrue(restoredId > 0);
        assertEquals(-1, storage.restore(entry, 501));
        var live = storage.loadAll().getFirst();
        assertEquals(500, live.createdAt());
        assertArrayEquals(last.items(), live.items());
        assertEquals(0, live.storedXP());
        storage.rollbackRestore(entry, restoredId, 501);
        assertTrue(storage.historyEntry(entry.id()).orElseThrow().restored());
        storage.rollbackRestore(entry, restoredId, 500);
        assertFalse(storage.historyEntry(entry.id()).orElseThrow().restored());
        assertTrue(storage.loadAll().isEmpty());
    }

    @Test
    void lootedLegacyRowsAreNeverClaimed() {
        UUID owner = UUID.randomUUID();
        storage.remove(storage.save(newRecord(owner)), EndReason.LOOTED);
        GraveRecord entry = storage.history(owner, 1).getFirst();
        assertFalse(storage.claimForRestore(entry.id()));
        assertEquals(-1, storage.restore(entry, 500));
        assertTrue(storage.loadAll().isEmpty());
    }

    @Test
    void failedInsertReleasesClaimInSameTransaction() throws SQLException {
        UUID owner = UUID.randomUUID();
        storage.remove(storage.save(newRecord(owner)), EndReason.REMOVED);
        GraveRecord entry = storage.history(owner, 1).getFirst();
        try (Connection connection = openConnection(); var st = connection.createStatement()) {
            st.executeUpdate("ALTER TABLE axgraves_graves ADD CONSTRAINT positive_time CHECK (created_at > 0)");
        }
        assertThrows(IllegalStateException.class, () -> storage.restore(entry, -1));
        assertFalse(storage.historyEntry(entry.id()).orElseThrow().restored());
        assertTrue(storage.loadAll().isEmpty());
        assertTrue(storage.restore(entry, 500) > 0);
    }

    @Test
    void simultaneousRestoresCreateExactlyOneGrave() throws Exception {
        UUID owner = UUID.randomUUID();
        storage.remove(storage.save(newRecord(owner)), EndReason.EXPIRED);
        GraveRecord entry = storage.history(owner, 1).getFirst();
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> { start.await(); return storage.restore(entry, 100); });
            var b = pool.submit(() -> { start.await(); return storage.restore(entry, 101); });
            start.countDown();
            assertTrue((a.get(5, TimeUnit.SECONDS) > 0) ^ (b.get(5, TimeUnit.SECONDS) > 0));
        }
        assertEquals(1, storage.loadAll().size());
        assertTrue(storage.historyEntry(entry.id()).orElseThrow().restored());
    }

    @Test
    void offlineNameLookupIsCaseInsensitiveAndRequiresUniqueOwner() {
        UUID owner = UUID.randomUUID();
        storage.remove(storage.save(newRecord(owner)), EndReason.EXPIRED);
        assertEquals(Optional.of(owner), storage.historyOwner("sTEVE"));
        assertTrue(storage.historyOwner("unknown").isEmpty());
        storage.remove(storage.save(newRecord(UUID.randomUUID())), EndReason.EXPIRED);
        assertTrue(storage.historyOwner("Steve").isEmpty());
    }
}
