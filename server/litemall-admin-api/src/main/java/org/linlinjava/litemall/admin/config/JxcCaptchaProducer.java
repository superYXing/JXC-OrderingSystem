package org.linlinjava.litemall.admin.config;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.security.SecureRandom;

/**
 * 登录验证码生成器。
 *
 * 上游使用 com.github.penggle:kaptcha 2.3.2，该库依赖 javax.servlet 且已多年未维护，
 * 在 Jakarta 命名空间下无法使用；这里保留原有的 createText()/createImage() 两个调用点，
 * 用标准 AWT 自行绘制，去掉一个停止维护的第三方依赖。
 *
 * 图形内容与原先一致：100x40、4 位数字字母、无干扰线。
 */
public class JxcCaptchaProducer {

    private static final int WIDTH = 100;
    private static final int HEIGHT = 40;
    private static final int TEXT_LENGTH = 4;
    private static final int FONT_SIZE = 32;
    private static final char[] CHARS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ".toCharArray();

    private final SecureRandom random = new SecureRandom();

    public String createText() {
        StringBuilder text = new StringBuilder(TEXT_LENGTH);
        for (int i = 0; i < TEXT_LENGTH; i++) {
            text.append(CHARS[random.nextInt(CHARS.length)]);
        }
        return text.toString();
    }

    public BufferedImage createImage(String text) {
        BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, WIDTH, HEIGHT);
            graphics.setColor(Color.LIGHT_GRAY);
            graphics.drawRect(0, 0, WIDTH - 1, HEIGHT - 1);

            graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, FONT_SIZE));
            int x = 8;
            for (char c : text.toCharArray()) {
                graphics.setColor(new Color(random.nextInt(120), random.nextInt(120), random.nextInt(120)));
                graphics.drawString(String.valueOf(c), x, 32);
                x += 22;
            }
        } finally {
            graphics.dispose();
        }
        return image;
    }
}
