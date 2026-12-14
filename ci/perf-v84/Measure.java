import com.fable.browser.engine.FrameWindow;
import com.fable.browser.util.SiteIconBudget;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;
import java.util.Random;

/** Host-only probes. These numbers do not estimate Android end-to-end time. */
public final class Measure {
    static volatile Object sink;
    static final com.sun.management.ThreadMXBean bean=(com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    static final long tid=Thread.currentThread().getId();
    static long bytes(){return bean.getThreadAllocatedBytes(tid);}
    static String reference(byte[] b) {
        StringBuilder buf = new StringBuilder();
        for(byte x : b) buf.append(String.format(Locale.ROOT, "%02x", x));
        return buf.toString();
    }
    static long[] measure(byte[][] inputs, boolean old, int n) {
        long before=bytes(), start=System.nanoTime();
        for(int i=0;i<n;++i) {
            byte[] a=inputs[i&255];
            sink=old?reference(a):SiteIconBudget.hex(a);
        }
        long time=System.nanoTime()-start, used=bytes()-before;
        return new long[]{time/n,used/n};
    }
    static void frames(FrameWindow f,int n) {
        for(int i=0;i<n;++i) {
            FrameWindow.Sample s=f.record(8333333L+(i&63),8750000L,120,1000L+i*8L);
            if(s!=null) {sink=s;f.release(s);}
        }
    }
    public static void main(String[] args) {
        if(!bean.isThreadAllocatedMemorySupported())throw new IllegalStateException("No allocation counters");
        bean.setThreadAllocatedMemoryEnabled(true);
        Random rng=new Random(83); byte[][] inputs=new byte[256][20];
        for(byte[] v:inputs){rng.nextBytes(v); if(!reference(v).equals(SiteIconBudget.hex(v)))throw new AssertionError();}
        measure(inputs,true,3000);measure(inputs,false,20000);
        long[][] results=new long[4][7];
        for(int i=0;i<7;++i)for(int j=0;j<2;++j) {
            int which=(i+j)%2; long[] pair=measure(inputs,which==0,4000);
            for(int k=0;k<2;++k)results[which*2+k][i]=pair[k];
        }
        System.out.println("20-byte digest formatting, 7 alternating rounds of 4000 calls (JVM, not Android):");
        String[] labels={"Formatter reference ns/op","Formatter reference allocated B/op","direct hex ns/op","direct hex allocated B/op"};
        for(int i=0;i<4;i++) {Arrays.sort(results[i]); System.out.println(labels[i]+": median="+results[i][3]+" sorted="+Arrays.toString(results[i]));}
        for(int i=0;i<3;i++) frames(new FrameWindow(),200000);
        FrameWindow f=new FrameWindow();long before=bytes();frames(f,1000000);long allocated=bytes()-before;
        System.out.println("FrameWindow.record + release only, 1000000 calls, allocated bytes total: "+allocated);
        System.out.println("Excludes coroutine, Android callbacks, percentile worker and snapshot/UI. Not an FPS or GC measurement.");
    }
}
