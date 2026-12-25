import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.nio.charset.StandardCharsets;
import javax.imageio.ImageIO;

/** Contact sheets are scaling of exact PNGs, not synthesized application screens. */
public class ComposeNexusSheet {
    private static byte[] readBlock(DataInputStream in, int max) throws Exception {
        int n=in.readInt();
        if (n<1 || n>max) throw new IllegalArgumentException("Invalid input frame length");
        byte[] data=in.readNBytes(n);
        if(data.length!=n) throw new IllegalArgumentException("Truncated input frame");
        return data;
    }
    public static void main(String[] args) throws Exception {
        DataInputStream in=new DataInputStream(System.in);
        int n=in.readInt();
        if(n<1 || n>8) throw new IllegalArgumentException("Expected 1..8 captured screens");
        final int cellWidth=410, cellHeight=320, gutter=6, cols=2, rows=(n+1)/2;
        BufferedImage sheet=new BufferedImage(cols*cellWidth+(cols+1)*gutter,rows*cellHeight+(rows+1)*gutter,BufferedImage.TYPE_INT_RGB);
        Graphics2D g=sheet.createGraphics();
        try {
            g.setColor(new Color(0x192633)); g.fillRect(0,0,sheet.getWidth(),sheet.getHeight());
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            for(int i=0;i<n;i++) {
                String label=new String(readBlock(in,1024),StandardCharsets.UTF_8);
                byte[] png=readBlock(in,32*1024*1024);
                BufferedImage img=ImageIO.read(new ByteArrayInputStream(png));
                if(img==null || img.getWidth()<1 || img.getHeight()<1) throw new IllegalArgumentException("Unreadable original screenshot: "+label);
                int x=gutter+(i%cols)*(cellWidth+gutter), y=gutter+(i/cols)*(cellHeight+gutter);
                g.setColor(new Color(0x213241)); g.fillRoundRect(x,y,cellWidth,cellHeight,10,10);
                double scale=Math.min((cellWidth-14.0)/img.getWidth(),(cellHeight-40.0)/img.getHeight());
                int w=Math.max(1,(int)Math.round(img.getWidth()*scale)), h=Math.max(1,(int)Math.round(img.getHeight()*scale));
                g.drawImage(img,x+(cellWidth-w)/2,y+7+(cellHeight-40-h)/2,w,h,null);
                g.setFont(new Font("SansSerif",Font.PLAIN,14));
                while(g.getFontMetrics().stringWidth(label)>cellWidth-18 && g.getFont().getSize()>8)
                    g.setFont(g.getFont().deriveFont((float)(g.getFont().getSize()-1)));
                g.setColor(Color.WHITE);
                if(g.getFontMetrics().stringWidth(label)>cellWidth-18) throw new IllegalArgumentException("Label exceeds contact sheet cell: "+label);
                g.drawString(label,x+(cellWidth-g.getFontMetrics().stringWidth(label))/2,y+cellHeight-13);
                img.flush();
            }
            if(in.read()!=-1) throw new IllegalArgumentException("Unexpected trailing frame bytes");
        } finally { g.dispose(); }
        if(!ImageIO.write(sheet,"jpeg",System.out)) throw new IllegalStateException("Java ImageIO JPEG writer missing");
    }
}
