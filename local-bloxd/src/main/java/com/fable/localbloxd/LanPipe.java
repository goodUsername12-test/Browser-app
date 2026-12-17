package com.fable.localbloxd;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** One private room, one invited peer. No discovery, public listener, relay or external identity. */
public final class LanPipe implements AutoCloseable {
    public interface Events { void state(String state); void receive(byte[] data); }
    private static final int MAX = 512 * 1024;
    private static final SecureRandom RNG = new SecureRandom();
    private final Events events;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final BlockingQueue<byte[]> sendQ = new ArrayBlockingQueue<>(96);
    private final AtomicInteger pending = new AtomicInteger();
    private final ExecutorService threads = Executors.newFixedThreadPool(2);
    private volatile Socket client;
    private volatile ServerSocket server;
    private volatile boolean connected;
    private final AtomicBoolean started = new AtomicBoolean();
    public LanPipe(Events e){events=e;}
    private static void validate(InetAddress a) throws IOException {
        if (!(a instanceof Inet4Address) || !a.isSiteLocalAddress()) throw new IOException("Use a private IPv4 Wi-Fi address");
    }
    public static final class Invite {
        final InetAddress address; final int port; final long until; final byte[] key;
        Invite(InetAddress a,int p,long until,byte[] k){address=a;port=p;this.until=until;key=k;}
        public String host(){return address.getHostAddress();}
        public String link(){return "bloxd-local://join/"+host()+"/"+port+"/"+until+"#"+Base64.getUrlEncoder().withoutPadding().encodeToString(key);}
        public static Invite parse(String link) throws IOException {
            if(link==null||link.length()>150||!link.matches("bloxd-local://join/[0-9]{1,3}(?:\\.[0-9]{1,3}){3}/[0-9]{4,5}/[0-9]{13}#[a-zA-Z0-9_-]{43}"))throw new IOException("Invalid invitation");
            String[] fields=link.substring("bloxd-local://join/".length()).split("[/#]");
            byte[] ip=new byte[4];int i=0;for(String s:fields[0].split("\\.")){int x=Integer.parseInt(s);if(x>255)throw new IOException("Invalid address");ip[i++]=(byte)x;}
            InetAddress a=InetAddress.getByAddress(ip);validate(a);int port=Integer.parseInt(fields[1]);long until=Long.parseLong(fields[2]);
            if(port<1024||port>65535||until<System.currentTimeMillis()||until>System.currentTimeMillis()+360000L)throw new IOException("Invalid or expired invitation");
            return new Invite(a,port,until,Base64.getUrlDecoder().decode(fields[3]));
        }
    }
    // Host and join run on a background thread. Caller provides its Wi-Fi interface explicitly.
    public Invite host(InetAddress bind) throws IOException {
        validate(bind); if(!started.compareAndSet(false,true)||closed.get())throw new IOException("Already started");
        ServerSocket listener=new ServerSocket();server=listener;
        try{listener.bind(new InetSocketAddress(bind,0),1);if(closed.get())throw new IOException("Closed");}catch(IOException ex){listener.close();close();throw ex;}
        byte[] key=new byte[32];RNG.nextBytes(key);Invite ticket=new Invite(bind,listener.getLocalPort(),System.currentTimeMillis()+300000L,key);
        threads.execute(()->{
            try{
                while(!closed.get()){
                    long left=ticket.until-System.currentTimeMillis();if(left<=0)break;
                    listener.setSoTimeout((int)Math.min(300000L,left));Socket peer=listener.accept();client=peer;
                    try{validate(peer.getInetAddress());channel(peer,ticket,true);break;}
                    catch(Exception ex){if(listener.isClosed())break;}finally{try{peer.close();}catch(IOException ignored){}}
                }
            }catch(Exception ignored){}finally{close();}
        });return ticket;
    }
    public void join(InetAddress bind,Invite ticket) throws IOException {
        validate(bind);validate(ticket.address);
        if(!started.compareAndSet(false,true)||closed.get()||ticket.until<System.currentTimeMillis())throw new IOException("Inactive invite");
        threads.execute(()->{try(Socket peer=new Socket()){
            client=peer;if(closed.get())return;peer.bind(new InetSocketAddress(bind,0));peer.connect(new InetSocketAddress(ticket.address,ticket.port),5000);
            channel(peer,ticket,false);
        }catch(Exception ignored){}finally{close();}});
    }
    public boolean send(byte[] data){
        if(!connected||closed.get()||data==null||data.length==0||data.length>MAX)return false;
        if(pending.addAndGet(data.length)>4*1024*1024||!sendQ.offer(data.clone())){close();return false;}return true;
    }
    private static byte[] transform(boolean encrypt,byte[] data,byte[] key,byte[] salt,long counter,boolean fromHost) throws Exception {
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        byte[] iv=ByteBuffer.allocate(12).put(salt,0,4).putLong(counter).array();iv[0]=(byte)((iv[0]&127)|(fromHost?128:0));
        java.security.MessageDigest hash=java.security.MessageDigest.getInstance("SHA-256");hash.update(key);hash.update(salt);
        c.init(encrypt?Cipher.ENCRYPT_MODE:Cipher.DECRYPT_MODE,new SecretKeySpec(hash.digest(),"AES"),new GCMParameterSpec(128,iv));
        return c.doFinal(data);
    }
    private void channel(Socket s,Invite ticket,boolean host)throws Exception{
        if(closed.get())return;s.setTcpNoDelay(true);s.setSoTimeout(5000);
        DataInputStream in=new DataInputStream(new BufferedInputStream(s.getInputStream()));DataOutputStream out=new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));
        byte[] local=new byte[16],remote=new byte[16];RNG.nextBytes(local);out.write(local);out.flush();in.readFully(remote);
        byte[] salt=ByteBuffer.allocate(32).put(host?local:remote).put(host?remote:local).array();
        byte[] hello={76,66,1};out.write(transform(true,hello,ticket.key,salt,0,host));out.flush();byte[] proof=new byte[19];in.readFully(proof);
        if(!Arrays.equals(hello,transform(false,proof,ticket.key,salt,0,!host))||closed.get()||System.currentTimeMillis()>ticket.until)throw new IOException("Join failed");
        if(host)server.close();s.setSoTimeout(30000);connected=true;
        threads.execute(()->{try{for(long i=1;!closed.get();i++){
            byte[] msg=sendQ.poll(10,TimeUnit.SECONDS);if(msg==null)msg=new byte[0];else pending.addAndGet(-msg.length);
            byte[] data=transform(true,msg,ticket.key,salt,i,host);out.writeInt(data.length);out.write(data);out.flush();
        }}catch(Exception ignored){}finally{close();}});
        events.state("connected");
        for(long i=1;!closed.get();i++){
            int n=in.readInt();if(n<16||n>MAX+16)throw new IOException("Frame size");byte[] encrypted=new byte[n];in.readFully(encrypted);
            byte[] data=transform(false,encrypted,ticket.key,salt,i,!host);if(data.length>0)events.receive(data);
        }
    }
    public void close(){if(!closed.compareAndSet(false,true))return;connected=false;
        try{if(server!=null)server.close();}catch(IOException ignored){}try{if(client!=null)client.close();}catch(IOException ignored){}
        threads.shutdownNow();sendQ.clear();events.state("closed");}
}
