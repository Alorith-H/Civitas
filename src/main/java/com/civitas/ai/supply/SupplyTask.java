package com.civitas.ai.supply;

import com.civitas.ai.core.DemandKey;
import com.civitas.ai.core.TargetKey;
import com.civitas.ai.core.TaskRecord;
import com.civitas.ai.core.TaskSource;
import com.civitas.ai.settle.PortRef;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * A supply task plus the pure-logic payload its handler needs.
 *
 * <p>The {@link TaskRecord} remains the single lifecycle truth: status,
 * assignee, epoch, revision, and dependencies live there. The extra fields only
 * describe the protocol payload (ports, recipe, station, resource node, shared
 * demand). No Minecraft object is referenced.</p>
 */
public final class SupplyTask {
    private final TaskRecord record;
    private final SupplyTaskType type;

    private PortRef source;
    private PortRef destination;
    private String recipeId;
    private int batches = 1;
    private String stationId;
    private String toolId;
    private String resourceNodeId;
    private DemandKey demandKey;
    private boolean shared;
    private final Set<String> consumers = new LinkedHashSet<>();

    public SupplyTask(String taskId, String townId, SupplyTaskType type,
                      String itemId, int count, long createdTick) {
        this(newRecord(taskId, townId, type, itemId, count, createdTick), type);
    }

    public SupplyTask(TaskRecord record) {
        this(record, SupplyTaskType.valueOf(Objects.requireNonNull(record, "record").type()));
    }

    public SupplyTask(TaskRecord record, SupplyTaskType type) {
        this.record = Objects.requireNonNull(record, "record");
        this.type = Objects.requireNonNull(type, "type");
        if (!record.type().equals(type.name())) {
            throw new IllegalArgumentException("record type " + record.type()
                    + " does not match supply type " + type);
        }
        if (!hasText(record.itemId())) {
            throw new IllegalArgumentException("supply task requires an item id");
        }
        if (record.count() <= 0) {
            throw new IllegalArgumentException("supply task requires a positive count");
        }
    }

    private static TaskRecord newRecord(String taskId, String townId, SupplyTaskType type,
                                        String itemId, int count, long createdTick) {
        Objects.requireNonNull(type, "type");
        TaskRecord record = new TaskRecord(taskId, townId, type.name(), createdTick);
        record.setItem(itemId, count);
        record.setSource(TaskSource.LOGISTICS);
        return record;
    }

    public TaskRecord record() {
        return record;
    }

    public SupplyTaskType type() {
        return type;
    }

    public String taskId() {
        return record.taskId();
    }

    public String townId() {
        return record.townId();
    }

    public String itemId() {
        return record.itemId();
    }

    public int count() {
        return record.count();
    }

    public PortRef source() {
        return source;
    }

    public SupplyTask source(PortRef source) {
        this.source = source;
        return this;
    }

    public PortRef destination() {
        return destination;
    }

    public SupplyTask destination(PortRef destination) {
        this.destination = destination;
        return this;
    }

    public String recipeId() {
        return recipeId;
    }

    public SupplyTask recipe(String recipeId) {
        this.recipeId = recipeId;
        return this;
    }

    public int batches() {
        return batches;
    }

    public SupplyTask batches(int batches) {
        if (batches <= 0) {
            throw new IllegalArgumentException("batches must be positive");
        }
        this.batches = batches;
        return this;
    }

    public String stationId() {
        return stationId;
    }

    public SupplyTask station(String stationId) {
        this.stationId = stationId;
        return this;
    }

    public String toolId() {
        return toolId;
    }

    public SupplyTask tool(String toolId) {
        this.toolId = toolId;
        return this;
    }

    public String resourceNodeId() {
        return resourceNodeId;
    }

    public SupplyTask resourceNode(String resourceNodeId) {
        this.resourceNodeId = resourceNodeId;
        return this;
    }

    public DemandKey demandKey() {
        return demandKey;
    }

    public SupplyTask demand(DemandKey demandKey) {
        this.demandKey = demandKey;
        return this;
    }

    public SupplyTask parent(String parentTaskId) {
        record.setParentTaskId(parentTaskId);
        return this;
    }

    public SupplyTask target(TargetKey targetKey) {
        record.setTarget(targetKey);
        return this;
    }

    public SupplyTask source(TaskSource taskSource) {
        record.setSource(taskSource);
        return this;
    }

    public SupplyTask priority(int priority) {
        record.setPriority(priority);
        return this;
    }

    public boolean isShared() {
        return shared;
    }

    public SupplyTask markShared() {
        this.shared = true;
        return this;
    }

    public Set<String> consumers() {
        return Set.copyOf(consumers);
    }

    public SupplyTask addConsumer(String consumerTaskId) {
        if (consumerTaskId == null || consumerTaskId.isBlank()) {
            throw new IllegalArgumentException("consumerTaskId must not be blank");
        }
        consumers.add(consumerTaskId);
        return this;
    }

    public boolean removeConsumer(String consumerTaskId) {
        return consumers.remove(consumerTaskId);
    }

    public void clearConsumers() {
        consumers.clear();
    }

    /** Validates fields that must be present before a task reaches the board. */
    public void validateForPublish() {
        if (!hasText(record.itemId())) {
            throw new IllegalArgumentException("supply task requires an item id");
        }
        if (record.count() <= 0) {
            throw new IllegalArgumentException("supply task requires a positive count");
        }
        if (type.isCrafting()) {
            if (!hasText(recipeId)) {
                throw new IllegalArgumentException(type + " requires a recipe id");
            }
            if (batches <= 0) {
                throw new IllegalArgumentException("batches must be positive");
            }
        }
        if (type == SupplyTaskType.HAUL_ITEM
                && (source == null || destination == null)) {
            throw new IllegalArgumentException("HAUL_ITEM requires source and destination ports");
        }
        if (type == SupplyTaskType.FETCH_MATERIAL && source == null) {
            throw new IllegalArgumentException("FETCH_MATERIAL requires a source port");
        }
        if (type == SupplyTaskType.DEPOSIT_ITEM
                && (source == null || destination == null)) {
            throw new IllegalArgumentException("DEPOSIT_ITEM requires source and destination ports");
        }
        if ((type == SupplyTaskType.HAUL_ITEM || type == SupplyTaskType.FETCH_MATERIAL
                || type == SupplyTaskType.DEPOSIT_ITEM)
                && source != null && source.equals(destination)) {
            throw new IllegalArgumentException("transfer source and destination must differ");
        }
        if (demandKey != null && !demandKey.itemId().equals(record.itemId())) {
            throw new IllegalArgumentException("demand key item " + demandKey.itemId()
                    + " does not match task item " + record.itemId());
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    @Override
    public String toString() {
        return "SupplyTask{" + record.taskId() + ", " + type + ", item=" + record.itemId()
                + ", count=" + record.count() + ", status=" + record.status() + '}';
    }
}
