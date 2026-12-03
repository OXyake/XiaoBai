package com.xiaobai.module;

import android.os.Bundle;

/** Private callback supplied only during a signed local Binder session. */
oneway interface ILocalEvents {
    void onEvent(in Bundle event);
}
