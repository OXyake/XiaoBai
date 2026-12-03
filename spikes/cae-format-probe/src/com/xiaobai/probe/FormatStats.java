package com.xiaobai.probe;

/** Numeric-only, fixed-storage callback observer. No retained sample arrays. */
public final class FormatStats {
    private static final long SECOND=1000000000L;
    private static final int MAX_LENGTH=1048576, MAX_SAMPLES=4000000;
    private final long[] windowBytes=new long[20], windowCalls=new long[20];
    private final int[] lengths=new int[32];
    private final long[] lengthCounts=new long[32];
    private int used;
    private long start, calls, bytes, invalid, outside, overflow, samples, sum, squares, clipped, odd, skipped;
    private boolean active, started;
    public synchronized void start(long now) { if(started) throw new IllegalStateException("already started"); start=now; active=true; started=true; }
    public synchronized void audio(byte[] data,int length,long now) {
        if(!active || now-start<0 || now-start>=20*SECOND) { outside++; return; }
        calls++;
        if(data==null || length<0 || length>data.length || length>MAX_LENGTH) { invalid++; return; }
        bytes+=length;
        int window=(int)((now-start)/SECOND);
        windowBytes[window]+=length; windowCalls[window]++;
        int i=0; while(i<used && lengths[i]!=length) i++;
        if(i<used) lengthCounts[i]++;
        else if(used<lengths.length) { lengths[used]=length; lengthCounts[used++]=1; }
        else overflow++;
        odd+=length%2;
        int count=(int)Math.min(length/2,MAX_SAMPLES-samples);
        skipped+=length/2-count;
        for(i=0;i<count*2;i+=2) {
            int v=(short)((data[i]&255)|((data[i+1]&255)<<8));
            samples++; sum+=v; squares+=(long)v*v;
            if(v==-32768 || v==32767) clipped++;
        }
    }
    public synchronized String finish(long now) {
        active=false;
        long elapsed=started?Math.max(0,Math.min(20*SECOND,now-start)):0;
        double dc=samples==0?0:(double)sum/samples;
        double meanSquare=samples==0?0:(double)squares/samples;
        StringBuilder b=new StringBuilder("format candidate=PCM16LE_unverified calls=").append(calls)
            .append(" bytes=").append(bytes).append(" invalid=").append(invalid).append(" outside=").append(outside)
            .append(" active_ns=").append(elapsed).append(" bytes_per_second=").append(elapsed==0?0:bytes*1e9/elapsed)
            .append(" samples=").append(samples).append(" dc=").append(dc).append(" rms=").append(Math.sqrt(meanSquare))
            .append(" ac_rms=").append(Math.sqrt(Math.max(0,meanSquare-dc*dc)))
            .append(" clipped=").append(clipped).append(" clip_fraction=").append(samples==0?0:(double)clipped/samples)
            .append(" odd_bytes=").append(odd).append(" skipped_samples=").append(skipped).append(" histogram_overflow=").append(overflow).append('\n');
        for(int i=0;i<used;i++) b.append("length=").append(lengths[i]).append(" count=").append(lengthCounts[i]).append('\n');
        for(int i=0;i<20 && (long)i*SECOND<elapsed;i++) {
            long duration=Math.min(SECOND,elapsed-i*SECOND);
            b.append("window=").append(i).append(" duration_ns=").append(duration).append(" calls=").append(windowCalls[i])
                .append(" bytes=").append(windowBytes[i]).append(" bytes_per_second=").append(windowBytes[i]*1e9/duration).append('\n');
        }
        return b.toString();
    }
}
