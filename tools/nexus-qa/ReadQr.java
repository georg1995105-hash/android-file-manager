import com.google.zxing.*;
import com.google.zxing.common.*;
import com.google.zxing.qrcode.QRCodeReader;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.Map;
import javax.imageio.ImageIO;
/** Only decodes pixels captured from the tested APK, never generates an expected QR. */
public class ReadQr {
    public static void main(String[] args) throws Exception {
        BufferedImage im=ImageIO.read(Path.of(args[0]).toFile());
        int x=Integer.parseInt(args[1]), y=Integer.parseInt(args[2]);
        int w=Integer.parseInt(args[3])-x, h=Integer.parseInt(args[4])-y;
        int[] rgb=im.getRGB(x,y,w,h,null,0,w);
        var bitmap=new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(w,h,rgb)));
        System.out.print(new QRCodeReader().decode(bitmap,Map.of(DecodeHintType.TRY_HARDER,true)).getText());
    }
}
