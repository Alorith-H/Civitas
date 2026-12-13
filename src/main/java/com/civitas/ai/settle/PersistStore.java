package com.civitas.ai.settle;

import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.ControlMode;
import com.civitas.ai.core.LedgerEntry;
import com.civitas.ai.core.SchemaVersion;
import com.civitas.ai.core.UnsupportedSchemaVersionException;
import com.civitas.ai.core.VersionedDocument;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Versioned snapshot store for authoritative settlement records.
 *
 * <p>Only active tasks, leases, reservations, custody obligations, unsettled
 * intents, cooldowns, custody contents and the world version are persisted.
 * The ordinary diagnostic ledger ring is deliberately excluded so the save
 * does not grow without bound.</p>
 */
public final class PersistStore {
    private static final String FORMAT = "settle-snapshot-v1";

    public String save(WorldTransactionService service) {
        if (service == null) {
            throw new IllegalArgumentException("service must not be null");
        }
        return VersionedDocument.ofCurrent(serialize(service.persistState())).write();
    }

    public WorldTransactionService.LoadReport load(WorldTransactionService service, String text) {
        if (service == null) {
            throw new IllegalArgumentException("service must not be null");
        }
        // VersionedDocument.read validates the schema before this method can
        // touch any authoritative state. Unknown/newer versions are rejected.
        VersionedDocument document = VersionedDocument.read(text);
        if (document.version().compareTo(SchemaVersion.CURRENT) != 0) {
            throw new UnsupportedSchemaVersionException(document.version().toToken(),
                    SchemaVersion.CURRENT);
        }
        WorldTransactionService.PersistedState state = parse(document.payload());
        return service.restoreState(state);
    }

    private String serialize(WorldTransactionService.PersistedState state) {
        StringBuilder out = new StringBuilder();
        line(out, "FORMAT", FORMAT);
        line(out, "WORLD", Long.toString(state.worldVersion()));
        line(out, "CLOCK", Long.toString(state.clockTick()));
        for (TaskSummary task : state.tasks()) {
            line(out, "TASK", enc(task.taskId()), enc(task.citizenId()),
                    task.status().name(), Long.toString(task.claimEpoch()),
                    Long.toString(task.taskRevision()), Long.toString(task.leaseExpireTick()),
                    enc(task.note()));
        }
        for (ClaimToken token : state.leases()) {
            line(out, "LEASE", enc(token.taskId()), enc(token.citizenId()),
                    Long.toString(token.claimEpoch()), Long.toString(token.taskRevision()),
                    Long.toString(token.leaseExpireTick()), token.ownerSystem().name());
        }
        for (String citizen : state.loadedCitizens()) {
            line(out, "CITIZEN", enc(citizen));
        }
        for (Reservation reservation : state.reservations()) {
            line(out, "RES", enc(reservation.reservationId()), enc(reservation.taskId()),
                    enc(reservation.containerId()), enc(reservation.itemId()),
                    Integer.toString(reservation.count()),
                    Long.toString(reservation.claimEpoch()),
                    Long.toString(reservation.taskRevision()),
                    Long.toString(reservation.leaseExpireTick()),
                    Long.toString(reservation.createdTick()),
                    reservation.status().name(), enc(reservation.note()));
        }
        for (DepositObligation obligation : state.obligations()) {
            line(out, "DEP", enc(obligation.obligationId()), enc(obligation.taskId()),
                    enc(obligation.itemId()), Integer.toString(obligation.count()),
                    enc(obligation.targetId()), Long.toString(obligation.createdTick()),
                    obligation.status().name(), enc(obligation.note()));
        }
        for (UnsettledIntent intent : state.unsettledIntents()) {
            line(out, "INTENT", enc(intent.operationId()), enc(intent.taskId()),
                    enc(intent.type()), enc(intent.source()), enc(intent.destination()),
                    enc(intent.itemId()), Integer.toString(intent.count()),
                    Long.toString(intent.tick()), enc(intent.reason()),
                    enc(intent.expected()), intent.phase().name());
        }
        for (FailureCooldownRecord cooldown : state.cooldowns()) {
            line(out, "COOLDOWN", enc(cooldown.key()), enc(cooldown.targetKey()),
                    enc(cooldown.reason()), Long.toString(cooldown.worldVersion()),
                    Integer.toString(cooldown.failures()), Long.toString(cooldown.untilTick()));
        }
        for (WorldTransactionService.PendingUnload pending : state.pendingUnloads()) {
            line(out, "UNLOAD", enc(pending.token().taskId()),
                    enc(pending.token().citizenId()),
                    Long.toString(pending.token().claimEpoch()),
                    Long.toString(pending.token().taskRevision()),
                    Long.toString(pending.token().leaseExpireTick()),
                    pending.token().ownerSystem().name(),
                    Long.toString(pending.unloadedAt()),
                    Long.toString(pending.deadline()),
                    Boolean.toString(pending.reloaded()));
        }
        for (TransactionResult result : state.recentResults()) {
            line(out, "RESULT", enc(result.operationId()), enc(result.taskId()),
                    result.status().name(), result.phase().name(), enc(result.detail()),
                    enc(result.recoveryId()));
            for (LedgerEntry entry : result.ledgerEntries()) {
                line(out, "RENTRY", enc(result.operationId()), enc(entry.operationId()),
                        Long.toString(entry.tick()), enc(entry.taskId()),
                        entry.action().name(), enc(entry.source()), enc(entry.destination()),
                        enc(entry.itemId()), Integer.toString(entry.count()),
                        enc(entry.reason()));
            }
        }
        for (Map.Entry<String, Integer> entry : state.custody().entrySet()) {
            line(out, "CUSTODY", enc(entry.getKey()), Integer.toString(entry.getValue()));
        }
        return out.toString();
    }

    private WorldTransactionService.PersistedState parse(String payload) {
        long worldVersion = 0L;
        long clockTick = 0L;
        boolean formatSeen = false;
        List<TaskSummary> tasks = new ArrayList<>();
        List<ClaimToken> leases = new ArrayList<>();
        List<String> citizens = new ArrayList<>();
        List<Reservation> reservations = new ArrayList<>();
        List<DepositObligation> obligations = new ArrayList<>();
        List<UnsettledIntent> intents = new ArrayList<>();
        List<FailureCooldownRecord> cooldowns = new ArrayList<>();
        List<WorldTransactionService.PendingUnload> pendingUnloads = new ArrayList<>();
        Map<String, ResultHeader> resultHeaders = new LinkedHashMap<>();
        Map<String, List<LedgerEntry>> resultEntries = new LinkedHashMap<>();
        Map<String, Integer> custody = new LinkedHashMap<>();

        for (String rawLine : payload.split("\n", -1)) {
            if (rawLine.isEmpty()) {
                continue;
            }
            String[] fields = rawLine.split("\\|", -1);
            switch (fields[0]) {
                case "FORMAT" -> {
                    requireFields(fields, 2, rawLine);
                    if (!FORMAT.equals(fields[1])) {
                        throw new IllegalArgumentException("unsupported snapshot format: "
                                + fields[1]);
                    }
                    formatSeen = true;
                }
                case "WORLD" -> {
                    requireFields(fields, 2, rawLine);
                    worldVersion = parseLong(fields[1], "worldVersion");
                }
                case "CLOCK" -> {
                    requireFields(fields, 2, rawLine);
                    clockTick = parseLong(fields[1], "clockTick");
                }
                case "TASK" -> {
                    requireFields(fields, 8, rawLine);
                    tasks.add(new TaskSummary(dec(fields[1]), dec(fields[2]),
                            TaskSummary.Status.valueOf(fields[3]), parseLong(fields[4], "epoch"),
                            parseLong(fields[5], "revision"), parseLong(fields[6], "lease"),
                            dec(fields[7])));
                }
                case "LEASE" -> {
                    requireFields(fields, 7, rawLine);
                    leases.add(new ClaimToken(dec(fields[1]), dec(fields[2]),
                            parseLong(fields[3], "epoch"), parseLong(fields[4], "revision"),
                            parseLong(fields[5], "lease"), ControlMode.valueOf(fields[6])));
                }
                case "CITIZEN" -> {
                    requireFields(fields, 2, rawLine);
                    citizens.add(dec(fields[1]));
                }
                case "RES" -> {
                    requireFields(fields, 12, rawLine);
                    reservations.add(new Reservation(dec(fields[1]), dec(fields[2]),
                            dec(fields[3]), dec(fields[4]), parseInt(fields[5], "count"),
                            parseLong(fields[6], "epoch"), parseLong(fields[7], "revision"),
                            parseLong(fields[8], "lease"), parseLong(fields[9], "created"),
                            Reservation.Status.valueOf(fields[10]), dec(fields[11])));
                }
                case "DEP" -> {
                    requireFields(fields, 9, rawLine);
                    obligations.add(new DepositObligation(dec(fields[1]), dec(fields[2]),
                            dec(fields[3]), parseInt(fields[4], "count"), dec(fields[5]),
                            parseLong(fields[6], "created"),
                            DepositObligation.Status.valueOf(fields[7]), dec(fields[8])));
                }
                case "INTENT" -> {
                    requireFields(fields, 12, rawLine);
                    intents.add(new UnsettledIntent(dec(fields[1]), dec(fields[2]),
                            dec(fields[3]), dec(fields[4]), dec(fields[5]), dec(fields[6]),
                            parseInt(fields[7], "count"), parseLong(fields[8], "tick"),
                            dec(fields[9]), dec(fields[10]),
                            TransactionPhase.valueOf(fields[11])));
                }
                case "COOLDOWN" -> {
                    requireFields(fields, 7, rawLine);
                    cooldowns.add(new FailureCooldownRecord(dec(fields[1]), dec(fields[2]),
                            dec(fields[3]), parseLong(fields[4], "worldVersion"),
                            parseInt(fields[5], "failures"), parseLong(fields[6], "until")));
                }
                case "UNLOAD" -> {
                    requireFields(fields, 10, rawLine);
                    pendingUnloads.add(new WorldTransactionService.PendingUnload(
                            new ClaimToken(dec(fields[1]), dec(fields[2]),
                                    parseLong(fields[3], "epoch"),
                                    parseLong(fields[4], "revision"),
                                    parseLong(fields[5], "lease"),
                                    ControlMode.valueOf(fields[6])),
                            parseLong(fields[7], "unloadedAt"),
                            parseLong(fields[8], "deadline"),
                            Boolean.parseBoolean(fields[9])));
                }
                case "CUSTODY" -> {
                    requireFields(fields, 3, rawLine);
                    custody.put(dec(fields[1]), parseInt(fields[2], "custody"));
                }
                case "RESULT" -> {
                    requireFields(fields, 7, rawLine);
                    resultHeaders.put(dec(fields[1]), new ResultHeader(
                            dec(fields[1]), dec(fields[2]),
                            TransactionResult.Status.valueOf(fields[3]),
                            TransactionPhase.valueOf(fields[4]),
                            dec(fields[5]), dec(fields[6])));
                }
                case "RENTRY" -> {
                    requireFields(fields, 11, rawLine);
                    LedgerEntry entry = new LedgerEntry(
                            parseLong(fields[3], "tick"), dec(fields[4]),
                            dec(fields[2]), LedgerEntry.Action.valueOf(fields[5]),
                            dec(fields[6]), dec(fields[7]), dec(fields[8]),
                            parseInt(fields[9], "count"), dec(fields[10]));
                    resultEntries.computeIfAbsent(dec(fields[1]),
                            ignored -> new ArrayList<>()).add(entry);
                }
                default -> throw new IllegalArgumentException(
                        "unknown snapshot line: " + fields[0]);
            }
        }
        if (!formatSeen) {
            throw new IllegalArgumentException("snapshot is missing its format line");
        }
        List<TransactionResult> recentResults = new ArrayList<>();
        for (ResultHeader header : resultHeaders.values()) {
            recentResults.add(new TransactionResult(header.operationId(), header.taskId(),
                    header.status(), header.phase(), header.detail(),
                    resultEntries.getOrDefault(header.operationId(), List.of()),
                    header.recoveryId()));
        }
        return new WorldTransactionService.PersistedState(worldVersion, clockTick, tasks,
                leases, citizens, reservations, obligations, intents, cooldowns,
                pendingUnloads, recentResults, custody);
    }

    private static void line(StringBuilder out, String tag, String... fields) {
        out.append(tag);
        for (String field : fields) {
            out.append('|').append(field);
        }
        out.append('\n');
    }

    private static String enc(String value) {
        String safe = value == null ? "" : value;
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(safe.getBytes(StandardCharsets.UTF_8));
    }

    private static String dec(String value) {
        try {
            return new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("invalid base64 snapshot field", failure);
        }
    }

    private static void requireFields(String[] fields, int expected, String line) {
        if (fields.length != expected) {
            throw new IllegalArgumentException("snapshot line has " + fields.length
                    + " fields, expected " + expected + ": " + line);
        }
    }

    private static long parseLong(String value, String name) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException("invalid " + name + " in snapshot: " + value,
                    failure);
        }
    }

    private static int parseInt(String value, String name) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException("invalid " + name + " in snapshot: " + value,
                    failure);
        }
    }

    private record ResultHeader(
            String operationId,
            String taskId,
            TransactionResult.Status status,
            TransactionPhase phase,
            String detail,
            String recoveryId) {
    }
}
