package com.civitas.ai.settle;

import com.civitas.ai.core.ClaimToken;

/**
 * A task executor submits intent records only; it never mutates a container or
 * backpack directly. Every intent carries the lease token and a unique
 * operation id.
 */
public sealed interface SettlementIntent
        permits SettlementIntent.Transfer,
        SettlementIntent.Reserve,
        SettlementIntent.ReleaseReserve,
        SettlementIntent.Debit,
        SettlementIntent.Credit,
        SettlementIntent.Craft,
        SettlementIntent.Deposit {

    String operationId();

    ClaimToken token();

    default String taskId() {
        return token().taskId();
    }

    default String type() {
        return getClass().getSimpleName();
    }

    static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    static String requireText(String value, String name) {
        if (blank(value)) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }

    static int requirePositive(int value, String name) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        return value;
    }

    record Transfer(
            String operationId,
            ClaimToken token,
            PortRef source,
            PortRef destination,
            String itemId,
            int count,
            String reason) implements SettlementIntent {

        public Transfer {
            requireText(operationId, "operationId");
            java.util.Objects.requireNonNull(token, "token");
            java.util.Objects.requireNonNull(source, "source");
            java.util.Objects.requireNonNull(destination, "destination");
            requireText(itemId, "itemId");
            requirePositive(count, "count");
            reason = reason == null ? "" : reason;
            if (source.equals(destination)) {
                throw new IllegalArgumentException("transfer source and destination must differ");
            }
        }
    }

    record Reserve(
            String operationId,
            ClaimToken token,
            String containerId,
            String itemId,
            int count,
            String reason) implements SettlementIntent {

        public Reserve {
            requireText(operationId, "operationId");
            java.util.Objects.requireNonNull(token, "token");
            requireText(containerId, "containerId");
            requireText(itemId, "itemId");
            requirePositive(count, "count");
            reason = reason == null ? "" : reason;
        }
    }

    record ReleaseReserve(
            String operationId,
            ClaimToken token,
            String reservationId,
            String reason) implements SettlementIntent {

        public ReleaseReserve {
            requireText(operationId, "operationId");
            java.util.Objects.requireNonNull(token, "token");
            requireText(reservationId, "reservationId");
            reason = reason == null ? "" : reason;
        }
    }

    record Debit(
            String operationId,
            ClaimToken token,
            PortRef source,
            String destinationAccount,
            String itemId,
            int count,
            String reason) implements SettlementIntent {

        public Debit {
            requireText(operationId, "operationId");
            java.util.Objects.requireNonNull(token, "token");
            java.util.Objects.requireNonNull(source, "source");
            requireText(destinationAccount, "destinationAccount");
            requireText(itemId, "itemId");
            requirePositive(count, "count");
            reason = reason == null ? "" : reason;
        }
    }

    record Credit(
            String operationId,
            ClaimToken token,
            PortRef destination,
            String sourceRecordId,
            String itemId,
            int count,
            String reason) implements SettlementIntent {

        public Credit {
            requireText(operationId, "operationId");
            java.util.Objects.requireNonNull(token, "token");
            java.util.Objects.requireNonNull(destination, "destination");
            requireText(sourceRecordId, "sourceRecordId");
            requireText(itemId, "itemId");
            requirePositive(count, "count");
            reason = reason == null ? "" : reason;
        }
    }

    record Craft(
            String operationId,
            ClaimToken token,
            String recipeId,
            PortRef input,
            PortRef output,
            int batches,
            String reason) implements SettlementIntent {

        public Craft {
            requireText(operationId, "operationId");
            java.util.Objects.requireNonNull(token, "token");
            requireText(recipeId, "recipeId");
            java.util.Objects.requireNonNull(input, "input");
            java.util.Objects.requireNonNull(output, "output");
            requirePositive(batches, "batches");
            reason = reason == null ? "" : reason;
        }
    }

    record Deposit(
            String operationId,
            ClaimToken token,
            String obligationId,
            PortRef destination,
            String reason) implements SettlementIntent {

        public Deposit {
            requireText(operationId, "operationId");
            java.util.Objects.requireNonNull(token, "token");
            requireText(obligationId, "obligationId");
            java.util.Objects.requireNonNull(destination, "destination");
            reason = reason == null ? "" : reason;
        }
    }
}
