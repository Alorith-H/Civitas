package com.civitas.ai.supply;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Pure in-memory resource source. A node is finite until explicitly replenished
 * by a test; reserving reduces the node immediately and rollback restores it.
 */
public final class InMemoryWorldResourcePort implements WorldResourcePort {
    public static final class Node {
        private final String id;
        private final String itemId;
        private int available;
        private String obstructionId;

        public Node(String id, String itemId, int available, String obstructionId) {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("node id must not be blank");
            }
            if (itemId == null || itemId.isBlank()) {
                throw new IllegalArgumentException("node itemId must not be blank");
            }
            if (available < 0) {
                throw new IllegalArgumentException("available must not be negative");
            }
            this.id = id;
            this.itemId = itemId;
            this.available = available;
            this.obstructionId = obstructionId == null ? "" : obstructionId;
        }

        public String id() {
            return id;
        }

        public String itemId() {
            return itemId;
        }

        public int available() {
            return available;
        }

        public String obstructionId() {
            return obstructionId;
        }
    }

    private final Map<String, Node> nodes = new LinkedHashMap<>();
    private final Map<String, GatherTicket> pending = new LinkedHashMap<>();
    private long sequence;

    public synchronized Node addNode(String id, String itemId, int available) {
        return addNode(id, itemId, available, "");
    }

    public synchronized Node addNode(String id, String itemId, int available,
                                     String obstructionId) {
        if (nodes.containsKey(id)) {
            throw new IllegalArgumentException("resource node already exists: " + id);
        }
        Node node = new Node(id, itemId, available, obstructionId);
        nodes.put(id, node);
        return node;
    }

    public synchronized Node node(String id) {
        return nodes.get(id);
    }

    public synchronized int available(String itemId) {
        int total = 0;
        for (Node node : nodes.values()) {
            if (node.itemId().equals(itemId) && node.obstructionId().isBlank()) {
                total += node.available();
            }
        }
        return total;
    }

    @Override
    public synchronized ResourceProbe probe(String itemId, String nodeId) {
        requireText(itemId, "itemId");
        Node node = selectNode(itemId, nodeId);
        if (node == null) {
            return new ResourceProbe(nodeId, itemId, 0, "");
        }
        return new ResourceProbe(node.id(), node.itemId(), node.available(),
                node.obstructionId());
    }

    @Override
    public synchronized GatherTicket reserve(String taskId, String itemId, int count,
                                              String nodeId) {
        requireText(taskId, "taskId");
        requireText(itemId, "itemId");
        if (count <= 0) {
            throw new IllegalArgumentException("count must be positive");
        }
        Node node = selectNode(itemId, nodeId);
        if (node == null) {
            throw new IllegalStateException("no world resource node for " + itemId);
        }
        if (!node.obstructionId().isBlank()) {
            throw new IllegalStateException("resource node " + node.id()
                    + " is obstructed by " + node.obstructionId());
        }
        if (node.available() < count) {
            throw new IllegalStateException("resource node " + node.id() + " has "
                    + node.available() + " x " + itemId + ", needs " + count);
        }
        node.available -= count;
        long id = ++sequence;
        GatherTicket ticket = new GatherTicket("gather-res-" + id, "gather-src-" + id,
                node.id(), taskId, itemId, count,
                "world resource node " + node.id());
        pending.put(ticket.reservationId(), ticket);
        return ticket;
    }

    @Override
    public synchronized void confirm(GatherTicket ticket) {
        Objects.requireNonNull(ticket, "ticket");
        pending.remove(ticket.reservationId());
    }

    @Override
    public synchronized void rollback(GatherTicket ticket) {
        Objects.requireNonNull(ticket, "ticket");
        if (pending.remove(ticket.reservationId()) == null) {
            return;
        }
        Node node = nodes.get(ticket.nodeId());
        if (node != null) {
            node.available += ticket.count();
        }
    }

    public synchronized int pendingCount() {
        return pending.size();
    }

    private Node selectNode(String itemId, String nodeId) {
        if (nodeId != null && !nodeId.isBlank()) {
            Node node = nodes.get(nodeId);
            return node != null && node.itemId().equals(itemId) ? node : null;
        }
        Node obstructed = null;
        for (Node node : nodes.values()) {
            if (!node.itemId().equals(itemId)) {
                continue;
            }
            if (node.obstructionId().isBlank()) {
                return node;
            }
            if (obstructed == null) {
                obstructed = node;
            }
        }
        return obstructed;
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
