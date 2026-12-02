package kr.ac.jbnu.se.tetris;

import java.awt.*;
import java.awt.event.*;
import java.io.*;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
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
 */
public final class Tetris extends JFrame {
    // ===== 조작 정의 =====
    /** 게임 동작 이름. GameEngine.action()에 그대로 전달되는 명령 문자열입니다. */
    private static final String[] ACTIONS = {
        "left", "right", "soft", "drop", "cw", "ccw", "hold", "pause", "fill", "bomb", "double"
    };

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
    private static final Set<String> REPEATING = Set.of("left", "right", "soft");

    /** MATCH_SECONDS: 대전 제한 시간(초). SHIFT_DELAY: 좌우 키를 누른 뒤 반복이 시작되기까지의 지연(초). */
    private static final double MATCH_SECONDS = 180, SHIFT_DELAY = .16;

    /** AI 블록은 레벨과 상관없이 이 시간(초)마다 한 칸씩 내려옵니다(레벨 1 중력). 멈춰 있는 것처럼 보이지 않게 하기 위함입니다. */
    private static final double AI_FALL = .8;

    // ===== 화면 구성 요소와 보조 객체 =====
    private final Board board = new Board();
    private final JLabel status = new JLabel("  오프라인 준비 완료");
    private final JButton retry = button("재도전", this::retry);
    private final JButton quit = button("종료 / 메뉴", this::leaveGame);
    private final JButton startRoom = button("방 시작", this::startOnlineRoom);
    private final NetworkClient client = new NetworkClient();
    private final Sound sound = new Sound();

    /** 키 설정, 소리 설정, 서버 주소, 모드별 최고 점수를 저장하는 사용자 설정 저장소. */
    private final Preferences prefs = Preferences.userNodeForPackage(Tetris.class);

    /** 네트워크 요청 전용 스레드 하나. 화면(EDT)이 서버 응답을 기다리느라 멈추지 않게 합니다. */
    private final ExecutorService worker =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "tetris-network");
                        t.setDaemon(true);
                        return t;
                    });

    /** 상태 조회(poll) 요청이 이미 진행 중인지 표시합니다. 요청이 겹쳐 쌓이지 않게 합니다. */
    private final AtomicBoolean polling = new AtomicBoolean();

    // ===== 키 입력 상태 =====
    private final Map<Integer, String[]> bindings = new HashMap<>(); // 키 코드 -> {플레이어 번호, 동작}
    private final Map<Integer, double[]> held = new HashMap<>(); // 키 코드 -> {누른 시간(초), 다음 반복 시각}

    // ===== 게임 상태 =====
    /** game: 내(1P) 게임, ai: AI 대전 상대, second: 2인 대전의 2P 게임. 해당 모드가 아니면 null입니다. */
    private GameEngine game, ai, second;

    /**
     * localMode: 현재 오프라인 모드 이름, room: 온라인 방 코드, lastOnlineType: 마지막 온라인 방 종류(private/match/ai),
     * onlinePhase: 서버 방 상태(waiting/running/ended), tutorialPrompt: 튜토리얼 안내 문구, aiLevel: AI 난이도.
     */
    private String localMode = "solo",
            room = "",
            lastOnlineType = "private",
            onlinePhase = "",
            tutorialPrompt = "",
            aiLevel = "보통";

    /**
     * online: 온라인 접속 중, spectator: 관전 중, finished: 오프라인 게임 종료됨, savedOnline: 온라인 리플레이 저장 완료,
     * paused: 일시정지 중, unfocused: 창이 포커스를 잃음.
     */
    private boolean online, spectator, finished, savedOnline, paused, unfocused;

    // AI는 aiStepTime마다 입력 하나(계획 / 회전 / 이동 / 낙하)를 합니다. 사람처럼 일정한 박자를 내기 위함입니다.
    // versusTime: 대전 경과 시간(초).
    private double aiClock, aiStepTime = .2, versusTime;
    private double resumeIn; // 일시정지를 푼 뒤 남은 카운트다운 시간(초). 카운트다운 중이 아니면 0
    private GameEngine leftGame; // 창이 포커스를 잃었을 때 화면에 있던 오프라인 게임

    /** 온라인에서 직전에 받은 내 상태(지운 줄, 놓은 블록, 날씨). 값이 바뀌면 효과음을 냅니다. */
    private int remoteLines, remotePieces;

    private String remoteWeather = "";

    /** 튜토리얼 따라 하기에서 현재 몇 번째 단계인지. */
    private int tutorialStep;

    /** 직전 tick() 시각(나노초). 프레임 간 경과 시간 계산에 씁니다. */
    private long lastTick = System.nanoTime();

    /** 포커스를 가져가지 않는 버튼을 만듭니다. 버튼이 포커스를 가져가면 게임 키 입력이 끊기기 때문입니다. */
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
        client.setBase(prefs.get("server", "https://server.so4.kr"));
        sound.setEnabled(prefs.getBoolean("sound", true));
        sound.setMusicEnabled(prefs.getBoolean("music", true));
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setSize(1180, 730);
        setMinimumSize(new Dimension(1120, 690));
        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 7, 8));
        top.setBackground(new Color(25, 36, 57));
        top.add(button("혼자 하기", () -> startLocal("solo")));
        top.add(button("AI 대전", this::chooseAi));
        top.add(button("2인 대전 (1PC)", () -> startLocal("local2")));
        top.add(button("챕터 미션", this::chooseMission));
        top.add(button("온라인", this::onlineMenu));
        top.add(button("튜토리얼", this::tutorial));
        top.add(button("키 설정", this::keySettings));
        top.add(button("리플레이", this::showReplays));
        top.add(button("랭킹", this::leaderboard));
        top.add(button("계정", this::accountMenu));
        add(top, BorderLayout.NORTH);
        add(board, BorderLayout.CENTER);
        JPanel bottom = new JPanel(new BorderLayout());
        bottom.setBackground(new Color(25, 36, 57));
        status.setForeground(new Color(225, 233, 245));
        bottom.add(status, BorderLayout.CENTER);
        JPanel controls = new JPanel(new FlowLayout(FlowLayout.RIGHT, 5, 5));
        controls.setOpaque(false);
        controls.add(button("채우기", () -> fire(0, "fill")));
        controls.add(button("폭탄", () -> fire(0, "bomb")));
        controls.add(button("2배", () -> fire(0, "double")));
        controls.add(startRoom);
        controls.add(retry);
        controls.add(quit);
        bottom.add(controls, BorderLayout.EAST);
        add(bottom, BorderLayout.SOUTH);
        // 보드를 클릭해 폭탄 위치를 고르면 그 좌표로 "bomb" 명령을 보냅니다.
        board.setBombAction((player, x, y) -> command(player, "bomb", x, y));
        // 창이 포커스를 잃으면 오프라인 게임을 멈추고(unfocused), 다시 돌아오면 카운트다운 뒤 재개합니다.
        addWindowFocusListener(
                new WindowAdapter() {
                    @Override
                    public void windowLostFocus(WindowEvent e) {
                        unfocused = true;
                        leftGame = game;
                        held.clear();
                        board.setUnfocused(true);
                    }

                    @Override
                    public void windowGainedFocus(WindowEvent e) {
                        boolean wasAway = unfocused;
                        unfocused = false;
                        board.setUnfocused(false);
                        board.requestFocusInWindow();
                        // 하던 게임으로 그대로 돌아오면 일시정지를 풀 때처럼 카운트다운합니다. 그사이 메뉴 대화상자에서
                        // 새로 시작한 게임이나 플레이어가 직접 일시정지한 게임은 건드리지 않습니다.
                        if (wasAway
                                && game != null
                                && game == leftGame
                                && !online
                                && !finished
                                && !paused) startCountdown();
                    }
                });
        // 모든 키 이벤트를 컴포넌트보다 먼저 가로채 dispatchKey()로 처리합니다.
        KeyboardFocusManager.getCurrentKeyboardFocusManager()
                .addKeyEventDispatcher(this::dispatchKey);
        installKeys(false);
        new javax.swing.Timer(16, e -> tick()).start(); // 게임 루프: 약 60fps
        new javax.swing.Timer(200, e -> poll()).start(); // 온라인 방 상태 조회: 0.2초마다
        startLocal("solo");
        setLocationRelativeTo(null);
    }

    /** 키 묶음 set에서 index번째 동작에 지정된 키 코드. 저장된 값이 없으면 기본 키를 돌려줍니다. */
    private int keyCode(int set, int index) {
        return prefs.getInt(SETS[set] + ACTIONS[index], DEFAULT_KEYS[set][index]);
    }

    /** 키 묶음 set에서 동작 action에 지정된 키의 표시 이름(예: "Left", "Space"). 안내 문구에 씁니다. */
    private String keyName(int set, String action) {
        return KeyEvent.getKeyText(keyCode(set, Arrays.asList(ACTIONS).indexOf(action)));
    }

    /** 1인/온라인 키 묶음에서 action의 키 이름. */
    private String key(String action) {
        return keyName(0, action);
    }

    /**
     * 현재 모드에 맞게 키 코드 -> {플레이어, 동작} 연결표(bindings)를 다시 만듭니다.
     *
     * @param duel true면 2인 대전용(1P·2P 키 묶음 둘 다), false면 1인/온라인 키 묶음 하나만 등록합니다.
     */
    private void installKeys(boolean duel) {
        bindings.clear();
        held.clear();
        if (duel)
            for (int set = 1; set <= 2; set++)
                for (int i = 0; i < ACTIONS.length; i++)
                    bindings.put(
                            keyCode(set, i), new String[] {String.valueOf(set - 1), ACTIONS[i]});
        else
            for (int i = 0; i < ACTIONS.length; i++)
                bindings.put(keyCode(0, i), new String[] {"0", ACTIONS[i]});
    }

    /**
     * 키를 누르고 떼는 원시 이벤트를 직접 읽습니다. 그래서 두 사람이 동시에 키를 누르고 있을 수 있고, 보조 키(Shift, Ctrl 등)도 지정할 수 있습니다. 자동
     * 반복은 OS가 아니라 {@link #repeatKeys}에서 시간을 재서 만듭니다.
     *
     * @return 게임 키로 처리했으면 true(다른 컴포넌트로 전달하지 않음), 관계없는 키면 false
     */
    private boolean dispatchKey(KeyEvent e) {
        if (e.getID() != KeyEvent.KEY_PRESSED && e.getID() != KeyEvent.KEY_RELEASED) return false;
        Component source = e.getComponent();
        Window window =
                source instanceof Window
                        ? (Window) source
                        : source == null ? null : SwingUtilities.getWindowAncestor(source);
        if (window != this) return false; // 대화상자 등 다른 창의 키 입력은 건드리지 않음
        String[] binding = bindings.get(e.getKeyCode());
        if (binding == null) return false;
        if (e.getID() == KeyEvent.KEY_RELEASED) {
            held.remove(e.getKeyCode());
            return true;
        }
        if (held.containsKey(e.getKeyCode())) return true; // OS 자동 반복으로 온 중복 눌림은 무시
        // 처음 눌렀을 때: 즉시 한 번 실행하고, 첫 반복 시각을 기록(소프트 드롭은 바로, 좌우는 SHIFT_DELAY 뒤)
        held.put(
                e.getKeyCode(),
                new double[] {0, binding[1].equals("soft") ? repeatRate("soft") : SHIFT_DELAY});
        fire(Integer.parseInt(binding[0]), binding[1]);
        return true;
    }

    /** 키를 누르고 있을 때 반복 간격(초). 온라인은 서버 요청 수를 줄이려고 조금 느리게 반복합니다. */
    private double repeatRate(String action) {
        return action.equals("soft") ? (online ? .06 : .035) : (online ? .07 : .045);
    }

    /** 매 프레임 호출되어, 누르고 있는 반복 키(좌우, 소프트 드롭)의 누른 시간을 늘리고 반복 시각이 되면 동작을 실행합니다. */
    private void repeatKeys(double dt) {
        for (Map.Entry<Integer, double[]> entry : new ArrayList<>(held.entrySet())) {
            String[] binding = bindings.get(entry.getKey());
            if (binding == null || !REPEATING.contains(binding[1])) continue;
            double[] timer = entry.getValue();
            timer[0] += dt;
            // 한 프레임이 길어도 최대 5번까지만 반복해 한꺼번에 많이 움직이지 않게 합니다.
            for (int guard = 0; timer[0] >= timer[1] && guard < 5; guard++) {
                timer[1] += repeatRate(binding[1]);
                fire(Integer.parseInt(binding[0]), binding[1]);
            }
        }
    }

    /** 키 하나가 눌렸을 때의 동작을 실행합니다. 폭탄은 바로 쓰지 않고 "조준 상태"로 만들어 보드 클릭을 기다리고, 나머지 동작은 command()로 넘깁니다. */
    private void fire(int player, String action) {
        if (action.equals("bomb")) {
            if (online && spectator) return;
            board.armBomb(
                    player, (second != null ? (player + 1) + "P " : "") + "폭탄 위치를 보드에서 클릭하세요");
            return;
        }
        command(player, action, -1, -1);
    }

    /**
     * 동작 하나를 실제 게임에 적용합니다.
     *
     * <ul>
     *   <li>온라인: 네트워크 스레드에서 서버에 "action" 요청을 보내고, 서버가 계산한 내 상태를 받아 invokeLater로 화면(EDT)에서 갱신합니다.
     *       응답을 기다리지 않으므로 항상 true를 돌려줍니다.
     *   <li>오프라인: 일시정지/카운트다운/포커스 상태를 확인한 뒤 해당 플레이어의 GameEngine.action()을 부르고, 효과음, 튜토리얼 진행, 화면 갱신을
     *       처리합니다.
     * </ul>
     *
     * @param player 0 = 1P(또는 혼자), 1 = 2인 대전의 2P
     * @param x 폭탄 위치(열). 폭탄이 아니면 -1
     * @param y 폭탄 위치(행). 폭탄이 아니면 -1
     * @return 동작이 받아들여졌으면 true
     */
    private boolean command(int player, String action, int x, int y) {
        if (online) {
            if (spectator) return false;
            if (action.equals("pause")) {
                status.setText("  온라인 대전은 일시정지할 수 없습니다");
                return false;
            }
            String code = room; // 응답이 왔을 때 아직 같은 방에 있는지 확인하려고 기억해 둠
            worker.execute(
                    () -> {
                        try {
                            Properties response =
                                    client.call(
                                            "action",
                                            Map.of(
                                                    "room", code, "action", action, "x", "" + x,
                                                    "y", "" + y));
                            SwingUtilities.invokeLater(
                                    () -> {
                                        if (online && room.equals(code)) {
                                            GameSnapshot view =
                                                    GameSnapshot.from(response, "self.");
                                            board.updatePlayer(view);
                                            remoteSound(view);
                                            if (action.equals("bomb")
                                                    || action.equals("fill")
                                                    || action.equals("double"))
                                                sound.effect(
                                                        action.equals("bomb") ? "bomb" : "item");
                                        }
                                    });
                        } catch (Exception ex) {
                            SwingUtilities.invokeLater(
                                    () -> status.setText("  " + ex.getMessage()));
                        }
                    });
            return true;
        }
        if (game == null || finished) return false;
        if (action.equals("pause")) {
            togglePause();
            return true;
        }
        if (paused || resumeIn > 0 || unfocused) return false; // 멈춘 동안에는 조작 무시
        GameEngine target = player == 1 ? second : game;
        if (target == null || !target.action(action, x, y)) {
            showLocal();
            return false;
        }
        if (!target.lastEvent().isEmpty()) sound.effect(target.lastEvent());
        if (player == 0) advanceTutorial(action);
        showLocal();
        return true;
    }

    /**
     * 일시정지를 켜거나 끕니다. 일시정지는 즉시 걸리고, 풀 때(또는 창으로 돌아올 때)는 먼저 3초를 셉니다. 카운트다운 중에 일시정지 키를 다시 누르면 다시
     * 일시정지됩니다.
     */
    private void togglePause() {
        if (paused) {
            paused = false;
            startCountdown();
            return;
        }
        paused = true;
        resumeIn = 0;
        String hint =
                (second != null ? keyName(1, "pause") + " / " + keyName(2, "pause") : key("pause"))
                        + " 키로 계속";
        board.setOverlay(0, "일시정지", hint);
        board.setOverlay(1, "일시정지", hint);
        status.setText("  일시정지 · " + hint);
    }

    /** 3초 재개 카운트다운을 시작합니다. */
    private void startCountdown() {
        resumeIn = 3;
        showCountdown();
        sound.effect("hold");
    }

    /** 남은 카운트다운 초를 보드 위 안내와 상태 표시줄에 보여 줍니다. */
    private void showCountdown() {
        String count = String.valueOf((int) Math.ceil(resumeIn));
        board.setOverlay(0, count, "곧 게임이 다시 시작됩니다");
        board.setOverlay(1, count, "곧 게임이 다시 시작됩니다");
        status.setText("  " + count + "초 뒤 다시 시작");
    }

    /** 재개 카운트다운을 dt만큼 진행합니다. 게임이 아직 멈춰 있어야 하면 true, 카운트다운이 끝났거나 없으면 false. */
    private boolean counting(double dt) {
        if (resumeIn <= 0) return false;
        int before = (int) Math.ceil(resumeIn);
        resumeIn -= dt;
        if (resumeIn > 0) {
            if ((int) Math.ceil(resumeIn) != before) sound.effect("hold"); // 숫자가 바뀔 때마다 "삑"
            showCountdown();
            return true;
        }
        resumeIn = 0;
        board.setOverlay(0, null, null);
        board.setOverlay(1, null, null);
        status.setText(
                "  " + (localMode.equals("practice") ? tutorialPrompt : missionLabel(localMode)));
        return false;
    }

    /**
     * 오프라인 게임을 새로 시작합니다. 온라인 방에 있었다면 먼저 나갑니다.
     *
     * @param mode solo(혼자), practice(따라 하기), spin_practice(T-Spin 훈련), ai(AI 대전), local2(2인 대전),
     *     sprint/bomb/score(챕터 1~3 미션)
     */
    private void startLocal(String mode) {
        if (online) leaveRoom();
        online = false;
        spectator = false;
        room = "";
        onlinePhase = "";
        localMode = mode;
        finished = false;
        paused = false;
        resumeIn = 0;
        tutorialStep = 0;
        installKeys(mode.equals("local2"));
        board.clearOverlays();
        board.disarmBomb();
        long seed = new Random().nextLong();
        boolean versus = mode.equals("ai") || mode.equals("local2");
        // 대전 상대와 같은 seed를 써서 두 사람이 같은 블록 순서를 받게 합니다. 튜토리얼(practice)은 날씨 이벤트를 끕니다.
        game =
                mode.equals("spin_practice")
                        ? GameEngine.spinPractice()
                        : new GameEngine(versus ? "versus" : mode, seed, !mode.equals("practice"));
        ai = null;
        second = null;
        if (mode.equals("ai")) {
            ai = new GameEngine("versus", seed, true);
            ai.setAiControlled(true);
            ai.setAiFall(AI_FALL);
        }
        if (mode.equals("local2")) second = new GameEngine("versus", seed, true);
        versusTime = aiClock = 0;
        lastTick = System.nanoTime();
        tutorialPrompt = mode.equals("practice") ? "따라 하기 0/5 · " + tutorialStepPrompt(0) : "";
        board.setBest(mode.equals("local2") ? -1 : prefs.getInt("best." + mode, 0));
        status.setText("  " + (mode.equals("practice") ? tutorialPrompt : missionLabel(mode)));
        showLocal();
        board.requestFocusInWindow();
    }

    /** 모드별로 상태 표시줄에 보여 줄 설명 문구(현재 키 설정을 반영)를 만듭니다. */
    private String missionLabel(String mode) {
        switch (mode) {
            case "solo":
                return "혼자 하기 · 오프라인";
            case "practice":
                return "따라 하기";
            case "spin_practice":
                return "T-Spin 훈련 · "
                        + key("cw")
                        + "로 세우고 "
                        + key("soft")
                        + "로 틈까지 내린 뒤 "
                        + key("cw")
                        + " 한 번 더, "
                        + key("drop");
            case "ai":
                return "AI 대전 (" + aiLevel + ") · 180초";
            case "local2":
                return "1PC 2인 대전 · 180초 · 1P "
                        + keyName(1, "left")
                        + "/"
                        + keyName(1, "right")
                        + " · 2P "
                        + keyName(2, "left")
                        + "/"
                        + keyName(2, "right");
            case "sprint":
                return "챕터 1 · 120초 안에 10줄 제거";
            case "bomb":
                return "챕터 2 · 180초 안에 폭탄으로 8칸 제거";
            case "score":
                return "챕터 3 · 180초 안에 3,000점";
            default:
                return mode;
        }
    }

    /** 리플레이 파일 이름 등에 쓰는 짧은 모드 이름. */
    private static String shortLabel(String mode) {
        switch (mode) {
            case "solo":
                return "혼자 하기";
            case "practice":
                return "따라 하기";
            case "spin_practice":
                return "T-Spin 훈련";
            case "ai":
                return "AI 대전";
            case "local2":
                return "2인 대전";
            case "sprint":
                return "챕터 1";
            case "bomb":
                return "챕터 2";
            case "score":
                return "챕터 3";
            default:
                return mode;
        }
    }

    /**
     * 오프라인 게임의 현재 상태를 스냅샷으로 찍어 Board에 그리게 합니다. 2인 대전이면 두 보드를 나란히, 그 밖에는 내 보드와(AI 대전이면) AI 보드를 보여
     * 줍니다.
     */
    private void showLocal() {
        if (game == null) return;
        GameSnapshot view = game.snapshot();
        if (finished) view.dead = true; // 결과 안내 아래에 떨어지던 블록이 보이지 않게 숨김
        int left = (int) Math.max(0, Math.ceil(MATCH_SECONDS - versusTime));
        if (second != null) {
            GameSnapshot other = second.snapshot();
            if (finished) other.dead = true;
            board.showDuel(view, other, "1P", "2P", "1PC 2인 대전 · 남은 " + left + "초");
        } else {
            String info =
                    ai != null
                            ? "AI 대전 (" + aiLevel + ") · 남은 " + left + "초"
                            : localMode.equals("practice")
                                    ? tutorialPrompt
                                    : missionLabel(localMode);
            board.showState(
                    view,
                    "나",
                    info,
                    ai == null ? List.of() : List.of(ai.snapshot()),
                    ai == null ? List.of() : List.of("AI · " + aiLevel));
        }
        retry.setEnabled(finished);
        startRoom.setVisible(false);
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
        long now = System.nanoTime();
        double dt = Math.min(.2, (now - lastTick) / 1e9);
        lastTick = now;
        if (dt <= 0) return;
        repeatKeys(dt);
        if (online) {
            sound.setPlaying(onlinePhase.equals("running") && !spectator);
            return;
        }
        // 오프라인 게임은 일시정지 중이거나 다른 창이 키보드를 가져간 동안 시간이 멈춥니다.
        if (game == null || finished || paused || unfocused || counting(dt)) {
            sound.setPlaying(false);
            return;
        }
        sound.setPlaying(true);
        game.tick(dt);
        if (!game.lastEvent().isEmpty()) sound.effect(game.lastEvent());
        GameEngine rival = ai != null ? ai : second;
        if (rival != null) {
            versusTime += dt;
            rival.tick(dt);
            if (second != null && !second.lastEvent().isEmpty()) sound.effect(second.lastEvent());
            if (ai != null) {
                aiClock += dt;
                // 밀린 시간만큼 AI 입력을 실행해 일정한 박자를 유지합니다.
                while (aiClock >= aiStepTime) {
                    aiClock -= aiStepTime;
                    ai.aiStep();
                }
            }
            // 이번 프레임에 생긴 공격 줄을 상대에게 넘깁니다(상쇄는 받는 쪽 엔진이 lock 때 처리).
            int attack = game.drainAttack();
            if (attack > 0) rival.incoming(attack);
            int back = rival.drainAttack();
            if (back > 0) game.incoming(back);
            if (game.isDead() || rival.isDead() || versusTime >= MATCH_SECONDS) finishLocal();
        } else if (game.isDead() || game.isCompleted()) finishLocal();
        showLocal();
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
        if (finished) return;
        finished = true;
        board.disarmBomb();
        held.clear();
        GameSnapshot current = game.snapshot();
        GameEngine rival = ai != null ? ai : second;
        String result;
        boolean won;
        if (rival != null) {
            GameSnapshot other = rival.snapshot();
            // 먼저 꼭대기까지 쌓인 쪽이 집니다. 아니면 180초 시점의 (지운 줄 - 블록이 남은 줄)로 정합니다.
            // verdict: 1 = 내(1P) 승리, -1 = 상대 승리, 0 = 무승부
            int verdict =
                    game.isDead() && !rival.isDead()
                            ? -1
                            : rival.isDead() && !game.isDead()
                                    ? 1
                                    : Integer.compare(current.metric, other.metric);
            String reason =
                    (game.isDead() || rival.isDead() ? "탈락" : "180초 종료")
                            + " · 승부값 "
                            + current.metric
                            + " : "
                            + other.metric;
            if (second != null) {
                result = verdict > 0 ? "1P 승리" : verdict < 0 ? "2P 승리" : "무승부";
                board.setOverlay(0, verdict > 0 ? "1P 승리!" : verdict < 0 ? "1P 패배" : "무승부", reason);
                board.setOverlay(1, verdict < 0 ? "2P 승리!" : verdict > 0 ? "2P 패배" : "무승부", reason);
                won = verdict != 0; // 2인 대전은 누군가 이기면 승리 효과음
            } else {
                result = verdict > 0 ? "승리" : verdict < 0 ? "패배" : "무승부";
                board.setOverlay(0, verdict > 0 ? "승리!" : result, reason);
                won = verdict > 0;
            }
            result += " · " + reason;
        } else {
            boolean timeout = current.message.startsWith("시간 종료");
            result = current.completed ? "미션 성공" : timeout ? "시간 종료 · 미션 실패" : "게임 오버";
            won = current.completed;
            board.setOverlay(
                    0,
                    current.completed ? "미션 성공!" : timeout ? "시간 종료" : "게임 오버",
                    timeout ? "미션 실패 · 재도전 버튼으로 다시" : "재도전 버튼으로 다시 시작");
        }
        // 최고 점수 기록: 2인 대전은 두 사람 중 높은 점수를 씁니다.
        int score =
                second != null ? Math.max(current.score, second.snapshot().score) : current.score;
        int previousBest = prefs.getInt("best." + localMode, 0),
                best = Math.max(previousBest, score);
        prefs.putInt("best." + localMode, best);
        board.setBest(second != null ? -1 : best);
        String record = score > previousBest ? " · 최고 기록!" : " · 최고 " + best + "점";
        if (second != null) {
            GameSnapshot other = second.snapshot();
            status.setText(
                    "  "
                            + result
                            + " · 1P "
                            + current.score
                            + "점/"
                            + current.lines
                            + "줄 · 2P "
                            + other.score
                            + "점/"
                            + other.lines
                            + "줄"
                            + record);
        } else
            status.setText(
                    "  "
                            + result
                            + " · "
                            + current.score
                            + "점"
                            + record
                            + " · "
                            + current.elapsed
                            + "초 · "
                            + current.lines
                            + "줄 · 최대 콤보 "
                            + current.maxCombo);
        // 결과 프레임을 덧붙인 뒤 리플레이 저장
        game.finishRecording(result);
        saveReplay(
                shortLabel(localMode) + (second != null ? " 1P" : ""),
                game.history(),
                current,
                localMode);
        if (second != null) {
            second.finishRecording(result);
            saveReplay(
                    shortLabel(localMode) + " 2P", second.history(), second.snapshot(), localMode);
        }
        sound.setPlaying(false);
        sound.effect(won ? "win" : "lose");
        showLocal();
    }

    /**
     * "재도전" 버튼. 오프라인이면 같은 모드를 다시 시작합니다. 온라인 초대 방이 끝난 뒤라면 같은 방에서 재대결을 요청하고, 그 밖의 온라인 방은 나간 뒤 같은 종류의
     * 방을 새로 만듭니다.
     */
    private void retry() {
        if (online) {
            if (lastOnlineType.equals("private") && onlinePhase.equals("ended")) {
                request(
                        "rematch",
                        Map.of("room", room),
                        p -> status.setText("  같은 방에서 재대결을 준비합니다 · 방장이 시작하세요"));
                return;
            }
            String type = lastOnlineType;
            leaveRoom();
            createOnline(type.equals("ai") ? "ai" : type.equals("match") ? "match" : "create", "");
        } else startLocal(localMode);
    }

    /** "종료 / 메뉴" 버튼. 진행 중인 게임(또는 온라인 방)을 끝내고 빈 보드와 메뉴 안내를 보여 줍니다. */
    private void leaveGame() {
        if (online) leaveRoom();
        game = null;
        ai = null;
        second = null;
        finished = false;
        paused = false;
        resumeIn = 0;
        installKeys(false);
        board.clearOverlays();
        board.disarmBomb();
        board.showState(null, "나", "", List.of(), List.of());
        retry.setEnabled(false);
        startRoom.setVisible(false);
        sound.setPlaying(false);
        status.setText("  메뉴에서 모드를 선택하세요");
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
        if (answer == null) return;
        aiLevel = answer;
        // AI는 블록 하나에 평균 약 5번 입력합니다(계획, 회전/이동 약 3번, 낙하). 그래서 블록당 1.6 / 1.0 / 0.55초가 됩니다.
        aiStepTime = (answer.equals("쉬움") ? 1.6 : answer.equals("보통") ? 1.0 : .55) / 5.1;
        startLocal("ai");
    }

    /** 챕터 미션(1: 10줄 제거, 2: 폭탄 8칸, 3: 3,000점) 중 하나를 고르는 대화상자를 띄우고 시작합니다. */
    private void chooseMission() {
        String[] options = {missionLabel("sprint"), missionLabel("bomb"), missionLabel("score")};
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
        if (answer != null)
            startLocal(
                    answer.equals(options[0])
                            ? "sprint"
                            : answer.equals(options[1]) ? "bomb" : "score");
    }

    /**
     * 튜토리얼 대화상자. 기본 규칙과 현재 키 설정을 반영한 조작법을 보여 주고, "따라 하기"(practice) 또는 "T-Spin Double
     * 연습"(spin_practice)을 시작할 수 있게 합니다.
     */
    private void tutorial() {
        JTextArea text =
                new JTextArea(
                        "기본 규칙\n블록을 움직이고 회전해 가로 10칸을 채우면 줄이 사라집니다.\n쌓인 블록이 위까지 닿으면 게임 오버입니다.\n\n"
                                + "조작 (키 설정에서 바꿀 수 있습니다)\n"
                                + key("left")
                                + " / "
                                + key("right")
                                + " 이동 · "
                                + key("soft")
                                + " 빠르게 내리기 · "
                                + key("drop")
                                + " 즉시 떨어뜨리기\n"
                                + key("cw")
                                + " 시계 방향 회전 · "
                                + key("ccw")
                                + " 반시계 방향 회전 · "
                                + key("hold")
                                + " 보관/교체 · "
                                + key("pause")
                                + " 일시정지\n\n"
                                + "심화 연습\n고스트 블록으로 착지 위치를 예측하세요. T 블록을 틈에 회전해 넣으면 T-Spin 보너스를 받습니다.\n"
                                + "연속으로 줄을 지우면 콤보 보너스가 붙습니다.\n"
                                + "아이템은 3줄을 지울 때마다 폭탄 → 채우기 → 2배 순서로 하나씩 보충됩니다.\n"
                                + key("fill")
                                + " 다음에 놓는 블록 주변 빈칸 채우기 · "
                                + key("bomb")
                                + " 폭탄 위치 선택 · "
                                + key("double")
                                + " 현재 블록 점수 2배\n\n"
                                + "대전은 먼저 탈락하면 지고, 180초가 지나면 (제거한 줄 − 남은 줄)이 큰 사람이 이깁니다.");
        text.setEditable(false);
        text.setFont(new Font("SansSerif", Font.PLAIN, 15));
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
        if (answer == 0) startLocal("practice");
        if (answer == 1) startLocal("spin_practice");
    }

    /** 따라 하기 튜토리얼에서 순서대로 해 봐야 하는 동작 5가지. */
    private static final String[] TUTORIAL_STEPS = {"left", "cw", "soft", "hold", "drop"};

    /** 튜토리얼 step번째 단계의 안내 문구(현재 키 이름 포함). 모든 단계를 마치면 완료 문구를 돌려줍니다. */
    private String tutorialStepPrompt(int step) {
        switch (step) {
            case 0:
                return key("left") + " 키로 블록을 왼쪽으로 옮기세요";
            case 1:
                return key("cw") + " 키로 시계 방향 회전하세요";
            case 2:
                return key("soft") + " 키로 빠르게 내리세요";
            case 3:
                return key("hold") + " 키로 블록을 보관하세요";
            case 4:
                return key("drop") + " 키로 즉시 떨어뜨리세요";
            default:
                return "완료! 고스트 블록을 보며 줄을 지워 보세요";
        }
    }

    /** 따라 하기 모드에서 지금 단계가 요구하는 동작을 했으면 다음 단계로 넘어갑니다. 마지막 단계를 마치면 효과음을 냅니다. */
    private void advanceTutorial(String action) {
        if (!localMode.equals("practice")
                || tutorialStep >= TUTORIAL_STEPS.length
                || !action.equals(TUTORIAL_STEPS[tutorialStep])) return;
        tutorialStep++;
        tutorialPrompt = "따라 하기 " + tutorialStep + "/5 · " + tutorialStepPrompt(tutorialStep);
        status.setText("  " + tutorialPrompt);
        if (tutorialStep == TUTORIAL_STEPS.length) sound.effect("win");
    }

    /**
     * "키 설정" 대화상자. 탭 3개(1인/온라인, 2인 1P, 2인 2P)에서 키를 바꾸고, 마지막 탭에서 효과음·배경 음악·서버 주소를 설정합니다.
     *
     * <p>확인을 누르면 키가 겹치는지 검사합니다(1인 묶음 안에서, 그리고 2인 1P·2P 묶음 전체에서). 겹치거나 서버 주소가 잘못되면 알려 준 뒤, 입력한 값을
     * 그대로 둔 채 대화상자를 다시 띄웁니다(while 반복). 문제가 없으면 Preferences에 저장하고 키 연결표를 다시 설치합니다. 취소하면 아무것도 저장하지
     * 않습니다.
     */
    @SuppressWarnings("unchecked")
    private void keySettings() {
        // 편집 중인 키 설정 사본. 저장된 값으로 채워 시작합니다.
        Map<String, Integer>[] chosen = new Map[SETS.length];
        for (int set = 0; set < SETS.length; set++) {
            chosen[set] = new LinkedHashMap<>();
            for (int i = 0; i < ACTIONS.length; i++) chosen[set].put(ACTIONS[i], keyCode(set, i));
        }
        boolean effectsOn = sound.enabled(), musicOn = sound.musicEnabled();
        String serverUrl = client.base();
        while (true) { // 입력이 올바를 때까지 대화상자를 다시 띄움
            JTabbedPane tabs = new JTabbedPane();
            for (int set = 0; set < SETS.length; set++)
                tabs.add(SET_NAMES[set], keyPanel(chosen[set], DEFAULT_KEYS[set]));
            JPanel misc = new JPanel(new GridLayout(3, 2, 8, 5));
            JCheckBox effects = new JCheckBox("효과음", effectsOn),
                    music = new JCheckBox("배경 음악", musicOn);
            JTextField server = new JTextField(serverUrl);
            misc.add(effects);
            misc.add(music);
            misc.add(new JLabel("서버 주소"));
            misc.add(server);
            misc.add(new JLabel("효과음과 배경 음악은 따로 켜고 끌 수 있습니다"));
            misc.add(new JLabel(""));
            tabs.add("소리 / 서버", misc);
            int answer =
                    JOptionPane.showConfirmDialog(
                            this,
                            tabs,
                            "키 / 소리 / 서버 설정",
                            JOptionPane.OK_CANCEL_OPTION,
                            JOptionPane.PLAIN_MESSAGE);
            effectsOn = effects.isSelected();
            musicOn = music.isSelected();
            serverUrl = server.getText(); // 다시 띄울 때 유지
            if (answer != JOptionPane.OK_OPTION) return;
            // 1인 묶음은 혼자, 2인 묶음(1P+2P)은 같은 키보드를 같이 쓰므로 둘을 합쳐서 겹침을 검사합니다.
            String conflict = conflict(chosen, 0, 0);
            if (conflict == null) conflict = conflict(chosen, 1, 2);
            if (conflict != null) {
                JOptionPane.showMessageDialog(
                        this, conflict + "\n겹치지 않게 다시 지정하세요. 입력한 설정은 그대로 남아 있습니다.");
                continue;
            }
            try {
                changeServer(serverUrl);
            } catch (IllegalArgumentException ex) {
                JOptionPane.showMessageDialog(this, ex.getMessage());
                continue;
            }
            break;
        }
        // 검사를 통과했으면 저장하고 적용합니다.
        for (int set = 0; set < SETS.length; set++)
            for (Map.Entry<String, Integer> entry : chosen[set].entrySet())
                prefs.putInt(SETS[set] + entry.getKey(), entry.getValue());
        sound.setEnabled(effectsOn);
        sound.setMusicEnabled(musicOn);
        prefs.putBoolean("sound", effectsOn);
        prefs.putBoolean("music", musicOn);
        installKeys(!online && localMode.equals("local2") && game != null);
        if (!online && game != null)
            status.setText(
                    "  "
                            + (localMode.equals("practice")
                                    ? tutorialPrompt
                                    : missionLabel(localMode)));
    }

    /** firstSet~lastSet 키 묶음 안에서 두 번 쓰인 첫 번째 키를 찾아, 어느 동작끼리 겹치는지 알리는 문구를 돌려줍니다. 겹침이 없으면 null. */
    private static String conflict(Map<String, Integer>[] chosen, int firstSet, int lastSet) {
        Map<Integer, String> used = new HashMap<>();
        for (int set = firstSet; set <= lastSet; set++)
            for (int i = 0; i < ACTIONS.length; i++) {
                int code = chosen[set].get(ACTIONS[i]);
                String label = SET_NAMES[set] + " '" + LABELS[i] + "'";
                String previous = used.putIfAbsent(code, label);
                if (previous != null)
                    return "'"
                            + KeyEvent.getKeyText(code)
                            + "' 키가 "
                            + previous
                            + "와 "
                            + label
                            + "에 겹칩니다.";
            }
        return null;
    }

    /**
     * 키 묶음 하나를 편집하는 탭 패널을 만듭니다. 동작마다 "이름 | 현재 키 버튼"을 한 줄씩 놓고, 버튼을 누르면 새 키를 입력받습니다. 맨 아래 "기본값으로" 버튼은
     * 이 묶음을 기본 키로 되돌립니다.
     *
     * @param chosen 편집 중인 값(동작 -> 키 코드). 이 맵을 직접 수정합니다.
     */
    private JPanel keyPanel(Map<String, Integer> chosen, int[] defaults) {
        JPanel panel = new JPanel(new GridLayout(ACTIONS.length + 1, 2, 8, 5));
        List<JButton> buttons = new ArrayList<>();
        for (int i = 0; i < ACTIONS.length; i++) {
            String action = ACTIONS[i];
            JButton capture = new JButton(KeyEvent.getKeyText(chosen.get(action)));
            capture.addActionListener(event -> captureKey(action, chosen, capture));
            buttons.add(capture);
            panel.add(new JLabel(LABELS[i]));
            panel.add(capture);
        }
        JButton reset = new JButton("기본값으로");
        reset.addActionListener(
                event -> {
                    for (int i = 0; i < ACTIONS.length; i++) {
                        chosen.put(ACTIONS[i], defaults[i]);
                        buttons.get(i).setText(KeyEvent.getKeyText(defaults[i]));
                    }
                });
        panel.add(new JLabel(""));
        panel.add(reset);
        return panel;
    }

    /** 작은 모달 대화상자를 띄워 다음에 누른 키를 action의 새 키로 기록하고 버튼 글자를 바꿉니다. 창을 닫으면 취소됩니다. */
    private void captureKey(String action, Map<String, Integer> chosen, JButton capture) {
        JDialog dialog = new JDialog(this, "새 키를 누르세요", true);
        JLabel prompt = new JLabel("원하는 키를 누르세요 (창을 닫으면 취소)", SwingConstants.CENTER);
        prompt.setFocusable(true);
        prompt.setFocusTraversalKeysEnabled(false); // Tab 키도 포커스 이동이 아니라 키로 입력받을 수 있게 함
        prompt.addKeyListener(
                new KeyAdapter() {
                    @Override
                    public void keyPressed(KeyEvent e) {
                        if (e.getKeyCode() == KeyEvent.VK_UNDEFINED) return;
                        chosen.put(action, e.getKeyCode());
                        capture.setText(KeyEvent.getKeyText(e.getKeyCode()));
                        dialog.dispose();
                    }
                });
        dialog.add(prompt);
        dialog.setSize(320, 110);
        dialog.setLocationRelativeTo(this);
        dialog.addWindowFocusListener(
                new WindowAdapter() {
                    @Override
                    public void windowGainedFocus(WindowEvent e) {
                        prompt.requestFocusInWindow();
                    }
                });
        dialog.setVisible(true);
    }

    /** 서버 요청이 성공했을 때 응답을 받아 처리하는 콜백. */
    private interface Handler {
        void accept(Properties result);
    }

    /** 서버에 명령 cmd를 보내는 공통 함수. 네트워크 스레드에서 요청하고, 성공하면 handler를, 실패하면 오류 대화상자를 화면 스레드(EDT)에서 실행합니다. */
    private void request(String cmd, Map<String, String> fields, Handler handler) {
        worker.execute(
                () -> {
                    try {
                        Properties result = client.call(cmd, fields);
                        SwingUtilities.invokeLater(() -> handler.accept(result));
                    } catch (Exception ex) {
                        SwingUtilities.invokeLater(
                                () -> {
                                    status.setText("  서버: " + ex.getMessage());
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
        if (choice == null) return;
        if (choice.equals("서버 주소")) {
            String url = JOptionPane.showInputDialog(this, "서버 주소", client.base());
            if (url != null)
                try {
                    changeServer(url);
                } catch (IllegalArgumentException ex) {
                    JOptionPane.showMessageDialog(this, ex.getMessage());
                }
            return;
        }
        String code = "";
        if (choice.equals("방 참가") || choice.equals("관전")) {
            code = JOptionPane.showInputDialog(this, "방 코드 6자리");
            if (code == null || code.isBlank()) return;
        }
        String command =
                choice.equals("방 만들기")
                        ? "create"
                        : choice.equals("빠른 매칭")
                                ? "match"
                                : choice.equals("AI 온라인 대전")
                                        ? "ai"
                                        : choice.equals("관전") ? "spectate" : "join";
        createOnline(command, code.trim());
    }

    /**
     * 서버 주소를 바꿉니다. 형식이 잘못되면 setBase()가 IllegalArgumentException을 던집니다. 주소가 바뀌면 온라인 게임을 끝내고, 이전 서버의
     * 로그인 정보(토큰)를 지운 뒤 새 주소를 저장합니다.
     */
    private void changeServer(String url) {
        NetworkClient validation = new NetworkClient();
        validation.setBase(url); // 임시 객체로 주소 형식만 먼저 검사
        if (validation.base().equals(client.base())) return;
        if (online) leaveGame();
        // 진행 중인 요청과 섞이지 않도록 네트워크 스레드에서 바꿉니다.
        worker.execute(
                () -> {
                    client.clear();
                    client.setBase(validation.base());
                });
        prefs.put("server", validation.base());
    }

    /** 방장이 "방 시작" 버튼을 누르면 서버에 대전 시작을 요청합니다. */
    private void startOnlineRoom() {
        request("start", Map.of("room", room), p -> status.setText("  대전 시작"));
    }

    /**
     * 온라인 방에 들어갑니다(만들기/참가/매칭/AI/관전). 네트워크 스레드에서 실행됩니다. 로그인하지 않았으면 먼저 손님 계정을 발급받고, 서버가 재시작되어 세션이
     * 사라졌으면 손님으로 다시 접속해 한 번 더 시도합니다. 성공하면 화면 스레드에서 온라인 상태로 바꾸고 바로 상태 조회(poll)를 시작합니다.
     *
     * @param command 서버 명령(create, join, match, ai, spectate)
     * @param code 방 코드. 참가/관전이 아니면 빈 문자열
     */
    private void createOnline(String command, String code) {
        if (online) leaveRoom();
        Map<String, String> fields = code.isEmpty() ? Map.of() : Map.of("room", code);
        worker.execute(
                () -> {
                    try {
                        boolean renewed = false;
                        if (client.token().isEmpty())
                            client.call("guest", Map.of()); // 로그인 안 했으면 손님 토큰 발급
                        Properties p;
                        try {
                            p = client.call(command, fields);
                        } catch (IllegalArgumentException ex) {
                            if (!"로그인이 필요합니다".equals(ex.getMessage())) throw ex;
                            // 서버가 다시 시작되어 이전 세션을 잊었습니다. 새 손님으로 이어서 접속합니다.
                            client.clear();
                            client.call("guest", Map.of());
                            renewed = true;
                            p = client.call(command, fields);
                        }
                        // 람다 안에서 쓰기 위해 final 변수로 옮김
                        Properties joined = p;
                        boolean guestAgain = renewed;
                        SwingUtilities.invokeLater(
                                () -> {
                                    room = joined.getProperty("room");
                                    online = true;
                                    spectator = command.equals("spectate");
                                    savedOnline = false;
                                    onlinePhase = "";
                                    remoteLines = remotePieces = 0;
                                    remoteWeather = "";
                                    lastOnlineType =
                                            command.equals("ai")
                                                    ? "ai"
                                                    : command.equals("match") ? "match" : "private";
                                    game = null;
                                    ai = null;
                                    second = null;
                                    finished = false;
                                    paused = false;
                                    resumeIn = 0;
                                    installKeys(false);
                                    board.clearOverlays();
                                    board.disarmBomb();
                                    status.setText(
                                            "  방 "
                                                    + room
                                                    + " · "
                                                    + (spectator ? "관전 중" : "대기 중 · 초대 코드를 공유하세요")
                                                    + (guestAgain
                                                            ? " · 서버 세션이 만료되어 손님으로 접속했습니다"
                                                            : ""));
                                    retry.setEnabled(false);
                                    startRoom.setVisible(command.equals("create"));
                                    poll();
                                });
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
     * 온라인 방에서 나갑니다. 화면 상태는 즉시 오프라인으로 바꾸고, 서버에 "leave" 요청은 백그라운드로 보냅니다(실패해도 무시). 그사이 서버 주소나 로그인이
     * 바뀌어도 원래 계정으로 나가도록 client 사본을 씁니다.
     */
    private void leaveRoom() {
        if (room.isEmpty()) return;
        String code = room;
        room = "";
        online = false;
        spectator = false;
        onlinePhase = "";
        NetworkClient leaving = client.copy();
        worker.execute(
                () -> {
                    try {
                        leaving.call("leave", Map.of("room", code));
                    } catch (Exception ignored) {
                    }
                });
    }

    /**
     * 0.2초마다 타이머가 부르는 온라인 상태 조회. 서버에 "state"를 요청해 응답을 showOnline()으로 그립니다. 이전 요청이 아직 끝나지 않았으면
     * 건너뜁니다(polling 플래그). 세션이나 방이 사라졌다는 오류가 오면 온라인 상태를 끝내고 안내를 띄웁니다.
     */
    private void poll() {
        if (!online || !polling.compareAndSet(false, true)) return;
        String code = room;
        worker.execute(
                () -> {
                    try {
                        Properties response = client.call("state", Map.of("room", code));
                        SwingUtilities.invokeLater(
                                () -> {
                                    if (online && room.equals(code)) showOnline(response);
                                    polling.set(false);
                                });
                    } catch (Exception ex) {
                        SwingUtilities.invokeLater(
                                () -> {
                                    String message = ex.getMessage();
                                    if (online
                                            && room.equals(code)
                                            && ("로그인이 필요합니다".equals(message)
                                                    || "방을 찾을 수 없습니다".equals(message)
                                                    || "방에 참여하지 않았습니다".equals(message))) {
                                        room = "";
                                        online = false;
                                        onlinePhase = "";
                                        sound.setPlaying(false);
                                        status.setText(
                                                "  서버와의 방 연결이 끊겼습니다 ("
                                                        + message
                                                        + ") · 온라인 메뉴에서 다시 접속하세요");
                                    } else status.setText("  연결 오류: " + message);
                                    polling.set(false);
                                });
                    }
                });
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
     */
    private void showOnline(Properties p) {
        String phase = p.getProperty("status", "waiting");
        if (!phase.equals(onlinePhase)) {
            // 대기나 진행으로 바뀌면(재대결 포함) 이전 결과 안내를 지우고 리플레이를 다시 저장할 수 있게 합니다.
            if (!phase.equals("ended")) {
                board.clearOverlays();
                savedOnline = false;
            }
            onlinePhase = phase;
        }
        int count = Integer.parseInt(p.getProperty("count", "0"));
        GameSnapshot mine = null;
        String myName = client.name();
        List<GameSnapshot> others = new ArrayList<>();
        List<String> names = new ArrayList<>();
        // 참가자들을 내 보드(mine)와 상대 보드(others)로 나눕니다.
        for (int i = 0; i < count; i++) {
            String prefix = "p" + i + ".";
            GameSnapshot s = GameSnapshot.from(p, prefix);
            String player = p.getProperty(prefix + "name", "선수");
            if (Boolean.parseBoolean(p.getProperty(prefix + "self", "false"))) {
                mine = s;
                myName = player;
            } else {
                others.add(s);
                names.add(player);
            }
        }
        String header = myName;
        // 관전 중이면 첫 번째 참가자를 큰 보드로 보여 줍니다.
        if (mine == null && !others.isEmpty()) {
            mine = others.remove(0);
            header = names.remove(0) + " · 관전";
        }
        String result = p.getProperty("result", ""); // 예: "홍길동 승리", "무승부"
        if (phase.equals("ended")) {
            // 결과 안내 아래로 떨어지던 블록을 숨깁니다.
            if (mine != null) mine.dead = true;
            for (GameSnapshot other : others) other.dead = true;
            if (spectator) board.setOverlay(0, "경기 종료", result);
            else
                board.setOverlay(
                        0,
                        result.equals("무승부") ? "무승부" : result.equals(myName + " 승리") ? "승리!" : "패배",
                        result + (lastOnlineType.equals("private") ? " · 재도전 = 같은 방 재대결" : ""));
        }
        if (mine != null) {
            board.showState(
                    mine,
                    header,
                    "방 " + room + " · " + p.getProperty("seconds", "180") + "초 남음",
                    others,
                    names);
            remoteSound(mine);
        }
        if (phase.equals("waiting")) {
            status.setText("  방 " + room + " · " + count + "명 대기 · 방장이 시작할 수 있습니다 (2~5인)");
            startRoom.setVisible(Boolean.parseBoolean(p.getProperty("host", "false")));
            retry.setEnabled(false);
        } else if (phase.equals("running")) {
            status.setText(
                    "  대전 중 · "
                            + p.getProperty("seconds", "")
                            + "초 · 먼저 탈락하면 패배, 180초 뒤 제거한 줄 − 남은 줄로 판정");
            startRoom.setVisible(false);
            retry.setEnabled(false);
        } else {
            status.setText("  경기 종료 · " + result);
            retry.setEnabled(!spectator);
            startRoom.setVisible(false);
            if (!savedOnline) {
                savedOnline = true;
                fetchOnlineReplay(mine);
            } // 경기당 한 번만 저장
        }
    }

    /**
     * 온라인에서는 엔진의 lastEvent를 직접 받을 수 없으므로, 직전 상태와 비교해 효과음을 냅니다. 지운 줄이 늘면 "줄 제거", 놓은 블록이 늘면 "고정", 새
     * 날씨가 시작되면 "날씨" 소리를 냅니다.
     */
    private void remoteSound(GameSnapshot state) {
        if (state.lines > remoteLines) sound.effect("clear");
        else if (state.pieces > remotePieces) sound.effect("lock");
        if (!state.weather.isEmpty() && !state.weather.equals(remoteWeather))
            sound.effect("weather");
        remoteLines = state.lines;
        remotePieces = state.pieces;
        remoteWeather = state.weather;
    }

    /**
     * 끝난 온라인 경기의 리플레이 프레임을 서버에서 받아 로컬 리플레이 파일로 저장합니다. 네트워크 스레드에서 실행되고 실패는 무시합니다.
     *
     * @param result 리플레이 목록에 보여 줄 마지막 결과 스냅샷
     */
    private void fetchOnlineReplay(GameSnapshot result) {
        String code = room;
        boolean watching = spectator;
        worker.execute(
                () -> {
                    try {
                        Properties p = client.call("replay", Map.of("room", code));
                        // 응답의 "f0.", "f1." ... 접두어 항목을 프레임 목록으로 되돌립니다.
                        int count = Integer.parseInt(p.getProperty("frames", "0"));
                        List<GameSnapshot> frames = new ArrayList<>();
                        for (int i = 0; i < count; i++)
                            frames.add(GameSnapshot.from(p, "f" + i + "."));
                        if (!frames.isEmpty())
                            saveReplay(
                                    "온라인 방 " + code + (watching ? " 관전" : ""),
                                    frames,
                                    result,
                                    "online");
                    } catch (Exception ignored) {
                    }
                });
    }

    /**
     * "계정" 메뉴. 로그인, 회원가입, 내 정보, 회원 탈퇴, 로그아웃을 처리합니다. 계정이 바뀌면 방 참가 정보가 꼬이므로 온라인 게임 중이면 먼저 나갑니다.
     * 로그인/가입/탈퇴는 이름과 비밀번호(탈퇴는 비밀번호만)를 입력받아 서버에 보냅니다.
     */
    private void accountMenu() {
        if (online) leaveGame();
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
        if (choice == null) return;
        if (choice.startsWith("로그아웃")) {
            // 서버 세션을 끊고(실패해도 무시) 토큰을 지웁니다. 다음 온라인 접속 때 손님 토큰을 새로 받습니다.
            worker.execute(
                    () -> {
                        try {
                            if (!client.token().isEmpty()) client.call("logout", Map.of());
                        } catch (Exception ignored) {
                        }
                        client.clear();
                    });
            status.setText("  로그아웃했습니다 · 손님 계정으로 온라인에 접속합니다");
            return;
        }
        if (choice.equals("내 정보")) {
            request(
                    "profile",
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
            return;
        }
        JTextField name = new JTextField(client.name());
        JPasswordField password = new JPasswordField();
        JPanel panel = new JPanel(new GridLayout(choice.equals("회원 탈퇴") ? 1 : 2, 2, 8, 8));
        if (!choice.equals("회원 탈퇴")) {
            panel.add(new JLabel("이름"));
            panel.add(name);
        }
        panel.add(new JLabel("비밀번호"));
        panel.add(password);
        if (JOptionPane.showConfirmDialog(this, panel, choice, JOptionPane.OK_CANCEL_OPTION)
                != JOptionPane.OK_OPTION) return;
        String secret = new String(password.getPassword());
        // 로그인/가입이 성공하면 NetworkClient.call()이 응답의 새 토큰과 이름을 자동으로 기억합니다.
        if (choice.equals("회원 탈퇴"))
            request(
                    "delete",
                    Map.of("password", secret),
                    p -> {
                        client.clear();
                        status.setText("  계정과 서버 기록을 삭제했습니다");
                    });
        else
            request(
                    choice.equals("로그인") ? "login" : "register",
                    Map.of("name", name.getText(), "password", secret),
                    p -> status.setText("  " + p.getProperty("name") + " 계정으로 접속했습니다"));
    }

    /** 서버에서 상위 20명 랭킹(최고 점수, 승리, 경기 수)을 받아 대화상자로 보여 줍니다. */
    private void leaderboard() {
        request(
                "leaderboard",
                Map.of(),
                p -> {
                    JTextArea text = new JTextArea(p.getProperty("ranking", "기록이 없습니다"));
                    text.setEditable(false);
                    text.setFont(new Font("Monospaced", Font.PLAIN, 16));
                    JOptionPane.showMessageDialog(
                            this, new JScrollPane(text), "온라인 랭킹", JOptionPane.PLAIN_MESSAGE);
                });
    }

    /** 리플레이 저장 폴더: 사용자 홈의 .tetris2026/replays */
    private Path replayDir() {
        return Path.of(System.getProperty("user.home"), ".tetris2026", "replays");
    }

    /** 리플레이 파일 이름 앞에 붙는 시각 형식(밀리초까지 넣어 같은 초에 저장해도 이름이 겹치지 않게 함). */
    private static final DateTimeFormatter FILE_STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");

    /**
     * 리플레이(프레임 목록 + 결과)를 Java 직렬화로 파일에 저장합니다. 파일 이름은 "{시각}__{라벨}.replay"입니다. 그래서 목록을 보여 줄 때 리플레이
     * 파일을 하나하나 열지 않고도 제목을 알 수 있습니다. 네트워크 스레드에서도 불리므로 실패 안내는 invokeLater로 화면 스레드에서 보여 줍니다.
     *
     * @param mode 모드별 최고 점수를 찾을 때 쓰는 모드 이름(온라인은 "online")
     */
    private void saveReplay(
            String label, List<GameSnapshot> frames, GameSnapshot result, String mode) {
        LocalDateTime now = LocalDateTime.now();
        ReplayData data =
                new ReplayData(
                        now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")) + " " + label,
                        frames,
                        result,
                        mode);
        try {
            Files.createDirectories(replayDir());
            // 파일 이름에 쓸 수 없는 문자(\ / : * ? " < > |)는 _로 바꿉니다.
            Path file =
                    replayDir()
                            .resolve(
                                    now.format(FILE_STAMP)
                                            + "__"
                                            + label.replaceAll("[\\\\/:*?\"<>|]", "_")
                                            + ".replay");
            try (ObjectOutputStream output = new ObjectOutputStream(Files.newOutputStream(file))) {
                output.writeObject(data);
            }
        } catch (Exception ex) {
            SwingUtilities.invokeLater(() -> status.setText("  리플레이 저장 실패: " + ex.getMessage()));
        }
    }

    /**
     * 리플레이 파일 이름("{시각}__{라벨}.replay")을 목록에 보여 줄 "yyyy-MM-dd HH:mm:ss · 라벨" 형태로 바꿉니다. 형식이 다르면 파일 이름
     * 그대로.
     */
    private static String replayName(Path file) {
        String name = file.getFileName().toString().replaceFirst("\\.replay$", "");
        int split = name.indexOf("__");
        if (split < 0) return name;
        try {
            LocalDateTime time = LocalDateTime.parse(name.substring(0, split), FILE_STAMP);
            return time.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
                    + " · "
                    + name.substring(split + 2);
        } catch (Exception ex) {
            return name;
        }
    }

    /**
     * "리플레이" 메뉴. 최근 리플레이 30개 중 하나를 고르면 별도 창에서 다시 보여 줍니다. 슬라이더로 원하는 장면으로 이동하거나, "재생" 버튼으로 0.12초마다 한
     * 장면씩 자동 재생할 수 있습니다.
     */
    private void showReplays() {
        try {
            Files.createDirectories(replayDir());
            List<Path> files;
            // 파일 이름이 시각으로 시작하므로 이름 역순 정렬 = 최신순
            try (java.util.stream.Stream<Path> stream = Files.list(replayDir())) {
                files =
                        stream.filter(p -> p.toString().endsWith(".replay"))
                                .sorted(Comparator.reverseOrder())
                                .limit(30)
                                .toList();
            }
            if (files.isEmpty()) {
                JOptionPane.showMessageDialog(this, "저장된 리플레이가 없습니다");
                return;
            }
            String[] names = files.stream().map(Tetris::replayName).toArray(String[]::new);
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
            if (selected == null) return;
            ReplayData replay;
            try (ObjectInputStream input =
                    new ObjectInputStream(
                            Files.newInputStream(
                                    files.get(Arrays.asList(names).indexOf(selected))))) {
                replay = (ReplayData) input.readObject();
            }
            if (replay.frames.isEmpty()) return;
            // 리플레이 창: 가운데에 Board 하나, 아래에 결과 요약, 재생 버튼, 장면 슬라이더
            JDialog dialog = new JDialog(this, "리플레이 · " + replay.title, false);
            dialog.setLayout(new BorderLayout());
            Board viewer = new Board();
            viewer.showState(replay.frames.get(0), "기록", replay.title, List.of(), List.of());
            dialog.add(viewer, BorderLayout.CENTER);
            JSlider slider = new JSlider(0, replay.frames.size() - 1, 0);
            slider.addChangeListener(
                    e ->
                            viewer.showState(
                                    replay.frames.get(slider.getValue()),
                                    "기록",
                                    "장면 " + (slider.getValue() + 1) + "/" + replay.frames.size(),
                                    List.of(),
                                    List.of()));
            JPanel foot = new JPanel(new BorderLayout());
            String best =
                    replay.mode == null || replay.mode.equals("online")
                            ? ""
                            : " · 이 모드 최고 " + prefs.getInt("best." + replay.mode, 0) + "점";
            foot.add(
                    new JLabel(
                            "  "
                                    + replay.result.score
                                    + "점 · "
                                    + replay.result.elapsed
                                    + "초 · "
                                    + replay.result.lines
                                    + "줄 · 최대 콤보 "
                                    + replay.result.maxCombo
                                    + best),
                    BorderLayout.NORTH);
            JButton play = new JButton("재생");
            // 0.12초마다 슬라이더를 한 칸 옮겨 재생합니다. 끝에 닿으면 멈춥니다.
            javax.swing.Timer playback =
                    new javax.swing.Timer(
                            120,
                            e -> {
                                if (slider.getValue() < slider.getMaximum())
                                    slider.setValue(slider.getValue() + 1);
                                else {
                                    ((javax.swing.Timer) e.getSource()).stop();
                                    play.setText("재생");
                                }
                            });
            play.addActionListener(
                    e -> {
                        if (playback.isRunning()) {
                            playback.stop();
                            play.setText("재생");
                        } else {
                            if (slider.getValue() == slider.getMaximum())
                                slider.setValue(0); // 끝이면 처음부터
                            playback.start();
                            play.setText("일시정지");
                        }
                    });
            foot.add(play, BorderLayout.WEST);
            foot.add(slider, BorderLayout.SOUTH);
            dialog.add(foot, BorderLayout.SOUTH);
            dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
            dialog.addWindowListener(
                    new WindowAdapter() {
                        @Override
                        public void windowClosed(WindowEvent e) {
                            playback.stop();
                        }
                    }); // 창을 닫으면 재생 타이머도 정지
            dialog.setSize(720, 680);
            dialog.setLocationRelativeTo(this);
            dialog.setVisible(true);
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(
                    this, ex.getMessage(), "리플레이 오류", JOptionPane.ERROR_MESSAGE);
        }
    }

    /** 클라이언트 시작 지점. Swing 규칙에 따라 화면 스레드(EDT)에서 창을 만들고 띄웁니다. */
    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new Tetris().setVisible(true));
    }
}
