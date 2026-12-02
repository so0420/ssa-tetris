package kr.ac.jbnu.se.tetris;

import java.awt.*;
import java.awt.event.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.prefs.Preferences;

import javax.swing.*;

/**
 * Swing 클라이언트(메인 창이자 컨트롤러): 혼자 하기, 튜토리얼, 미션, AI 대전, 한 키보드 2인 대전은 모두 오프라인으로 실행됩니다. 키 입력을 받아
 * GameEngine에 명령을 전달하고, 게임 루프(tick)를 돌리며, 결과를 Board에 그리게 합니다. 온라인 모드에서는 NetworkClient로 서버에 명령을 보내고
 * 서버가 계산한 상태를 받아 그립니다.
 *
 * <p>스레드 규칙: 화면과 게임 상태는 모두 화면 스레드(EDT)에서만 바꿉니다. 게임 루프와 온라인 상태 조회는 Swing 타이머라 EDT에서 돌고, 서버 요청은 네트워크
 * 전용 스레드(worker)에서 보낸 뒤 결과를 {@code SwingUtilities.invokeLater}로 EDT에 넘겨 반영합니다. 프로그램 시작은 {@code
 * Main.main()}이 서버 인자가 없을 때 {@link #main}을 불러 이루어집니다.
 */
public final class Tetris extends JFrame {
    // ===== 조작 정의 =====
    /** 게임 동작 목록. 키 설정 화면에 보이는 순서이며 LABELS, DEFAULT_KEYS와 같은 순서입니다. */
    private static final GameAction[] ACTIONS = GameAction.values();

    /** ACTIONS와 같은 순서로 키 설정 화면에 보여 줄 한글 이름. */
    private static final String[] LABELS = {
        "왼쪽",
        "오른쪽",
        "빠르게 내리기",
        "즉시 떨어뜨리기",
        "시계 방향 회전",
        "반시계 방향 회전",
        "보관/교체",
        "일시정지",
        "빈칸 채우기",
        "폭탄",
        "점수 2배"
    };

    /** 키 묶음(Preferences 저장 키 접두어): 0 = 1인 및 온라인, 1 = 2인 대전 1P, 2 = 2인 대전 2P. */
    private static final String[] SETS = {"key.", "key1.", "key2."};

    /** 키 설정 탭에 보여 줄 각 키 묶음의 이름. */
    private static final String[] SET_NAMES = {"1인 / 온라인", "2인 대전 1P", "2인 대전 2P"};

    /** 키 묶음별 기본 키 코드. 행은 SETS, 열은 ACTIONS 순서입니다. */
    private static final int[][] DEFAULT_KEYS = {
        {
            KeyEvent.VK_LEFT,
            KeyEvent.VK_RIGHT,
            KeyEvent.VK_DOWN,
            KeyEvent.VK_SPACE,
            KeyEvent.VK_UP,
            KeyEvent.VK_Z,
            KeyEvent.VK_C,
            KeyEvent.VK_P,
            KeyEvent.VK_1,
            KeyEvent.VK_2,
            KeyEvent.VK_3
        },
        {
            KeyEvent.VK_A,
            KeyEvent.VK_D,
            KeyEvent.VK_S,
            KeyEvent.VK_SPACE,
            KeyEvent.VK_W,
            KeyEvent.VK_Q,
            KeyEvent.VK_E,
            KeyEvent.VK_ESCAPE,
            KeyEvent.VK_1,
            KeyEvent.VK_2,
            KeyEvent.VK_3
        },
        {
            KeyEvent.VK_LEFT,
            KeyEvent.VK_RIGHT,
            KeyEvent.VK_DOWN,
            KeyEvent.VK_ENTER,
            KeyEvent.VK_UP,
            KeyEvent.VK_PERIOD,
            KeyEvent.VK_SLASH,
            KeyEvent.VK_P,
            KeyEvent.VK_8,
            KeyEvent.VK_9,
            KeyEvent.VK_0
        }
    };

    /** 키를 누르고 있으면 반복 입력되는 동작(좌우 이동, 소프트 드롭). */
    private static final Set<GameAction> REPEATING =
            Set.of(GameAction.LEFT, GameAction.RIGHT, GameAction.SOFT);

    /** 온라인 경기 리플레이에 넣는 모드 이름. 오프라인 모드가 아니라서 GameMode에는 없습니다. */
    private static final String ONLINE_REPLAY_MODE = "online";

    /** 키 하나에 연결된 조작: 어느 플레이어(0 = 1P, 1 = 2P)의 어떤 동작인지 담습니다. */
    private record Binding(int player, GameAction action) {}

    /** 좌우 키를 누른 뒤 반복이 시작되기까지의 지연(초). */
    private static final double SHIFT_DELAY = .16;

    /** 좌우 키를 누르고 있을 때의 반복 간격(초). */
    private static final double SHIFT_REPEAT = .045;

    /** 온라인에서 좌우 키의 반복 간격(초). 서버 요청 수를 줄이려고 조금 느립니다. */
    private static final double SHIFT_REPEAT_ONLINE = .07;

    /** 소프트 드롭 키를 누르고 있을 때의 반복 간격(초). */
    private static final double SOFT_REPEAT = .035;

    /** 온라인에서 소프트 드롭 키의 반복 간격(초). */
    private static final double SOFT_REPEAT_ONLINE = .06;

    /** 한 프레임에 키 하나가 반복 입력될 수 있는 최대 횟수. */
    private static final int MAX_REPEATS_PER_FRAME = 5;

    /** AI 블록은 레벨과 상관없이 이 시간(초)마다 한 칸씩 내려옵니다(레벨 1 중력). 멈춰 있는 것처럼 보이지 않게 하기 위함입니다. */
    private static final double AI_FALL = GameEngine.BASE_INTERVAL;

    /** AI가 블록 하나를 놓는 데 걸리는 시간(초): 쉬움. */
    private static final double AI_EASY_SECONDS = 1.6;

    /** AI가 블록 하나를 놓는 데 걸리는 시간(초): 보통. */
    private static final double AI_NORMAL_SECONDS = 1.0;

    /** AI가 블록 하나를 놓는 데 걸리는 시간(초): 어려움. */
    private static final double AI_HARD_SECONDS = .55;

    /** AI가 블록 하나에 하는 평균 입력 횟수(계획, 회전/이동 약 3번, 낙하). */
    private static final double AI_INPUTS_PER_PIECE = 5.1;

    /** 안내 문구에 넣는 대전 제한 시간 글자(예: "180초"). 시간은 GameEngine.MATCH_SECONDS 한 곳에서 정합니다. */
    private static final String MATCH_TIME_TEXT = GameEngine.MATCH_SECONDS + "초";

    /** 게임 루프 타이머 주기(ms). 약 60fps입니다. */
    private static final int TICK_MILLIS = 16;

    /** 온라인 방 상태 조회 주기(ms). */
    private static final int POLL_MILLIS = 200;

    /** 리플레이 자동 재생에서 한 장면을 보여 주는 시간(ms). */
    private static final int REPLAY_FRAME_MILLIS = 120;

    /** 한 프레임에 진행할 수 있는 최대 시간(초). 창이 멈췄다 돌아와도 게임이 한꺼번에 진행되지 않게 합니다. */
    private static final double MAX_FRAME_SECONDS = .2;

    /** 1초를 나노초로 나타낸 값. */
    private static final double NANOS_PER_SECOND = 1e9;

    /** 일시정지를 풀 때 세는 카운트다운(초). */
    private static final int COUNTDOWN_SECONDS = 3;

    /** 메인 창의 처음 너비(픽셀). */
    private static final int WINDOW_WIDTH = 1180;

    /** 메인 창의 처음 높이(픽셀). */
    private static final int WINDOW_HEIGHT = 730;

    /** 메인 창의 최소 너비(픽셀). */
    private static final int MIN_WINDOW_WIDTH = 1120;

    /** 메인 창의 최소 높이(픽셀). */
    private static final int MIN_WINDOW_HEIGHT = 690;

    /** 새 키 입력 대화상자의 너비(픽셀). */
    private static final int KEY_DIALOG_WIDTH = 320;

    /** 새 키 입력 대화상자의 높이(픽셀). */
    private static final int KEY_DIALOG_HEIGHT = 110;

    /** 리플레이 창의 너비(픽셀). */
    private static final int REPLAY_WINDOW_WIDTH = 720;

    /** 리플레이 창의 높이(픽셀). */
    private static final int REPLAY_WINDOW_HEIGHT = 680;

    /** 위쪽 메뉴 줄과 아래쪽 상태 표시줄의 배경색. */
    private static final Color BAR_COLOR = new Color(25, 36, 57);

    /** 상태 표시줄 글자색. */
    private static final Color STATUS_COLOR = new Color(225, 233, 245);

    /** 서버가 세션을 모를 때 돌려주는 오류 문구. 이 문구가 오면 손님으로 다시 접속합니다. */
    private static final String LOGIN_REQUIRED = "로그인이 필요합니다";

    /** 실패해도 게임에 지장이 없는 요청(로그아웃, 방 나가기, 온라인 리플레이 받기)의 오류를 남기는 로거. */
    private static final System.Logger LOG = System.getLogger(Tetris.class.getName());

    // ===== 화면 구성 요소와 보조 객체 =====
    /** 게임 화면을 그리는 패널. 창 가운데에 놓이며 키 입력 포커스도 이 패널이 받습니다. */
    private final Board board = new Board();

    /** 창 아래쪽 상태 표시줄. 문구는 setStatus()로만 바꿉니다. */
    private final JLabel status = new JLabel("  오프라인 준비 완료");

    /** "재도전" 버튼. 오프라인 게임이나 온라인 경기(관전 제외)가 끝났을 때만 켜집니다. */
    private final JButton retry = button("재도전", this::retry);

    /** "종료 / 메뉴" 버튼. 언제든 지금 게임이나 온라인 방을 끝내고 빈 보드로 돌아갑니다. */
    private final JButton quit = button("종료 / 메뉴", this::leaveGame);

    /** "방 시작" 버튼. 온라인 대기 방의 방장에게만 보입니다. */
    private final JButton startRoom = button("방 시작", this::startOnlineRoom);

    /** 서버와 통신하는 HTTP 클라이언트(서버 주소, 세션 토큰, 이름을 기억). 서버 요청(call)은 worker 스레드에서만 보냅니다. */
    private final NetworkClient client = new NetworkClient();

    /** 효과음과 배경 음악. 실제 재생은 Sound 안의 스레드가 하므로 EDT에서 바로 불러도 멈추지 않습니다. */
    private final Sound sound = new Sound();

    /** 키 설정, 소리 설정, 서버 주소, 모드별 최고 점수를 저장하는 사용자 설정 저장소. */
    private final Preferences prefs = Preferences.userNodeForPackage(Tetris.class);

    /** 네트워크 요청 전용 스레드 하나. 화면(EDT)이 서버 응답을 기다리느라 멈추지 않게 합니다. */
    private final ExecutorService worker =
            Executors.newSingleThreadExecutor(
                    r -> {
                        // 데몬 스레드로 만들어, 끝나지 않은 요청이 남아 있어도 JVM 종료를 막지 않게 합니다.
                        Thread t = new Thread(r, "tetris-network");
                        t.setDaemon(true);
                        return t;
                    });

    /** 상태 조회(poll) 요청이 이미 진행 중인지 표시합니다. 요청이 겹쳐 쌓이지 않게 합니다. */
    private final AtomicBoolean polling = new AtomicBoolean();

    // ===== 키 입력 상태 =====
    private final Map<Integer, Binding> bindings = new HashMap<>(); // 키 코드 -> 플레이어 번호와 동작
    // 키 코드 -> {누른 뒤 지난 시간(초), 다음 반복을 실행할 시점(누른 뒤 지난 시간 기준, 초)}. 누르고 있는 게임 키만 들어 있습니다.
    private final Map<Integer, double[]> held = new HashMap<>();

    /** 새 게임의 블록 순서를 정하는 seed를 뽑는 난수 생성기. 한 번 만들어 계속 씁니다. */
    private final Random seedSource = new java.security.SecureRandom();

    // ===== 게임 상태 =====
    /** 내(1P) 게임. 게임을 하고 있지 않으면 null입니다. */
    private GameEngine game;

    /** AI 대전 상대. AI 대전이 아니면 null입니다. */
    private GameEngine ai;

    /** 2인 대전의 2P 게임. 2인 대전이 아니면 null입니다. */
    private GameEngine second;

    /** 현재 오프라인 모드. */
    private GameMode localMode = GameMode.SOLO;

    /** 온라인 방 코드. 방에 없으면 빈 문자열입니다. */
    private String room = "";

    /** 마지막 온라인 방 종류(private/match/ai). */
    private String lastOnlineType = Protocol.TYPE_PRIVATE;

    /** 서버가 알려 준 방 상태(waiting/running/ended). 아직 상태를 받지 못했거나 오프라인이면 빈 문자열입니다. */
    private String onlinePhase = "";

    /** 따라 하기 튜토리얼의 현재 안내 문구(예: "따라 하기 1/5 · ..."). 따라 하기 모드가 아니면 빈 문자열입니다. */
    private String tutorialPrompt = "";

    /** AI 난이도 이름("쉬움", "보통", "어려움"). 난이도 대화상자의 기본 선택과 화면 문구에 씁니다. */
    private String aiLevel = "보통";

    /** 온라인 방에 들어가 있으면 true. 이때 조작은 서버로 보내고, 게임 루프는 게임을 진행하지 않습니다. */
    private boolean online;

    /** 온라인 방에 관전자로 들어갔으면 true. 관전 중에는 조작을 보내지 않습니다. */
    private boolean spectator;

    /** 오프라인 게임이 끝나 결과 처리까지 마쳤으면 true. finishLocal()이 한 번만 실행되게 합니다. */
    private boolean finished;

    /** 이번 온라인 경기의 리플레이를 이미 받으러 갔으면 true. 경기당 한 번만 받아 저장하게 합니다(재대결로 상태가 바뀌면 false로). */
    private boolean savedOnline;

    /** 플레이어가 일시정지 키로 멈췄으면 true(오프라인 전용). */
    private boolean paused;

    /** 창이 포커스를 잃었으면 true. 그동안 오프라인 게임은 멈추고 조작도 무시합니다. */
    private boolean unfocused;

    /** AI가 다음 입력을 하기까지 쌓인 시간(초). */
    private double aiClock;

    /**
     * AI는 aiStepTime(초)마다 입력 하나(계획 / 회전 / 이동 / 낙하)를 합니다. 사람처럼 일정한 박자를 내기 위함입니다. 처음 값 0.2초는 기본 난이도
     * "보통"(1.0초 / 5.1 ≈ 0.2초)에 맞춘 값이고, 난이도를 고르면 chooseAi()가 다시 계산합니다.
     */
    private double aiStepTime = .2;

    /** 오프라인 대전(AI, 2인) 경과 시간(초). MATCH_SECONDS에 닿으면 경기가 끝납니다. */
    private double versusTime;

    private double resumeIn; // 일시정지를 푼 뒤 남은 카운트다운 시간(초). 카운트다운 중이 아니면 0
    private GameEngine leftGame; // 창이 포커스를 잃었을 때 화면에 있던 오프라인 게임

    /** 온라인에서 직전에 받은 내 상태의 지운 줄 수. 값이 바뀌면 효과음을 냅니다. */
    private int remoteLines;

    /** 온라인에서 직전에 받은 내 상태의 놓은 블록 수. 값이 늘면 고정 효과음을 냅니다. */
    private int remotePieces;

    /** 온라인에서 직전에 받은 내 상태의 날씨. 새 날씨가 시작되면 효과음을 냅니다. */
    private String remoteWeather = "";

    /** 튜토리얼 따라 하기에서 현재 몇 번째 단계인지(0부터, TUTORIAL_STEPS.length면 모두 마침). */
    private int tutorialStep;

    /** 직전 tick() 시각(나노초). 프레임 간 경과 시간 계산에 씁니다. */
    private long lastTick = System.nanoTime();

    /**
     * 포커스를 가져가지 않는 버튼을 만듭니다. 버튼이 포커스를 가져가면 게임 키 입력이 끊기기 때문입니다.
     *
     * @param label 버튼 글자
     * @param task 버튼을 눌렀을 때 실행할 일(EDT에서 실행)
     * @return 만든 버튼
     */
    private static JButton button(String label, Runnable task) {
        JButton b = new JButton(label);
        b.setFocusPainted(false);
        b.setFocusable(false);
        b.addActionListener(e -> task.run());
        return b;
    }

    /**
     * 메인 창을 만듭니다. 저장된 설정(서버 주소, 소리)을 불러오고, 위쪽 메뉴 버튼과 아래쪽 상태 표시줄/아이템 버튼을 배치합니다. 키 입력 가로채기, 창 포커스 감시,
     * 게임 루프 타이머(16ms ≈ 60fps)와 온라인 상태 조회 타이머(200ms)를 시작하고 처음에는 "혼자 하기"로 게임을 시작합니다.
     */
    public Tetris() {
        super("Tetris 2026");
        // 지난번에 저장한 서버 주소와 소리 설정을 불러옵니다(저장된 값이 없으면 기본값).
        client.setBase(prefs.get("server", Protocol.DEFAULT_SERVER));
        sound.setEnabled(prefs.getBoolean("sound", true));
        sound.setMusicEnabled(prefs.getBoolean("music", true));
        // 창을 닫으면 프로그램 종료. 위 = 메뉴 버튼 줄, 가운데 = 게임 보드, 아래 = 상태 표시줄입니다.
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setSize(WINDOW_WIDTH, WINDOW_HEIGHT);
        setMinimumSize(new Dimension(MIN_WINDOW_WIDTH, MIN_WINDOW_HEIGHT));
        add(buildMenuPanel(), BorderLayout.NORTH);
        add(board, BorderLayout.CENTER);
        add(buildStatusPanel(), BorderLayout.SOUTH);
        // 보드를 클릭해 폭탄 위치를 고르면 그 좌표로 "bomb" 명령을 보냅니다. command()가 true를 돌려주면 Board가 조준 상태를 끝냅니다.
        board.setBombAction((player, x, y) -> command(player, GameAction.BOMB, x, y));
        watchWindowFocus();
        // 모든 키 이벤트를 컴포넌트보다 먼저 가로채 dispatchKey()로 처리합니다.
        KeyboardFocusManager.getCurrentKeyboardFocusManager()
                .addKeyEventDispatcher(this::dispatchKey);
        installKeys(false); // 처음에는 1인 / 온라인 키 묶음
        // Swing 타이머는 EDT에서 실행되므로 tick()과 poll()은 화면 상태를 바로 다뤄도 됩니다.
        new javax.swing.Timer(TICK_MILLIS, e -> tick()).start(); // 게임 루프: 약 60fps
        new javax.swing.Timer(POLL_MILLIS, e -> poll()).start(); // 온라인 방 상태 조회: 0.2초마다
        startLocal(GameMode.SOLO);
        setLocationRelativeTo(null); // 화면 가운데에 창을 놓음
    }

    /**
     * 창 위쪽의 메뉴 버튼 줄을 만듭니다. 버튼마다 해당 모드나 대화상자를 여는 메서드를 연결합니다.
     *
     * @return 메뉴 버튼이 왼쪽부터 놓인 패널
     */
    private JPanel buildMenuPanel() {
        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 7, 8));
        top.setBackground(BAR_COLOR);
        top.add(button("혼자 하기", () -> startLocal(GameMode.SOLO)));
        top.add(button("AI 대전", this::chooseAi));
        top.add(button("2인 대전 (1PC)", () -> startLocal(GameMode.LOCAL2)));
        top.add(button("챕터 미션", this::chooseMission));
        top.add(button("온라인", this::onlineMenu));
        top.add(button("튜토리얼", this::tutorial));
        top.add(button("키 설정", this::keySettings));
        top.add(button("리플레이", this::showReplays));
        top.add(button("랭킹", this::leaderboard));
        top.add(button("계정", this::accountMenu));
        return top;
    }

    /**
     * 창 아래쪽의 상태 표시줄과 아이템/방 시작/재도전/종료 버튼 줄을 만듭니다.
     *
     * @return 왼쪽(가운데)에 상태 표시줄, 오른쪽에 버튼 줄이 있는 패널
     */
    private JPanel buildStatusPanel() {
        JPanel bottom = new JPanel(new BorderLayout());
        bottom.setBackground(BAR_COLOR);
        status.setForeground(STATUS_COLOR);
        bottom.add(status, BorderLayout.CENTER);
        JPanel controls = new JPanel(new FlowLayout(FlowLayout.RIGHT, 5, 5));
        controls.setOpaque(false); // 바탕(BAR_COLOR)이 비치게 투명
        // 아이템 버튼은 키와 같은 fire()를 거쳐 1P(player 0)에게 적용됩니다. 폭탄 버튼도 먼저 조준 상태가 됩니다.
        controls.add(button("채우기", () -> fire(0, GameAction.FILL)));
        controls.add(button("폭탄", () -> fire(0, GameAction.BOMB)));
        controls.add(button("2배", () -> fire(0, GameAction.DOUBLE)));
        controls.add(startRoom);
        controls.add(retry);
        controls.add(quit);
        bottom.add(controls, BorderLayout.EAST);
        return bottom;
    }

    /** 창 포커스를 감시합니다. 창이 포커스를 잃으면 오프라인 게임을 멈추고(unfocused), 다시 돌아오면 카운트다운 뒤 재개합니다. */
    private void watchWindowFocus() {
        addWindowFocusListener(
                /** 메인 창의 포커스를 잃고 얻는 순간을 받아 게임을 멈추고 재개하는 익명 리스너입니다. */
                new WindowAdapter() {
                    /** 포커스를 잃으면 게임을 멈추고, 떠날 때의 게임을 기억해 둡니다. */
                    @Override
                    public void windowLostFocus(WindowEvent e) {
                        unfocused = true;
                        leftGame = game; // 돌아왔을 때 같은 게임인지 비교하려고 기억
                        // 창을 떠난 동안에는 키를 뗀 이벤트(KEY_RELEASED)를 받지 못하므로, 키가 눌린 채로 남지 않게 지웁니다.
                        held.clear();
                        board.setUnfocused(true);
                    }

                    /** 포커스를 되찾으면 보드에 키 입력 포커스를 주고, 하던 게임으로 돌아왔으면 카운트다운을 시작합니다. */
                    @Override
                    public void windowGainedFocus(WindowEvent e) {
                        boolean wasAway = unfocused;
                        unfocused = false;
                        board.setUnfocused(false);
                        board.requestFocusInWindow();
                        // 정말 창을 떠났다가 같은 오프라인 게임으로 돌아온 경우에만 3초 뒤 재개
                        if (wasAway && returnedToSameGame()) {
                            startCountdown();
                        }
                    }
                });
    }

    /**
     * 창으로 돌아왔을 때 하던 오프라인 게임이 그대로 있는지 알려 줍니다. 하던 게임으로 그대로 돌아오면 일시정지를 풀 때처럼 카운트다운합니다. 그사이 메뉴 대화상자에서
     * 새로 시작한 게임이나 플레이어가 직접 일시정지한 게임은 건드리지 않습니다.
     *
     * @return 떠날 때와 같은 오프라인 게임이 아직 진행 중(끝나지 않았고 직접 일시정지하지 않음)이면 true
     */
    private boolean returnedToSameGame() {
        return game != null && game == leftGame && !online && !finished && !paused;
    }

    /** 상태 표시줄 문구를 바꿉니다. 왼쪽 여백으로 공백 두 칸을 앞에 붙입니다. */
    private void setStatus(String text) {
        status.setText("  " + text);
    }

    /**
     * 키 묶음 set에서 index번째 동작에 지정된 키 코드. 저장된 값이 없으면 기본 키를 돌려줍니다.
     *
     * @param set 키 묶음 번호(SETS의 위치: 0 = 1인/온라인, 1 = 2인 1P, 2 = 2인 2P)
     * @param index 동작 번호(ACTIONS의 위치)
     * @return KeyEvent.VK_* 키 코드
     */
    private int keyCode(int set, int index) {
        // Preferences 키는 묶음 접두어 + 동작 키입니다(예: "key1.left").
        return prefs.getInt(SETS[set] + ACTIONS[index].key(), DEFAULT_KEYS[set][index]);
    }

    /** 키 묶음 set에서 동작 action에 지정된 키의 표시 이름(예: "Left", "Space"). 안내 문구에 씁니다. */
    private String keyName(int set, GameAction action) {
        return KeyEvent.getKeyText(keyCode(set, action.ordinal()));
    }

    /** 1인/온라인 키 묶음에서 action의 키 이름. */
    private String key(GameAction action) {
        return keyName(0, action);
    }

    /**
     * 현재 모드에 맞게 키 코드 -> {플레이어, 동작} 연결표(bindings)를 다시 만듭니다.
     *
     * @param duel true면 2인 대전용(1P·2P 키 묶음 둘 다), false면 1인/온라인 키 묶음 하나만 등록합니다.
     */
    private void installKeys(boolean duel) {
        // 이전 연결표와 그 키의 누름 상태를 모두 지우고 새로 등록합니다.
        bindings.clear();
        held.clear();
        if (duel) {
            // 한 키보드를 둘이 나눠 씀: 키 묶음 1 -> 1P, 키 묶음 2 -> 2P
            bindSet(1, 0);
            bindSet(2, 1);
        } else {
            bindSet(0, 0);
        }
    }

    /**
     * 키 묶음 set의 모든 동작 키를 플레이어 player의 조작으로 연결표에 등록합니다. 같은 키가 두 번 나오면 나중 동작이 덮어쓰지만, 키 설정 화면이 겹치는 키를
     * 저장하지 못하게 막습니다.
     *
     * @param set 키 묶음 번호(SETS의 위치)
     * @param player 이 키들로 조작할 플레이어(0 = 1P, 1 = 2P)
     */
    private void bindSet(int set, int player) {
        for (int i = 0; i < ACTIONS.length; i++) {
            bindings.put(keyCode(set, i), new Binding(player, ACTIONS[i]));
        }
    }

    /**
     * 키를 누르고 떼는 원시 이벤트를 직접 읽습니다. 그래서 두 사람이 동시에 키를 누르고 있을 수 있고, 보조 키(Shift, Ctrl 등)도 지정할 수 있습니다. 자동
     * 반복은 OS가 아니라 {@link #repeatKeys}에서 시간을 재서 만듭니다.
     *
     * @param e KeyboardFocusManager가 넘겨 주는 키 이벤트(모든 창의 이벤트가 옴)
     * @return 게임 키로 처리했으면 true(다른 컴포넌트로 전달하지 않음), 관계없는 키면 false
     */
    private boolean dispatchKey(KeyEvent e) {
        // 문자 입력(KEY_TYPED)은 게임에서 쓰지 않으므로 그대로 통과시킵니다.
        if (e.getID() != KeyEvent.KEY_PRESSED && e.getID() != KeyEvent.KEY_RELEASED) {
            return false;
        }
        if (windowOf(e.getComponent()) != this) {
            return false; // 대화상자 등 다른 창의 키 입력은 건드리지 않음
        }
        Binding binding = bindings.get(e.getKeyCode());
        if (binding == null) {
            return false; // 게임 키가 아니면 원래대로 컴포넌트에 전달
        }
        if (e.getID() == KeyEvent.KEY_RELEASED) {
            held.remove(e.getKeyCode()); // 키를 떼면 반복도 멈춤
            return true;
        }
        if (held.containsKey(e.getKeyCode())) {
            return true; // OS 자동 반복으로 온 중복 눌림은 무시
        }
        // 처음 눌렀을 때: 즉시 한 번 실행하고 첫 반복 시점을 기록합니다. 소프트 드롭은 지연 없이 반복 간격 한 번 뒤부터, 좌우는 SHIFT_DELAY 뒤부터
        // 반복합니다. 반복하지 않는 동작(회전, 드롭 등)도 기록해 두어야 OS 자동 반복을 걸러 낼 수 있습니다.
        double firstRepeat =
                binding.action() == GameAction.SOFT ? repeatRate(GameAction.SOFT) : SHIFT_DELAY;
        held.put(e.getKeyCode(), new double[] {0, firstRepeat});
        fire(binding.player(), binding.action());
        return true;
    }

    /**
     * 키 이벤트가 일어난 컴포넌트가 속한 창을 찾습니다. 키 설정의 새 키 입력 창처럼 다른 창이 받은 키를 게임이 가로채지 않게 할 때 씁니다.
     *
     * @param source 키 이벤트가 일어난 컴포넌트(창 자체일 수도 있음)
     * @return 그 컴포넌트를 담은 창. 컴포넌트가 없으면 null
     */
    private static Window windowOf(Component source) {
        if (source instanceof Window) {
            return (Window) source;
        }
        if (source == null) {
            return null;
        }
        return SwingUtilities.getWindowAncestor(source);
    }

    /**
     * 키를 누르고 있을 때 반복 간격(초). 온라인은 서버 요청 수를 줄이려고 조금 느리게 반복합니다.
     *
     * @param action 반복할 동작. SOFT면 소프트 드롭 간격, 그 밖(좌우)이면 좌우 이동 간격
     * @return 반복 간격(초)
     */
    private double repeatRate(GameAction action) {
        if (action == GameAction.SOFT) {
            return online ? SOFT_REPEAT_ONLINE : SOFT_REPEAT;
        }
        return online ? SHIFT_REPEAT_ONLINE : SHIFT_REPEAT;
    }

    /**
     * 매 프레임 호출되어, 누르고 있는 반복 키(좌우, 소프트 드롭)의 누른 시간을 늘리고 반복 시점이 되면 동작을 실행합니다.
     *
     * @param dt 직전 프레임 이후 지난 시간(초)
     */
    private void repeatKeys(double dt) {
        // 순회하는 동안 held가 바뀌어도 안전하도록 사본을 돌며 처리합니다.
        for (Map.Entry<Integer, double[]> entry : new ArrayList<>(held.entrySet())) {
            Binding binding = bindings.get(entry.getKey());
            // 회전, 드롭 같은 동작은 누르고 있어도 처음 한 번만 실행
            if (binding == null || !REPEATING.contains(binding.action())) {
                continue;
            }
            double[] timer = entry.getValue();
            timer[0] += dt; // 누른 뒤 지난 시간
            // 한 프레임이 길어도 최대 5번까지만 반복해 한꺼번에 많이 움직이지 않게 합니다.
            for (int guard = 0; timer[0] >= timer[1] && guard < MAX_REPEATS_PER_FRAME; guard++) {
                timer[1] += repeatRate(binding.action()); // 다음 반복 시점을 한 간격 뒤로
                fire(binding.player(), binding.action());
            }
        }
    }

    /**
     * 키 하나가 눌렸을 때의 동작을 실행합니다. 폭탄은 바로 쓰지 않고 "조준 상태"로 만들어 보드 클릭을 기다리고, 나머지 동작은 command()로 넘깁니다. 조준 중에
     * 폭탄 키를 다시 누르면 Board.armBomb()이 조준을 취소합니다.
     *
     * @param player 0 = 1P(또는 혼자), 1 = 2인 대전의 2P
     * @param action 실행할 동작
     */
    private void fire(int player, GameAction action) {
        if (action == GameAction.BOMB) {
            if (online && spectator) {
                return; // 관전자는 폭탄을 쓸 수 없음
            }
            // 2인 대전이면 안내 문구에 어느 플레이어의 폭탄인지 붙입니다.
            String who = second != null ? (player + 1) + "P " : "";
            board.armBomb(player, who + "폭탄 위치를 보드에서 클릭하세요");
            return;
        }
        command(player, action, -1, -1); // 폭탄이 아니면 좌표가 필요 없음
    }

    /**
     * 동작 하나를 실제 게임에 적용합니다. 온라인이면 서버로 보내고, 오프라인이면 해당 플레이어의 엔진에 바로 적용합니다.
     *
     * @param player 0 = 1P(또는 혼자), 1 = 2인 대전의 2P
     * @param action 적용할 동작
     * @param x 폭탄 위치(열). 폭탄이 아니면 -1
     * @param y 폭탄 위치(행). 폭탄이 아니면 -1
     * @return 동작이 받아들여졌으면 true
     */
    private boolean command(int player, GameAction action, int x, int y) {
        if (online) {
            return commandOnline(action, x, y);
        }
        return commandLocal(player, action, x, y);
    }

    /**
     * 온라인 동작: 네트워크 스레드에서 서버에 "action" 요청을 보내고, 서버가 계산한 내 상태를 받아 invokeLater로 화면(EDT)에서 갱신합니다. 응답을
     * 기다리지 않으므로 요청을 보냈으면 항상 true를 돌려줍니다.
     *
     * @param action 보낼 동작
     * @param x 폭탄 위치(열). 폭탄이 아니면 -1
     * @param y 폭탄 위치(행). 폭탄이 아니면 -1
     * @return 요청을 보냈으면 true, 관전 중이거나 일시정지 요청이면 false
     */
    private boolean commandOnline(GameAction action, int x, int y) {
        if (spectator) {
            return false; // 관전자는 조작을 보낼 수 없음
        }
        // 온라인 경기는 모든 참가자의 시간이 함께 흐르므로 한 사람만 멈출 수 없습니다.
        if (action == GameAction.PAUSE) {
            setStatus("온라인 대전은 일시정지할 수 없습니다");
            return false;
        }
        String code = room; // 응답이 왔을 때 아직 같은 방에 있는지 확인하려고 기억해 둠
        // action 요청 필드: room = 방 코드, action = GameAction.key(), x / y = 폭탄 좌표(폭탄이 아니면 -1)
        Map<String, String> fields =
                Map.of(
                        "room",
                        code,
                        "action",
                        action.key(),
                        "x",
                        String.valueOf(x),
                        "y",
                        String.valueOf(y));
        // 네트워크 스레드: 서버 응답을 기다린 뒤 화면 반영은 EDT로 넘깁니다.
        worker.execute(
                () -> {
                    try {
                        Properties response = client.call(Protocol.CMD_ACTION, fields);
                        SwingUtilities.invokeLater(() -> applyOnlineAction(code, action, response));
                    } catch (Exception ex) {
                        // 거부된 조작(속도 제한, 연결 오류 등)은 상태 표시줄에만 알립니다.
                        SwingUtilities.invokeLater(() -> setStatus(ex.getMessage()));
                    }
                });
        return true;
    }

    /**
     * 서버가 돌려준 내 상태를 화면에 반영하고 아이템 효과음을 냅니다. 그사이 방을 나갔으면 아무것도 하지 않습니다. EDT에서 실행됩니다.
     *
     * @param code 요청을 보낼 때의 방 코드
     * @param action 보냈던 동작(아이템 효과음을 고르는 데 씀)
     * @param response 서버의 action 응답
     */
    private void applyOnlineAction(String code, GameAction action, Properties response) {
        // 응답이 오는 사이 방을 나갔거나 다른 방에 들어갔으면 오래된 응답이므로 버립니다.
        if (!online || !room.equals(code)) {
            return;
        }
        // 서버는 조작 결과를 "self." 접두어로 바로 돌려줍니다. 다음 상태 조회를 기다리지 않고 내 보드만 먼저 갱신합니다.
        GameSnapshot view = GameSnapshot.from(response, "self.");
        board.updatePlayer(view);
        remoteSound(view);
        // 아이템 사용은 스냅샷 비교로 알 수 없으므로 보낸 동작으로 효과음을 고릅니다.
        if (action == GameAction.BOMB) {
            sound.effect("bomb");
        } else if (action == GameAction.FILL || action == GameAction.DOUBLE) {
            sound.effect("item");
        }
    }

    /**
     * 오프라인 동작: 일시정지/카운트다운/포커스 상태를 확인한 뒤 해당 플레이어의 GameEngine.action()을 부르고, 효과음, 튜토리얼 진행, 화면 갱신을
     * 처리합니다.
     *
     * @param player 0 = 1P(또는 혼자), 1 = 2인 대전의 2P
     * @param action 적용할 동작
     * @param x 폭탄 위치(열). 폭탄이 아니면 -1
     * @param y 폭탄 위치(행). 폭탄이 아니면 -1
     * @return 엔진이 동작을 받아들였으면(일시정지 전환 포함) true
     */
    private boolean commandLocal(int player, GameAction action, int x, int y) {
        if (game == null || finished) {
            return false; // 게임이 없거나 이미 끝났으면 무시
        }
        // 일시정지 키는 멈춰 있는 동안에도 받아야 하므로 아래 검사보다 먼저 처리합니다.
        if (action == GameAction.PAUSE) {
            togglePause();
            return true;
        }
        if (paused || resumeIn > 0 || unfocused) {
            return false; // 멈춘 동안에는 조작 무시
        }
        GameEngine target = player == 1 ? second : game; // 2P 조작은 second, 그 밖은 내 게임
        // 엔진이 받아들이지 않은 동작(벽에 막힘, 아이템 없음 등)이어도 화면은 다시 그립니다.
        if (target == null || !target.action(action, x, y)) {
            showLocal();
            return false;
        }
        playEvent(target);
        // 튜토리얼 진행은 1P 조작만 셉니다.
        if (player == 0) {
            advanceTutorial(action);
        }
        showLocal();
        return true;
    }

    /**
     * 엔진에서 방금 일어난 일(lastEvent)이 있으면 그에 맞는 효과음을 냅니다.
     *
     * @param engine 방금 action()이나 tick()을 실행한 엔진
     */
    private void playEvent(GameEngine engine) {
        if (!engine.lastEvent().isEmpty()) {
            sound.effect(engine.lastEvent());
        }
    }

    /**
     * 일시정지를 켜거나 끕니다. 일시정지는 즉시 걸리고, 풀 때(또는 창으로 돌아올 때)는 먼저 3초를 셉니다. 카운트다운 중에 일시정지 키를 다시 누르면 다시
     * 일시정지됩니다.
     */
    private void togglePause() {
        // 일시정지 중이면 풀기: 바로 재개하지 않고 카운트다운부터 시작
        if (paused) {
            paused = false;
            startCountdown();
            return;
        }
        paused = true;
        resumeIn = 0; // 카운트다운 도중이었다면 취소
        // 2인 대전이면 1P·2P 일시정지 키를 모두 안내합니다.
        String hint =
                (second != null
                                ? keyName(1, GameAction.PAUSE)
                                        + " / "
                                        + keyName(2, GameAction.PAUSE)
                                : key(GameAction.PAUSE))
                        + " 키로 계속";
        // 두 보드 칸 모두에 설정합니다. [1]은 2인 대전의 2P 보드에서만 보입니다.
        board.setOverlay(0, "일시정지", hint);
        board.setOverlay(1, "일시정지", hint);
        setStatus("일시정지 · " + hint);
    }

    /** 3초 재개 카운트다운을 시작합니다. 남은 시간은 counting()이 매 프레임 줄입니다. */
    private void startCountdown() {
        resumeIn = COUNTDOWN_SECONDS;
        showCountdown();
        sound.effect("hold"); // 짧은 "삑" 소리로 쓰는 홀드 효과음
    }

    /** 남은 카운트다운 초를 보드 위 안내와 상태 표시줄에 보여 줍니다. */
    private void showCountdown() {
        String count = String.valueOf((int) Math.ceil(resumeIn)); // 올림해서 3, 2, 1로 보여 줌
        board.setOverlay(0, count, "곧 게임이 다시 시작됩니다");
        board.setOverlay(1, count, "곧 게임이 다시 시작됩니다");
        setStatus(count + "초 뒤 다시 시작");
    }

    /**
     * 재개 카운트다운을 dt만큼 진행합니다.
     *
     * @param dt 직전 프레임 이후 지난 시간(초)
     * @return 게임이 아직 멈춰 있어야 하면 true, 카운트다운이 끝났거나 없으면 false
     */
    private boolean counting(double dt) {
        if (resumeIn <= 0) {
            return false; // 카운트다운 중이 아님
        }
        int before = (int) Math.ceil(resumeIn); // 줄이기 전 화면에 보이던 숫자
        resumeIn -= dt;
        // 아직 남았으면 계속 멈춰 있음
        if (resumeIn > 0) {
            if ((int) Math.ceil(resumeIn) != before) {
                sound.effect("hold"); // 숫자가 바뀔 때마다 "삑"
            }
            showCountdown();
            return true;
        }
        // 카운트다운 끝: 보드 위 숫자를 지우고 상태 표시줄을 모드 안내로 되돌림
        resumeIn = 0;
        board.setOverlay(0, null, null);
        board.setOverlay(1, null, null);
        setStatus(localGuide(localMode));
        return false;
    }

    /**
     * 오프라인 게임을 새로 시작합니다. 온라인 방에 있었다면 먼저 나갑니다.
     *
     * @param mode SOLO(혼자), PRACTICE(따라 하기), SPIN_PRACTICE(T-Spin 훈련), AI(AI 대전), LOCAL2(2인 대전),
     *     SPRINT/BOMB/SCORE(챕터 1~3 미션)
     */
    private void startLocal(GameMode mode) {
        if (online) {
            leaveRoom();
        }
        resetOnlineState();
        // 이전 판의 종료/일시정지/카운트다운/튜토리얼 상태를 모두 처음으로
        localMode = mode;
        finished = false;
        paused = false;
        resumeIn = 0;
        tutorialStep = 0;
        installKeys(mode == GameMode.LOCAL2); // 2인 대전이면 1P·2P 키 묶음
        board.clearOverlays();
        board.disarmBomb();
        createEngines(mode, seedSource.nextLong()); // 판마다 새 seed로 다른 블록 순서
        versusTime = 0;
        aiClock = 0;
        // 대화상자를 띄운 동안 흐른 시간이 첫 프레임에 들어가지 않게 기준 시각을 지금으로
        lastTick = System.nanoTime();
        tutorialPrompt = mode == GameMode.PRACTICE ? tutorialProgress(0) : "";
        // 2인 대전은 보드에 최고 점수를 표시하지 않음(-1)
        board.setBest(mode == GameMode.LOCAL2 ? -1 : prefs.getInt("best." + mode.key(), 0));
        setStatus(localGuide(mode));
        showLocal();
        board.requestFocusInWindow(); // 키 입력을 바로 받을 수 있게 보드에 포커스
    }

    /** 온라인 접속 상태(방 코드, 관전 여부, 방 상태)를 오프라인으로 되돌립니다. 서버에 알리지는 않습니다(그것은 leaveRoom()이 합니다). */
    private void resetOnlineState() {
        room = "";
        online = false;
        spectator = false;
        onlinePhase = "";
    }

    /**
     * 모드에 맞는 게임 엔진(내 게임과 대전 상대)을 새로 만듭니다. 대전 상대와 같은 seed를 써서 두 사람이 같은 블록 순서를 받게 합니다. 튜토리얼(따라 하기,
     * T-Spin 훈련)은 날씨 이벤트를 끕니다.
     *
     * @param mode 화면에서 고른 오프라인 모드
     * @param seed 블록 순서와 날씨 난수의 seed(T-Spin 훈련은 쓰지 않음)
     */
    private void createEngines(GameMode mode, long seed) {
        // AI 대전과 2인 대전은 엔진을 대전 규칙(VERSUS)으로 만듭니다. 제한 시간은 엔진이 아니라 tickVersus()가 잽니다.
        boolean versus = mode == GameMode.AI || mode == GameMode.LOCAL2;
        if (mode == GameMode.SPIN_PRACTICE) {
            // T-Spin 훈련은 미리 짜 둔 연습 보드로 시작합니다(날씨 꺼짐, seed 사용 안 함).
            game = GameEngine.spinPractice();
        } else {
            game = new GameEngine(versus ? GameMode.VERSUS : mode, seed, mode != GameMode.PRACTICE);
        }
        ai = null;
        second = null;
        // AI 상대: 같은 seed, 날씨 켬, AI가 조종하며 레벨과 상관없이 AI_FALL 간격으로 내려옴
        if (mode == GameMode.AI) {
            ai = new GameEngine(GameMode.VERSUS, seed, true);
            ai.setAiControlled(true);
            ai.setAiFall(AI_FALL);
        }
        if (mode == GameMode.LOCAL2) {
            second = new GameEngine(GameMode.VERSUS, seed, true);
        }
    }

    /**
     * 오프라인 게임 중 상태 표시줄과 보드 위에 보여 줄 안내 문구. 따라 하기는 튜토리얼 문구, 나머지는 모드 설명입니다.
     *
     * @param mode 오프라인 모드
     * @return 안내 문구
     */
    private String localGuide(GameMode mode) {
        return mode == GameMode.PRACTICE ? tutorialPrompt : missionLabel(mode);
    }

    /**
     * 모드별로 상태 표시줄에 보여 줄 설명 문구(현재 키 설정을 반영)를 만듭니다. 챕터 미션 대화상자의 선택지 문구로도 씁니다.
     *
     * @param mode 오프라인 모드
     * @return 설명 문구. 화면에서 고르지 않는 모드(VERSUS)는 모드 키 그대로
     */
    private String missionLabel(GameMode mode) {
        switch (mode) {
            case SOLO:
                return "혼자 하기 · 오프라인";
            case PRACTICE:
                return "따라 하기";
            case SPIN_PRACTICE:
                return "T-Spin 훈련 · "
                        + key(GameAction.CW)
                        + "로 세우고 "
                        + key(GameAction.SOFT)
                        + "로 틈까지 내린 뒤 "
                        + key(GameAction.CW)
                        + " 한 번 더, "
                        + key(GameAction.DROP);
            case AI:
                return "AI 대전 (" + aiLevel + ") · " + MATCH_TIME_TEXT;
            case LOCAL2:
                return "1PC 2인 대전 · "
                        + MATCH_TIME_TEXT
                        + " · 1P "
                        + keyName(1, GameAction.LEFT)
                        + "/"
                        + keyName(1, GameAction.RIGHT)
                        + " · 2P "
                        + keyName(2, GameAction.LEFT)
                        + "/"
                        + keyName(2, GameAction.RIGHT);
            case SPRINT:
                return "챕터 1 · 120초 안에 10줄 제거";
            case BOMB:
                return "챕터 2 · 180초 안에 폭탄으로 8칸 제거";
            case SCORE:
                return "챕터 3 · 180초 안에 3,000점";
            default:
                return mode.key();
        }
    }

    /**
     * 리플레이 제목과 파일 이름에 쓰는 짧은 모드 이름.
     *
     * @param mode 오프라인 모드
     * @return 짧은 이름(예: "AI 대전", "챕터 1")
     */
    private static String shortLabel(GameMode mode) {
        switch (mode) {
            case SOLO:
                return "혼자 하기";
            case PRACTICE:
                return "따라 하기";
            case SPIN_PRACTICE:
                return "T-Spin 훈련";
            case AI:
                return "AI 대전";
            case LOCAL2:
                return "2인 대전";
            case SPRINT:
                return "챕터 1";
            case BOMB:
                return "챕터 2";
            case SCORE:
                return "챕터 3";
            default:
                return mode.key();
        }
    }

    /**
     * 오프라인 게임의 현재 상태를 스냅샷으로 찍어 Board에 그리게 합니다. 2인 대전이면 두 보드를 나란히, 그 밖에는 내 보드와(AI 대전이면) AI 보드를 보여
     * 줍니다.
     */
    private void showLocal() {
        if (game == null) {
            return;
        }
        GameSnapshot view = game.snapshot();
        if (finished) {
            view.dead = true; // 결과 안내 아래에 떨어지던 블록이 보이지 않게 숨김
        }
        // 대전 남은 시간(초): 올림해서 보여 주고 0 아래로는 내려가지 않게 합니다.
        int left = (int) Math.max(0, Math.ceil(GameEngine.MATCH_SECONDS - versusTime));
        // 2인 대전: 같은 크기 보드 두 개를 나란히
        if (second != null) {
            GameSnapshot other = second.snapshot();
            if (finished) {
                other.dead = true;
            }
            board.showDuel(view, other, "1P", "2P", "1PC 2인 대전 · 남은 " + left + "초");
        } else if (ai != null) {
            // AI 대전: 내 보드는 크게, AI 보드는 오른쪽에 작게
            board.showState(
                    view,
                    "나",
                    "AI 대전 (" + aiLevel + ") · 남은 " + left + "초",
                    List.of(ai.snapshot()),
                    List.of("AI · " + aiLevel));
        } else {
            // 혼자 하기 / 미션 / 튜토리얼: 내 보드 하나
            board.showState(view, "나", localGuide(localMode), List.of(), List.of());
        }
        retry.setEnabled(finished); // 재도전은 게임이 끝났을 때만
        startRoom.setVisible(false); // 방 시작은 온라인 전용
    }

    /** 대전 상대 엔진(AI 또는 2P). 대전이 아니면 null입니다. */
    private GameEngine rival() {
        return ai != null ? ai : second;
    }

    /**
     * 게임 루프. Swing 타이머가 약 16ms마다 화면 스레드(EDT)에서 부릅니다.
     *
     * <ol>
     *   <li>직전 호출 이후 경과 시간 dt를 구합니다(창이 멈췄다 돌아와도 한 번에 0.2초 넘게 진행하지 않음).
     *   <li>누르고 있는 키의 반복 입력을 처리합니다.
     *   <li>온라인이면 배경 음악만 조절하고 끝냅니다(게임 진행은 서버가 하고, 상태는 poll()로 받음).
     *   <li>오프라인이면 일시정지/포커스/카운트다운 중이 아닐 때 내 게임과 상대(AI 또는 2P) 게임을 dt만큼 진행합니다.
     *   <li>AI는 aiStepTime마다 입력을 하나씩 하고, 양쪽의 공격 줄을 서로 주고받습니다.
     *   <li>탈락, 미션 완료, 180초 경과 같은 종료 조건을 확인한 뒤 화면을 다시 그립니다.
     * </ol>
     */
    private void tick() {
        // 경과 시간(초)을 MAX_FRAME_SECONDS로 잘라, 창이 멈췄다 돌아와도 한 번에 크게 진행하지 않게 합니다.
        long now = System.nanoTime();
        double dt = Math.min(MAX_FRAME_SECONDS, (now - lastTick) / NANOS_PER_SECOND);
        lastTick = now;
        if (dt <= 0) {
            return; // 시간이 흐르지 않았으면 할 일이 없음
        }
        repeatKeys(dt);
        // 온라인: 게임 진행은 서버가 합니다. 경기 중이고 관전자가 아닐 때만 배경 음악을 켭니다.
        if (online) {
            sound.setPlaying(onlinePhase.equals(Protocol.RUNNING) && !spectator);
            return;
        }
        // 오프라인 게임은 일시정지 중이거나 다른 창이 키보드를 가져간 동안 시간이 멈춥니다.
        if (game == null || finished || paused || unfocused || counting(dt)) {
            sound.setPlaying(false);
            return;
        }
        sound.setPlaying(true);
        game.tick(dt); // 중력, 날씨, 제한 시간 등 내 게임을 dt만큼 진행
        playEvent(game);
        GameEngine rival = rival();
        // 대전이면 상대도 진행하고 대전 종료 조건을 확인, 아니면 혼자/미션의 종료(게임 오버, 미션 성공)를 확인
        if (rival != null) {
            tickVersus(rival, dt);
        } else if (game.isDead() || game.isCompleted()) {
            finishLocal();
        }
        showLocal();
    }

    /**
     * 대전 한 프레임: 상대 게임을 dt만큼 진행하고, AI 입력과 공격 줄 교환을 처리한 뒤 종료 조건(탈락, 제한 시간)을 확인합니다.
     *
     * @param rival 대전 상대 엔진(AI 또는 2P)
     * @param dt 직전 프레임 이후 지난 시간(초)
     */
    private void tickVersus(GameEngine rival, double dt) {
        versusTime += dt;
        rival.tick(dt);
        // 2P의 효과음도 냅니다. AI의 효과음은 내지 않습니다.
        if (second != null) {
            playEvent(second);
        }
        if (ai != null) {
            runAi(dt);
        }
        exchangeAttacks(rival);
        // 누군가 탈락했거나 제한 시간(MATCH_SECONDS)이 지나면 경기 종료
        if (game.isDead() || rival.isDead() || versusTime >= GameEngine.MATCH_SECONDS) {
            finishLocal();
        }
    }

    /**
     * AI는 aiStepTime마다 입력을 하나씩 합니다. 밀린 시간만큼 AI 입력을 실행해 일정한 박자를 유지합니다.
     *
     * @param dt 직전 프레임 이후 지난 시간(초)
     */
    private void runAi(double dt) {
        aiClock += dt;
        // 프레임이 길었으면 밀린 만큼 여러 번 입력하고, 남은 시간은 다음 프레임으로 넘깁니다.
        while (aiClock >= aiStepTime) {
            aiClock -= aiStepTime;
            ai.aiStep();
        }
    }

    /**
     * 이번 프레임에 생긴 공격 줄을 서로 상대에게 넘깁니다(상쇄는 받는 쪽 엔진이 lock 때 처리).
     *
     * @param rival 대전 상대 엔진(AI 또는 2P)
     */
    private void exchangeAttacks(GameEngine rival) {
        int attack = game.drainAttack(); // 내 공격 -> 상대의 받을 방해 줄
        if (attack > 0) {
            rival.incoming(attack);
        }
        int back = rival.drainAttack(); // 상대 공격 -> 내 받을 방해 줄
        if (back > 0) {
            game.incoming(back);
        }
    }

    /**
     * 오프라인 게임을 끝내고 결과를 처리합니다. 한 번만 실행됩니다.
     *
     * <ul>
     *   <li>대전(AI, 2인): 먼저 탈락한 쪽이 지고, 둘 다 살아 있으면 승부값(metric = 지운 줄 − 블록이 남은 줄)으로 판정합니다.
     *   <li>혼자/미션: 미션 성공, 시간 종료, 게임 오버 중 하나로 표시합니다.
     * </ul>
     *
     * 그다음 모드별 최고 점수를 Preferences에 저장하고, 상태 표시줄에 요약을 보여 주며, 리플레이를 파일로 저장하고(2인 대전은 1P·2P 각각), 승리/패배
     * 효과음을 냅니다.
     */
    private void finishLocal() {
        if (finished) {
            return; // 이미 처리한 게임
        }
        finished = true;
        // 조준 중이던 폭탄과 누르고 있던 키를 정리합니다.
        board.disarmBomb();
        held.clear();
        GameSnapshot current = game.snapshot();
        GameEngine rival = rival();
        String result;
        boolean won;
        // 대전이면 판정 후 승패 안내, 혼자/미션이면 성공·실패 안내
        if (rival != null) {
            int verdict = judge(game, rival);
            result = showVersusResult(verdict, rival, current);
            // 2인 대전은 누군가 이기면 승리 효과음, AI 대전은 내가 이겨야 승리 효과음
            won = second != null ? verdict != 0 : verdict > 0;
        } else {
            result = showSoloResult(current);
            won = current.completed;
        }
        // 공통 마무리: 최고 점수 -> 상태 표시줄 -> 리플레이 저장 -> 음악 끄고 결과 효과음
        String bestNote = updateBestScore(current);
        showResultStatus(result, current, bestNote);
        saveReplays(result, current);
        sound.setPlaying(false);
        sound.effect(won ? "win" : "lose");
        showLocal();
    }

    /**
     * 대전 승패를 판정합니다. 먼저 꼭대기까지 쌓인 쪽이 집니다. 아니면 제한 시간 시점의 승부값(지운 줄 - 블록이 남은 줄)으로 정합니다.
     *
     * @param mine 내(1P) 게임
     * @param rival 상대(AI 또는 2P) 게임
     * @return 1 = mine 승리, -1 = rival 승리, 0 = 무승부
     */
    private static int judge(GameEngine mine, GameEngine rival) {
        if (mine.isDead() && !rival.isDead()) {
            return -1;
        }
        if (rival.isDead() && !mine.isDead()) {
            return 1;
        }
        // 둘 다 살아 있거나 둘 다 탈락했으면 승부값이 큰 쪽이 이깁니다(같으면 0 = 무승부).
        return Integer.compare(mine.snapshot().metric, rival.snapshot().metric);
    }

    /**
     * 판정값(verdict)이 양수면 win, 음수면 lose, 0이면 draw 문구를 고릅니다.
     *
     * @param verdict judge()의 판정값(1P 기준)
     * @return 고른 문구
     */
    private static String byVerdict(int verdict, String win, String lose, String draw) {
        if (verdict > 0) {
            return win;
        }
        if (verdict < 0) {
            return lose;
        }
        return draw;
    }

    /**
     * 대전 결과를 보드 위 안내로 띄웁니다. 2인 대전은 두 보드에 각각, AI 대전은 내 보드에만 띄웁니다.
     *
     * @param verdict judge()의 판정값
     * @param rival 대전 상대 엔진(AI 또는 2P)
     * @param current 끝난 시점의 내(1P) 스냅샷
     * @return 상태 표시줄과 리플레이에 쓸 결과 문구(예: "승리 · 탈락 · 승부값 3 : 1")
     */
    private String showVersusResult(int verdict, GameEngine rival, GameSnapshot current) {
        GameSnapshot other = rival.snapshot();
        // 끝난 이유: 누군가 탈락했으면 "탈락", 아니면 제한 시간 종료
        String cause = game.isDead() || rival.isDead() ? "탈락" : MATCH_TIME_TEXT + " 종료";
        String reason = cause + " · 승부값 " + current.metric + " : " + other.metric;
        String result;
        // 2인 대전: 두 보드에 각자의 관점(1P 승리면 2P 보드에는 패배)으로 띄움
        if (second != null) {
            result = byVerdict(verdict, "1P 승리", "2P 승리", "무승부");
            board.setOverlay(0, byVerdict(verdict, "1P 승리!", "1P 패배", "무승부"), reason);
            board.setOverlay(1, byVerdict(verdict, "2P 패배", "2P 승리!", "무승부"), reason);
        } else {
            result = byVerdict(verdict, "승리", "패배", "무승부");
            board.setOverlay(0, byVerdict(verdict, "승리!", "패배", "무승부"), reason);
        }
        return result + " · " + reason;
    }

    /**
     * 혼자 하기/미션 결과(미션 성공, 시간 종료, 게임 오버)를 보드 위 안내로 띄웁니다.
     *
     * @param current 끝난 시점의 내 스냅샷
     * @return 상태 표시줄과 리플레이에 쓸 결과 문구
     */
    private String showSoloResult(GameSnapshot current) {
        // 엔진은 미션 제한 시간이 지나면 message를 "시간 종료 · 미션 실패"로 바꾸므로 그 문구로 시간 종료를 구분합니다.
        boolean timeout = current.message.startsWith("시간 종료");
        String hint = timeout ? "미션 실패 · 재도전 버튼으로 다시" : "재도전 버튼으로 다시 시작";
        String result;
        String title;
        if (current.completed) {
            result = "미션 성공";
            title = "미션 성공!";
        } else if (timeout) {
            result = "시간 종료 · 미션 실패";
            title = "시간 종료";
        } else {
            result = "게임 오버";
            title = "게임 오버";
        }
        board.setOverlay(0, title, hint);
        return result;
    }

    /**
     * 모드별 최고 점수를 Preferences에 저장하고 보드에 표시합니다. 2인 대전은 두 사람 중 높은 점수를 씁니다.
     *
     * @param current 끝난 시점의 내(1P) 스냅샷
     * @return 상태 표시줄 끝에 붙일 기록 문구(" · 최고 기록!" 또는 " · 최고 N점")
     */
    private String updateBestScore(GameSnapshot current) {
        int score = current.score;
        if (second != null) {
            score = Math.max(current.score, second.snapshot().score);
        }
        // 저장 키는 "best." + 모드 키입니다(예: "best.sprint").
        int previousBest = prefs.getInt("best." + localMode.key(), 0);
        int best = Math.max(previousBest, score);
        prefs.putInt("best." + localMode.key(), best);
        board.setBest(second != null ? -1 : best); // 2인 대전은 보드에 표시하지 않음
        // 이전 기록보다 높을 때만 "최고 기록!"
        return score > previousBest ? " · 최고 기록!" : " · 최고 " + best + "점";
    }

    /**
     * 끝난 게임의 요약(결과, 점수, 줄 수, 기록)을 상태 표시줄에 보여 줍니다. 2인 대전은 1P·2P의 점수와 줄 수를, 그 밖에는 시간과 최대 콤보까지 보여 줍니다.
     *
     * @param result 결과 문구
     * @param current 끝난 시점의 내(1P) 스냅샷
     * @param bestNote updateBestScore()가 만든 기록 문구
     */
    private void showResultStatus(String result, GameSnapshot current, String bestNote) {
        if (second != null) {
            GameSnapshot other = second.snapshot();
            setStatus(
                    result
                            + " · 1P "
                            + current.score
                            + "점/"
                            + current.lines
                            + "줄 · 2P "
                            + other.score
                            + "점/"
                            + other.lines
                            + "줄"
                            + bestNote);
        } else {
            setStatus(
                    result
                            + " · "
                            + current.score
                            + "점"
                            + bestNote
                            + " · "
                            + current.elapsed
                            + "초 · "
                            + current.lines
                            + "줄 · 최대 콤보 "
                            + current.maxCombo);
        }
    }

    /**
     * 결과 프레임을 덧붙인 뒤 리플레이를 저장합니다. 2인 대전은 1P·2P를 각각 저장합니다.
     *
     * @param result 마지막 프레임에 넣을 결과 문구
     * @param current 리플레이 결과로 저장할 내(1P) 스냅샷
     */
    private void saveReplays(String result, GameSnapshot current) {
        // 결과 문구를 담은 마지막 프레임을 기록에 덧붙인 뒤 저장합니다. 2인 대전이면 라벨에 1P / 2P를 붙여 구분합니다.
        game.finishRecording(result);
        saveReplay(
                shortLabel(localMode) + (second != null ? " 1P" : ""),
                game.history(),
                current,
                localMode.key());
        if (second != null) {
            second.finishRecording(result);
            saveReplay(
                    shortLabel(localMode) + " 2P",
                    second.history(),
                    second.snapshot(),
                    localMode.key());
        }
    }

    /**
     * "재도전" 버튼. 오프라인이면 같은 모드를 다시 시작합니다. 온라인 초대 방이 끝난 뒤라면 같은 방에서 재대결을 요청하고, 그 밖의 온라인 방은 나간 뒤 같은 종류의
     * 방을 새로 만듭니다.
     */
    private void retry() {
        // 오프라인: 같은 모드로 새 판
        if (!online) {
            startLocal(localMode);
            return;
        }
        // 끝난 초대 방: 방을 유지한 채 재대결을 요청합니다. 실제 시작은 방장이 "방 시작"으로 합니다.
        if (lastOnlineType.equals(Protocol.TYPE_PRIVATE) && onlinePhase.equals(Protocol.ENDED)) {
            request(
                    Protocol.CMD_REMATCH,
                    Map.of("room", room),
                    p -> setStatus("같은 방에서 재대결을 준비합니다 · 방장이 시작하세요"));
            return;
        }
        // 그 밖(빠른 매칭, AI 방): 지금 방을 나가고 같은 종류의 방을 새로 만듭니다.
        String type = lastOnlineType;
        leaveRoom();
        createOnline(createCommand(type), "");
    }

    /**
     * 방 종류(private/match/ai)의 방을 새로 만들 때 서버에 보내는 명령.
     *
     * @param type Protocol.TYPE_* 방 종류
     * @return Protocol.CMD_* 명령(ai, match, 그 밖은 create)
     */
    private static String createCommand(String type) {
        if (type.equals(Protocol.TYPE_AI)) {
            return Protocol.CMD_AI;
        }
        if (type.equals(Protocol.TYPE_MATCH)) {
            return Protocol.CMD_MATCH;
        }
        return Protocol.CMD_CREATE;
    }

    /**
     * 방에 들어갈 때 쓴 서버 명령으로 방 종류(private/match/ai)를 정합니다. 참가(join)와 관전(spectate)은 초대 방으로 봅니다.
     *
     * @param command 방에 들어갈 때 쓴 Protocol.CMD_* 명령
     * @return Protocol.TYPE_* 방 종류
     */
    private static String roomType(String command) {
        if (command.equals(Protocol.CMD_AI)) {
            return Protocol.TYPE_AI;
        }
        if (command.equals(Protocol.CMD_MATCH)) {
            return Protocol.TYPE_MATCH;
        }
        return Protocol.TYPE_PRIVATE;
    }

    /** "종료 / 메뉴" 버튼. 진행 중인 게임(또는 온라인 방)을 끝내고 빈 보드와 메뉴 안내를 보여 줍니다. */
    private void leaveGame() {
        if (online) {
            leaveRoom();
        }
        clearLocalGame();
        board.showState(null, "나", "", List.of(), List.of()); // 스냅샷이 null이면 빈 보드와 모드 선택 안내
        retry.setEnabled(false);
        startRoom.setVisible(false);
        sound.setPlaying(false);
        setStatus("메뉴에서 모드를 선택하세요");
    }

    /** 오프라인 게임을 모두 치웁니다: 엔진을 버리고, 종료/일시정지 상태와 키 연결표, 보드 위 안내를 처음 상태로 되돌립니다. */
    private void clearLocalGame() {
        game = null;
        ai = null;
        second = null;
        finished = false;
        paused = false;
        resumeIn = 0;
        installKeys(false);
        board.clearOverlays();
        board.disarmBomb();
    }

    /** AI 난이도(쉬움/보통/어려움)를 고르는 대화상자를 띄우고 AI 대전을 시작합니다. 난이도는 AI의 입력 속도로 정해집니다. */
    private void chooseAi() {
        String[] options = {"쉬움", "보통", "어려움"};
        String answer =
                (String)
                        JOptionPane.showInputDialog(
                                this,
                                "AI 난이도를 고르세요 (블록을 놓는 속도)",
                                "AI 대전",
                                JOptionPane.PLAIN_MESSAGE,
                                null,
                                options,
                                aiLevel);
        if (answer == null) {
            return; // 취소하면 난이도도 바꾸지 않음
        }
        aiLevel = answer;
        // AI는 블록 하나에 평균 약 5번 입력합니다(계획, 회전/이동 약 3번, 낙하). 그래서 블록당 1.6 / 1.0 / 0.55초가 됩니다.
        aiStepTime = secondsPerPiece(answer) / AI_INPUTS_PER_PIECE;
        startLocal(GameMode.AI);
    }

    /**
     * AI 난이도 이름에 해당하는, 블록 하나를 놓는 데 걸리는 시간(초).
     *
     * @param level "쉬움", "보통", "어려움". 그 밖의 값은 어려움으로 봅니다
     * @return 블록당 시간(초)
     */
    private static double secondsPerPiece(String level) {
        if (level.equals("쉬움")) {
            return AI_EASY_SECONDS;
        }
        if (level.equals("보통")) {
            return AI_NORMAL_SECONDS;
        }
        return AI_HARD_SECONDS;
    }

    /** 챕터 미션(1: 10줄 제거, 2: 폭탄 8칸, 3: 3,000점) 중 하나를 고르는 대화상자를 띄우고 시작합니다. */
    private void chooseMission() {
        String[] options = {
            missionLabel(GameMode.SPRINT), missionLabel(GameMode.BOMB), missionLabel(GameMode.SCORE)
        };
        String answer =
                (String)
                        JOptionPane.showInputDialog(
                                this,
                                "도전할 챕터를 고르세요",
                                "챕터 미션",
                                JOptionPane.PLAIN_MESSAGE,
                                null,
                                options,
                                options[0]);
        if (answer == null) {
            return;
        }
        // 고른 문구의 위치로 모드를 정합니다(options 순서 = SPRINT, BOMB, SCORE).
        if (answer.equals(options[0])) {
            startLocal(GameMode.SPRINT);
        } else if (answer.equals(options[1])) {
            startLocal(GameMode.BOMB);
        } else {
            startLocal(GameMode.SCORE);
        }
    }

    /**
     * 튜토리얼 대화상자. 기본 규칙과 현재 키 설정을 반영한 조작법을 보여 주고, "따라 하기"(practice) 또는 "T-Spin Double
     * 연습"(spin_practice)을 시작할 수 있게 합니다.
     */
    private void tutorial() {
        // 조작 안내의 키 이름은 key()로 현재 1인 키 설정에서 가져옵니다.
        JTextArea text =
                new JTextArea(
                        "기본 규칙\n블록을 움직이고 회전해 가로 10칸을 채우면 줄이 사라집니다.\n쌓인 블록이 위까지 닿으면 게임 오버입니다.\n\n"
                                + "조작 (키 설정에서 바꿀 수 있습니다)\n"
                                + key(GameAction.LEFT)
                                + " / "
                                + key(GameAction.RIGHT)
                                + " 이동 · "
                                + key(GameAction.SOFT)
                                + " 빠르게 내리기 · "
                                + key(GameAction.DROP)
                                + " 즉시 떨어뜨리기\n"
                                + key(GameAction.CW)
                                + " 시계 방향 회전 · "
                                + key(GameAction.CCW)
                                + " 반시계 방향 회전 · "
                                + key(GameAction.HOLD)
                                + " 보관/교체 · "
                                + key(GameAction.PAUSE)
                                + " 일시정지\n\n"
                                + "심화 연습\n고스트 블록으로 착지 위치를 예측하세요. T 블록을 틈에 회전해 넣으면 T-Spin 보너스를 받습니다.\n"
                                + "연속으로 줄을 지우면 콤보 보너스가 붙습니다.\n"
                                + "아이템은 3줄을 지울 때마다 폭탄 → 채우기 → 2배 순서로 하나씩 보충됩니다.\n"
                                + key(GameAction.FILL)
                                + " 다음에 놓는 블록 주변 빈칸 채우기 · "
                                + key(GameAction.BOMB)
                                + " 폭탄 위치 선택 · "
                                + key(GameAction.DOUBLE)
                                + " 현재 블록 점수 2배\n\n"
                                + "대전은 먼저 탈락하면 지고, "
                                + MATCH_TIME_TEXT
                                + "가 지나면 (제거한 줄 − 남은 줄)이 큰 사람이 이깁니다.");
        text.setEditable(false);
        text.setFont(new Font("SansSerif", Font.PLAIN, 15));
        // 버튼 번호: 0 = 따라 하기, 1 = T-Spin Double 연습, 2 = 닫기(창을 닫으면 -1). 0과 1만 게임을 시작합니다.
        int answer =
                JOptionPane.showOptionDialog(
                        this,
                        new JScrollPane(text),
                        "튜토리얼 / 훈련",
                        JOptionPane.DEFAULT_OPTION,
                        JOptionPane.PLAIN_MESSAGE,
                        null,
                        new String[] {"따라 하기 시작", "T-Spin Double 연습", "닫기"},
                        "따라 하기 시작");
        if (answer == 0) {
            startLocal(GameMode.PRACTICE);
        }
        if (answer == 1) {
            startLocal(GameMode.SPIN_PRACTICE);
        }
    }

    /** 따라 하기 튜토리얼에서 순서대로 해 봐야 하는 동작 5가지. */
    private static final GameAction[] TUTORIAL_STEPS = {
        GameAction.LEFT, GameAction.CW, GameAction.SOFT, GameAction.HOLD, GameAction.DROP
    };

    /**
     * 튜토리얼 step번째 단계의 안내 문구(현재 키 이름 포함). 모든 단계를 마치면 완료 문구를 돌려줍니다.
     *
     * @param step 단계 번호(0~4는 TUTORIAL_STEPS의 동작, 5 이상은 완료)
     * @return 안내 문구
     */
    private String tutorialStepPrompt(int step) {
        switch (step) {
            case 0:
                return key(GameAction.LEFT) + " 키로 블록을 왼쪽으로 옮기세요";
            case 1:
                return key(GameAction.CW) + " 키로 시계 방향 회전하세요";
            case 2:
                return key(GameAction.SOFT) + " 키로 빠르게 내리세요";
            case 3:
                return key(GameAction.HOLD) + " 키로 블록을 보관하세요";
            case 4:
                return key(GameAction.DROP) + " 키로 즉시 떨어뜨리세요";
            default:
                return "완료! 고스트 블록을 보며 줄을 지워 보세요";
        }
    }

    /**
     * 따라 하기 모드에서 지금 단계가 요구하는 동작을 했으면 다음 단계로 넘어갑니다. 마지막 단계를 마치면 효과음을 냅니다.
     *
     * @param action 1P가 방금 성공한 동작
     */
    private void advanceTutorial(GameAction action) {
        // 따라 하기가 아니거나, 이미 다 마쳤거나, 이번 단계가 요구하는 동작이 아니면 그대로
        if (localMode != GameMode.PRACTICE
                || tutorialStep >= TUTORIAL_STEPS.length
                || action != TUTORIAL_STEPS[tutorialStep]) {
            return;
        }
        tutorialStep++;
        tutorialPrompt = tutorialProgress(tutorialStep);
        setStatus(tutorialPrompt);
        if (tutorialStep == TUTORIAL_STEPS.length) {
            sound.effect("win");
        }
    }

    /**
     * 따라 하기 진행 상황 문구(예: "따라 하기 2/5 · ... 키로 빠르게 내리세요").
     *
     * @param step 지금까지 마친 단계 수
     * @return 진행 상황 문구
     */
    private String tutorialProgress(int step) {
        return "따라 하기 " + step + "/" + TUTORIAL_STEPS.length + " · " + tutorialStepPrompt(step);
    }

    /**
     * "키 설정" 대화상자. 탭 3개(1인/온라인, 2인 1P, 2인 2P)에서 키를 바꾸고, 마지막 탭에서 효과음·배경 음악·서버 주소를 설정합니다.
     *
     * <p>확인을 누르면 키가 겹치는지 검사합니다(1인 묶음 안에서, 그리고 2인 1P·2P 묶음 전체에서). 겹치거나 서버 주소가 잘못되면 알려 준 뒤, 입력한 값을
     * 그대로 둔 채 대화상자를 다시 띄웁니다(while 반복). 문제가 없으면 Preferences에 저장하고 키 연결표를 다시 설치합니다. 취소하면 아무것도 저장하지
     * 않습니다.
     */
    private void keySettings() {
        // 편집용 사본과 현재 값. 확인을 통과하기 전에는 저장된 설정을 건드리지 않습니다.
        Map<GameAction, Integer>[] chosen = loadChosenKeys();
        boolean effectsOn = sound.enabled();
        boolean musicOn = sound.musicEnabled();
        String serverUrl = client.base();
        boolean accepted = false;
        while (!accepted) { // 입력이 올바를 때까지 대화상자를 다시 띄움
            // 컴포넌트는 매번 새로 만들고, 직전에 입력한 값으로 채웁니다.
            JCheckBox effects = new JCheckBox("효과음", effectsOn);
            JCheckBox music = new JCheckBox("배경 음악", musicOn);
            JTextField server = new JTextField(serverUrl);
            int answer =
                    JOptionPane.showConfirmDialog(
                            this,
                            settingsTabs(chosen, effects, music, server),
                            "키 / 소리 / 서버 설정",
                            JOptionPane.OK_CANCEL_OPTION,
                            JOptionPane.PLAIN_MESSAGE);
            effectsOn = effects.isSelected();
            musicOn = music.isSelected();
            serverUrl = server.getText(); // 다시 띄울 때 유지
            if (answer != JOptionPane.OK_OPTION) {
                return; // 취소 / 닫기: 아무것도 저장하지 않음
            }
            accepted = acceptSettings(chosen, serverUrl); // 서버 주소는 여기서 바로 적용됨
        }
        saveSettings(chosen, effectsOn, musicOn); // 키와 소리 설정은 검사를 통과한 뒤에만 저장
    }

    /**
     * 편집 중인 키 설정 사본을 만듭니다. 키 묶음마다 저장된 값(없으면 기본 키)으로 채워 시작합니다. 제네릭 배열은 바로 만들 수 없어 raw 배열(new Map[])을
     * 만들고, 그 경고를 @SuppressWarnings로 끕니다.
     *
     * @return 키 묶음 번호(SETS 순서)마다 동작 -> 키 코드 맵
     */
    @SuppressWarnings("unchecked")
    private Map<GameAction, Integer>[] loadChosenKeys() {
        Map<GameAction, Integer>[] chosen = new Map[SETS.length];
        for (int set = 0; set < SETS.length; set++) {
            chosen[set] = new LinkedHashMap<>(); // ACTIONS 순서를 유지
            for (int i = 0; i < ACTIONS.length; i++) {
                chosen[set].put(ACTIONS[i], keyCode(set, i));
            }
        }
        return chosen;
    }

    /**
     * 설정 대화상자의 탭들을 만듭니다: 키 묶음마다 탭 하나, 마지막에 "소리 / 서버" 탭.
     *
     * @param chosen 편집 중인 키 묶음별 값(탭의 버튼이 직접 고침)
     * @param effects 효과음 체크박스
     * @param music 배경 음악 체크박스
     * @param server 서버 주소 입력 칸
     * @return 대화상자에 넣을 탭 패널
     */
    private JTabbedPane settingsTabs(
            Map<GameAction, Integer>[] chosen,
            JCheckBox effects,
            JCheckBox music,
            JTextField server) {
        JTabbedPane tabs = new JTabbedPane();
        for (int set = 0; set < SETS.length; set++) {
            tabs.add(SET_NAMES[set], keyPanel(chosen[set], DEFAULT_KEYS[set]));
        }
        // 소리 / 서버 탭: 3행 2열(체크박스 둘, 서버 주소, 설명 + 빈 칸)
        JPanel misc = new JPanel(new GridLayout(3, 2, 8, 5));
        misc.add(effects);
        misc.add(music);
        misc.add(new JLabel("서버 주소"));
        misc.add(server);
        misc.add(new JLabel("효과음과 배경 음악은 따로 켜고 끌 수 있습니다"));
        misc.add(new JLabel(""));
        tabs.add("소리 / 서버", misc);
        return tabs;
    }

    /**
     * 확인을 누른 설정을 검사하고 서버 주소를 적용합니다. 1인 묶음은 혼자, 2인 묶음(1P+2P)은 같은 키보드를 같이 쓰므로 둘을 합쳐서 겹침을 검사합니다.
     *
     * @param chosen 편집한 키 묶음별 값
     * @param serverUrl 입력한 서버 주소
     * @return 문제가 없으면 true. 키가 겹치거나 서버 주소가 잘못되면 알려 주고 false
     */
    private boolean acceptSettings(Map<GameAction, Integer>[] chosen, String serverUrl) {
        String conflict = conflict(chosen, 0, 0); // 1인 / 온라인 묶음만
        if (conflict == null) {
            conflict = conflict(chosen, 1, 2); // 2인 1P + 2P 묶음을 합쳐서
        }
        if (conflict != null) {
            JOptionPane.showMessageDialog(
                    this, conflict + "\n겹치지 않게 다시 지정하세요. 입력한 설정은 그대로 남아 있습니다.");
            return false;
        }
        // 키에 문제가 없을 때만 서버 주소를 적용합니다. 형식이 틀리면 changeServer()가 예외를 던집니다.
        try {
            changeServer(serverUrl);
        } catch (IllegalArgumentException ex) {
            JOptionPane.showMessageDialog(this, ex.getMessage());
            return false;
        }
        return true;
    }

    /**
     * 검사를 통과한 키와 소리 설정을 Preferences에 저장하고 바로 적용합니다.
     *
     * @param chosen 키 묶음별 동작 -> 키 코드
     * @param effectsOn 효과음 켜기
     * @param musicOn 배경 음악 켜기
     */
    private void saveSettings(
            Map<GameAction, Integer>[] chosen, boolean effectsOn, boolean musicOn) {
        // Preferences 키: 묶음 접두어 + 동작 키(예: "key2.drop")
        for (int set = 0; set < SETS.length; set++) {
            for (Map.Entry<GameAction, Integer> entry : chosen[set].entrySet()) {
                prefs.putInt(SETS[set] + entry.getKey().key(), entry.getValue());
            }
        }
        sound.setEnabled(effectsOn);
        sound.setMusicEnabled(musicOn);
        prefs.putBoolean("sound", effectsOn);
        prefs.putBoolean("music", musicOn);
        // 새 키로 연결표를 다시 만듭니다. 지금 2인 대전 중이면 2인 키 묶음으로 설치합니다.
        installKeys(!online && localMode == GameMode.LOCAL2 && game != null);
        // 상태 표시줄 안내에 들어간 키 이름도 새 키로 바꿉니다.
        if (!online && game != null) {
            setStatus(localGuide(localMode));
        }
    }

    /**
     * firstSet~lastSet 키 묶음 안에서 두 번 쓰인 첫 번째 키를 찾아, 어느 동작끼리 겹치는지 알리는 문구를 돌려줍니다.
     *
     * @param chosen 키 묶음별 동작 -> 키 코드
     * @param firstSet 검사할 첫 키 묶음 번호
     * @param lastSet 검사할 마지막 키 묶음 번호(포함)
     * @return 겹침을 알리는 문구. 겹침이 없으면 null
     */
    private static String conflict(Map<GameAction, Integer>[] chosen, int firstSet, int lastSet) {
        Map<Integer, String> used = new HashMap<>(); // 키 코드 -> 처음 쓴 곳("묶음 이름 '동작 이름'")
        for (int set = firstSet; set <= lastSet; set++) {
            for (int i = 0; i < ACTIONS.length; i++) {
                int code = chosen[set].get(ACTIONS[i]);
                String label = SET_NAMES[set] + " '" + LABELS[i] + "'";
                // putIfAbsent가 이전 값을 돌려주면 이 키는 이미 다른 동작에 쓰인 것입니다.
                String previous = used.putIfAbsent(code, label);
                if (previous != null) {
                    return "'"
                            + KeyEvent.getKeyText(code)
                            + "' 키가 "
                            + previous
                            + "와 "
                            + label
                            + "에 겹칩니다.";
                }
            }
        }
        return null;
    }

    /**
     * 키 묶음 하나를 편집하는 탭 패널을 만듭니다. 동작마다 "이름 | 현재 키 버튼"을 한 줄씩 놓고, 버튼을 누르면 새 키를 입력받습니다. 맨 아래 "기본값으로" 버튼은
     * 이 묶음을 기본 키로 되돌립니다.
     *
     * @param chosen 편집 중인 값(동작 -> 키 코드). 이 맵을 직접 수정합니다.
     * @param defaults 이 묶음의 기본 키 코드(ACTIONS 순서)
     * @return 키 묶음 탭 패널
     */
    private JPanel keyPanel(Map<GameAction, Integer> chosen, int[] defaults) {
        // 행 수 = 동작 수 + 맨 아래 "기본값으로" 줄, 열 = 이름 | 키 버튼
        JPanel panel = new JPanel(new GridLayout(ACTIONS.length + 1, 2, 8, 5));
        List<JButton> buttons = new ArrayList<>(); // "기본값으로"가 버튼 글자를 고칠 수 있게 모아 둠
        for (int i = 0; i < ACTIONS.length; i++) {
            GameAction action = ACTIONS[i];
            JButton capture = new JButton(KeyEvent.getKeyText(chosen.get(action)));
            capture.addActionListener(event -> captureKey(action, chosen, capture));
            buttons.add(capture);
            panel.add(new JLabel(LABELS[i]));
            panel.add(capture);
        }
        JButton reset = new JButton("기본값으로");
        reset.addActionListener(
                event -> {
                    // 편집 중인 값과 버튼 글자를 모두 기본 키로 되돌립니다(확인을 눌러야 저장됨).
                    for (int i = 0; i < ACTIONS.length; i++) {
                        chosen.put(ACTIONS[i], defaults[i]);
                        buttons.get(i).setText(KeyEvent.getKeyText(defaults[i]));
                    }
                });
        panel.add(new JLabel("")); // 마지막 줄 왼쪽은 빈 칸
        panel.add(reset);
        return panel;
    }

    /**
     * 작은 모달 대화상자를 띄워 다음에 누른 키를 action의 새 키로 기록하고 버튼 글자를 바꿉니다. 창을 닫으면 취소됩니다. 이 대화상자의 키 입력은 메인 창이
     * 아니므로 dispatchKey()가 가로채지 않습니다.
     *
     * @param action 키를 바꿀 동작
     * @param chosen 편집 중인 값(동작 -> 키 코드). 새 키를 여기에 넣습니다
     * @param capture 누른 키 이름을 보여 줄 버튼
     */
    private void captureKey(GameAction action, Map<GameAction, Integer> chosen, JButton capture) {
        JDialog dialog = new JDialog(this, "새 키를 누르세요", true); // 모달: 키를 받을 때까지 설정 창 조작을 막음
        JLabel prompt = new JLabel("원하는 키를 누르세요 (창을 닫으면 취소)", SwingConstants.CENTER);
        prompt.setFocusable(true);
        prompt.setFocusTraversalKeysEnabled(false); // Tab 키도 포커스 이동이 아니라 키로 입력받을 수 있게 함
        prompt.addKeyListener(
                /** 안내 라벨이 받은 첫 키를 새 키로 기록하는 익명 리스너입니다. */
                new KeyAdapter() {
                    /** 누른 키를 기록하고 버튼 글자를 바꾼 뒤 대화상자를 닫습니다. */
                    @Override
                    public void keyPressed(KeyEvent e) {
                        // 키 코드가 없는 입력(VK_UNDEFINED, 일부 입력기 키 등)은 지정할 수 없으므로 무시
                        if (e.getKeyCode() == KeyEvent.VK_UNDEFINED) {
                            return;
                        }
                        chosen.put(action, e.getKeyCode());
                        capture.setText(KeyEvent.getKeyText(e.getKeyCode()));
                        dialog.dispose();
                    }
                });
        dialog.add(prompt);
        dialog.setSize(KEY_DIALOG_WIDTH, KEY_DIALOG_HEIGHT);
        dialog.setLocationRelativeTo(this);
        dialog.addWindowFocusListener(
                /** 대화상자가 포커스를 얻으면 안내 라벨이 키 입력을 받게 하는 익명 리스너입니다. */
                new WindowAdapter() {
                    /** 안내 라벨에 키 입력 포커스를 줍니다. */
                    @Override
                    public void windowGainedFocus(WindowEvent e) {
                        prompt.requestFocusInWindow();
                    }
                });
        dialog.setVisible(true); // 모달이므로 키를 누르거나 창을 닫을 때까지 여기서 기다림
    }

    /** 서버 요청이 성공했을 때 응답을 받아 처리하는 콜백. request()가 EDT에서 부릅니다. */
    private interface Handler {
        /**
         * 성공한 응답을 처리합니다.
         *
         * @param result 서버 응답(ok=true인 Properties)
         */
        void accept(Properties result);
    }

    /**
     * 서버에 명령 cmd를 보내는 공통 함수. 네트워크 스레드에서 요청하고, 성공하면 handler를, 실패하면 오류 대화상자를 화면 스레드(EDT)에서 실행합니다.
     *
     * @param cmd Protocol.CMD_* 서버 명령
     * @param fields 함께 보낼 요청 필드(토큰은 NetworkClient가 붙임)
     * @param handler 성공했을 때 응답을 처리할 콜백
     */
    private void request(String cmd, Map<String, String> fields, Handler handler) {
        worker.execute(
                () -> {
                    try {
                        Properties result = client.call(cmd, fields);
                        SwingUtilities.invokeLater(() -> handler.accept(result));
                    } catch (Exception ex) {
                        // 실패(서버 오류 문구, 연결 실패 등)는 상태 표시줄과 오류 대화상자로 알립니다.
                        SwingUtilities.invokeLater(
                                () -> {
                                    setStatus("서버: " + ex.getMessage());
                                    JOptionPane.showMessageDialog(
                                            this,
                                            ex.getMessage(),
                                            "서버 오류",
                                            JOptionPane.ERROR_MESSAGE);
                                });
                    }
                });
    }

    /**
     * "온라인" 메뉴. 방 만들기, 방 참가, 빠른 매칭, AI 온라인 대전, 관전, 서버 주소 변경 중 하나를 고릅니다. 방 참가와 관전은 6자리 방 코드를 입력받고,
     * 선택에 맞는 서버 명령으로 createOnline()을 부릅니다.
     */
    private void onlineMenu() {
        String[] options = {"방 만들기", "방 참가", "빠른 매칭", "AI 온라인 대전", "관전", "서버 주소"};
        String choice =
                (String)
                        JOptionPane.showInputDialog(
                                this,
                                "온라인 모드 · 현재 서버 " + client.base(),
                                "온라인",
                                JOptionPane.PLAIN_MESSAGE,
                                null,
                                options,
                                options[0]);
        if (choice == null) {
            return;
        }
        // 서버 주소 변경은 방에 들어가는 것이 아니므로 따로 처리
        if (choice.equals("서버 주소")) {
            askServerAddress();
            return;
        }
        String code = "";
        // 방 참가와 관전만 방 코드가 필요합니다. 비워 두거나 취소하면 아무것도 하지 않습니다.
        if (choice.equals("방 참가") || choice.equals("관전")) {
            code = JOptionPane.showInputDialog(this, "방 코드 6자리");
            if (code == null || code.isBlank()) {
                return;
            }
        }
        createOnline(onlineCommand(choice), code.trim()); // 앞뒤 공백은 지우고 보냄
    }

    /** 서버 주소를 입력받아 바꿉니다. 형식이 잘못되면 이유를 알려 줍니다. */
    private void askServerAddress() {
        String url = JOptionPane.showInputDialog(this, "서버 주소", client.base());
        if (url == null) {
            return; // 취소
        }
        try {
            changeServer(url);
        } catch (IllegalArgumentException ex) {
            JOptionPane.showMessageDialog(this, ex.getMessage());
        }
    }

    /**
     * 온라인 메뉴에서 고른 항목에 해당하는 서버 명령(create, match, ai, spectate, join).
     *
     * @param choice 온라인 메뉴에서 고른 항목 문구
     * @return Protocol.CMD_* 명령. 위에 없는 항목("방 참가")은 join
     */
    private static String onlineCommand(String choice) {
        switch (choice) {
            case "방 만들기":
                return Protocol.CMD_CREATE;
            case "빠른 매칭":
                return Protocol.CMD_MATCH;
            case "AI 온라인 대전":
                return Protocol.CMD_AI;
            case "관전":
                return Protocol.CMD_SPECTATE;
            default:
                return Protocol.CMD_JOIN;
        }
    }

    /**
     * 서버 주소를 바꿉니다. 형식이 잘못되면 setBase()가 IllegalArgumentException을 던집니다. 주소가 바뀌면 온라인 게임을 끝내고, 이전 서버의
     * 로그인 정보(토큰)를 지운 뒤 새 주소를 저장합니다.
     *
     * @param url 새 서버 주소(http:// 또는 https://)
     * @throws IllegalArgumentException 주소 형식이 잘못되었을 때
     */
    private void changeServer(String url) {
        NetworkClient validation = new NetworkClient();
        validation.setBase(url); // 임시 객체로 주소 형식만 먼저 검사
        // 정리된 주소(끝의 / 제거)가 지금과 같으면 접속을 끊을 이유가 없음
        if (validation.base().equals(client.base())) {
            return;
        }
        if (online) {
            leaveGame();
        }
        // 진행 중인 요청과 섞이지 않도록 네트워크 스레드에서 바꿉니다.
        worker.execute(
                () -> {
                    client.clear();
                    client.setBase(validation.base());
                });
        prefs.put("server", validation.base()); // 다음 실행 때 쓸 주소(끝의 / 없이)
    }

    /** 방장이 "방 시작" 버튼을 누르면 서버에 대전 시작을 요청합니다. */
    private void startOnlineRoom() {
        request(Protocol.CMD_START, Map.of("room", room), p -> setStatus("대전 시작"));
    }

    /**
     * 온라인 방에 들어갑니다(만들기/참가/매칭/AI/관전). 요청은 네트워크 스레드에서 실행되고, 실패하면 오류 대화상자를 띄웁니다.
     *
     * @param command 서버 명령(create, join, match, ai, spectate)
     * @param code 방 코드. 참가/관전이 아니면 빈 문자열
     */
    private void createOnline(String command, String code) {
        if (online) {
            leaveRoom();
        }
        Map<String, String> fields =
                code.isEmpty() ? Map.of() : Map.of("room", code); // 방 코드가 있을 때만 room 필드
        // 입장 요청은 서버를 기다리므로 네트워크 스레드에서 실행합니다.
        worker.execute(
                () -> {
                    try {
                        joinOnline(command, fields);
                    } catch (Exception ex) {
                        SwingUtilities.invokeLater(
                                () ->
                                        JOptionPane.showMessageDialog(
                                                this,
                                                ex.getMessage(),
                                                "온라인 오류",
                                                JOptionPane.ERROR_MESSAGE));
                    }
                });
    }

    /**
     * 네트워크 스레드에서 서버에 방 입장을 요청합니다. 로그인하지 않았으면 먼저 손님 계정을 발급받고, 서버가 재시작되어 세션이 사라졌으면 손님으로 다시 접속해 한 번 더
     * 시도합니다. 성공하면 화면 스레드에서 enterRoom()을 실행합니다.
     *
     * @param command 방 입장 서버 명령(create, join, match, ai, spectate)
     * @param fields 요청 필드(참가/관전이면 room)
     * @throws Exception 서버가 거부했거나(IllegalArgumentException) 연결에 실패했을 때
     */
    private void joinOnline(String command, Map<String, String> fields) throws Exception {
        boolean renewed = false;
        if (client.token().isEmpty()) {
            client.call(Protocol.CMD_GUEST, Map.of()); // 로그인 안 했으면 손님 토큰 발급
        }
        Properties p;
        try {
            p = client.call(command, fields);
        } catch (IllegalArgumentException ex) {
            // "로그인이 필요합니다"가 아닌 거부(방 없음, 입장할 수 없는 방 등)는 그대로 알림
            if (!LOGIN_REQUIRED.equals(ex.getMessage())) {
                throw ex;
            }
            // 서버가 다시 시작되어 이전 세션을 잊었습니다. 새 손님으로 이어서 접속합니다.
            client.clear();
            client.call(Protocol.CMD_GUEST, Map.of());
            renewed = true;
            p = client.call(command, fields);
        }
        // 람다 안에서 쓰기 위해 final 변수로 옮김
        Properties joined = p;
        boolean guestAgain = renewed;
        SwingUtilities.invokeLater(() -> enterRoom(command, joined, guestAgain));
    }

    /**
     * 방 입장에 성공한 뒤 화면을 온라인 상태로 바꾸고 바로 상태 조회(poll)를 시작합니다.
     *
     * @param joined 서버의 입장 응답(방 코드 포함)
     * @param command 방에 들어갈 때 쓴 서버 명령
     * @param guestAgain 세션이 만료되어 손님으로 다시 접속했으면 true
     */
    private void enterRoom(String command, Properties joined, boolean guestAgain) {
        room = joined.getProperty("room");
        online = true;
        spectator = command.equals(Protocol.CMD_SPECTATE);
        // 새 방이므로 경기 상태와 효과음 비교용 직전 값을 처음으로
        savedOnline = false;
        onlinePhase = "";
        remoteLines = 0;
        remotePieces = 0;
        remoteWeather = "";
        lastOnlineType = roomType(command); // 재도전 때 같은 종류의 방을 고르려고 기억
        clearLocalGame(); // 오프라인 엔진은 버리고 1인 / 온라인 키 묶음으로
        String state = spectator ? "관전 중" : "대기 중 · 초대 코드를 공유하세요";
        String notice = guestAgain ? " · 서버 세션이 만료되어 손님으로 접속했습니다" : "";
        setStatus("방 " + room + " · " + state + notice);
        retry.setEnabled(false);
        // 방을 만든 사람에게만 먼저 "방 시작"을 보여 줍니다. 이후에는 상태 조회의 host 값으로 정합니다.
        startRoom.setVisible(command.equals(Protocol.CMD_CREATE));
        poll(); // 타이머를 기다리지 않고 바로 첫 상태 조회
    }

    /**
     * 온라인 방에서 나갑니다. 화면 상태는 즉시 오프라인으로 바꾸고, 서버에 "leave" 요청은 백그라운드로 보냅니다(실패해도 무시). 그사이 서버 주소나 로그인이
     * 바뀌어도 원래 계정으로 나가도록 client 사본을 씁니다.
     */
    private void leaveRoom() {
        if (room.isEmpty()) {
            return; // 방에 없으면 할 일 없음
        }
        String code = room; // 상태를 지우기 전에 나갈 방 코드를 기억
        resetOnlineState();
        NetworkClient leaving = client.copy();
        worker.execute(
                () -> {
                    try {
                        leaving.call(Protocol.CMD_LEAVE, Map.of("room", code));
                    } catch (Exception ex) {
                        // 화면은 이미 오프라인으로 바뀌었고 사용자가 더 할 수 있는 일이 없으므로 기록만 남기고 넘어갑니다.
                        LOG.log(System.Logger.Level.DEBUG, "방 나가기 요청 실패(무시)", ex);
                    }
                });
    }

    /**
     * 0.2초마다 타이머가 부르는 온라인 상태 조회. 서버에 "state"를 요청해 응답을 showOnline()으로 그립니다. 이전 요청이 아직 끝나지 않았으면
     * 건너뜁니다(polling 플래그). 세션이나 방이 사라졌다는 오류가 오면 온라인 상태를 끝내고 안내를 띄웁니다.
     */
    private void poll() {
        // compareAndSet: 진행 중인 조회가 없을 때만 플래그를 세우고 진행. 플래그는 pollSucceeded/pollFailed가 풉니다.
        if (!online || !polling.compareAndSet(false, true)) {
            return;
        }
        String code = room; // 응답이 왔을 때 같은 방인지 확인하려고 기억
        // 네트워크 스레드에서 조회하고, 성공이든 실패든 결과 처리는 EDT로 넘깁니다.
        worker.execute(
                () -> {
                    try {
                        Properties response = client.call(Protocol.CMD_STATE, Map.of("room", code));
                        SwingUtilities.invokeLater(() -> pollSucceeded(code, response));
                    } catch (Exception ex) {
                        SwingUtilities.invokeLater(() -> pollFailed(code, ex.getMessage()));
                    }
                });
    }

    /**
     * 상태 조회 응답을 화면에 그립니다. 그리다가 예외가 나도 polling 플래그는 반드시 풀어 다음 조회가 막히지 않게 합니다.
     *
     * @param code 조회를 보낼 때의 방 코드
     * @param response 서버의 state 응답
     */
    private void pollSucceeded(String code, Properties response) {
        try {
            // 그사이 방을 나갔거나 다른 방에 들어갔으면 오래된 응답이므로 그리지 않음
            if (online && room.equals(code)) {
                showOnline(response);
            }
        } finally {
            polling.set(false);
        }
    }

    /**
     * 상태 조회가 실패했을 때: 세션이나 방이 사라진 오류면 온라인 상태를 끝내고, 그 밖의 오류(일시적인 연결 오류 등)는 상태 표시줄에만 알립니다. 그 경우 다음 조회
     * 때 다시 시도합니다.
     *
     * @param code 조회를 보낼 때의 방 코드
     * @param message 오류 문구
     */
    private void pollFailed(String code, String message) {
        try {
            if (online && room.equals(code) && isRoomLost(message)) {
                resetOnlineState();
                sound.setPlaying(false);
                setStatus("서버와의 방 연결이 끊겼습니다 (" + message + ") · 온라인 메뉴에서 다시 접속하세요");
            } else {
                setStatus("연결 오류: " + message);
            }
        } finally {
            polling.set(false);
        }
    }

    /**
     * 서버 오류 문구가 "세션이나 방이 더 이상 없다"는 뜻인지 확인합니다. 비교하는 문구는 TetrisServer가 보내는 오류 문구와 같아야 합니다.
     *
     * @param message 서버 오류 문구(연결 오류면 예외 메시지)
     * @return 다시 조회해도 소용없는 오류면 true
     */
    private static boolean isRoomLost(String message) {
        return LOGIN_REQUIRED.equals(message)
                || "방을 찾을 수 없습니다".equals(message)
                || "방에 참여하지 않았습니다".equals(message);
    }

    /**
     * 서버의 방 상태 응답을 화면에 반영합니다.
     *
     * <ul>
     *   <li>응답에는 참가자 count명의 스냅샷이 "p0.", "p1." ... 접두어로 들어 있고, "self=true"인 것이 내 보드입니다. 관전자는 내 보드가
     *       없으므로 첫 번째 참가자를 크게 보여 줍니다.
     *   <li>status(waiting/running/ended)에 따라 상태 표시줄 문구와 "방 시작"/"재도전" 버튼을 바꿉니다.
     *   <li>경기가 끝나면 승리/패배/무승부를 보드에 띄우고, 한 번만 서버에서 리플레이를 받아 저장합니다.
     * </ul>
     *
     * @param p 서버의 state 응답
     */
    private void showOnline(Properties p) {
        String phase = p.getProperty("status", Protocol.WAITING);
        changePhase(phase); // 상태가 바뀌었으면 이전 결과 안내 정리
        int count = Integer.parseInt(p.getProperty("count", "0")); // 참가자 수(관전자 제외)
        RoomPlayers players = splitPlayers(p, count);
        int self = players.self();
        List<GameSnapshot> others = players.others();
        List<String> names = players.names();
        GameSnapshot mine = null;
        String myName = client.name();
        // 참가자로 들어가 있으면 내 보드와 서버가 정한 내 이름을 씁니다.
        if (self >= 0) {
            mine = GameSnapshot.from(p, "p" + self + ".");
            myName = p.getProperty("p" + self + ".name", "선수");
        }
        String header = myName;
        // 관전 중이면 첫 번째 참가자를 큰 보드로 보여 줍니다.
        if (mine == null && !others.isEmpty()) {
            mine = others.remove(0);
            header = names.remove(0) + " · 관전";
        }
        String result = p.getProperty("result", ""); // 예: "홍길동 승리", "무승부"
        if (phase.equals(Protocol.ENDED)) {
            showOnlineResult(mine, others, result, myName);
        }
        // 보드 그리기. seconds는 서버가 계산한 남은 시간(초)입니다.
        if (mine != null) {
            String seconds = p.getProperty("seconds", String.valueOf(GameEngine.MATCH_SECONDS));
            board.showState(mine, header, "방 " + room + " · " + seconds + "초 남음", others, names);
            remoteSound(mine);
        }
        // 방 상태별 상태 표시줄과 버튼
        if (phase.equals(Protocol.WAITING)) {
            showWaiting(p, count);
        } else if (phase.equals(Protocol.RUNNING)) {
            showRunning(p);
        } else {
            showEnded(result, mine);
        }
    }

    /**
     * 방 상태가 바뀌었으면 기억합니다. 대기나 진행으로 바뀌면(재대결 포함) 이전 결과 안내를 지우고 리플레이를 다시 저장할 수 있게 합니다.
     *
     * @param phase 이번 응답의 방 상태(waiting/running/ended)
     */
    private void changePhase(String phase) {
        if (phase.equals(onlinePhase)) {
            return;
        }
        // 끝난 상태로 바뀔 때는 지우지 않습니다. 결과 안내는 곧 showOnlineResult()가 띄웁니다.
        if (!phase.equals(Protocol.ENDED)) {
            board.clearOverlays();
            savedOnline = false;
        }
        onlinePhase = phase;
    }

    /**
     * 방 상태 응답의 참가자를 나와 나머지로 나눈 결과.
     *
     * @param self "self=true"인 참가자의 번호. 없으면(관전) -1
     * @param others 내가 아닌 참가자들의 스냅샷
     * @param names others와 같은 순서의 참가자 이름
     */
    private record RoomPlayers(int self, List<GameSnapshot> others, List<String> names) {}

    /**
     * 응답의 참가자 count명 중 "self=true"인 내 번호를 찾고, 내가 아닌 사람의 스냅샷과 이름을 따로 모읍니다.
     *
     * @param p 서버의 state 응답(참가자는 "p0.", "p1." ... 접두어)
     * @param count 응답의 참가자 수
     * @return 내 번호와 나머지 참가자 목록
     */
    private static RoomPlayers splitPlayers(Properties p, int count) {
        List<GameSnapshot> others = new ArrayList<>();
        List<String> names = new ArrayList<>();
        int self = -1;
        for (int i = 0; i < count; i++) {
            String prefix = "p" + i + ".";
            if (Boolean.parseBoolean(p.getProperty(prefix + "self", "false"))) {
                self = i;
            } else {
                others.add(GameSnapshot.from(p, prefix));
                names.add(p.getProperty(prefix + "name", "선수"));
            }
        }
        return new RoomPlayers(self, others, names);
    }

    /**
     * 끝난 경기의 결과(승리/패배/무승부, 관전자는 "경기 종료")를 보드 위 안내로 띄우고, 결과 안내 아래로 떨어지던 블록을 숨깁니다.
     *
     * @param mine 크게 그릴 보드(관전자는 첫 번째 참가자). 없으면 null
     * @param others 작게 그릴 다른 참가자 보드
     * @param result 서버의 결과 문구("이름 승리" 또는 "무승부")
     * @param myName 서버가 알려 준 내 이름
     */
    private void showOnlineResult(
            GameSnapshot mine, List<GameSnapshot> others, String result, String myName) {
        // dead로 표시하면 Board가 떨어지던 블록을 그리지 않습니다.
        if (mine != null) {
            mine.dead = true;
        }
        for (GameSnapshot other : others) {
            other.dead = true;
        }
        if (spectator) {
            board.setOverlay(0, "경기 종료", result);
            return;
        }
        // 서버 결과 문구를 내 이름과 비교해 승리/패배를 정합니다.
        String title;
        if (result.equals("무승부")) {
            title = "무승부";
        } else if (result.equals(myName + " 승리")) {
            title = "승리!";
        } else {
            title = "패배";
        }
        // 초대 방만 재도전 버튼이 같은 방 재대결이므로 그때만 안내를 붙임
        String hint = lastOnlineType.equals(Protocol.TYPE_PRIVATE) ? " · 재도전 = 같은 방 재대결" : "";
        board.setOverlay(0, title, result + hint);
    }

    /**
     * 대기 중인 방: 인원 수를 알리고 방장에게만 "방 시작" 버튼을 보여 줍니다.
     *
     * @param p 서버의 state 응답(host = 내가 방장인지)
     * @param count 참가자 수
     */
    private void showWaiting(Properties p, int count) {
        setStatus("방 " + room + " · " + count + "명 대기 · 방장이 시작할 수 있습니다 (2~5인)");
        startRoom.setVisible(Boolean.parseBoolean(p.getProperty("host", "false")));
        retry.setEnabled(false);
    }

    /**
     * 진행 중인 방: 남은 시간과 판정 규칙을 상태 표시줄에 보여 줍니다.
     *
     * @param p 서버의 state 응답(seconds = 남은 시간)
     */
    private void showRunning(Properties p) {
        setStatus(
                "대전 중 · "
                        + p.getProperty("seconds", "")
                        + "초 · 먼저 탈락하면 패배, "
                        + MATCH_TIME_TEXT
                        + " 뒤 제거한 줄 − 남은 줄로 판정");
        startRoom.setVisible(false);
        retry.setEnabled(false);
    }

    /**
     * 끝난 방: 결과를 알리고 재도전 버튼을 켭니다(관전자 제외). 리플레이는 경기당 한 번만 받아 저장합니다.
     *
     * @param result 서버의 결과 문구
     * @param mine 리플레이 결과로 저장할 스냅샷(크게 그린 보드)
     */
    private void showEnded(String result, GameSnapshot mine) {
        setStatus("경기 종료 · " + result);
        retry.setEnabled(!spectator);
        startRoom.setVisible(false);
        // 끝난 뒤에도 0.2초마다 같은 응답이 오므로 처음 한 번만 리플레이를 받습니다.
        if (!savedOnline) {
            savedOnline = true;
            fetchOnlineReplay(mine);
        }
    }

    /**
     * 온라인에서는 엔진의 lastEvent를 직접 받을 수 없으므로, 직전 상태와 비교해 효과음을 냅니다. 지운 줄이 늘면 "줄 제거", 놓은 블록이 늘면 "고정", 새
     * 날씨가 시작되면 "날씨" 소리를 냅니다.
     *
     * @param state 방금 받은 내(관전자는 크게 그리는 참가자의) 스냅샷
     */
    private void remoteSound(GameSnapshot state) {
        // 줄을 지운 고정은 줄 제거 소리만 냅니다(고정 소리와 겹치지 않게 else if).
        if (state.lines > remoteLines) {
            sound.effect("clear");
        } else if (state.pieces > remotePieces) {
            sound.effect("lock");
        }
        if (!state.weather.isEmpty() && !state.weather.equals(remoteWeather)) {
            sound.effect("weather");
        }
        // 다음 응답과 비교할 값으로 기억
        remoteLines = state.lines;
        remotePieces = state.pieces;
        remoteWeather = state.weather;
    }

    /**
     * 끝난 온라인 경기의 리플레이 프레임을 서버에서 받아 로컬 리플레이 파일로 저장합니다. 네트워크 스레드에서 실행되고, 실패하면 화면에는 알리지 않고
     * 로그(WARNING)만 남깁니다.
     *
     * @param result 리플레이 목록에 보여 줄 마지막 결과 스냅샷
     */
    private void fetchOnlineReplay(GameSnapshot result) {
        // 네트워크 스레드에서 쓸 값을 지금 복사해 둡니다(그사이 방을 나가도 이 경기 기준으로 저장).
        String code = room;
        boolean watching = spectator;
        worker.execute(
                () -> {
                    try {
                        Properties p = client.call(Protocol.CMD_REPLAY, Map.of("room", code));
                        List<GameSnapshot> frames = replayFrames(p);
                        // 프레임이 없으면 저장할 것이 없음. 파일 저장도 이 네트워크 스레드에서 합니다.
                        if (!frames.isEmpty()) {
                            saveReplay(
                                    "온라인 방 " + code + (watching ? " 관전" : ""),
                                    frames,
                                    result,
                                    ONLINE_REPLAY_MODE);
                        }
                    } catch (Exception ex) {
                        // 리플레이 저장은 부가 기능이라 받지 못해도 게임에는 영향이 없습니다. 화면에는 알리지 않고 기록만 남깁니다.
                        LOG.log(System.Logger.Level.WARNING, "온라인 리플레이를 받지 못했습니다", ex);
                    }
                });
    }

    /**
     * 서버 응답의 "f0.", "f1." ... 접두어 항목을 프레임 목록으로 되돌립니다.
     *
     * @param p 서버의 replay 응답
     * @return 시간 순서의 프레임 목록. 프레임이 없으면 빈 목록
     */
    private static List<GameSnapshot> replayFrames(Properties p) {
        int count = Integer.parseInt(p.getProperty("frames", "0")); // frames = 프레임 개수
        List<GameSnapshot> frames = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            frames.add(GameSnapshot.from(p, "f" + i + "."));
        }
        return frames;
    }

    /**
     * "계정" 메뉴. 로그인, 회원가입, 내 정보, 회원 탈퇴, 로그아웃을 처리합니다. 계정이 바뀌면 방 참가 정보가 꼬이므로 온라인 게임 중이면 먼저 나갑니다.
     * 로그인/가입/탈퇴는 이름과 비밀번호(탈퇴는 비밀번호만)를 입력받아 서버에 보냅니다.
     */
    private void accountMenu() {
        // 계정이 바뀌면 지금 방의 참가 정보와 맞지 않으므로 온라인 게임을 먼저 끝냅니다.
        if (online) {
            leaveGame();
        }
        String[] options = {"로그인", "회원가입", "내 정보", "회원 탈퇴", "로그아웃 (손님으로 사용)"};
        String choice =
                (String)
                        JOptionPane.showInputDialog(
                                this,
                                "계정 관리 · 서버 " + client.base(),
                                "계정",
                                JOptionPane.PLAIN_MESSAGE,
                                null,
                                options,
                                options[0]);
        if (choice == null) {
            return; // 취소
        }
        if (choice.startsWith("로그아웃")) {
            logout();
        } else if (choice.equals("내 정보")) {
            showProfile();
        } else {
            submitAccountForm(choice);
        }
    }

    /** 서버 세션을 끊고(실패해도 무시) 토큰을 지웁니다. 다음 온라인 접속 때 손님 토큰을 새로 받습니다. */
    private void logout() {
        // 같은 네트워크 스레드에서 요청 -> 토큰 지우기 순서로 실행해, logout 요청에 아직 토큰이 실려 가게 합니다.
        worker.execute(
                () -> {
                    try {
                        // 토큰이 없으면 끊을 서버 세션도 없음
                        if (!client.token().isEmpty()) {
                            client.call(Protocol.CMD_LOGOUT, Map.of());
                        }
                    } catch (Exception ex) {
                        // 요청이 실패해도 바로 아래에서 토큰을 지우므로 이 클라이언트는 로그아웃된 상태가 됩니다. 기록만 남깁니다.
                        LOG.log(System.Logger.Level.DEBUG, "로그아웃 요청 실패(무시)", ex);
                    }
                    client.clear();
                });
        setStatus("로그아웃했습니다 · 손님 계정으로 온라인에 접속합니다");
    }

    /** 서버에서 내 정보(이름, 최고 점수, 승리, 경기 수)를 받아 대화상자로 보여 줍니다. 손님은 기록이 모두 0입니다. */
    private void showProfile() {
        // profile 응답 키: name, best, wins, games
        request(
                Protocol.CMD_PROFILE,
                Map.of(),
                p ->
                        JOptionPane.showMessageDialog(
                                this,
                                p.getProperty("name")
                                        + "\n최고 "
                                        + p.getProperty("best")
                                        + "점\n승리 "
                                        + p.getProperty("wins")
                                        + "회\n경기 "
                                        + p.getProperty("games")
                                        + "회"));
    }

    /**
     * 로그인/회원가입/회원 탈퇴 입력 대화상자를 띄우고 서버에 요청합니다. 탈퇴는 비밀번호만, 나머지는 이름과 비밀번호를 입력받습니다.
     *
     * @param choice 계정 메뉴에서 고른 항목("로그인", "회원가입", "회원 탈퇴")
     */
    private void submitAccountForm(String choice) {
        boolean deleting = choice.equals("회원 탈퇴");
        JTextField name = new JTextField(client.name()); // 지금 이름으로 미리 채움
        JPasswordField password = new JPasswordField();
        // 탈퇴는 비밀번호 한 줄, 로그인/가입은 이름과 비밀번호 두 줄
        JPanel panel = new JPanel(new GridLayout(deleting ? 1 : 2, 2, 8, 8));
        if (!deleting) {
            panel.add(new JLabel("이름"));
            panel.add(name);
        }
        panel.add(new JLabel("비밀번호"));
        panel.add(password);
        if (JOptionPane.showConfirmDialog(this, panel, choice, JOptionPane.OK_CANCEL_OPTION)
                != JOptionPane.OK_OPTION) {
            return; // 확인이 아니면 취소
        }
        String secret = new String(password.getPassword());
        // 로그인/가입이 성공하면 NetworkClient.call()이 응답의 새 토큰과 이름을 자동으로 기억합니다.
        if (deleting) {
            request(
                    Protocol.CMD_DELETE,
                    Map.of("password", secret),
                    p -> {
                        // 서버에서 계정과 세션이 지워졌으므로 이 클라이언트의 토큰도 버립니다.
                        client.clear();
                        setStatus("계정과 서버 기록을 삭제했습니다");
                    });
        } else {
            request(
                    choice.equals("로그인") ? Protocol.CMD_LOGIN : Protocol.CMD_REGISTER,
                    Map.of("name", name.getText(), "password", secret),
                    p -> setStatus(p.getProperty("name") + " 계정으로 접속했습니다"));
        }
    }

    /** 서버에서 상위 20명 랭킹(최고 점수, 승리, 경기 수)을 받아 대화상자로 보여 줍니다. 로그인하지 않아도 볼 수 있습니다. */
    private void leaderboard() {
        request(
                Protocol.CMD_LEADERBOARD,
                Map.of(),
                p -> {
                    // ranking: 서버가 한 줄에 한 명씩 만든 순위 텍스트
                    JTextArea text = new JTextArea(p.getProperty("ranking", "기록이 없습니다"));
                    text.setEditable(false);
                    text.setFont(new Font("Monospaced", Font.PLAIN, 16)); // 고정폭 글꼴로 줄을 맞춤
                    JOptionPane.showMessageDialog(
                            this, new JScrollPane(text), "온라인 랭킹", JOptionPane.PLAIN_MESSAGE);
                });
    }

    /**
     * 리플레이(프레임 목록 + 결과)를 ReplayStore로 파일에 저장합니다. 네트워크 스레드에서도 불리므로 실패 안내는 invokeLater로 화면 스레드에서 보여
     * 줍니다.
     *
     * @param label 리플레이 제목과 파일 이름에 넣을 라벨(예: "AI 대전", "온라인 방 ABC123")
     * @param frames 시간 순서의 프레임 목록
     * @param result 리플레이 요약에 보여 줄 최종 스냅샷
     * @param mode 모드별 최고 점수를 찾을 때 쓰는 모드 이름(온라인은 "online")
     */
    private void saveReplay(
            String label, List<GameSnapshot> frames, GameSnapshot result, String mode) {
        try {
            ReplayStore.save(label, frames, result, mode);
        } catch (IOException | RuntimeException ex) {
            // 저장에 실패해도 게임은 계속합니다. 알림만 EDT에서 상태 표시줄에 띄웁니다.
            SwingUtilities.invokeLater(() -> setStatus("리플레이 저장 실패: " + ex.getMessage()));
        }
    }

    /**
     * "리플레이" 메뉴. 최근 리플레이 30개 중 하나를 고르면 별도 창에서 다시 보여 줍니다. 슬라이더로 원하는 장면으로 이동하거나, "재생" 버튼으로 0.12초마다 한
     * 장면씩 자동 재생할 수 있습니다.
     */
    private void showReplays() {
        try {
            List<Path> files = ReplayStore.recent();
            if (files.isEmpty()) {
                JOptionPane.showMessageDialog(this, "저장된 리플레이가 없습니다");
                return;
            }
            Path chosen = chooseReplay(files);
            if (chosen == null) {
                return;
            }
            ReplayData replay = ReplayStore.load(chosen);
            if (replay.frames.isEmpty()) {
                return; // 보여 줄 장면이 없음
            }
            openReplayWindow(replay);
        } catch (IOException | ClassNotFoundException | RuntimeException ex) {
            // 폴더/파일 읽기 실패, 손상되었거나 다른 형식의 파일은 오류 대화상자로 알립니다.
            JOptionPane.showMessageDialog(
                    this, ex.getMessage(), "리플레이 오류", JOptionPane.ERROR_MESSAGE);
        }
    }

    /**
     * 리플레이 파일 목록을 대화상자로 보여 주고 고른 파일을 돌려줍니다.
     *
     * @param files 최신순 리플레이 파일 목록(비어 있지 않음)
     * @return 고른 파일. 취소하면 null
     */
    private Path chooseReplay(List<Path> files) {
        String[] names = files.stream().map(ReplayStore::displayName).toArray(String[]::new);
        String selected =
                (String)
                        JOptionPane.showInputDialog(
                                this,
                                "볼 기록을 선택하세요",
                                "리플레이",
                                JOptionPane.PLAIN_MESSAGE,
                                null,
                                names,
                                names[0]);
        if (selected == null) {
            return null;
        }
        // 표시 이름은 files와 같은 순서이므로 고른 이름의 위치로 파일을 찾습니다.
        return files.get(Arrays.asList(names).indexOf(selected));
    }

    /**
     * 리플레이 창을 엽니다: 가운데에 Board 하나, 아래에 결과 요약, 재생 버튼, 장면 슬라이더.
     *
     * @param replay 보여 줄 리플레이(프레임이 하나 이상)
     */
    private void openReplayWindow(ReplayData replay) {
        // 모달이 아닌 창(false): 리플레이를 띄워 둔 채 메인 창도 쓸 수 있습니다.
        JDialog dialog = new JDialog(this, "리플레이 · " + replay.title, false);
        dialog.setLayout(new BorderLayout());
        Board viewer = new Board(); // 메인 보드와 따로 그리는 리플레이 전용 보드
        viewer.showState(replay.frames.get(0), "기록", replay.title, List.of(), List.of()); // 첫 장면부터
        dialog.add(viewer, BorderLayout.CENTER);
        JSlider slider = new JSlider(0, replay.frames.size() - 1, 0); // 값 = 장면 번호(0부터)
        // 슬라이더가 움직이면(손으로든 자동 재생이든) 그 장면을 그립니다.
        slider.addChangeListener(
                e ->
                        viewer.showState(
                                replay.frames.get(slider.getValue()),
                                "기록",
                                "장면 " + (slider.getValue() + 1) + "/" + replay.frames.size(),
                                List.of(),
                                List.of()));
        JPanel foot = new JPanel(new BorderLayout());
        foot.add(new JLabel(replaySummary(replay)), BorderLayout.NORTH);
        JButton play = new JButton("재생");
        // 0.12초마다 슬라이더를 한 칸 옮겨 재생합니다. 끝에 닿으면 멈춥니다.
        javax.swing.Timer playback =
                new javax.swing.Timer(
                        REPLAY_FRAME_MILLIS,
                        e -> stepPlayback((javax.swing.Timer) e.getSource(), slider, play));
        play.addActionListener(e -> togglePlayback(playback, slider, play));
        foot.add(play, BorderLayout.WEST);
        foot.add(slider, BorderLayout.SOUTH);
        dialog.add(foot, BorderLayout.SOUTH);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        dialog.addWindowListener(
                /** 리플레이 창이 닫힐 때 자동 재생 타이머를 멈추는 익명 리스너입니다. */
                new WindowAdapter() {
                    /** 창이 닫히면 재생 타이머를 멈춥니다. */
                    @Override
                    public void windowClosed(WindowEvent e) {
                        playback.stop();
                    }
                }); // 창을 닫으면 재생 타이머도 정지
        dialog.setSize(REPLAY_WINDOW_WIDTH, REPLAY_WINDOW_HEIGHT);
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }

    /**
     * 리플레이 창 아래에 보여 줄 결과 요약(점수, 시간, 줄 수, 최대 콤보, 이 모드의 최고 점수).
     *
     * @param replay 요약할 리플레이
     * @return 요약 문구
     */
    private String replaySummary(ReplayData replay) {
        String best = "";
        // 최고 점수는 오프라인 모드에만 있습니다. 온라인 리플레이나 모드가 없는 리플레이에는 붙이지 않습니다.
        if (replay.mode != null && !replay.mode.equals(ONLINE_REPLAY_MODE)) {
            best = " · 이 모드 최고 " + prefs.getInt("best." + replay.mode, 0) + "점";
        }
        return "  "
                + replay.result.score
                + "점 · "
                + replay.result.elapsed
                + "초 · "
                + replay.result.lines
                + "줄 · 최대 콤보 "
                + replay.result.maxCombo
                + best;
    }

    /**
     * 자동 재생 한 단계: 슬라이더를 한 칸 옮기고, 끝에 닿으면 타이머를 멈춥니다.
     *
     * @param playback 자동 재생 타이머
     * @param slider 장면 슬라이더(값을 바꾸면 장면이 그려짐)
     * @param play 재생 버튼(멈추면 글자를 "재생"으로 되돌림)
     */
    private static void stepPlayback(javax.swing.Timer playback, JSlider slider, JButton play) {
        if (slider.getValue() < slider.getMaximum()) {
            slider.setValue(slider.getValue() + 1);
        } else {
            playback.stop();
            play.setText("재생");
        }
    }

    /**
     * "재생" 버튼: 재생 중이면 멈추고, 멈춰 있으면(끝이면 처음부터) 재생을 시작합니다. 버튼 글자는 재생 중 "일시정지", 멈추면 "재생"입니다.
     *
     * @param playback 자동 재생 타이머
     * @param slider 장면 슬라이더
     * @param play 재생 버튼
     */
    private static void togglePlayback(javax.swing.Timer playback, JSlider slider, JButton play) {
        if (playback.isRunning()) {
            playback.stop();
            play.setText("재생");
            return;
        }
        if (slider.getValue() == slider.getMaximum()) {
            slider.setValue(0); // 끝이면 처음부터
        }
        playback.start();
        play.setText("일시정지");
    }

    /**
     * 클라이언트 시작 지점. Swing 규칙에 따라 화면 스레드(EDT)에서 창을 만들고 띄웁니다. Main.main()이 "server" 인자가 없을 때 부릅니다.
     *
     * @param args 명령줄 인자(쓰지 않음)
     */
    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new Tetris().setVisible(true));
    }
}
