// Обучение начальных вероятностей формата 1 векторных рисунков (PRIOR_HEX в ZxVector.java и zxcodec.js).
// Обучающие картинки: примеры scikit-image (кроме тестовых astronaut, chelsea, coffee) и 24 синтетических рисунка
// (make_train.py). Запуск: собрать Zx*.java и этот файл, java TrainPrior prior.hex — печатает выигрыш на train и test.
import ru.pokrova.zxsms.*;
import javax.imageio.ImageIO; import java.awt.image.BufferedImage; import java.io.File; import java.util.*;
public class Train {
  static java.lang.reflect.Field F(String n) throws Exception { java.lang.reflect.Field f = ZxVector.class.getDeclaredField(n); f.setAccessible(true); return f; }
  static List<ZxVector.Drawing> load(String dir) throws Exception {
    File cache = new File(dir+".cache");
    List<ZxVector.Drawing> out = new ArrayList<>();
    if (cache.exists()) { for (String ln : java.nio.file.Files.readAllLines(cache.toPath())) { boolean[] b = ZxCodec.stringToBits(ln); ZxCodec.Dec d = new ZxCodec.Dec(b,b.length); d.bits(3); out.add(ZxVector.decode(d)); } return out; }
    StringBuilder cs = new StringBuilder(); File[] fs = new File(dir).listFiles(); Arrays.sort(fs);
    for (File fl : fs) { BufferedImage im = ImageIO.read(fl); int w=im.getWidth(), h=im.getHeight(); int[] px=im.getRGB(0,0,w,h,null,0,w);
      for (int parts : new int[]{1,2,4}) { ZxImage.Fit f = ZxVector.fit(px,w,h,parts,null); if (f==null) continue;
        ZxCodec.Dec d = new ZxCodec.Dec(f.stream.b, f.stream.n); d.bits(3); out.add(ZxVector.decode(d)); cs.append(ZxCodec.bitsToString(f.stream.b, f.stream.n)).append('\n'); } }
    java.nio.file.Files.write(cache.toPath(), cs.toString().getBytes());
    return out;
  }
  public static void main(String[] a) throws Exception {
    F("PRIOR").set(null, new int[0]);
    List<ZxVector.Drawing> tr = load("/tmp/vec/train"), te = load("/tmp/vec/img");
    long[][] rec = new long[2000][2]; F("REC").set(null, rec);
    for (ZxVector.Drawing d : tr) { d.fmt=1; ZxVector.stream(d); }
    F("REC").set(null, null);
    int nb=0; for (int i=0;i<rec.length;i++) if (rec[i][0]+rec[i][1]>0) nb=i+1;
    StringBuilder hex=new StringBuilder(); int[] pr = new int[nb];
    for (int i=0;i<nb;i++){ long n0=rec[i][0], n1=rec[i][1]; int q = n0+n1<4 ? 8 : (int)Math.round(16.0*(n0+0.5)/(n0+n1+1)); q=Math.max(1,Math.min(15,q)); pr[i]=q; hex.append(Integer.toHexString(q)); }
    for (String set : new String[]{"train","test"}) { List<ZxVector.Drawing> L = set.equals("train")?tr:te;
      long b0=0; for (ZxVector.Drawing d: L){ d.fmt=0; b0+=ZxVector.stream(d).n; }
      F("PRIOR").set(null,new int[0]); long b1=0; for (ZxVector.Drawing d: L){ d.fmt=1; b1+=ZxVector.stream(d).n; }
      StringBuilder sb=new StringBuilder(set+": fmt0="+b0+" ctx="+b1+String.format("(%.1f%%)",100.0*(b1-b0)/b0));
      F("PRIOR").set(null,null);
      { long b=0; for (ZxVector.Drawing d: L){ d.fmt=1; b+=ZxVector.stream(d).n; } sb.append(String.format(" prior=%d(%.1f%%)",b,100.0*(b-b0)/b0)); }
      System.out.println(sb);
    }
    System.out.println("bins="+nb); if (a.length>0) java.nio.file.Files.write(new File(a[0]).toPath(), hex.toString().getBytes());
  }
}
