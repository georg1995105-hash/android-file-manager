package test.files81.sender;
import android.app.Activity;
import android.os.Bundle;
import android.net.Uri;
import android.content.*;
import java.util.ArrayList;
/** Independent UI-less test source. Android's unfiltered chooser issues real temporary read grants. */
public class Emit extends Activity {
 public void onCreate(Bundle b) {super.onCreate(b);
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
}
