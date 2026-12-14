package com.filemind.nearby.core;

import java.util.EnumSet;

/** Small explicit state machine; data transfer is unreachable until approval. */
public final class TransferStateMachine {
    public enum State { IDLE, DISCOVERING, CONNECTING, WAITING_FOR_APPROVAL, APPROVED, TRANSFERRING,
        VERIFYING, SAVING, COMPLETED, REJECTED, CANCELLED, INTERRUPTED, FAILED }
    private State state = State.IDLE;

    public synchronized State get() { return state; }

    public synchronized void move(State next) {
        if (!allowed(state, next)) throw new IllegalStateException("Illegal transfer transition: " + state + " -> " + next);
        state = next;
    }

    private boolean allowed(State from, State to) {
        if (EnumSet.of(State.COMPLETED, State.REJECTED, State.CANCELLED, State.INTERRUPTED, State.FAILED).contains(from)) {
            return to == State.IDLE;
        }
        switch (from) {
            case IDLE: return to == State.DISCOVERING || to == State.CONNECTING;
            case DISCOVERING: return to == State.IDLE || to == State.CONNECTING || to == State.CANCELLED || to == State.FAILED;
            case CONNECTING: return to == State.WAITING_FOR_APPROVAL || to == State.CANCELLED || to == State.INTERRUPTED || to == State.FAILED;
            case WAITING_FOR_APPROVAL: return to == State.APPROVED || to == State.REJECTED || to == State.CANCELLED || to == State.INTERRUPTED || to == State.FAILED;
            case APPROVED: return to == State.TRANSFERRING || to == State.CANCELLED || to == State.INTERRUPTED || to == State.FAILED;
            case TRANSFERRING: return to == State.VERIFYING || to == State.CANCELLED || to == State.INTERRUPTED || to == State.FAILED;
            case VERIFYING: return to == State.SAVING || to == State.FAILED || to == State.CANCELLED;
            case SAVING: return to == State.COMPLETED || to == State.FAILED || to == State.CANCELLED;
            default: return false;
        }
    }
}
