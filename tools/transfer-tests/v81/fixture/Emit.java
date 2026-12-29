package test.files81.sender;
import android.app.Activity;
import android.os.Bundle;
import android.net.Uri;
import android.content.*;
import java.util.ArrayList;
/** Independent UI-less test source. Android's unfiltered chooser issues real temporary read grants. */
public class Emit extends Activity {
 public void onCreate(Bundle b) {super.onCreate(b);
  if(Intent.ACTION_VIEW.equals(getIntent().getAction())){viewReceived();return;}
  String[] names=getIntent().getStringExtra("names").split(",");
  if(names.length<1||names.length>3)throw new IllegalArgumentException();
  ArrayList<Uri> uris=new ArrayList<>();
  for(String name:names)uris.add(Streams.uri(name));
  Intent share=new Intent(names.length==1?Intent.ACTION_SEND:Intent.ACTION_SEND_MULTIPLE);
  share.setType("application/octet-stream");share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
  ClipData clips=ClipData.newRawUri("Synthetic fixture",uris.get(0));
  for(int i=1;i<uris.size();i++)clips.addItem(new ClipData.Item(uris.get(i)));
  if(names.length==1)share.putExtra(Intent.EXTRA_STREAM,uris.get(0));
  else share.putParcelableArrayListExtra(Intent.EXTRA_STREAM,uris);
  share.setClipData(clips);startActivity(Intent.createChooser(share,"Share fixture"));finish();
 }
 /** Verify a selected, explicitly granted app-private disposable received URI; no raw path access. */
 private void viewReceived(){
  try{
   Intent incoming=getIntent();Uri uri=incoming.getData();
   if(uri==null||!"content".equals(uri.getScheme())||!"io.personal.filemanager.files".equals(uri.getAuthority())||
      uri.getPathSegments().size()!=2||!"received".equals(uri.getPathSegments().get(0))||
      (incoming.getFlags()&Intent.FLAG_GRANT_READ_URI_PERMISSION)==0||
      checkUriPermission(uri,android.os.Process.myPid(),android.os.Process.myUid(),Intent.FLAG_GRANT_READ_URI_PERMISSION)
        !=android.content.pm.PackageManager.PERMISSION_GRANTED)throw new SecurityException();
   String n=uri.getLastPathSegment();
   if(n==null||!n.matches("fa81-(old-tv|phone-one|phone-two|tv-back|restart-a|restart-b|with-vpn|vpn-back|reconnected)\\.bin"))throw new SecurityException();
   java.security.MessageDigest md=java.security.MessageDigest.getInstance("SHA-256");int total=0;
   try(java.io.InputStream in=getContentResolver().openInputStream(uri)){
    if(in==null)throw new java.io.IOException();
    byte[] buf=new byte[4096];int r;
    while((r=in.read(buf))!=-1){total+=r;if(total>100000)throw new java.io.IOException();md.update(buf,0,r);}
   }
   StringBuilder hex=new StringBuilder();for(byte b:md.digest())hex.append(String.format(java.util.Locale.ROOT,"%02x",b&255));
   String result="verified "+n+" bytes="+total+" sha256="+hex+" uid="+android.os.Process.myUid();
   android.util.Log.i("Files81View",result);
   android.widget.TextView text=new android.widget.TextView(this);text.setText("Files81 fixture verified\n"+n);text.setTextSize(20);setContentView(text);
  }catch(Exception e){
   android.util.Log.e("Files81View","Fixture URI read failed: "+e.getClass().getSimpleName());
   android.widget.TextView text=new android.widget.TextView(this);text.setText("Files81 fixture read failed");setContentView(text);
  }
 }
}
