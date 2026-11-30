package com.flashseat.inventory.waitingroom;

import java.util.UUID;

public abstract sealed class WaitingRoomException extends RuntimeException {

    private WaitingRoomException(String message) {
        super(message);
    }

    private WaitingRoomException(String message, Throwable cause) {
        super(message, cause);
    }

    public static final class EventNotFound extends WaitingRoomException {
        public EventNotFound(UUID eventId) {
            super("Event " + eventId + " does not exist");
        }
    }

    public static final class NotInQueue extends WaitingRoomException {
        public NotInQueue(UUID eventId) {
            super("You have not joined the queue for event " + eventId);
        }
    }

    /** Queue positions live in Redis; without Redis nobody can be given a fair place in line. */
    public static final class Unavailable extends WaitingRoomException {
        public Unavailable(UUID eventId, Throwable cause) {
            super("The queue for event " + eventId + " is unavailable right now", cause);
        }
    }
}
