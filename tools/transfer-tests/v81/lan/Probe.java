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
import java.util.*;
import java.util.concurrent.*;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.*;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.security.cert.CertificateException;

// Runs as its own test-only UID on an isolated AVD. No app data access,
// packet capture, enrollment, VPN bypass, multicast lock or port forwarding.
public final class Probe extends Instrumentation {
    private static final String PRODUCT = "_pfmtransfer._tcp.";
    private static final String CONTROL = "_files81qa._tcp.";
    private Bundle args;
    private ConnectivityManager cm;
    private NsdManager nsd;
    private final Executor dispatch = Runnable::run;

    @Override public void onCreate(Bundle b) { super.onCreate(b); args=b; start(); }
    private static JSONObject put(JSONObject j, String k, Object v) {
        try { return j.put(k,v==null?JSONObject.NULL:v); }
        catch (JSONException e) { throw new IllegalStateException(e); }
    }
    private static String kind(Throwable e){return e.getClass().getSimpleName();}
    private static boolean private4(InetAddress a) {
        return a instanceof Inet4Address && a.isSiteLocalAddress();
    }
    private static InetAddress numeric(String s) throws Exception {
        if (s==null || !s.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) throw new IllegalArgumentException();
        InetAddress a=InetAddress.getByName(s);
        if (!private4(a)) throw new IllegalArgumentException();
        return a;
    }
    private static JSONArray types(NetworkCapabilities c) {
        JSONArray t=new JSONArray();
        if(c==null)return t;
        if(c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))t.put("wifi");
        if(c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))t.put("ethernet");
        if(c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))t.put("cellular");
        if(c.hasTransport(NetworkCapabilities.TRANSPORT_VPN))t.put("vpn");
        return t;
    }
    private static boolean vpn(NetworkCapabilities c) {
        return c!=null && c.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
    }
    private static boolean physical(NetworkCapabilities c) {
        return c!=null && !vpn(c) && (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                                      c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET));
    }
    private Network inventory(JSONObject out, InetAddress mine) {
        Network active=cm.getActiveNetwork(), chosen=null;
        put(out,"defaultHandle",active==null?null:active.getNetworkHandle());
        NetworkCapabilities activeCaps=active==null?null:cm.getNetworkCapabilities(active);
        put(out,"activeTransports",types(activeCaps));
        boolean lockdown="1".equals(args.getString("lockdown"));
        boolean anyVpn=vpn(activeCaps);
        JSONArray links=new JSONArray();
        for(Network n:cm.getAllNetworks()){
            NetworkCapabilities c=cm.getNetworkCapabilities(n);
            anyVpn|=vpn(c);
            if(!physical(c))continue;
            LinkProperties lp=cm.getLinkProperties(n);
            if(lp==null) continue;
            JSONObject l=new JSONObject();
            put(l,"handle",n.getNetworkHandle()); put(l,"default",n.equals(active));
            put(l,"interface",lp.getInterfaceName()); put(l,"transports",types(c));
            JSONArray a=new JSONArray(),r=new JSONArray();
            for(LinkAddress la:lp.getLinkAddresses())if(private4(la.getAddress())){
                a.put(la.getAddress().getHostAddress()+"/"+la.getPrefixLength());
                if(la.getAddress().equals(mine)) chosen=n;
            }
            for(RouteInfo route:lp.getRoutes()){
                InetAddress dst=route.getDestination().getAddress(), gw=route.getGateway();
                if(dst instanceof Inet4Address && (private4(dst)||route.isDefaultRoute()) &&
                    (gw==null||gw.isAnyLocalAddress()||private4(gw))) {
                    JSONObject row=new JSONObject();
                    put(row,"destination",route.getDestination().toString());
                    put(row,"gateway",gw==null?null:gw.getHostAddress());
                    put(row,"interface",route.getInterface()); r.put(row);
                }
            }
            put(l,"addresses",a); put(l,"routes",r); links.put(l);
        }
        put(out,"physicalNetworks",links); put(out,"vpnActive",anyVpn); put(out,"lockdownConfigured",lockdown);
        boolean allowed=!anyVpn && !lockdown && chosen!=null;
        put(out,"offVpnFixture",allowed);
        put(out,"chosenPhysicalHandle",chosen==null?null:chosen.getNetworkHandle());
        return allowed?chosen:null;
    }

    private boolean stillOffVpn(){
        if("1".equals(args.getString("lockdown")))return false;
        Network active=cm.getActiveNetwork();
        if(active!=null && vpn(cm.getNetworkCapabilities(active)))return false;
        for(Network n:cm.getAllNetworks())if(vpn(cm.getNetworkCapabilities(n)))return false;
        return true;
    }

    private static byte[] pinBytes(String hex){
        if(hex==null || !hex.matches("[0-9A-Fa-f]{64}"))return null;
        byte[] out=new byte[32];
        for(int i=0;i<out.length;i++)out[i]=(byte)Integer.parseInt(hex.substring(2*i,2*i+2),16);
        return out;
    }
    private JSONObject tcp(InetAddress peer, int port, Network local) {
        JSONObject out=new JSONObject();
        if(port<1||port>65535) return put(out,"status","no-peer-qr-endpoint");
        if(local==null || !stillOffVpn())return put(out,"status","not-run-network-policy");
        // Ordinary per-Network socket on the exact off-VPN local Wi-Fi. The optional TLS check uses the exact
        // ephemeral peer QR certificate SHA-256, never trust-all or enrollment.
        byte[] expected=pinBytes(args.getString("peerPin"));
        try(Socket s=local.getSocketFactory().createSocket()){
            s.connect(new InetSocketAddress(peer,port),2500);
            InetAddress source=s.getLocalAddress();
            put(out,"status","connected"); put(out,"sourceIsPhysicalFixture",
                source.getHostAddress().equals(args.getString("own")));
            put(out,"peer",peer.getHostAddress()); put(out,"port",port);
            if(expected==null){put(out,"tlsPeerCertificate","no-fixture-pin");return out;}
            if(!stillOffVpn()){put(out,"tlsPeerCertificate","not-run-network-policy");return out;}
            try{
                X509TrustManager pinned=new X509TrustManager(){
                    public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[0];}
                    public void checkClientTrusted(X509Certificate[] chain,String auth) throws CertificateException{
                        throw new CertificateException("Client certificates not used");
                    }
                    public void checkServerTrusted(X509Certificate[] chain,String auth) throws CertificateException{
                        if(chain==null||chain.length==0)throw new CertificateException("No peer certificate");
                        try{
                            chain[0].checkValidity();
                            byte[] actual=MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded());
                            if(!MessageDigest.isEqual(actual,expected))throw new CertificateException("Wrong fixture certificate");
                        }catch(CertificateException e){throw e;}
                        catch(Exception e){throw new CertificateException("Certificate check failed",e);}
                    }
                };
                SSLContext ssl=SSLContext.getInstance("TLS");
                ssl.init(null,new TrustManager[]{pinned},null);
                try(SSLSocket channel=(SSLSocket)ssl.getSocketFactory().createSocket(s,peer.getHostAddress(),port,false)){
                    channel.setSoTimeout(3500);
                    channel.startHandshake();
                    put(out,"tlsPeerCertificate","exact-pinned-peer");
                }
            }catch(Exception e){put(out,"tlsPeerCertificate","not-proven");put(out,"tlsException",kind(e));}
        }catch(Exception e){put(out,"status","failed"); put(out,"exception",kind(e));}
        return out;
    }

    private final class Browse implements NsdManager.DiscoveryListener {
        private final String type,expected;
        private final InetAddress peer;
        private final Object m=new Object();
        private final JSONObject out=new JSONObject();
        private final CountDownLatch done=new CountDownLatch(1);
        private boolean resolving=false, active=true, resolved=false;
        Browse(String type,String expected,InetAddress peer){
            this.type=type; this.expected=expected; this.peer=peer;
            put(out,"started",false);put(out,"foundExact",false);put(out,"resolvedPeer",false);
        }
        @Override public void onDiscoveryStarted(String t){synchronized(m){if(active)put(out,"started",true);}}
        @Override public void onStartDiscoveryFailed(String t,int c){synchronized(m){if(active)put(out,"startError",c);}done.countDown();}
        @Override public void onDiscoveryStopped(String t){}
        @Override public void onStopDiscoveryFailed(String t,int c){}
        @Override public void onServiceLost(NsdServiceInfo i){}
        @Override public void onServiceFound(NsdServiceInfo i) {
            synchronized(m){
                if(!active || resolving || resolved || !expected.equals(i.getServiceName()))return;
                put(out,"foundExact",true);
                if(Build.VERSION.SDK_INT>=33 && i.getNetwork()!=null)
                    put(out,"foundNetworkHandle",i.getNetwork().getNetworkHandle());
                resolving=true;
                try {
                    nsd.resolveService(i,new NsdManager.ResolveListener(){
                        @Override public void onResolveFailed(NsdServiceInfo info,int c){
                            synchronized(m){if(active){put(out,"resolveError",c);resolving=false;}}
                        }
                        @Override public void onServiceResolved(NsdServiceInfo info){
                            synchronized(m){
                                if(!active)return;
                                List<InetAddress> all;
                                if(Build.VERSION.SDK_INT>=34)all=info.getHostAddresses();
                                else all=Collections.singletonList(info.getHost());
                                put(out,"resolvedAddressCount",all.size());
                                // Never report address data outside the exact disposable peer.
                                if(all.contains(peer)){
                                    resolved=true; put(out,"resolvedPeer",true);
                                    put(out,"address",peer.getHostAddress());put(out,"port",info.getPort());
                                    if(Build.VERSION.SDK_INT>=33 && info.getNetwork()!=null)
                                        put(out,"resolvedNetworkHandle",info.getNetwork().getNetworkHandle());
                                }else put(out,"resolvedAddressMismatch",true);
                                resolving=false;
                            }
                            if(resolved)done.countDown();
                        }
                    });
                }catch(Exception e){put(out,"resolveException",kind(e));resolving=false;}
            }
        }
        JSONObject run(Network n, int seconds) {
            put(out,"type",type); put(out,"expected",expected);
            if(n==null || !stillOffVpn())return put(out,"scope","not-run-network-policy");
            try {
                if(Build.VERSION.SDK_INT>=33){
                    put(out,"scope","explicit_physical_network");
                    nsd.discoverServices(type,NsdManager.PROTOCOL_DNS_SD,n,dispatch,this);
                }else{
                    put(out,"scope","legacy_default");
                    nsd.discoverServices(type,NsdManager.PROTOCOL_DNS_SD,this);
                }
                done.await(seconds,TimeUnit.SECONDS);
            }catch(Exception e){synchronized(m){put(out,"exception",kind(e));}}
            finally{
                synchronized(m){active=false;}
                try{nsd.stopServiceDiscovery(this);}catch(Exception ignored){}
            }
            return out;
        }
    }

    private final class Advertisement implements NsdManager.RegistrationListener, AutoCloseable {
        final JSONObject out=new JSONObject();
        private ServerSocket listener;
        private boolean attempted;
        @Override public void onServiceRegistered(NsdServiceInfo i){
            synchronized(out){put(out,"registered",true);put(out,"exactName",args.getString("control").equals(i.getServiceName()));}
        }
        @Override public void onRegistrationFailed(NsdServiceInfo i,int code){synchronized(out){put(out,"registrationError",code);}}
        @Override public void onServiceUnregistered(NsdServiceInfo i){}
        @Override public void onUnregistrationFailed(NsdServiceInfo i,int code){}
        void register(InetAddress own,Network n){
            if(n==null || !stillOffVpn()){put(out,"status","not-run-network-policy");return;}
            try{
                listener=new ServerSocket(0,2,own);
                NsdServiceInfo i=new NsdServiceInfo();
                i.setServiceName(args.getString("control"));i.setServiceType(CONTROL);i.setPort(listener.getLocalPort());
                synchronized(out){put(out,"registered",false);put(out,"port",listener.getLocalPort());}
                attempted=true; nsd.registerService(i,NsdManager.PROTOCOL_DNS_SD,this);
            }catch(Exception e){synchronized(out){put(out,"exception",kind(e));}}
        }
        public void close(){
            if(attempted)try{nsd.unregisterService(this);}catch(Exception ignored){}
            if(listener!=null)try{listener.close();}catch(Exception ignored){}
        }
    }

    @Override public void onStart() {
        JSONObject result=new JSONObject(); Advertisement adv=null;
        try{
            cm=getTargetContext().getSystemService(ConnectivityManager.class);
            nsd=getTargetContext().getSystemService(NsdManager.class);
            InetAddress own=numeric(args.getString("own")),peer=numeric(args.getString("peer"));
            if(own.equals(peer))throw new IllegalArgumentException();
            String expected=new String(Base64.decode(args.getString("peerName64"),Base64.DEFAULT),StandardCharsets.UTF_8);
            String role=args.getString("role");
            put(result,"api",Build.VERSION.SDK_INT); put(result,"model",Build.MODEL); put(result,"role",role);
            Network n=inventory(result,own);
            String mode=args.getString("mode");
            put(result,"mode",mode);
            if("product".equals(mode)){
                put(result,"tcp",tcp(peer,Integer.parseInt(args.getString("peerPort")),n));
                Browse product=new Browse(PRODUCT,expected,peer);
                put(result,"product",product.run(n,14));
            }else if("control".equals(mode) && "tv".equals(role)){
                adv=new Advertisement();adv.register(own,n);
                Thread.sleep(22_000);
                synchronized(adv.out){put(result,"controlAdvertiser",new JSONObject(adv.out.toString()));}
            }else if("control".equals(mode) && "phone".equals(role)){
                Thread.sleep(1200);
                put(result,"control",new Browse(CONTROL,args.getString("control"),peer).run(n,14));
            }else throw new IllegalArgumentException();
        }catch(Exception e){put(result,"fixtureError",kind(e));}
        finally{
            if(adv!=null)adv.close();
            Bundle b=new Bundle();
            b.putString("json64",Base64.encodeToString(result.toString().getBytes(StandardCharsets.UTF_8),Base64.NO_WRAP));
            finish(Activity.RESULT_OK,b);
        }
    }
}
