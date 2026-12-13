package com.civitas.ai.core;

/** Raised when a task transition is absent from the frozen transition table. */
public class IllegalTransitionException extends IllegalStateException {
    private final TaskStatus from;
    private final TaskStatus to;

    public IllegalTransitionException(TaskStatus from, TaskStatus to, String detail) {
        super("illegal task transition " + from + " -> " + to + (detail == null ? "" : ": " + detail));
        this.from = from;
        this.to = to;
    }

    public TaskStatus from() {
        return from;
    }

    public TaskStatus to() {
        return to;
    }
}
