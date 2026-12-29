package test.files81.sender;
import android.content.*; import android.net.Uri; import android.database.*;
import android.os.*; import android.provider.OpenableColumns; import android.util.Log;
import java.io.*; import java.nio.charset.StandardCharsets;
public class Streams extends ContentProvider {
 static final String AUTH="test.files81.sender.streams";
 static String valid(String n){if(n==null||!n.matches("fa81-[a-z0-9-]{1,48}\\.bin"))throw new IllegalArgumentException();return n;}
 static Uri uri(String n){return new Uri.Builder().scheme("content").authority(AUTH).appendPath(valid(n)).build();}
 String name(Uri u){String n=valid(u.getLastPathSegment());if(!uri(n).equals(u))throw new IllegalArgumentException();return n;}
 byte[] unit(String n){return ("Files81|"+n+"\n").getBytes(StandardCharsets.UTF_8);}
 public boolean onCreate(){return true;}
 public String getType(Uri u){name(u);return "application/octet-stream";}
 public Cursor query(Uri u,String[] p,String w,String[] args,String order){String n=name(u);if(p==null)p=new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE};
  MatrixCursor c=new MatrixCursor(p);MatrixCursor.RowBuilder row=c.newRow();
  for(String col:p)row.add(OpenableColumns.DISPLAY_NAME.equals(col)?n:OpenableColumns.SIZE.equals(col)?unit(n).length*197L:null);return c;}
 public synchronized ParcelFileDescriptor openFile(Uri u,String mode)throws FileNotFoundException{
  if(!mode.equals("r"))throw new FileNotFoundException();String n=name(u);File f=new File(getContext().getFilesDir(),n);
  try(FileOutputStream s=new FileOutputStream(f)){for(int i=0;i<197;i++)s.write(unit(n));}
  catch(IOException e){throw new FileNotFoundException();}
  Log.i("Files81Grant","open "+n+" uid="+Binder.getCallingUid());return ParcelFileDescriptor.open(f,ParcelFileDescriptor.MODE_READ_ONLY);}
 public Uri insert(Uri u,ContentValues v){throw new UnsupportedOperationException();} public int delete(Uri u,String a,String[] b){throw new UnsupportedOperationException();}
 public int update(Uri u,ContentValues v,String a,String[] b){throw new UnsupportedOperationException();}
}
