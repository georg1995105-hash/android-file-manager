package test.files81.lan;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Build;
import android.os.Bundle;
import android.util.Base64;
import android.net.*;
import android.net.nsd.*;
import org.json.*;
import java.net.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.security.SecureRandom;
import java.security.MessageDigest;

// Only a fresh emulator topology companion. No Files install, data, pairing,
// privileged API, VPN bypass, route mutation or multicast filtering changes.
public final class TopologyProbe extends Instrumentation {
    private static final String TYPE="_files81topo._tcp.";
    private static final int PORT=43817;
    private static final Executor DIRECT=Runnable::run;
    private Bundle args;
    private ConnectivityManager cm;
    private NsdManager nsd;
    private String role, other, nonce, iface, deviceIdentityHash;
    private static final SecureRandom RNG=new SecureRandom();
    private InetAddress own, peer;
    private final Set<String> incoming=Collections.synchronizedSet(new HashSet<>());
    private final Map<String,JSONObject> incomingProof=new ConcurrentHashMap<>();
    private final CountDownLatch inboundDone=new CountDownLatch(2);
    @Override public void onCreate(Bundle b){super.onCreate(b);args=b;start();}
    private static JSONObject put(JSONObject j,String key,Object value){
        try{return j.put(key,value==null?JSONObject.NULL:value);}
        catch(JSONException e){throw new IllegalStateException(e);}
    }
    private static String kind(Throwable e){return e.getClass().getSimpleName();}
    private static InetAddress numeric(String s)throws Exception{
        if(s==null||!s.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}"))throw new IllegalArgumentException();
        InetAddress a=InetAddress.getByName(s);
        if(!(a instanceof Inet4Address)||!a.isSiteLocalAddress())throw new IllegalArgumentException();
        return a;
    }
    private boolean noVpn(){
        if(!"off".equals(args.getString("lockdown")))return false;
        Network active=cm.getActiveNetwork();
        if(active!=null){
            NetworkCapabilities c=cm.getNetworkCapabilities(active);
            if(c!=null&&c.hasTransport(NetworkCapabilities.TRANSPORT_VPN))return false;
        }
        for(Network n:cm.getAllNetworks()){
            NetworkCapabilities c=cm.getNetworkCapabilities(n);
            if(c!=null&&c.hasTransport(NetworkCapabilities.TRANSPORT_VPN))return false;
        }
        return true;
    }
    private Network physical(JSONObject out){
        put(out,"offVpnPolicy",noVpn());
        if(!noVpn())return null;
        Network active=cm.getActiveNetwork();
        put(out,"activeHandle",active==null?null:active.getNetworkHandle());
        for(Network n:cm.getAllNetworks()){
            NetworkCapabilities c=cm.getNetworkCapabilities(n);
            LinkProperties l=cm.getLinkProperties(n);
            int expected="wlan0".equals(iface)?NetworkCapabilities.TRANSPORT_WIFI:NetworkCapabilities.TRANSPORT_ETHERNET;
            if(c==null||l==null||!c.hasTransport(expected)||
                c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)||!iface.equals(l.getInterfaceName()))continue;
            boolean hasOwn=false;
            JSONArray routes=new JSONArray();
            for(LinkAddress a:l.getLinkAddresses())if(a.getAddress().equals(own)){hasOwn=true;break;}
            if(!hasOwn)continue;
            boolean connected=false;
            for(RouteInfo r:l.getRoutes()){
                boolean local=iface.equals(r.getInterface())&&r.getDestination().getAddress() instanceof Inet4Address&&
                    r.getDestination().contains(peer)&&(r.getGateway()==null||r.getGateway().isAnyLocalAddress())&&
                    !r.isDefaultRoute();
                if(local){connected=true;routes.put(r.getDestination().toString());}
            }
            put(out,"networkHandle",n.getNetworkHandle());put(out,"networkIsDefault",n.equals(active));
            put(out,"interface",iface);put(out,"transport","wlan0".equals(iface)?"wifi":"ethernet");
            put(out,"exactOwnAddress",hasOwn);put(out,"connectedRouteToPeer",connected);
            put(out,"matchingLocalRoutes",routes);
            put(out,"networkValidated",c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED));
            if(connected)return n;
        }
        return null;
    }
    private static String hex(byte[] data){
        StringBuilder s=new StringBuilder(data.length*2);
        for(byte b:data)s.append(String.format(Locale.ROOT,"%02x",b&0xff));
        return s.toString();
    }
    private static String randomHex(int length){
        byte[] v=new byte[length];RNG.nextBytes(v);return hex(v);
    }
    private static String sha(String v){
        try{return hex(MessageDigest.getInstance("SHA-256").digest(v.getBytes(StandardCharsets.UTF_8)));}
        catch(Exception e){throw new IllegalStateException(e);}
    }
    private static boolean hash(String s){return s!=null&&s.matches("[0-9a-f]{64}");}
    private String loadIdentity(){
        // Independent random identity in this disposable companion installation only.
        // No MAC/device identifiers, privileged reads or owner's Files state.
        android.content.SharedPreferences p=getTargetContext().getSharedPreferences("private-topology-id",0);
        String id=p.getString("hash",null);
        if(id==null){
            id=sha(randomHex(32));
            if(!p.edit().putString("hash",id).commit())throw new IllegalStateException("Companion identity write failed");
        }
        if(!hash(id))throw new IllegalStateException("Invalid companion identity");
        return id;
    }
    private String label(String who){return "Files81-topo-"+nonce+"-"+who;}
    private String message(String leg,String challenge){
        return nonce+":"+role+":"+leg+":"+deviceIdentityHash+":"+challenge;
    }
    private void serve(ServerSocket server){
        try{
            server.setSoTimeout(750);
            long until=android.os.SystemClock.elapsedRealtime()+46_000L;
            while(!server.isClosed()&&android.os.SystemClock.elapsedRealtime()<until&&inboundDone.getCount()!=0){
                try(Socket s=server.accept()){
                    s.setSoTimeout(1500);
                    if(!s.getInetAddress().equals(peer)||!s.getLocalAddress().equals(own)||!noVpn())continue;
                    String[] m=new DataInputStream(s.getInputStream()).readUTF().split(":",-1);
                    if(m.length!=5||!nonce.equals(m[0])||!other.equals(m[1])||
                       !("direct".equals(m[2])||"nsd".equals(m[2]))||!hash(m[3])||
                       deviceIdentityHash.equals(m[3])||!m[4].matches("[0-9a-f]{32}"))continue;
                    String leg=m[2],peerHash=m[3],challengeHash=sha(m[4]);
                    JSONObject known=incomingProof.get(leg);
                    // An idempotent retry may echo the same challenge, but never
                    // substitute a new identity or challenge for an accepted leg.
                    if(known!=null&&(!peerHash.equals(known.optString("peerIdentityHash"))||
                                      !challengeHash.equals(known.optString("challengeHash"))))continue;
                    for(JSONObject p:incomingProof.values()){
                        if(!peerHash.equals(p.optString("peerIdentityHash")))throw new IOException("Unexpected peer identity");
                    }
                    DataOutputStream d=new DataOutputStream(s.getOutputStream());
                    d.writeUTF("ok:"+nonce+":"+role+":"+leg+":"+deviceIdentityHash+":"+m[4]);d.flush();
                    if(known==null){
                        JSONObject proof=new JSONObject();
                        put(proof,"peerIdentityHash",peerHash);put(proof,"challengeHash",challengeHash);
                        put(proof,"exactSourceAndDestination",true);
                        incomingProof.put(leg,proof);
                        if(incoming.add(leg))inboundDone.countDown();
                    }
                }catch(SocketTimeoutException ignored){}
                catch(IOException ignored){if(server.isClosed())break;}
            }
        }catch(IOException ignored){}
    }
    private JSONObject connect(Network n,String leg,InetAddress dest,int port){
        JSONObject out=new JSONObject(); put(out,"sourceMatches",false);put(out,"exactChallengeEcho",false);
        if(n==null||!noVpn()||!peer.equals(dest)||port!=PORT)return put(out,"status","not-run-network-or-endpoint");
        String challenge=randomHex(16);put(out,"challengeHash",sha(challenge));
        long until=android.os.SystemClock.elapsedRealtime()+13_000L;
        int attempts=0;
        while(android.os.SystemClock.elapsedRealtime()<until && noVpn()){
            attempts++;
            // Ordinary per-Network socket on explicitly identified local-only Wi-Fi/Ethernet.
            try(Socket s=n.getSocketFactory().createSocket()){
                s.connect(new InetSocketAddress(dest,port),1200);s.setSoTimeout(1800);
                boolean source=s.getLocalAddress().equals(own)&&s.getInetAddress().equals(peer);
                put(out,"sourceMatches",source);
                if(!source)break;
                DataOutputStream d=new DataOutputStream(s.getOutputStream());
                d.writeUTF(message(leg,challenge));d.flush();
                String[] r=new DataInputStream(s.getInputStream()).readUTF().split(":",-1);
                boolean echo=r.length==6&&"ok".equals(r[0])&&nonce.equals(r[1])&&other.equals(r[2])&&
                    leg.equals(r[3])&&hash(r[4])&&!deviceIdentityHash.equals(r[4])&&challenge.equals(r[5]);
                put(out,"exactChallengeEcho",echo);
                if(echo){
                    put(out,"peerIdentityHash",r[4]);put(out,"attempts",attempts);
                    put(out,"peer",peer.getHostAddress());
                    return put(out,"status","peer-confirmed");
                }
            }catch(Exception e){put(out,"lastException",kind(e));}
            try{Thread.sleep(350);}catch(InterruptedException e){break;}
        }
        put(out,"attempts",attempts);return put(out,"status","peer-unconfirmed");
    }
    private final class Registration implements NsdManager.RegistrationListener{
        final JSONObject out=new JSONObject();final CountDownLatch done=new CountDownLatch(1);
        boolean attempted=false;
        @Override public void onServiceRegistered(NsdServiceInfo i){
            synchronized(out){put(out,"registered",true);put(out,"exactName",label(role).equals(i.getServiceName()));}done.countDown();
        }
        @Override public void onRegistrationFailed(NsdServiceInfo i,int e){
            synchronized(out){put(out,"registrationError",e);}done.countDown();
        }
        @Override public void onServiceUnregistered(NsdServiceInfo i){}
        @Override public void onUnregistrationFailed(NsdServiceInfo i,int e){}
        void start(Network n)throws InterruptedException{
            NsdServiceInfo i=new NsdServiceInfo();i.setServiceName(label(role));i.setServiceType(TYPE);i.setPort(PORT);
            if(Build.VERSION.SDK_INT>=33)i.setNetwork(n);
            synchronized(out){put(out,"registered",false);put(out,"exactName",false);
                put(out,"registrationScope",Build.VERSION.SDK_INT>=33?iface+" Network":"legacy Android");}
            try{attempted=true;nsd.registerService(i,NsdManager.PROTOCOL_DNS_SD,this);}
            catch(Exception e){synchronized(out){put(out,"registerException",kind(e));}done.countDown();}
            done.await(4,TimeUnit.SECONDS);
        }
        void close(){if(attempted)try{nsd.unregisterService(this);}catch(Exception ignored){}}
    }
    private final class Browse implements NsdManager.DiscoveryListener{
        final JSONObject out=new JSONObject(); final CountDownLatch done=new CountDownLatch(1);
        final Network n;
        boolean active=true,resolving=false;InetAddress resolved;int port=0;
        Browse(Network n){this.n=n;put(out,"started",false);put(out,"exactServiceFound",false);
            put(out,"exactPeerResolved",false);}
        @Override public synchronized void onDiscoveryStarted(String t){if(active)put(out,"started",true);}
        @Override public synchronized void onStartDiscoveryFailed(String t,int c){if(active)put(out,"startError",c);done.countDown();}
        @Override public void onDiscoveryStopped(String t){}
        @Override public void onStopDiscoveryFailed(String t,int c){}
        @Override public void onServiceLost(NsdServiceInfo i){}
        @Override public synchronized void onServiceFound(NsdServiceInfo i){
            if(!active||resolving||resolved!=null||!label(other).equals(i.getServiceName()))return;
            put(out,"exactServiceFound",true);resolving=true;
            if(Build.VERSION.SDK_INT>=33&&i.getNetwork()!=null)
                put(out,"foundOnExpectedNetwork",n.equals(i.getNetwork()));
            try{
                nsd.resolveService(i,new NsdManager.ResolveListener(){
                    @Override public void onResolveFailed(NsdServiceInfo q,int c){
                        synchronized(Browse.this){if(active){put(out,"resolveError",c);resolving=false;}}
                    }
                    @Override public void onServiceResolved(NsdServiceInfo q){
                        synchronized(Browse.this){
                            if(!active)return;
                            List<InetAddress> ad=Build.VERSION.SDK_INT>=34?q.getHostAddresses():Collections.singletonList(q.getHost());
                            put(out,"addressCount",ad.size());
                            boolean netOkay=Build.VERSION.SDK_INT<33||q.getNetwork()==null||n.equals(q.getNetwork());
                            put(out,"resolvedOnExpectedNetwork",netOkay);
                            if(netOkay&&ad.contains(peer)&&PORT==q.getPort()){
                                resolved=peer;port=q.getPort();
                                put(out,"exactPeerResolved",true);put(out,"peer",peer.getHostAddress());
                                put(out,"port",port);done.countDown();
                            }else put(out,"resolvedEndpointMismatch",true);
                            resolving=false;
                        }
                    }
                });
            }catch(Exception e){put(out,"resolveException",kind(e));resolving=false;}
        }
        void run()throws InterruptedException{
            boolean begun=false;
            try{
                if(Build.VERSION.SDK_INT>=33){
                    put(out,"discoveryScope",iface+" Network");
                    nsd.discoverServices(TYPE,NsdManager.PROTOCOL_DNS_SD,n,DIRECT,this);
                }else{put(out,"discoveryScope","legacy Android");nsd.discoverServices(TYPE,NsdManager.PROTOCOL_DNS_SD,this);}
                begun=true;done.await(15,TimeUnit.SECONDS);
            }catch(Exception e){synchronized(this){put(out,"exception",kind(e));}}
            finally{
                synchronized(this){active=false;}
                if(begun)try{nsd.stopServiceDiscovery(this);}catch(Exception ignored){}
            }
        }
    }
    @Override public void onStart(){
        JSONObject out=new JSONObject();Registration registration=null;ServerSocket server=null;
        ExecutorService workers=Executors.newFixedThreadPool(2);
        try{
            role=args.getString("role");other=args.getString("other");iface=args.getString("iface");
            if(!("wlan0".equals(iface)||"eth0".equals(iface)))throw new IllegalArgumentException();
            if(!(("phone".equals(role)&&"tv".equals(other))||("tv".equals(role)&&"phone".equals(other))||
                 ("phone1".equals(role)&&"phone2".equals(other))||("phone2".equals(role)&&"phone1".equals(other))))
                throw new IllegalArgumentException();
            nonce=args.getString("nonce");if(nonce==null||!nonce.matches("[0-9a-f]{12}"))throw new IllegalArgumentException();
            own=numeric(args.getString("own"));peer=numeric(args.getString("peer"));if(own.equals(peer))throw new IllegalArgumentException();
            put(out,"role",role);put(out,"model",Build.MODEL);put(out,"api",Build.VERSION.SDK_INT);
            deviceIdentityHash=loadIdentity();put(out,"deviceIdentityHash",deviceIdentityHash);
            cm=getTargetContext().getSystemService(ConnectivityManager.class);
            nsd=getTargetContext().getSystemService(NsdManager.class);
            Network n=physical(out);if(n==null)throw new IllegalStateException("No permitted exact local physical route");
            server=new ServerSocket(PORT,8,own);ServerSocket listener=server;
            workers.submit(()->serve(listener));
            // Independent IP reachability starts before NSD results and doesn't replace them.
            Future<JSONObject> direct=workers.submit(()->connect(n,"direct",peer,PORT));
            registration=new Registration();registration.start(n);
            Browse browse=new Browse(n);browse.run();
            put(out,"androidNsd",browse.out);
            synchronized(registration.out){put(out,"advertisement",new JSONObject(registration.out.toString()));}
            put(out,"directSocket",direct.get(10,TimeUnit.SECONDS));
            // Only a genuinely resolved exact NSD endpoint is used for this distinct leg.
            if(browse.resolved!=null)put(out,"nsdSocket",connect(n,"nsd",browse.resolved,browse.port));
            else put(out,"nsdSocket",put(new JSONObject(),"status","no-exact-nsd-endpoint"));
            inboundDone.await(12,TimeUnit.SECONDS);
            put(out,"incomingDirect",incoming.contains("direct"));put(out,"incomingNsd",incoming.contains("nsd"));
            JSONObject inbound=new JSONObject();
            for(Map.Entry<String,JSONObject> entry:incomingProof.entrySet())put(inbound,entry.getKey(),entry.getValue());
            put(out,"incomingProof",inbound);
        }catch(Exception e){put(out,"errorClass",kind(e));}
        finally{
            if(registration!=null)registration.close();
            if(server!=null)try{server.close();}catch(IOException ignored){}
            workers.shutdownNow();
            Bundle b=new Bundle();
            b.putString("json64",Base64.encodeToString(out.toString().getBytes(StandardCharsets.UTF_8),Base64.NO_WRAP));
            finish(Activity.RESULT_OK,b);
        }
    }
}
