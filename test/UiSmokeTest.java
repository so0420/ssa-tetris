package kr.ac.jbnu.se.tetris;

import java.awt.Component;
import java.awt.EventQueue;
import java.awt.KeyboardFocusManager;
import java.awt.Robot;
import java.awt.Toolkit;
import java.awt.event.KeyEvent;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;

/**
 * Run on a desktop (or under xvfb-run) to check startup, keyboard play, the 1PC duel and painting.
 * Key events are posted to the AWT queue because some desktops drop java.awt.Robot input to
 * background processes.
 */
public final class UiSmokeTest {
    private static Tetris frame;

    private static Object get(String name) throws Exception {
        Field f = Tetris.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(frame);
    }

    private static void key(int id, int code) {
        Component owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        Component target =
                owner != null && SwingUtilities.getWindowAncestor(owner) == frame ? owner : frame;
        Toolkit.getDefaultToolkit()
                .getSystemEventQueue()
                .postEvent(
                        new KeyEvent(
                                target,
                                id,
                                System.currentTimeMillis(),
                                0,
                                code,
                                KeyEvent.CHAR_UNDEFINED));
    }

    private static void settle(Robot robot, int millis) throws Exception {
        robot.delay(millis);
        EventQueue.invokeAndWait(() -> {});
    }

    private static void tap(Robot robot, int code) throws Exception {
        key(KeyEvent.KEY_PRESSED, code);
        settle(robot, 30);
        key(KeyEvent.KEY_RELEASED, code);
        settle(robot, 100);
    }

    /**
     * Paints the window off-screen, so the image is the game even when another window covers it.
     */
    private static void capture(String path) throws Exception {
        java.awt.image.BufferedImage image =
                new java.awt.image.BufferedImage(
                        frame.getWidth(),
                        frame.getHeight(),
                        java.awt.image.BufferedImage.TYPE_INT_RGB);
        SwingUtilities.invokeAndWait(
                () -> {
                    java.awt.Graphics2D g = image.createGraphics();
                    frame.getRootPane().paint(g);
                    g.dispose();
                });
        ImageIO.write(image, "png", new File(path));
    }

    public static void main(String[] args) throws Exception {
        try {
            SwingUtilities.invokeAndWait(
                    () -> {
                        frame = new Tetris();
                        frame.setVisible(true);
                        frame.toFront();
                    });
            Robot robot = new Robot();
            settle(robot, 600);
            tap(robot, KeyEvent.VK_SPACE);
            if (!frame.isShowing()) {
                throw new AssertionError("window did not open");
            }
            if (((GameEngine) get("game")).snapshot().pieces == 0) {
                throw new AssertionError("Space did not hard drop the piece");
            }
            capture(args[0]);

            Method start = Tetris.class.getDeclaredMethod("startLocal", GameMode.class);
            start.setAccessible(true);
            SwingUtilities.invokeAndWait(
                    () -> {
                        try {
                            start.invoke(frame, GameMode.LOCAL2);
                        } catch (Exception ex) {
                            throw new RuntimeException(ex);
                        }
                    });
            settle(robot, 200);
            GameEngine one = (GameEngine) get("game"), two = (GameEngine) get("second");
            String oneStart = one.snapshot().active, twoStart = two.snapshot().active;
            // Both players hold a direction key at the same time; the game's own repeat must slide
            // both pieces.
            key(KeyEvent.KEY_PRESSED, KeyEvent.VK_A);
            key(KeyEvent.KEY_PRESSED, KeyEvent.VK_RIGHT);
            settle(robot, 700);
            key(KeyEvent.KEY_RELEASED, KeyEvent.VK_A);
            key(KeyEvent.KEY_RELEASED, KeyEvent.VK_RIGHT);
            settle(robot, 100);
            if (one.snapshot().active.equals(oneStart) || two.snapshot().active.equals(twoStart)) {
                throw new AssertionError("simultaneous held keys did not move both players");
            }
            if (!one.snapshot().active.startsWith("0:") && !one.snapshot().active.contains(";0:")) {
                throw new AssertionError(
                        "held key did not auto-repeat to the wall: " + one.snapshot().active);
            }
            tap(robot, KeyEvent.VK_SPACE);
            tap(robot, KeyEvent.VK_ENTER);
            if (one.snapshot().pieces == 0 || two.snapshot().pieces == 0) {
                throw new AssertionError("1P Space / 2P Enter did not drop");
            }
            settle(robot, 200);
            if (args.length > 1) {
                capture(args[1]);
            }
            SwingUtilities.invokeAndWait(frame::dispose);
            System.out.println("UiSmokeTest OK");
            System.exit(0);
        } catch (Throwable failure) {
            failure.printStackTrace();
            System.exit(1);
        }
    }
}
