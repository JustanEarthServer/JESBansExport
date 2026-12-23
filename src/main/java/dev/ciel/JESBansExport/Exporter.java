package dev.ciel.JESBansExport;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import litebans.api.Database;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

class Exporter {

    record Result(String msg, int rows, int players, String error) {}

    private static class Punishment {
        char kind;
        long id, time, until;
        String uuid, reason, status;
    }

    private static final Pattern UUID_RE = Pattern.compile("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final Map<Character, String> TABLES = Map.of('b', "{bans}", 'm', "{mutes}", 'w', "{warnings}", 'k', "{kicks}");

    volatile Path out;
    volatile ReasonRules rules;
    volatile boolean stopping;

    private final Logger log;
    private final ReentrantLock lock = new ReentrantLock();
    private boolean warned;

    Exporter(Logger log) {
        this.log = log;
    }

    Result export() {
        if (!lock.tryLock()) return new Result("busy", 0, 0, "");
        try {
            Result res = build();
            if (res.rows == 0) {
                warnOnce("0 punishments to export, keeping the old file");
            } else if (warned) {
                warned = false;
                log.info("export works again");
            }
            return res;
        } catch (Exception | LinkageError err) {
            // sql messages can carry the host, the query or a reason, so only the code gets out
            String code = err instanceof SQLException sql ? "sql " + sql.getSQLState() + "/" + sql.getErrorCode() : err.getClass().getSimpleName();
            warnOnce("export failed (" + code + "), keeping the old file");
            return new Result("failed", 0, 0, code);
        } finally {
            lock.unlock();
        }
    }

    private void warnOnce(String msg) {
        if (warned || stopping) return;
        warned = true;
        log.warning(msg);
    }

    private Result build() throws SQLException, IOException {
        Set<String> staff = new HashSet<>(), staffIds = findStaff(staff);
        Map<String, String> nameOf = new HashMap<>();
        // oldest first, so the newest name is the one that stays in the map
        try (PreparedStatement st = Database.get().prepareStatement("SELECT uuid, name, MAX(date) AS seen FROM {history}"
                + " WHERE uuid IS NOT NULL AND name IS NOT NULL GROUP BY uuid, name ORDER BY seen, name");
             ResultSet rs = st.executeQuery()) {
            while (rs.next()) {
                String id = rs.getString("uuid").toLowerCase(Locale.ROOT), name = rs.getString("name");
                nameOf.put(id, name);
                if (staffIds.contains(id)) staff.add(name);
            }
        }

        ReasonFilter filter = new ReasonFilter(staff);
        List<Punishment> found = new ArrayList<>();
        ReasonRules rules = this.rules;
        for (char kind : TABLES.keySet()) read(kind, filter, rules, found);
        if (found.isEmpty()) return new Result("empty", 0, 0, "");

        // players are numbered oldest first so a new ban doesnt renumber everybody
        found.sort(Comparator.<Punishment>comparingLong(p -> p.time).thenComparing(p -> p.kind).thenComparing(p -> p.id));
        Map<String, Integer> nr = new LinkedHashMap<>();
        for (Punishment p : found) nr.putIfAbsent(p.uuid, nr.size());

        String players = nr.keySet().stream().map(id -> {
            String name = nameOf.get(id);
            return GSON.toJson(List.of(id, name == null || name.isEmpty() ? "Unknown" : name));
        }).collect(Collectors.joining(",\n"));

        StringJoiner rows = new StringJoiner(",\n");
        for (Punishment p : found.reversed())
            rows.add(GSON.toJson(new Object[]{p.kind, p.id, nr.get(p.uuid), p.reason, p.time, p.until, p.status}));

        boolean changed = swapIn("{\"players\":[\n" + players + "\n],\"rows\":[\n" + rows + "\n]}\n");
        return new Result(changed ? "written" : "unchanged", found.size(), nr.size(), "");
    }

    // silent ones count here too, their staff can still be named in someone elses reason
    private Set<String> findStaff(Set<String> names) throws SQLException {
        Set<String> ids = new HashSet<>();
        for (String table : TABLES.values()) {
            for (String by : table.equals("{kicks}") ? List.of("banned_by") : List.of("banned_by", "removed_by")) {
                try (PreparedStatement st = Database.get().prepareStatement("SELECT DISTINCT " + by + "_uuid AS id, " + by + "_name AS name FROM " + table);
                     ResultSet rs = st.executeQuery()) {
                    while (rs.next()) {
                        String id = rs.getString("id"), name = rs.getString("name");
                        if (id != null) ids.add(id.toLowerCase(Locale.ROOT));
                        if (name != null) names.add(name);
                    }
                }
            }
        }
        return ids;
    }

    private void read(char kind, ReasonFilter filter, ReasonRules rules, List<Punishment> found) throws SQLException {
        String until = "0", status = "''";
        if (kind != 'k') {
            until = "until";
            // litebans only flips active when the player joins again, so plain expiry is left to the page
            status = "CASE WHEN removed_by_name IS NOT NULL AND removed_by_name NOT IN ('', '#expired') THEN 'r'"
                    + " WHEN active + 0 = 0 AND (until <= 0 OR until > UNIX_TIMESTAMP() * 1000) THEN " + (kind == 'w' ? "'x'" : "'r'")
                    + " ELSE 'a' END";
        }
        String sql = "SELECT id, uuid, reason, time, " + until + " AS ends, " + status + " AS status FROM " + TABLES.get(kind) + " WHERE silent + 0 = 0";
        try (PreparedStatement st = Database.get().prepareStatement(sql); ResultSet rs = st.executeQuery()) {
            while (rs.next()) {
                String uuid = rs.getString("uuid");
                // ip only bans have #offline# or nothing here
                if (uuid == null || !UUID_RE.matcher(uuid = uuid.toLowerCase(Locale.ROOT)).matches()) continue;
                String reason = rules.apply(filter.clean(rs.getString("reason")));
                if (reason == null) continue;
                Punishment p = new Punishment();
                p.kind = kind;
                p.id = rs.getLong("id");
                p.uuid = uuid;
                p.reason = reason;
                p.time = rs.getLong("time");
                p.until = Math.max(0, rs.getLong("ends"));
                p.status = rs.getString("status");
                found.add(p);
            }
        }
    }

    private boolean swapIn(String json) throws IOException {
        Path file = out;
        byte[] fresh = json.getBytes(StandardCharsets.UTF_8);
        if (Files.exists(file) && Arrays.equals(Files.readAllBytes(file), fresh)) return false;

        Files.createDirectories(file.getParent());
        // has to sit in the same folder, an atomic move cant cross disks
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            Files.write(tmp, fresh);
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
        return true;
    }
}
