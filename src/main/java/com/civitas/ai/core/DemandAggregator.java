package com.civitas.ai.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Deduplicates demands by {@link DemandKey} and computes net demand after
 * subtracting allocatable stock, unique in-transit commitments, and unique
 * reservations exactly once.
 */
public final class DemandAggregator {
    public record NetDemand(
            DemandKey key,
            int gross,
            int stockApplied,
            int inTransit,
            int reserved,
            int net) {

        public NetDemand {
            Objects.requireNonNull(key, "key");
            if (gross < 0 || stockApplied < 0 || inTransit < 0 || reserved < 0 || net < 0) {
                throw new IllegalArgumentException("demand quantities must not be negative");
            }
        }

        public boolean hasEffectiveDemand() {
            return net > 0;
        }
    }

    private record Commitment(DemandKey key, int count) {
    }

    private final Map<DemandKey, Integer> anonymousDemand = new LinkedHashMap<>();
    private final Map<DemandKey, Map<String, Integer>> consumerDemand = new LinkedHashMap<>();
    private final Map<String, Commitment> inTransitById = new LinkedHashMap<>();
    private final Map<String, Commitment> reservationsById = new LinkedHashMap<>();

    /** Adds anonymous demand for simple callers; repeated calls accumulate. */
    public void addDemand(DemandKey key, int count) {
        Objects.requireNonNull(key, "key");
        requirePositive(count);
        anonymousDemand.merge(key, count, DemandAggregator::safeAdd);
    }

    /**
     * Sets one consumer's contribution. Re-setting the same consumer replaces
     * its contribution instead of double-counting it.
     */
    public void setConsumerDemand(DemandKey key, String consumerId, int count) {
        Objects.requireNonNull(key, "key");
        requireText(consumerId, "consumerId");
        if (count < 0) {
            throw new IllegalArgumentException("count must not be negative");
        }
        Map<String, Integer> consumers = consumerDemand.computeIfAbsent(key, ignored -> new LinkedHashMap<>());
        if (count == 0) {
            consumers.remove(consumerId);
            if (consumers.isEmpty()) {
                consumerDemand.remove(key);
            }
        } else {
            consumers.put(consumerId, count);
        }
    }

    public void removeConsumerDemand(DemandKey key, String consumerId) {
        Map<String, Integer> consumers = consumerDemand.get(key);
        if (consumers != null) {
            consumers.remove(consumerId);
            if (consumers.isEmpty()) {
                consumerDemand.remove(key);
            }
        }
    }

    public void clearDemand(DemandKey key) {
        anonymousDemand.remove(key);
        consumerDemand.remove(key);
    }

    /**
     * Records a unique in-transit production commitment. Replaying the same
     * commitment id is ignored so multiple consumers cannot count it twice.
     *
     * @return true if the commitment was new
     */
    public boolean recordInTransit(String commitmentId, DemandKey key, int count) {
        requireText(commitmentId, "commitmentId");
        Objects.requireNonNull(key, "key");
        requirePositive(count);
        return inTransitById.putIfAbsent(commitmentId, new Commitment(key, count)) == null;
    }

    public boolean removeInTransit(String commitmentId) {
        return inTransitById.remove(commitmentId) != null;
    }

    /** Records a unique reservation; duplicate reservation ids are ignored. */
    public boolean recordReservation(String reservationId, DemandKey key, int count) {
        requireText(reservationId, "reservationId");
        Objects.requireNonNull(key, "key");
        requirePositive(count);
        return reservationsById.putIfAbsent(reservationId, new Commitment(key, count)) == null;
    }

    public boolean removeReservation(String reservationId) {
        return reservationsById.remove(reservationId) != null;
    }

    public int grossDemand(DemandKey key) {
        int anonymous = anonymousDemand.getOrDefault(key, 0);
        int assigned = 0;
        for (int value : consumerDemand.getOrDefault(key, Map.of()).values()) {
            assigned += value;
        }
        return anonymous + assigned;
    }

    /**
     * Produces exactly one net requirement per demand key. Stock is applied
     * once per key, and each commitment/reservation id is counted once.
     */
    public List<NetDemand> aggregate(Map<DemandKey, Integer> allocatableStock) {
        Map<DemandKey, Integer> stock = allocatableStock == null ? Map.of() : allocatableStock;
        Map<DemandKey, Integer> inTransit = new HashMap<>();
        for (Commitment commitment : inTransitById.values()) {
            inTransit.merge(commitment.key(), commitment.count(), DemandAggregator::safeAdd);
        }
        Map<DemandKey, Integer> reserved = new HashMap<>();
        for (Commitment commitment : reservationsById.values()) {
            reserved.merge(commitment.key(), commitment.count(), DemandAggregator::safeAdd);
        }

        List<NetDemand> result = new ArrayList<>();
        for (DemandKey key : allDemandKeys()) {
            int gross = grossDemand(key);
            if (gross <= 0) {
                continue;
            }
            int available = Math.max(0, stock.getOrDefault(key, 0));
            int stockApplied = Math.min(gross, available);
            int transit = inTransit.getOrDefault(key, 0);
            int reservation = reserved.getOrDefault(key, 0);
            int net = Math.max(0, gross - stockApplied - transit - reservation);
            result.add(new NetDemand(key, gross, stockApplied, transit, reservation, net));
        }
        result.sort(Comparator
                .comparingInt((NetDemand demand) -> demand.key().priority()).reversed()
                .thenComparing(demand -> demand.key().townId())
                .thenComparing(demand -> demand.key().itemId())
                .thenComparing(demand -> demand.key().destination()));
        return List.copyOf(result);
    }

    /** Convenience view for schedulers: only keys that still need supply. */
    public List<NetDemand> publishable(Map<DemandKey, Integer> allocatableStock) {
        return aggregate(allocatableStock).stream()
                .filter(NetDemand::hasEffectiveDemand)
                .toList();
    }

    private List<DemandKey> allDemandKeys() {
        List<DemandKey> keys = new ArrayList<>();
        for (DemandKey key : anonymousDemand.keySet()) {
            if (!keys.contains(key)) {
                keys.add(key);
            }
        }
        for (DemandKey key : consumerDemand.keySet()) {
            if (!keys.contains(key)) {
                keys.add(key);
            }
        }
        return keys;
    }

    private static int safeAdd(int left, int right) {
        try {
            return Math.addExact(left, right);
        } catch (ArithmeticException overflow) {
            return Integer.MAX_VALUE;
        }
    }

    private static void requirePositive(int count) {
        if (count <= 0) {
            throw new IllegalArgumentException("count must be positive");
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
