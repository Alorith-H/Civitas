package com.civitas.ai.supply;

import com.civitas.ai.core.ClaimToken;
import com.civitas.ai.core.TaskStatus;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Pure-logic supply board. It coexists with the legacy
 * {@code com.civitas.town.SupplyBoard} but is not wired to it: this board only
 * holds in-memory supply tasks used by NEW/shadow planning or by the tests.
 *
 * <p>The board never mutates inventories. It is a registry and publication
 * surface; the lifecycle truth stays in {@link com.civitas.ai.core.TaskRecord}.</p>
 */
public final class ResourceBoard {
    public record Entry(String taskId, String citizenId, TaskStatus status,
                        String detail, long updatedTick) {
        public Entry {
            if (taskId == null || taskId.isBlank()) {
                throw new IllegalArgumentException("taskId must not be blank");
            }
            citizenId = citizenId == null ? "" : citizenId;
            Objects.requireNonNull(status, "status");
            detail = detail == null ? "" : detail;
            if (updatedTick < 0L) {
                throw new IllegalArgumentException("updatedTick must not be negative");
            }
        }

        public boolean active() {
            return status != TaskStatus.SUCCESS
                    && status != TaskStatus.FAILED
                    && status != TaskStatus.CANCELLED;
        }
    }

    private final Map<String, SupplyTask> tasks = new LinkedHashMap<>();
    private final Map<String, Entry> entries = new LinkedHashMap<>();

    public synchronized SupplyTask publish(SupplyTask task) {
        Objects.requireNonNull(task, "task");
        String taskId = task.taskId();
        if (tasks.containsKey(taskId)) {
            SupplyTask existing = tasks.get(taskId);
            if (existing == task) {
                return existing;
            }
            throw new IllegalStateException("supply task already published: " + taskId);
        }
        if (task.record().status() != TaskStatus.OPEN) {
            throw new IllegalStateException("only OPEN tasks can be published: " + taskId);
        }
        tasks.put(taskId, task);
        entries.put(taskId, entry(task, "", "published"));
        return task;
    }

    public synchronized Entry claim(String taskId, ClaimToken token) {
        Objects.requireNonNull(token, "token");
        SupplyTask task = requireTask(taskId);
        if (!token.taskId().equals(taskId)) {
            throw new IllegalArgumentException("token task " + token.taskId()
                    + " does not match " + taskId);
        }
        if (task.record().status() != TaskStatus.CLAIMED) {
            throw new IllegalStateException("claim requires CLAIMED, was "
                    + task.record().status());
        }
        return put(task, token.citizenId(), "claimed");
    }

    public synchronized Entry blocked(String taskId, String reason) {
        SupplyTask task = requireTask(taskId);
        if (task.record().status() != TaskStatus.BLOCKED) {
            throw new IllegalStateException("block requires BLOCKED, was "
                    + task.record().status());
        }
        return put(task, "", reason);
    }

    public synchronized Entry completed(String taskId, String evidence) {
        SupplyTask task = requireTask(taskId);
        if (task.record().status() != TaskStatus.SUCCESS) {
            throw new IllegalStateException("complete requires SUCCESS, was "
                    + task.record().status());
        }
        return put(task, "", evidence);
    }

    public synchronized Entry failed(String taskId, String reason) {
        SupplyTask task = requireTask(taskId);
        if (task.record().status() != TaskStatus.FAILED) {
            throw new IllegalStateException("failed requires FAILED, was "
                    + task.record().status());
        }
        return put(task, "", reason);
    }

    public synchronized Entry cancelled(String taskId, String reason) {
        SupplyTask task = requireTask(taskId);
        if (task.record().status() != TaskStatus.CANCELLED) {
            throw new IllegalStateException("cancel requires CANCELLED, was "
                    + task.record().status());
        }
        return put(task, "", reason);
    }

    public synchronized Entry sync(String taskId, String detail) {
        return put(requireTask(taskId), "", detail);
    }

    public synchronized SupplyTask task(String taskId) {
        return tasks.get(taskId);
    }

    public synchronized Entry entry(String taskId) {
        return entries.get(taskId);
    }

    public synchronized List<Entry> entries() {
        return List.copyOf(entries.values());
    }

    public synchronized List<SupplyTask> tasks() {
        return List.copyOf(tasks.values());
    }

    public synchronized List<SupplyTask> activeTasks() {
        return tasks.values().stream()
                .filter(task -> !task.record().status().isTerminal())
                .toList();
    }

    public synchronized List<SupplyTask> openTasks() {
        return tasks.values().stream()
                .filter(task -> task.record().status() == TaskStatus.OPEN)
                .toList();
    }

    public synchronized int size() {
        return tasks.size();
    }

    public synchronized boolean remove(String taskId) {
        entries.remove(taskId);
        return tasks.remove(taskId) != null;
    }

    private Entry put(SupplyTask task, String citizenId, String detail) {
        Entry entry = entry(task, citizenId, detail);
        entries.put(task.taskId(), entry);
        return entry;
    }

    private static Entry entry(SupplyTask task, String citizenId, String detail) {
        return new Entry(task.taskId(), citizenId, task.record().status(),
                detail, task.record().updatedTick());
    }

    private SupplyTask requireTask(String taskId) {
        Objects.requireNonNull(taskId, "taskId");
        SupplyTask task = tasks.get(taskId);
        if (task == null) {
            throw new IllegalArgumentException("unknown supply task: " + taskId);
        }
        return task;
    }
}
