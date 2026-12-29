package com.f2p.neron.classes.device;

final class ForwardTicket {
    private long sequence;
    private long issued = -1;

    long issue(long now) {
        issued = now;
        return ++sequence;
    }

    void cancel() { issued = -1; }

    boolean consume(long ticket, long now) {
        if (ticket != sequence || issued < 0) return false;
        long age = now - issued;
        cancel();
        return age >= 0 && age <= 2000;
    }
}
