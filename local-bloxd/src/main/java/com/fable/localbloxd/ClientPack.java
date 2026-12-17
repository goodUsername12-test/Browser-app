package com.fable.localbloxd;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.zip.*;
import java.util.*;

/** Only the exact private, sanitized resource pack is accepted. No files are extracted. */
public final class ClientPack implements Closeable {
    public static final String NAME="December-client.zip";
    public static final String HASH="9db1b3a76b8757a0ecc78a905d602da70a3c7d14e162a2ed9239cad9f239263c";
    public static final int LENGTH=35730199;
    private final ZipFile zip;
    private static MessageDigest sha() throws IOException {
        try{return MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException e){throw new IOException(e);}
    }
    private static void validate(InputStream src,OutputStream dest)throws IOException {
        byte[] buf=new byte[65536];int bytes=0;MessageDigest md=sha();
        for(int count;(count=src.read(buf))!=-1;){
            bytes+=count;if(bytes>LENGTH)throw new IOException("Wrong pack size");
            md.update(buf,0,count);if(dest!=null)dest.write(buf,0,count);
        }
        if(bytes!=LENGTH)throw new IOException("Incomplete pack");
        StringBuilder s=new StringBuilder();for(byte b:md.digest())s.append(Integer.toHexString((b&255)+256).substring(1));
        if(!s.toString().equals(HASH))throw new IOException("Wrong pack version or contents");
    }
    public static void install(File dir, InputStream src)throws IOException {
        File candidate=File.createTempFile("client-",".partial",dir);
        try{
            try(FileOutputStream dest=new FileOutputStream(candidate)){validate(src,dest);dest.getFD().sync();}
            Files.move(candidate.toPath(),new File(dir,NAME).toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{candidate.delete();}
    }
    public ClientPack(File dir)throws IOException {
        File f=new File(dir,NAME);try(InputStream in=new FileInputStream(f)){validate(in,null);}
        zip=new ZipFile(f);
        if(zip.size()!=564||zip.getEntry("index.html")==null||zip.getEntry("static/js/awn0ps.main.888c7eee.js")==null){zip.close();throw new IOException("Missing client");}
    }
    public synchronized byte[] read(String path)throws IOException {
        if(path.startsWith("/")||path.contains("..")||path.contains("\\"))return null;
        ZipEntry e=zip.getEntry(path);if(e==null||e.isDirectory())return null;
        if(e.getSize()<0||e.getSize()>16*1024*1024)throw new IOException("Unexpected entry size");
        byte[] bytes=new byte[(int)e.getSize()];try(DataInputStream in=new DataInputStream(zip.getInputStream(e))){in.readFully(bytes);}return bytes;
    }
    @Override public synchronized void close()throws IOException{zip.close();}
}
