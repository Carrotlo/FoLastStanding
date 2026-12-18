package me.foesio.foLastStanding;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.bukkit.plugin.java.JavaPlugin;

public final class LastStandingDatabase implements AutoCloseable {

    private final JavaPlugin plugin;
    private final File file;
    private Connection connection;

    public LastStandingDatabase(JavaPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "userdata.db");
    }

    public synchronized void open() throws SQLException, ClassNotFoundException {
        Class.forName("org.sqlite.JDBC");
        if (!plugin.getDataFolder().exists() && !plugin.getDataFolder().mkdirs()) {
            throw new SQLException("Could not create plugin data folder");
        }
        connection = DriverManager.getConnection("jdbc:sqlite:" + file.getAbsolutePath());
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA journal_mode=WAL");
            statement.execute("PRAGMA synchronous=FULL");
            statement.execute("PRAGMA busy_timeout=5000");
            statement.execute("PRAGMA foreign_keys=ON");
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS event_runs (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        scheduled_date TEXT NOT NULL,
                        world TEXT NOT NULL,
                        participant_count INTEGER NOT NULL,
                        started_at INTEGER NOT NULL,
                        ended_at INTEGER NOT NULL DEFAULT 0,
                        status TEXT NOT NULL,
                        winner_uuid TEXT,
                        winner_name TEXT,
                        cancel_reason TEXT NOT NULL DEFAULT ''
                    )
                    """);
            ensureColumn(statement, "event_runs", "cancel_reason", "TEXT NOT NULL DEFAULT ''");
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS event_participants (
                        event_id INTEGER NOT NULL,
                        uuid TEXT NOT NULL,
                        name TEXT NOT NULL,
                        joined_at INTEGER NOT NULL,
                        eliminated_at INTEGER NOT NULL DEFAULT 0,
                        placement INTEGER NOT NULL DEFAULT 0,
                        elimination_reason TEXT NOT NULL DEFAULT '',
                        PRIMARY KEY (event_id, uuid),
                        FOREIGN KEY (event_id) REFERENCES event_runs(id) ON DELETE CASCADE
                    )
                    """);
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS event_rewards (
                        event_id INTEGER NOT NULL,
                        placement INTEGER NOT NULL,
                        uuid TEXT NOT NULL,
                        command TEXT NOT NULL,
                        success INTEGER NOT NULL,
                        error TEXT NOT NULL DEFAULT '',
                        executed_at INTEGER NOT NULL,
                        PRIMARY KEY (event_id, placement, uuid, command),
                        FOREIGN KEY (event_id) REFERENCES event_runs(id) ON DELETE CASCADE
                    )
                    """);
            statement.execute("CREATE INDEX IF NOT EXISTS idx_event_runs_date ON event_runs(scheduled_date)");
            statement.execute("CREATE INDEX IF NOT EXISTS idx_event_participants_uuid ON event_participants(uuid)");
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS pending_inventory_restores (
                        uuid TEXT PRIMARY KEY,
                        snapshot TEXT NOT NULL,
                        saved_at INTEGER NOT NULL
                    )
                    """);
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS pending_kit_rewards (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        uuid TEXT NOT NULL,
                        player_name TEXT NOT NULL,
                        event_id INTEGER NOT NULL,
                        placement INTEGER NOT NULL,
                        command TEXT NOT NULL
                    )
                    """);
            statement.execute("CREATE INDEX IF NOT EXISTS idx_pending_kit_rewards_uuid ON pending_kit_rewards(uuid)");
        }
    }

    public synchronized void saveInventoryRestore(UUID uuid, String snapshot) throws SQLException {
        ensureOpen();
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO pending_inventory_restores(uuid, snapshot, saved_at) VALUES (?, ?, ?)")) {
            statement.setString(1, uuid.toString());
            statement.setString(2, snapshot);
            statement.setLong(3, Instant.now().toEpochMilli());
            statement.executeUpdate();
        }
    }

    public synchronized String loadInventoryRestore(UUID uuid) throws SQLException {
        ensureOpen();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT snapshot FROM pending_inventory_restores WHERE uuid = ?")) {
            statement.setString(1, uuid.toString());
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getString(1) : null;
            }
        }
    }

    public synchronized void deleteInventoryRestore(UUID uuid) throws SQLException {
        ensureOpen();
        try (PreparedStatement statement = connection.prepareStatement(
                "DELETE FROM pending_inventory_restores WHERE uuid = ?")) {
            statement.setString(1, uuid.toString());
            statement.executeUpdate();
        }
    }

    public synchronized void queueKitReward(UUID uuid, String playerName, long eventId,
                                            int placement, String command) throws SQLException {
        ensureOpen();
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO pending_kit_rewards(uuid, player_name, event_id, placement, command) VALUES (?, ?, ?, ?, ?)")) {
            statement.setString(1, uuid.toString());
            statement.setString(2, playerName);
            statement.setLong(3, eventId);
            statement.setInt(4, placement);
            statement.setString(5, command);
            statement.executeUpdate();
        }
    }

    public synchronized boolean hasPendingKitRewards(UUID uuid) throws SQLException {
        ensureOpen();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT 1 FROM pending_kit_rewards WHERE uuid = ? LIMIT 1")) {
            statement.setString(1, uuid.toString());
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    public synchronized java.util.List<PendingKitReward> pendingKitRewards(UUID uuid) throws SQLException {
        ensureOpen();
        java.util.List<PendingKitReward> rewards = new java.util.ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT id, player_name, event_id, placement, command FROM pending_kit_rewards WHERE uuid = ? ORDER BY id")) {
            statement.setString(1, uuid.toString());
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    rewards.add(new PendingKitReward(result.getLong(1), result.getString(2), result.getLong(3),
                            result.getInt(4), result.getString(5)));
                }
            }
        }
        return java.util.List.copyOf(rewards);
    }

    public synchronized void deletePendingKitReward(long id) throws SQLException {
        ensureOpen();
        try (PreparedStatement statement = connection.prepareStatement("DELETE FROM pending_kit_rewards WHERE id = ?")) {
            statement.setLong(1, id);
            statement.executeUpdate();
        }
    }

    public record PendingKitReward(long id, String playerName, long eventId, int placement, String command) { }

    public synchronized long createRun(LocalDate scheduledDate, String world, int participantCount) throws SQLException {
        ensureOpen();
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO event_runs(scheduled_date, world, participant_count, started_at, status) VALUES (?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            statement.setString(1, scheduledDate.toString());
            statement.setString(2, world);
            statement.setInt(3, participantCount);
            statement.setLong(4, Instant.now().toEpochMilli());
            statement.setString(5, "ACTIVE");
            statement.executeUpdate();
            try (ResultSet keys = statement.getGeneratedKeys()) {
                if (!keys.next()) {
                    throw new SQLException("SQLite did not return an event id");
                }
                return keys.getLong(1);
            }
        }
    }

    public synchronized void recordParticipant(long eventId, UUID uuid, String name) throws SQLException {
        ensureOpen();
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT OR REPLACE INTO event_participants(event_id, uuid, name, joined_at) VALUES (?, ?, ?, ?)")) {
            statement.setLong(1, eventId);
            statement.setString(2, uuid.toString());
            statement.setString(3, name);
            statement.setLong(4, Instant.now().toEpochMilli());
            statement.executeUpdate();
        }
    }

    public synchronized void recordElimination(long eventId, UUID uuid, String name, int placement, String reason) throws SQLException {
        ensureOpen();
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE event_participants
                SET name = ?, eliminated_at = ?, placement = ?, elimination_reason = ?
                WHERE event_id = ? AND uuid = ?
                """)) {
            statement.setString(1, name);
            statement.setLong(2, Instant.now().toEpochMilli());
            statement.setInt(3, placement);
            statement.setString(4, reason == null ? "" : reason);
            statement.setLong(5, eventId);
            statement.setString(6, uuid.toString());
            statement.executeUpdate();
        }
    }

    public synchronized void recordPlacement(long eventId, UUID uuid, String name, int placement) throws SQLException {
        ensureOpen();
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE event_participants
                SET name = ?, placement = ?
                WHERE event_id = ? AND uuid = ?
                """)) {
            statement.setString(1, name);
            statement.setInt(2, placement);
            statement.setLong(3, eventId);
            statement.setString(4, uuid.toString());
            statement.executeUpdate();
        }
    }

    public synchronized void finishRun(long eventId, String status, UUID winnerUuid, String winnerName) throws SQLException {
        ensureOpen();
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE event_runs
                SET ended_at = ?, status = ?, winner_uuid = ?, winner_name = ?
                WHERE id = ?
                """)) {
            statement.setLong(1, Instant.now().toEpochMilli());
            statement.setString(2, status);
            statement.setString(3, winnerUuid == null ? null : winnerUuid.toString());
            statement.setString(4, winnerName);
            statement.setLong(5, eventId);
            statement.executeUpdate();
        }
    }

    public synchronized void recordReward(long eventId, int placement, UUID uuid, String command,
                                           boolean success, String error) throws SQLException {
        ensureOpen();
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT OR REPLACE INTO event_rewards(event_id, placement, uuid, command, success, error, executed_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setLong(1, eventId);
            statement.setInt(2, placement);
            statement.setString(3, uuid.toString());
            statement.setString(4, command);
            statement.setBoolean(5, success);
            statement.setString(6, error == null ? "" : error);
            statement.setLong(7, Instant.now().toEpochMilli());
            statement.executeUpdate();
        }
    }

    public synchronized void recordCancelled(LocalDate date, String world, int participantCount, String reason) throws SQLException {
        ensureOpen();
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO event_runs(scheduled_date, world, participant_count, started_at, ended_at, status, cancel_reason) VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            long now = Instant.now().toEpochMilli();
            statement.setString(1, date.toString());
            statement.setString(2, world);
            statement.setInt(3, participantCount);
            statement.setLong(4, now);
            statement.setLong(5, now);
            statement.setString(6, "CANCELLED");
            statement.setString(7, reason == null ? "" : reason);
            statement.executeUpdate();
        }
    }

    private void ensureColumn(Statement statement, String table, String column, String definition) throws SQLException {
        try (ResultSet result = statement.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (result.next()) {
                if (column.equalsIgnoreCase(result.getString("name"))) {
                    return;
                }
            }
        }
        statement.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
    }

    private void ensureOpen() throws SQLException {
        if (connection == null || connection.isClosed()) {
            throw new SQLException("SQLite database is not open");
        }
    }

    @Override
    public synchronized void close() {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (SQLException exception) {
            plugin.getLogger().warning("Could not close userdata.db: " + exception.getMessage());
        } finally {
            connection = null;
        }
    }
}
