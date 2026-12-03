package com.xiaobai.module;

import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import com.xiaobai.module.ILocalEvents;

/** Receipt is queue acceptance, never proof of playback or physical movement. */
interface ILocalModule {
    int protocolVersion();
    int capabilities();
    boolean open(String session, ILocalEvents events);
    boolean command(in Bundle request, in ParcelFileDescriptor audio);
    void close(String session);
}
