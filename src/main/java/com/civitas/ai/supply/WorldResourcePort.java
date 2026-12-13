package com.civitas.ai.supply;

/**
 * Read/reserve port for world resources. A gather handler may only create an
 * item after a successful reserve; there is no method that fabricates stock.
 */
public interface WorldResourcePort {
    ResourceProbe probe(String itemId, String nodeId);

    GatherTicket reserve(String taskId, String itemId, int count, String nodeId);

    void confirm(GatherTicket ticket);

    void rollback(GatherTicket ticket);

    record ResourceProbe(String nodeId, String itemId, int available, String obstructionId) {
        public ResourceProbe {
            nodeId = nodeId == null ? "" : nodeId;
            if (itemId == null || itemId.isBlank()) {
                throw new IllegalArgumentException("itemId must not be blank");
            }
            if (available < 0) {
                throw new IllegalArgumentException("available must not be negative");
            }
            obstructionId = obstructionId == null ? "" : obstructionId;
        }

        public boolean obstructed() {
            return !obstructionId.isBlank();
        }
    }

    record GatherTicket(String reservationId, String sourceId, String nodeId,
                        String taskId, String itemId, int count, String detail) {
        public GatherTicket {
            if (reservationId == null || reservationId.isBlank()) {
                throw new IllegalArgumentException("reservationId must not be blank");
            }
            if (sourceId == null || sourceId.isBlank()) {
                throw new IllegalArgumentException("sourceId must not be blank");
            }
            nodeId = nodeId == null ? "" : nodeId;
            if (taskId == null || taskId.isBlank()) {
                throw new IllegalArgumentException("taskId must not be blank");
            }
            if (itemId == null || itemId.isBlank()) {
                throw new IllegalArgumentException("itemId must not be blank");
            }
            if (count <= 0) {
                throw new IllegalArgumentException("count must be positive");
            }
            detail = detail == null ? "" : detail;
        }
    }
}
