import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;

/** 现场生成一张测试用 PNG（渐变 + 白圆 + 文字），避免用任何外部图片素材。 */
public class MakePng {
    public static void main(String[] args) throws Exception {
        int w = 640, h = 480;
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING,
                    java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
            for (int y = 0; y < h; y++) {
                float t = y / (float) h;
                g.setColor(new Color((int) (30 + 120 * t), (int) (90 + 60 * t), (int) (210 - 140 * t)));
                g.fillRect(0, y, w, 1);
            }
            g.setColor(Color.WHITE);
            g.fillOval(w / 4, h / 4, w / 2, h / 2);
            g.setColor(new Color(20, 20, 40));
            g.setFont(new java.awt.Font("SansSerif", java.awt.Font.BOLD, 44));
            g.drawString("cloud-gallery", w / 5, h / 2 + 16);
        } finally {
            g.dispose();
        }
        File out = new File(args[0]);
        ImageIO.write(img, "png", out);
        System.out.println("written " + out.getAbsolutePath() + " bytes=" + out.length());
    }
}