package test.files81.sender;
import android.app.Activity;import android.os.Bundle;import android.content.Intent;import android.net.VpnService;
public class VpnSetup extends Activity {
 public void onCreate(Bundle b){super.onCreate(b);Intent c=VpnService.prepare(this);if(c!=null)startActivityForResult(c,91);else begin();}
 public void onActivityResult(int r,int v,Intent d){super.onActivityResult(r,v,d);if(r==91&&v==RESULT_OK)begin();else finish();}
 private void begin(){startForegroundService(new Intent(this,TestVpn.class));finish();}
}
