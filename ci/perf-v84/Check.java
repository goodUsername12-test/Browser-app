import com.fable.browser.engine.FrameWindow;
import com.fable.browser.util.SiteIconBudget;
import com.fable.browser.util.DisplayPacing;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

public final class Check {
    private static int checks;
    private static final long NOW = 1_800_000_000_000L;
    private static void check(boolean valid, String name) {
        if (!valid) throw new AssertionError(name);
        checks++;
    }
    private static Path entry(Path root, int id, String extension, int length, long age) throws IOException {
        Path f = root.resolve(String.format(Locale.ROOT, "%040x", id) + extension);
        Files.write(f, new byte[length]);
        Files.setLastModifiedTime(f, FileTime.fromMillis(NOW - age));
        return f;
    }
    private static void cleanup(Path root) throws IOException {
        Path dir = Files.createDirectory(root.resolve("favicons"));
        Path expired = entry(dir,1,".png",14,8000);
        Path miss = entry(dir,2,".none",0,1200);
        Path recent = entry(dir,3,".png",12,30);
        Path excess = entry(dir,4,".png",27,200);
        Path pinned = entry(dir,5,".png",10,9000);
        Path freshMiss = entry(dir,6,".none",0,7);
        Path nested = Files.createDirectory(dir.resolve("saved"));
        Path saved = entry(nested,1,".png",5,9000);
        Path unknown = Files.writeString(dir.resolve("important.png"),"keep");
        Path partial = entry(dir,7,".part",30,50000);
        Path link = Files.createSymbolicLink(dir.resolve("a".repeat(40) + ".png"), saved);
        Path alias = Files.createSymbolicLink(root.resolve("alias"), dir);
        Set<String> protect = Set.of(pinned.getFileName().toString().substring(0,40));
        check(!SiteIconBudget.prune(alias.toFile(), NOW,7000,1000,0,0,protect,()->false),"no linked directory");
        AtomicInteger reads = new AtomicInteger();
        check(!SiteIconBudget.prune(dir.toFile(), NOW,7000,1000,0,0,protect,()->reads.incrementAndGet() > 3),"canceled");
        check(Files.exists(expired) && Files.exists(excess) && Files.exists(miss),"no deletions on canceled scan");
        check(SiteIconBudget.prune(dir.toFile(), NOW,7000,1000,24,20,protect,()->false),"prune");
        check(!Files.exists(miss) && !Files.exists(expired),"expire on separate timers");
        check(!Files.exists(excess) && Files.exists(recent),"oldest excess first");
        for (Path keep : List.of(freshMiss, recent, pinned, unknown, saved, partial, link)) check(Files.exists(keep),"protected: "+keep);
        check(SiteIconBudget.prune(dir.toFile(), NOW,7000,1000,1000,2,protect,()->false),"limit count");
        check(Files.exists(freshMiss) && Files.exists(pinned) && !Files.exists(recent),"count and protected");
        check(Files.isSymbolicLink(link),"never unlink alias");
    }
    private static void images() {
        final int mib=1024*1024;
        check(SiteIconBudget.memoryBytes(256L*mib,true)==2*mib,"low RAM ceiling");
        check(SiteIconBudget.memoryBytes(512L*mib,false)==6*mib,"standard ceiling");
        check(SiteIconBudget.memoryBytes(0,false)==mib,"floor");
        check(SiteIconBudget.chargeBytes(4)==32768 && SiteIconBudget.chargeBytes(65536)==65536,"bookkeeping charge");
        check(SiteIconBudget.sample(0,1,128)==0,"invalid image");
        check(SiteIconBudget.sample(128,128,128)==1,"native size");
        check(SiteIconBudget.sample(8192,32,128)==64,"wide image");
        check(SiteIconBudget.sample(32,8192,128)==64,"tall image");
        for(int n: new int[]{16,127,128,255,256,257,1023,4097,60000,Integer.MAX_VALUE}) {
            int s=SiteIconBudget.sample(32,n,128);
            check(s>0 && (s&(s-1))==0 && (long)n<=256L*s,"sample boundary");
        }
        byte[] bytes=new byte[256]; for(int i=0;i<256;i++) bytes[i]=(byte)i;
        check(SiteIconBudget.hex(bytes).equals(HexFormat.of().formatHex(bytes)),"all existing hex bytes");
    }
    private static void frames(){
        FrameWindow window = new FrameWindow();
        long threshold = DisplayPacing.lateFrameNs(120f);
        check(window.record(0, threshold,0,0)==null && window.record(500000001,threshold,0,0)==null,"invalid intervals");
        FrameWindow.Sample pending=window.record(10000000,threshold,0,1000);
        check(pending!=null && pending.total==1 && pending.late==1,"first sample");
        for(int i=0;i<500;i++) check(window.record(20000000,threshold,0,2000+i)==null,"single outstanding sample");
        pending.compute();check(pending.fps==100 && pending.p99==10f,"stable pending sample");
        window.reset();check(!window.current(pending),"reset invalidates queued data");
        window.release(pending);
        Random rng = new Random(149); long[] ring=new long[120]; long last=0,late=0,severe=0;
        int publishes=0;
        for(int i=0;i<100000;i++) {
            long d=1000000L+rng.nextInt(50000000);
            threshold=DisplayPacing.lateFrameNs(i<50000?120:60);
            if(d>threshold)late++; if(d>33400000L)severe++;
            ring[i%120]=d;
            long t=10000L+9L*i;
            FrameWindow.Sample s=window.record(d,threshold,0,t);
            if(s==null) continue;
            check(t-last>=500,"publish cadence");last=t;publishes++;
            s.compute(); long[] sorted=Arrays.copyOf(ring, Math.min(i+1,120)); Arrays.sort(sorted);
            check(s.total==i+1 && s.late==late && s.severe==severe,"counts");
            check(s.p50==sorted[sorted.length*50/100]/1_000_000f,"P50");
            check(s.p95==sorted[sorted.length*95/100]/1_000_000f,"P95");
            check(s.p99==sorted[sorted.length*99/100]/1_000_000f,"P99");
            long sum=0;for(long v:sorted)sum+=v;
            check(s.fps==Math.min(240,1000000000L/(sum/sorted.length)),"frame rate");
            window.release(s);
        }
        check(publishes==1786,"publication count");
        System.out.println("Frame intervals: 100000, validated samples: "+publishes);
    }
    public static void main(String[] args) throws Exception {
        images(); frames(); cleanup(Path.of(args[0]));
        System.out.println("PASS: "+checks+" assertions on JVM helpers");
    }
}
