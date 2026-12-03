package com.xiaobai.module;

import com.xiaobai.module.IMusicEvents;

interface IMusicModule {
    int protocolVersion();
    boolean query(String requestId, String keyword, int limit, IMusicEvents events);
    void cancel(String requestId);
}
