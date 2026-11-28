import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
public class VerifyImage {
    public static void main(String[] a) throws Exception {
        BufferedImage img = ImageIO.read(new File(a[0]));
        if (img == null) { System.out.println("NOT AN IMAGE"); System.exit(1); }
        System.out.printf("OK ImageIO decoded: %dx%d bytes=%d%n", img.getWidth(), img.getHeight(), new File(a[0]).length());
    }
}
