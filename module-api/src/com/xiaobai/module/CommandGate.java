package com.xiaobai.module;

import java.util.LinkedHashSet;

/** One owner session, monotonic commands and a bounded replay history. */
public final class CommandGate {
    private String session;
    private long sequence;
    private long generation;
    private final LinkedHashSet<String> requests = new LinkedHashSet<String>();

    public synchronized boolean open(String id) {
        if (session != null || !LocalProtocol.identifier(id)) return false;
        session = id; sequence = 0; generation = 0; requests.clear();
        return true;
    }
    public synchronized boolean accept(String id, long token, long seq,
                                        String request, long now, long deadline) {
        if (session == null || !session.equals(id) || token < 1 || token < generation
                || seq <= sequence || !LocalProtocol.identifier(request) || requests.contains(request)
                || now < 0 || deadline < now || deadline - now > LocalProtocol.MAX_COMMAND_DELAY_MS)
            return false;
        generation = token; sequence = seq; requests.add(request);
        if (requests.size() > 64) requests.remove(requests.iterator().next());
        return true;
    }
    public synchronized long generation() { return generation; }
    public synchronized void close() {
        session = null; sequence = 0; generation = 0; requests.clear();
    }
}
