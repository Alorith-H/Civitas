package com.civitas.ai.settle;

/** The frozen settlement pipeline phases. RECOVER is entered on partial failure. */
public enum TransactionPhase {
    VALIDATE,
    PREPARE,
    COMMIT,
    VERIFY,
    SETTLE,
    RECOVER
}
