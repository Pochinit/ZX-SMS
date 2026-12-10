import ru.pokrova.zxsms.*;
import javax.imageio.ImageIO; import java.awt.image.BufferedImage; import java.io.File;
/** Растровый кодек ZX-SMS (вейвлет/DCT, автоподбор) на заданном числе SMS → декодированная картинка в исходном размере. */
public class Raster {
  public static void main(String[] a) throws Exception {
    BufferedImage im = ImageIO.read(new File(a[0])); int w=im.getWidth(), h=im.getHeight();
    int[] px = im.getRGB(0,0,w,h,null,0,w);
    int parts = Integer.parseInt(a[1]); boolean color = !a[0].contains("gray");
    ZxImage.Fit f = ZxCodec.fitImage(px, w, h, parts, color);
    int[] up = ZxImage.upscale(f.preview, w, h);
    BufferedImage o = new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB); o.setRGB(0,0,w,h,up,0,w);
    ImageIO.write(o, "png", new File(a[2]));
    System.out.println(f.stream.n + " " + f.w + "x" + f.h + " " + (f.color?"color":"gray"));
  }
}
