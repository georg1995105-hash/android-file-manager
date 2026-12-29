package test.files81.sender;
import android.net.VpnService;import android.app.*;import android.content.Intent;import android.os.ParcelFileDescriptor;import android.util.Log;
/** No proxy/Internet traffic. The real Android VPN owns only a documentation-only /32. */
public class TestVpn extends VpnService {
 private ParcelFileDescriptor fd;
 public int onStartCommand(Intent i,int flags,int start){
  NotificationManager nm=getSystemService(NotificationManager.class);
  nm.createNotificationChannel(new NotificationChannel("qa","Fixture VPN",NotificationManager.IMPORTANCE_LOW));
  startForeground(81,new Notification.Builder(this,"qa").setSmallIcon(android.R.drawable.ic_lock_lock).setContentTitle("Synthetic LAN-visible VPN").build());
  if(fd==null)fd=new Builder().setSession("Files81-Split-Fixture").addAddress("192.0.2.2",32).addRoute("192.0.2.1",32).establish();
  if(fd==null){stopSelf();return START_NOT_STICKY;}Log.i("Files81Vpn","established");return START_NOT_STICKY;
 }
 public void onDestroy(){try{if(fd!=null)fd.close();}catch(java.io.IOException ignored){}finally{fd=null;super.onDestroy();}}
}
