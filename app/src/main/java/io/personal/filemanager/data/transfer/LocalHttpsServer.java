package io.personal.filemanager.data.transfer;

import javax.net.ssl.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** Small, deliberately restricted HTTP/1.1 transport (TLS for app clients, plain HTTP for browsers): one request per connection,
 * fixed length bodies only, bounded headers/workers, no proxying, no filesystem routing. */
public final class LocalHttpsServer implements AutoCloseable {
    public interface Handler { void handle(Request request, OutputStream response) throws Exception; }
    public static final class Request {
        public final String method, path;
        public final Map<String,String> headers;
        public final long length;
        public final InputStream body;
        private Socket incoming;
        Request(String method, String path, Map<String,String> headers, long length, InputStream body) {
            this.method=method; this.path=path; this.headers=headers; this.length=length; this.body=body;
        }

        /** Only called by the authenticated-route rejection handler, after
         * parse() has validated a fixed length <= MAX_CHUNK. A sender normally
         * writes the complete PUT before reading its response. Closing TLS with
         * unread bytes resets the socket and loses the definitive 401.
         * Discard only the remaining, already bounded bytes: no upload writes,
         * no reading beyond Content-Length, and a six-second total deadline. */
        public void discardRejectedBody() throws IOException {
            if (!(body instanceof Limited)) throw new IOException("Unbounded body");
            Limited limited=(Limited)body;
            if(limited.left==0) return;
            if(incoming==null) throw new IOException("No request socket");
            final long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(6);
            final int oldTimeout=incoming.getSoTimeout();
            byte[] discard=new byte[32768];
            try {
                while(limited.left>0) {
                    long remaining=deadline-System.nanoTime();
                    if(remaining<=0) throw new SocketTimeoutException("Rejected request body timeout");
                    incoming.setSoTimeout((int)Math.max(1,TimeUnit.NANOSECONDS.toMillis(remaining)));
                    if(body.read(discard)<=0) throw new EOFException("Incomplete rejected body");
                }
            } finally {
                if(!incoming.isClosed()) incoming.setSoTimeout(oldTimeout);
            }
        }
    }
    private final ServerSocket listener;
    private final Handler handler;
    private final Set<Socket> clients=ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor workers=new ThreadPoolExecutor(4,4,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(8));
    private volatile boolean closed;
    public LocalHttpsServer(javax.net.ServerSocketFactory factory, Handler handler) throws IOException {
        this.handler=handler;
        listener=factory.createServerSocket(0,16);
        if(listener instanceof SSLServerSocket) ((SSLServerSocket)listener).setEnabledProtocols(new String[]{"TLSv1.2"});
    }
    /** A port is only a reachability hint. TLS pin and trusted peer checks stay mandatory. */
    public LocalHttpsServer(javax.net.ServerSocketFactory factory, int preferredPort, Handler handler) throws IOException {
        this.handler=handler;
        if(preferredPort!=0 && (preferredPort<1024 || preferredPort>65535)) throw new IllegalArgumentException("Invalid receiver port");
        listener=bind(factory,preferredPort);
        if(listener instanceof SSLServerSocket) ((SSLServerSocket)listener).setEnabledProtocols(new String[]{"TLSv1.2"});
    }
    private static ServerSocket bind(javax.net.ServerSocketFactory factory, int port) throws IOException {
        ServerSocket s=factory.createServerSocket();
        try {
            // Set before bind so recently closed connections do not prevent foreground resume.
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(port),16);
            return s;
        } catch(BindException occupied) {
            s.close();
            if(port==0) throw occupied;
            return bind(factory,0); // Keep NSD available when the old port now belongs to another app.
        } catch(IOException | RuntimeException error) {
            s.close();
            throw error;
        }
    }
    public int port() { return listener.getLocalPort(); }
    public void run() {
        while(!closed) {
            try {
                Socket socket=listener.accept();
                if (!socket.getInetAddress().isSiteLocalAddress() && !socket.getInetAddress().isLoopbackAddress()
                        && !socket.getInetAddress().isLinkLocalAddress()) { socket.close(); continue; }
                socket.setSoTimeout(30_000);
                clients.add(socket);
                try { workers.execute(()->serve(socket)); }
                catch(RejectedExecutionException e) { clients.remove(socket); socket.close(); }
            } catch(IOException e) { if(!closed) close(); }
        }
    }
    private void serve(Socket socket) {
        try (socket) {
            if(socket instanceof SSLSocket) ((SSLSocket)socket).startHandshake();
            InputStream in=new BufferedInputStream(socket.getInputStream(),65536);
            OutputStream out=socket.getOutputStream();
            Request request=parse(in);
            request.incoming=socket;
            try { handler.handle(request,out); }
            catch(Exception e) { /* Do not append an error after a partially written download. */ }
        } catch(Exception ignored) {
            // Malformed requests and disconnected clients do not terminate the listener.
        } finally { clients.remove(socket); }
    }
    static Request parse(InputStream in) throws IOException {
        String[] first=line(in,4096).split(" ",-1);
        if(first.length!=3 || !first[2].equals("HTTP/1.1") || !first[0].matches("GET|POST|PUT|DELETE")
                || !first[1].matches("/[a-zA-Z0-9/_-]*")) throw new IOException("Invalid request");
        Map<String,String> headers=new HashMap<>();
        int total=0;
        for(int n=0;;n++) {
            String line=line(in,4096); total+=line.length();
            if(total>16384 || n>40) throw new IOException("Headers too large");
            if(line.isEmpty()) break;
            int colon=line.indexOf(':');
            if(colon<=0) throw new IOException("Invalid header");
            String key=line.substring(0,colon).toLowerCase(Locale.ROOT);
            if(!key.matches("[a-z0-9-]+") || headers.put(key,line.substring(colon+1).trim())!=null)
                throw new IOException("Duplicate or invalid header");
        }
        if(headers.containsKey("transfer-encoding") || headers.containsKey("expect")) throw new IOException("Unsupported framing");
        String host=headers.get("host");
        if(host==null || !host.matches("[0-9.]+:[0-9]+|\\[[0-9a-fA-F:%]+\\]:[0-9]+")) throw new IOException("Numeric local host required");
        String origin=headers.get("origin");
        if(origin!=null && !origin.equals("https://"+host) && !origin.equals("http://"+host)) throw new IOException("Cross origin denied");
        String raw=headers.getOrDefault("content-length","0");
        if(!raw.matches("[0-9]{1,10}")) throw new IOException("Invalid length");
        long length=Long.parseLong(raw);
        if(length>IncomingTransfer.MAX_CHUNK) throw new IOException("Body too large");
        return new Request(first[0],first[1],Collections.unmodifiableMap(headers),length,new Limited(in,length));
    }
    private static String line(InputStream in,int limit) throws IOException {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        for(int n=0;n<limit;n++) {
            int c=in.read(); if(c<0) throw new EOFException();
            if(c=='\r') { if(in.read()!='\n') throw new IOException("Invalid line"); return bytes.toString("US-ASCII"); }
            if(c<32 || c>126) throw new IOException("Invalid header character");
            bytes.write(c);
        }
        throw new IOException("Line too long");
    }
    static final class ByteRange {
        final long start, end;
        ByteRange(long start,long end){this.start=start;this.end=end;}
        long length(){return end-start+1;}
    }
    static ByteRange parseRange(String value,long size) throws IOException {
        if(size<0)throw new IOException("Invalid size");
        if(value==null)return new ByteRange(0,size-1);
        if(size==0 || !value.matches("bytes=[0-9]{0,19}-[0-9]{0,19}"))throw new IOException("Invalid byte range");
        String[] ends=value.substring(6).split("-",-1);
        try {
            if(ends[0].isEmpty()){
                long count=Long.parseLong(ends[1]);
                if(count<=0)throw new IOException("Invalid suffix");
                return new ByteRange(Math.max(0,size-count),size-1);
            }
            long start=Long.parseLong(ends[0]),end=ends[1].isEmpty()?size-1:Math.min(size-1,Long.parseLong(ends[1]));
            if(start<0 || start>=size || end<start)throw new IOException("Unsatisfiable byte range");
            return new ByteRange(start,end);
        }catch(NumberFormatException e){throw new IOException("Invalid byte range",e);}
    }
    static void downloadHeaders(OutputStream out,ByteRange range,long size,boolean partial)throws IOException{
        String extra="Accept-Ranges: bytes\r\n";
        if(partial)extra+="Content-Range: bytes "+range.start+"-"+range.end+"/"+size+"\r\n";
        headers(out,partial?206:200,"application/octet-stream",range.length(),extra);
    }
    static void unsatisfiedRange(OutputStream out,long size)throws IOException{
        headers(out,416,"text/plain",0,"Content-Range: bytes */"+size+"\r\nAccept-Ranges: bytes\r\n");
    }
    public static void headers(OutputStream out,int status,String type,long length) throws IOException {
        headers(out,status,type,length,"");
    }
    private static void headers(OutputStream out,int status,String type,long length,String extra) throws IOException {
        out.write(("HTTP/1.1 "+status+" Response\r\nContent-Type: "+type+"\r\nContent-Length: "+length+
            "\r\n"+extra+"Connection: close\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n"+
            "Referrer-Policy: no-referrer\r\nContent-Security-Policy: default-src 'self'; script-src 'self'; style-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
    }
    public static void reply(OutputStream out,int status,String type,byte[] bytes) throws IOException {
        headers(out,status,type,bytes.length); out.write(bytes); out.flush();
    }
    public void close() {
        closed=true;
        try { listener.close(); } catch(IOException ignored) {}
        for(Socket s:clients) try{s.close();}catch(IOException ignored){}
        workers.shutdownNow();
    }
    private static final class Limited extends InputStream {
        private final InputStream input; private long left;
        Limited(InputStream in,long size){input=in;left=size;}
        public int read() throws IOException {byte[] b=new byte[1]; int n=read(b,0,1);return n<0?-1:b[0]&255;}
        public int read(byte[] b,int off,int len)throws IOException {
            if(left==0)return -1;
            int n=input.read(b,off,(int)Math.min(len,left));
            if(n<0)throw new EOFException(); left-=n; return n;
        }
    }
}
