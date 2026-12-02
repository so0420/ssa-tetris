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
 * 실제 창을 띄워 확인하는 화면 테스트입니다. 데스크톱(또는 Linux의 xvfb-run) 위에서 실행해 시작, 키보드 조작, 1PC 2인 대전, 화면 그리기를 확인합니다.
 * 일부 데스크톱은 뒤쪽 프로세스로 가는 java.awt.Robot 입력을 버리므로, 키 이벤트는 Robot으로 누르지 않고 AWT 이벤트 큐에 직접 넣습니다. Robot은
 * 기다리기(delay)에만 씁니다.
 *
 * <p>실행: {@code java -cp build/classes:out kr.ac.jbnu.se.tetris.UiSmokeTest 첫화면.png [대전화면.png]}. 첫
 * 번째 인자에 시작 화면을, 두 번째 인자(선택)에 2인 대전 화면을 PNG로 저장합니다. 통과하면 "UiSmokeTest OK"를 출력하고 종료 코드 0, 실패하면 오류를
 * 출력하고 1로 끝납니다.
 */
public final class UiSmokeTest {
    private static Tetris frame; // 테스트하는 게임 창 (EDT에서 만들고, 다른 스레드에서는 읽기만 함)

    /**
     * Tetris 창의 private 필드 값을 읽습니다 (현재 게임 엔진 "game", 2P 엔진 "second" 등).
     *
     * @param name 필드 이름
     * @return 필드 값
     */
    private static Object get(String name) throws Exception {
        Field f = Tetris.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(frame);
    }

    /**
     * 키 이벤트 하나를 AWT 이벤트 큐에 넣습니다. 받는 쪽은 이 창 안에서 포커스를 가진 컴포넌트이고, 없으면 창 자체입니다. Tetris의 키 가로채기
     * (KeyEventDispatcher)는 이벤트가 자기 창에서 온 것인지 보므로 대상이 이 창 안에 있어야 합니다.
     *
     * @param id KeyEvent.KEY_PRESSED 또는 KeyEvent.KEY_RELEASED
     * @param code 키 코드 (KeyEvent.VK_...)
     */
    private static void key(int id, int code) {
        Component owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        // 포커스가 다른 창(또는 아무 데도 없음)에 있으면 창 자체로 보냄
        Component target =
                owner != null && SwingUtilities.getWindowAncestor(owner) == frame ? owner : frame;
        // 보조 키 없음(0), 글자 없는 키(CHAR_UNDEFINED)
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

    /**
     * millis 밀리초 기다린 뒤, 그때까지 큐에 쌓인 이벤트가 화면 스레드(EDT)에서 모두 처리되기를 기다립니다. 빈 작업을 invokeAndWait로 넣으면 그 앞의
     * 이벤트가 먼저 처리되므로, 이 메서드가 돌아온 뒤에는 앞서 넣은 키 입력이 게임에 반영되어 있습니다.
     *
     * @param robot 기다리기에 쓸 Robot
     * @param millis 기다릴 시간 (밀리초)
     */
    private static void settle(Robot robot, int millis) throws Exception {
        robot.delay(millis);
        EventQueue.invokeAndWait(() -> {});
    }

    /**
     * 키를 한 번 눌렀다 뗍니다. 누른 뒤 30ms, 뗀 뒤 100ms를 기다리면서 그때마다 이벤트 처리를 마치게 해, 다음 입력과 섞이지 않게 합니다.
     *
     * @param code 누를 키 코드
     */
    private static void tap(Robot robot, int code) throws Exception {
        key(KeyEvent.KEY_PRESSED, code);
        settle(robot, 30);
        key(KeyEvent.KEY_RELEASED, code);
        settle(robot, 100);
    }

    /**
     * 창을 화면 밖 이미지에 직접 그려 PNG로 저장합니다. 화면을 찍는 방식이 아니므로 다른 창이 위를 가려도 게임 화면이 그대로 저장됩니다.
     *
     * @param path 저장할 PNG 파일 경로
     */
    private static void capture(String path) throws Exception {
        java.awt.image.BufferedImage image =
                new java.awt.image.BufferedImage(
                        frame.getWidth(),
                        frame.getHeight(),
                        java.awt.image.BufferedImage.TYPE_INT_RGB);
        // Swing 컴포넌트는 화면 스레드(EDT)에서만 그려야 하므로 invokeAndWait로 넘겨 그린 뒤 돌아옴
        SwingUtilities.invokeAndWait(
                () -> {
                    java.awt.Graphics2D g = image.createGraphics();
                    frame.getRootPane().paint(g);
                    g.dispose();
                });
        ImageIO.write(image, "png", new File(path));
    }

    /**
     * 화면 테스트를 실행합니다. 1) 창을 띄우고 Space로 혼자 하기 블록을 하드 드롭, 2) 2인 대전으로 바꿔 두 사람이 동시에 방향키를 누르고 있을 때 둘 다
     * 움직이는지와 자동 반복으로 벽까지 가는지, 3) 1P Space / 2P Enter 드롭을 확인합니다.
     *
     * @param args [0] 첫 화면 PNG 경로 (필수), [1] 2인 대전 화면 PNG 경로 (선택)
     */
    public static void main(String[] args) throws Exception {
        try {
            // 창 만들기와 띄우기는 Swing 규칙대로 화면 스레드(EDT)에서. 창은 시작하자마자 "혼자 하기" 게임을 시작함
            SwingUtilities.invokeAndWait(
                    () -> {
                        frame = new Tetris();
                        frame.setVisible(true);
                        frame.toFront();
                    });
            Robot robot = new Robot();
            settle(robot, 600); // 창이 뜨고 첫 화면이 준비될 때까지 기다림
            tap(robot, KeyEvent.VK_SPACE); // 1인 기본 키: Space = 하드 드롭
            if (!frame.isShowing()) {
                throw new AssertionError("window did not open");
            }
            // 하드 드롭은 바로 고정하므로 놓은 블록 수가 1 이상이어야 함
            if (((GameEngine) get("game")).snapshot().pieces == 0) {
                throw new AssertionError("Space did not hard drop the piece");
            }
            capture(args[0]);

            // 메뉴 버튼 대신 private startLocal(LOCAL2)를 EDT에서 직접 불러 1PC 2인 대전을 시작
            Method start = Tetris.class.getDeclaredMethod("startLocal", GameMode.class);
            start.setAccessible(true);
            SwingUtilities.invokeAndWait(
                    () -> {
                        try {
                            start.invoke(frame, GameMode.LOCAL2);
                        } catch (Exception ex) {
                            // Runnable 안에서는 검사 예외를 던질 수 없으므로 감싸서 던짐
                            throw new RuntimeException(ex);
                        }
                    });
            settle(robot, 200);
            GameEngine one = (GameEngine) get("game"), two = (GameEngine) get("second");
            String oneStart = one.snapshot().active, twoStart = two.snapshot().active;
            // 두 사람이 동시에 방향키를 누르고 있습니다(1P A = 왼쪽, 2P → = 오른쪽). OS 자동 반복이 아니라 게임의 자체 반복으로
            // 두 블록이 모두 미끄러져야 합니다. 0.7초면 반복 시작(0.16초) 뒤 0.045초 간격으로 10번 넘게 반복됨
            key(KeyEvent.KEY_PRESSED, KeyEvent.VK_A);
            key(KeyEvent.KEY_PRESSED, KeyEvent.VK_RIGHT);
            settle(robot, 700);
            key(KeyEvent.KEY_RELEASED, KeyEvent.VK_A);
            key(KeyEvent.KEY_RELEASED, KeyEvent.VK_RIGHT);
            settle(robot, 100);
            if (one.snapshot().active.equals(oneStart) || two.snapshot().active.equals(twoStart)) {
                throw new AssertionError("simultaneous held keys did not move both players");
            }
            // 1P 블록이 왼쪽 벽(0열)까지 갔는지: active의 어느 칸이든 "0:"으로 시작하면 0열
            if (!one.snapshot().active.startsWith("0:") && !one.snapshot().active.contains(";0:")) {
                throw new AssertionError(
                        "held key did not auto-repeat to the wall: " + one.snapshot().active);
            }
            // 2인 대전 기본 키: 1P Space, 2P Enter = 하드 드롭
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
            // Swing 타이머와 화면 스레드가 남아 JVM이 저절로 끝나지 않을 수 있으므로 종료 코드를 직접 정해 끝냄
            System.exit(0);
        } catch (Throwable failure) {
            // AssertionError를 포함한 모든 실패: 원인을 출력하고 종료 코드 1로 알림
            failure.printStackTrace();
            System.exit(1);
        }
    }
}
