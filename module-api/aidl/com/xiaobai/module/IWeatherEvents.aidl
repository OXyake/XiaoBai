package com.xiaobai.module;
oneway interface IWeatherEvents {
    void onResult(String requestId, String resultJson);
}
