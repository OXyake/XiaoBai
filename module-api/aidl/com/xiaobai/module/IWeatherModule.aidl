package com.xiaobai.module;
import com.xiaobai.module.IWeatherEvents;
interface IWeatherModule {
    int protocolVersion();
    boolean query(String requestId, String requestJson, IWeatherEvents events);
    void cancel(String requestId);
}
