package com.xiaobai.core;

import android.util.AtomicFile;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/** Bounded UTF-8 atomic disk snapshot; no SharedPreferences memory-before-disk ambiguity. */
public final class StewardStore implements LocalSteward.Store {
    private final AtomicFile file;
    private final File base;
    public StewardStore(File base) { this.base=base; file=new AtomicFile(base); }
    @Override public StewardState load() throws Exception {
        if (!base.exists() && !new File(base.getPath()+".bak").exists()) return new StewardState();
        FileInputStream in=file.openRead();
        try {
            ByteArrayOutputStream bytes=new ByteArrayOutputStream(); byte[] buffer=new byte[1024]; int n;
            while ((n=in.read(buffer))!=-1) {
                if (bytes.size()+n>16384) throw new java.io.IOException("snapshot_size");
                bytes.write(buffer,0,n);
            }
            return StewardState.decode(new String(bytes.toByteArray(),"UTF-8"));
        } finally { in.close(); }
    }
    @Override public void save(StewardState state) throws Exception {
        byte[] data=state.encode().getBytes("UTF-8");
        if (data.length>16384) throw new java.io.IOException("snapshot_size");
        FileOutputStream out=file.startWrite();
        try {
            out.write(data); out.flush(); out.getFD().sync(); file.finishWrite(out);
        } catch (Exception e) { file.failWrite(out); throw e; }
    }
}
