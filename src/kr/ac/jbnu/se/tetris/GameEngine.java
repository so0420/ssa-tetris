package kr.ac.jbnu.se.tetris;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * 테트리스 한 판의 규칙을 모두 처리하는 엔진입니다. 모든 조작은 여기서 검사합니다. 온라인 서버는 클라이언트가 보낸 보드나 점수를 절대 받지 않고, 이 엔진을 직접 돌려
 * 결과를 계산합니다. Swing에 의존하지 않으므로 오프라인 클라이언트, AI, 서버가 같은 코드를 씁니다. AI의 배치 탐색은 {@link TetrisAi}가 맡습니다.
 *
 * <p>공개 메서드는 synchronized로 엔진 객체를 잠가, 서버의 요청 처리 스레드와 ticker 스레드처럼 여러 스레드가 같은 엔진을 불러도 한 번에 하나씩만
 * 처리됩니다. private 메서드는 잠근 메서드 안(또는 생성 도중)에서만 불리므로 따로 잠그지 않습니다.
 */
public final class GameEngine {
    /** 보드 가로 칸 수 */
    public static final int WIDTH = 10;

    /** 보드 세로 칸 수 (맨 위 2줄은 블록이 나타나는 여유 공간) */
    public static final int HEIGHT = 22;

    /** 대전(AI, 2인, 온라인) 한 판의 제한 시간(초). 클라이언트와 서버가 같은 값을 씁니다. */
    public static final int MATCH_SECONDS = 180;

    // 바닥에 닿은 뒤 고정되기까지 기다리는 시간(초)
    private static final double LOCK_DELAY = .5;
    // 블록 하나가 바닥에서 다시 떠서 고정 지연을 처음부터 다시 셀 수 있는 최대 횟수
    private static final int MAX_LOCK_RESETS = 15;
    // 리플레이 최대 프레임 수
    private static final int HISTORY_LIMIT = 3000;
    // 채우기 아이템이 채우는 칸 수
    private static final int FILL_CELLS = 4;
    // 한 번 고정할 때 들어오는 방해 줄 최대 수
    private static final int MAX_GARBAGE_PER_LOCK = 8;
    // 대기열에 쌓아 둘 수 있는 방해 줄 최대 수
    private static final int MAX_PENDING = 12;
    // 새 블록이 나타나는 기준 위치(열, 행)
    private static final int SPAWN_X = 5;
    static final int SPAWN_Y = 2; // TetrisAi도 같은 행에서 시뮬레이션을 시작합니다.
    // 보드 맨 위의 여유 줄 수 (채우기 아이템은 이 영역을 채우지 않습니다)
    private static final int HIDDEN_ROWS = 2;
    // 미리 보기 큐에 채워 두는 다음 블록 수 (화면에는 앞의 4개만 그립니다)
    private static final int PREVIEW_COUNT = 5;

    // 한 번에 지운 줄 수(0~4)별 기본 점수
    private static final int[] LINE_SCORES = {0, 100, 300, 500, 800};
    // 콤보가 이어질 때마다 더하는 점수
    private static final int COMBO_BONUS = 50;
    // T-Spin으로 지운 줄당 보너스, 줄을 지우지 않은 T-Spin 점수
    private static final int TSPIN_LINE_BONUS = 400;
    private static final int TSPIN_NO_LINE_SCORE = 100;
    // T-Spin으로 인정되려면 막혀 있어야 하는 모서리 수
    private static final int TSPIN_CORNERS = 3;
    // 소프트 드롭·하드 드롭의 칸당 점수, 폭탄으로 지운 칸당 점수
    private static final int SOFT_DROP_SCORE = 1;
    private static final int HARD_DROP_SCORE = 2;
    private static final int BOMB_CELL_SCORE = 25;
    // 공격 줄이 1줄 추가되는 콤보 수
    private static final int ATTACK_COMBO = 3;

    // 아이템: 종류별 최대 보유 수, 아이템 하나가 보충되는 누적 줄 수, 폭탄 미션의 시작 폭탄 수
    private static final int MAX_ITEMS = 3;
    private static final int ITEM_REFILL_LINES = 3;
    private static final int BOMB_MISSION_BOMBS = 2;

    // 미션 목표와 제한 시간(초)
    private static final int SPRINT_GOAL_LINES = 10;
    private static final int BOMB_GOAL_CELLS = 8;
    private static final int SCORE_GOAL = 3000;
    private static final int SPIN_GOAL_LINES = 2;
    private static final int SPRINT_SECONDS = 120;
    private static final int MISSION_SECONDS = 180;

    // 레벨: 최고 레벨, 레벨 기준 점수 단위, 레벨 1의 낙하 간격(초), 레벨당 간격 배율, 최소 간격(초)
    private static final int MAX_LEVEL = 20;
    private static final double LEVEL_SCORE_UNIT = 250.0;
    static final double BASE_INTERVAL = .8;
    private static final double INTERVAL_RATIO = .85;
    private static final double MIN_INTERVAL = .05;

    // 날씨 이름 (GameSnapshot.weather에 그대로 실려 화면과 서버로 전달됩니다)
    static final String WIND = "wind";
    static final String QUAKE = "quake";
    static final String BLACKOUT = "blackout";
    private static final String[] WEATHERS = {WIND, QUAKE, BLACKOUT}; // startWeather()가 무작위로 고르는 목록
    // 첫 날씨 시각(초), 지진 지속 시간, 그 밖의 날씨 지속 시간, 다음 날씨까지의 최소 간격과 무작위로 더해지는 범위
    private static final double FIRST_WEATHER = 10;
    private static final int QUAKE_SECONDS = 2;
    private static final int WEATHER_SECONDS = 7;
    private static final int WEATHER_GAP = 25;
    private static final int WEATHER_GAP_RANGE = 14;
    // 강풍이 블록을 미는 초당 평균 횟수
    private static final int WIND_PUSHES_PER_SECOND = 2;
    // 지진이 옮기는 최대 칸 수, 지진이 건드리지 않는 맨 위 줄 수
    private static final int QUAKE_MOVES = 5;
    private static final int QUAKE_SAFE_ROWS = 3;

    // 월 킥: 회전이 제자리에서 안 되면 {열 이동, 행 이동}을 이 순서로 시도합니다(좌우 1~2칸, 위로 1칸 등).
    private static final int[][] WALL_KICKS = {
        {0, 0}, {-1, 0}, {1, 0}, {-2, 0}, {2, 0}, {0, -1}, {-1, -1}, {1, -1}
    };

    // AI가 홀드를 쓰려면 홀드 쪽 계획이 이 점수보다 더 많이 좋아야 합니다.
    private static final double HOLD_MARGIN = .5;

    // 7-bag에 들어가는 블록 7종
    private static final Tetrominoes[] TYPES = {
        Tetrominoes.ZShape,
        Tetrominoes.SShape,
        Tetrominoes.LineShape,
        Tetrominoes.TShape,
        Tetrominoes.SquareShape,
        Tetrominoes.LShape,
        Tetrominoes.MirroredLShape
    };
    // 시드를 지정하지 않은 게임의 시드를 뽑는 난수 (한 번만 만들어 모든 엔진이 함께 씁니다)
    private static final Random SEED_SOURCE = new Random();

    // 보드: board[행][열], ' '은 빈칸, 'Z','S','I','T','O','J','L'은 블록, 'G'는 방해 줄, 'F'는 채우기 칸, 소문자는 2배 블록
    private final char[][] board = new char[HEIGHT][WIDTH];
    // 7-bag에서 아직 꺼내지 않은 블록
    private final ArrayDeque<Tetrominoes> bag = new ArrayDeque<>();
    // 미리 보기에 보이는 다음 블록들
    private final ArrayDeque<Tetrominoes> next = new ArrayDeque<>();
    // 날씨·방해 줄 구멍 등 기타 난수
    private final Random random;
    // 블록 순서 전용 난수 (같은 시드면 같은 순서)
    private final Random bagRandom;
    // 게임 모드 (SOLO, VERSUS, SPRINT, BOMB, SCORE, PRACTICE, SPIN_PRACTICE). AI와 LOCAL2는 화면에서 VERSUS로
    // 바꿔 넘깁니다.
    private final GameMode mode;
    private final boolean weatherEnabled; // 날씨 이벤트 사용 여부
    private List<GameSnapshot> history = new ArrayList<>(); // 리플레이용 프레임 기록
    private Shape piece = new Shape(); // 현재 떨어지는 블록
    private Tetrominoes held = Tetrominoes.NoShape; // 홀드(보관)된 블록
    // 현재 블록의 기준 위치(열, 행)
    private int x;
    private int y;
    // 점수·줄·콤보 통계
    private int score; // 누적 점수
    private int lines; // 누적 제거 줄 수
    private int combo; // 현재 콤보: 줄을 지운 고정이 연속된 횟수 (못 지우면 0)
    private int maxCombo; // 이번 판의 최고 콤보
    private int tSpins; // T-Spin 횟수 (줄을 지우지 않은 T-Spin 포함)
    private int spinLines; // T-Spin 한 번으로 지운 최대 줄 수 (T-Spin 훈련 성공 판정용)
    private int pieces; // 고정한 블록 수
    private int bombCells; // 폭탄으로 지운 누적 칸 수 (폭탄 미션 판정용)
    private int pending; // 받을 방해 줄 (다음 고정 때 들어옴, 최대 MAX_PENDING)
    private int outgoing; // 보낼 공격 줄 (drainAttack()이 꺼내 감)
    // 아이템 보유 개수 (각각 1개로 시작하되 폭탄 미션은 폭탄 2개, 종류별 최대 3개)
    private int fillItems = 1;
    private int bombItems = 1;
    private int doubleItems = 1;
    private boolean holdUsed; // 이번 블록에서 홀드를 썼는지
    private boolean doubleActive; // 2배 아이템 활성화 여부
    private boolean fillActive; // 채우기 아이템 활성화 여부
    private boolean dead; // 게임 오버
    private boolean paused; // 일시정지
    private boolean completed; // 미션 완료
    private boolean lastRotation; // 마지막 동작이 회전인지 (T-Spin 판정용, 이동·낙하하면 false)
    private boolean aiControlled; // AI 조종 여부 (강풍 제외, 중력은 aiFall 사용)
    private String weather = ""; // 현재 날씨: WIND, QUAKE, BLACKOUT 중 하나, 날씨가 없으면 빈 문자열
    private String message = ""; // 화면에 띄울 안내 문구
    private double elapsed; // 경과 시간(초). 일시정지·게임 종료 중에는 늘지 않음
    private double gravity; // 중력 누적 시간(초). 낙하 간격만큼 쌓일 때마다 한 칸 내림
    private double groundTime; // 바닥에 닿아 있던 시간(초). LOCK_DELAY가 되면 고정
    private boolean touchedGround; // 현재 블록이 바닥에 닿은 뒤 아직 다시 뜨지 않았는지
    private int lockResets; // 현재 블록이 고정 지연을 처음부터 다시 센 횟수
    private boolean lockResetsUsedUp; // 허용 횟수를 다 쓴 뒤 또 떴는지 (다음에 닿으면 바로 고정)
    private double nextWeather = FIRST_WEATHER; // 다음 날씨 시작 시각 (elapsed 기준, 초)
    private double weatherUntil; // 현재 날씨가 끝나는 시각 (elapsed 기준, 초)
    private double aiFall; // AI 블록이 한 칸 내려오는 간격(초). 0이면 AI 블록에 중력 없음
    // 마지막 동작에서 일어난 이벤트 (효과음 재생용): hold, item, bomb, clear, lock, win, weather 또는 빈 문자열
    private String lastEvent = "";
    private TetrisAi.Placement aiTarget; // aiStep()이 현재 블록을 옮기고 있는 목표 위치
    private int aiTurns; // aiStep()이 아직 해야 하는 회전 수: 양수면 반시계, 음수면 시계 방향

    /**
     * 무작위 시드로 새 게임을 만듭니다. 튜토리얼(practice, spin_practice)에서는 날씨를 끕니다.
     *
     * @param mode 게임 모드
     */
    public GameEngine(GameMode mode) {
        this(mode, SEED_SOURCE.nextLong(), !mode.isTutorial());
    }

    /**
     * T-Spin Double 연습용 보드를 만듭니다. T를 세워 틈에 밀어 넣은 뒤, 떨어뜨리기 전에 한 번 더 회전해야 성공합니다. 모드가 SPIN_PRACTICE이므로
     * 날씨와 중력이 없고, 블록 하나를 고정했는데 성공하지 못하면 바로 실패합니다(lock() 참고).
     *
     * @return 연습 보드와 T 블록이 준비된 엔진
     */
    public static GameEngine spinPractice() {
        GameEngine game = new GameEngine(GameMode.SPIN_PRACTICE);
        // 아래 두 줄을 방해 줄로 채우고 T 모양 틈을 남깁니다.
        Arrays.fill(game.board[21], 'G');
        game.board[21][5] = ' ';
        Arrays.fill(game.board[20], 'G');
        game.board[20][4] = ' ';
        game.board[20][5] = ' ';
        game.board[20][6] = ' ';
        game.board[19][4] = 'G'; // 틈 위를 덮는 칸: 그냥 떨어뜨리면 들어갈 수 없게 만듭니다.
        // 생성자가 미리 보기 큐에서 내보낸 첫 블록 대신, 항상 T 블록으로 시작합니다.
        game.piece = new Shape();
        game.piece.setShape(Tetrominoes.TShape);
        game.x = SPAWN_X;
        game.y = SPAWN_Y;
        game.message = "T를 세워 틈에 내린 뒤 한 번 더 회전해 T-Spin Double!";
        // 생성자가 기록한 첫 프레임은 빈 보드이므로 지우고, 연습 보드로 다시 기록합니다.
        game.history.clear();
        game.record();
        return game;
    }

    /**
     * 시드를 지정해 새 게임을 만듭니다. 대전에서는 같은 시드를 줘서 두 사람이 같은 블록 순서를 받게 합니다.
     *
     * @param mode 게임 모드
     * @param seed 블록 순서와 기타 난수의 시드
     * @param weatherEnabled 날씨 이벤트를 켤지 여부
     */
    public GameEngine(GameMode mode, long seed, boolean weatherEnabled) {
        this.mode = mode;
        this.bagRandom = new Random(seed);
        // 날씨 등의 난수는 다른 값에서 시작해, 날씨가 일어나도 블록 순서는 달라지지 않게 합니다.
        this.random = new Random(seed ^ 0x5DEECE66DL);
        this.weatherEnabled = weatherEnabled;
        if (mode == GameMode.BOMB) {
            bombItems = BOMB_MISSION_BOMBS; // 챕터 2(폭탄 미션)는 폭탄 2개로 시작
        }
        // char 배열의 기본값은 '\0'이므로 모든 칸을 빈칸(' ')으로 채웁니다.
        for (int i = 0; i < HEIGHT; i++) {
            Arrays.fill(board[i], ' ');
        }
        for (int i = 0; i < PREVIEW_COUNT; i++) {
            next.add(draw()); // 미리 보기 큐를 5개 채웁니다.
        }
        // 첫 블록을 내보내고 시작 상태를 리플레이 첫 프레임으로 남깁니다.
        spawn(null);
        record();
    }

    /**
     * 모드 이름 문자열과 시드로 새 게임을 만듭니다.
     *
     * @param mode "solo", "versus" 같은 모드 이름. 모르는 이름이면 IllegalArgumentException
     * @param seed 블록 순서와 기타 난수의 시드
     * @param weatherEnabled 날씨 이벤트를 켤지 여부
     * @throws IllegalArgumentException 모르는 모드 이름일 때
     */
    public GameEngine(String mode, long seed, boolean weatherEnabled) {
        this(GameMode.fromKey(mode), seed, weatherEnabled);
    }

    /**
     * 7-bag에서 블록 하나를 꺼냅니다. 가방이 비면 7종을 섞어 다시 채웁니다. 그래서 7개마다 모든 종류가 한 번씩 나옵니다.
     *
     * @return 꺼낸 블록 종류
     */
    private Tetrominoes draw() {
        // bagRandom으로 섞으므로 시드가 같으면 블록 순서도 같습니다(대전 양쪽이 같은 순서를 받음).
        if (bag.isEmpty()) {
            List<Tetrominoes> shuffled = new ArrayList<>(Arrays.asList(TYPES));
            Collections.shuffle(shuffled, bagRandom);
            bag.addAll(shuffled);
        }
        return bag.removeFirst();
    }

    /**
     * 새 블록을 맨 위(5열, 2행)에 내보냅니다. 블록별 상태(아이템, 회전 여부, 중력, 고정 지연 등)를 초기화합니다. 나타날 자리가 이미 막혀 있으면 게임
     * 오버입니다.
     *
     * @param kind 내보낼 블록 종류. null이면 미리 보기 큐에서 꺼냅니다(홀드에서 꺼낼 때는 종류를 지정).
     */
    private void spawn(Tetrominoes kind) {
        piece = new Shape();
        // 미리 보기 큐의 맨 앞을 꺼내고 뒤에 하나를 보충해 큐 길이를 PREVIEW_COUNT로 유지합니다.
        if (kind == null) {
            kind = next.removeFirst();
            next.addLast(draw());
        }
        piece.setShape(kind);
        x = SPAWN_X;
        y = SPAWN_Y;
        // 블록마다 새로 시작하는 상태 (holdUsed는 lock()에서만 풀리므로 여기서 건드리지 않습니다)
        doubleActive = false;
        fillActive = false;
        lastRotation = false;
        gravity = 0;
        groundTime = 0;
        touchedGround = false;
        lockResets = 0;
        lockResetsUsedUp = false;
        aiTarget = null; // aiStep()이 끝나기 전에 중력으로 블록이 고정될 수 있으므로, 새 블록은 처음부터 다시 계획합니다.
        // 나타날 자리가 이미 쌓인 블록과 겹치면 더 진행할 수 없으므로 게임 오버입니다.
        if (!fits(piece, x, y)) {
            dead = true;
            message = "게임 오버";
        }
    }

    /** (col, row)가 보드 안의 칸인지 확인합니다. */
    private static boolean inside(int col, int row) {
        return col >= 0 && col < WIDTH && row >= 0 && row < HEIGHT;
    }

    /** 보드 cells의 (col, row)가 보드 안에 있는 빈칸인지 확인합니다. */
    private static boolean isFree(char[][] cells, int col, int row) {
        return inside(col, row) && cells[row][col] == ' ';
    }

    /**
     * 블록을 보드 cells의 (x, y)에 놓았을 때 보드 밖으로 나가거나 다른 블록과 겹치지 않는지 검사합니다. 실제 보드와 AI의 가상 보드에 같이 씁니다.
     *
     * @param cells 검사할 보드 (board[행][열])
     * @param shape 놓을 블록 모양
     * @param x 블록 기준점의 열
     * @param y 블록 기준점의 행
     * @return 4칸이 모두 보드 안의 빈칸이면 true
     */
    static boolean fitsOn(char[][] cells, Shape shape, int x, int y) {
        for (int i = 0; i < 4; i++) {
            // Shape의 y축은 위쪽이 +, 보드의 행 번호는 아래로 커지므로 y를 빼서 행을 구합니다.
            if (!isFree(cells, x + shape.x(i), y - shape.y(i))) {
                return false;
            }
        }
        return true;
    }

    /**
     * 블록을 실제 보드의 (nx, ny)에 놓았을 때 보드 밖으로 나가거나 다른 블록과 겹치지 않는지 검사합니다. 떨어지는 블록 자신은 보드에 새겨져 있지 않으므로 검사에
     * 끼지 않습니다.
     */
    private boolean fits(Shape shape, int nx, int ny) {
        return fitsOn(board, shape, nx, ny);
    }

    /**
     * 블록이 들어갈 수 있으면 그 모양과 위치로 옮기고 true를 돌려줍니다. 막혀 있으면 아무것도 바꾸지 않고 false입니다.
     *
     * @param shape 옮긴 뒤의 블록 모양 (회전할 때는 회전한 모양)
     * @param nx 옮길 열
     * @param ny 옮길 행
     * @return 옮겼으면 true
     */
    private boolean move(Shape shape, int nx, int ny) {
        if (!fits(shape, nx, ny)) {
            return false;
        }
        piece = shape;
        x = nx;
        y = ny;
        return true;
    }

    /** (col, row) 칸이 지금 떨어지고 있는 블록의 일부인지 확인합니다. 지진 때 블록끼리 겹치지 않게 하는 데 씁니다. */
    private boolean activeAt(int col, int row) {
        // 블록 4칸의 보드 좌표(열 = x + 상대x, 행 = y - 상대y) 가운데 하나라도 같으면 블록 칸입니다.
        for (int i = 0; i < 4; i++) {
            if (x + piece.x(i) == col && y - piece.y(i) == row) {
                return true;
            }
        }
        return false;
    }

    /**
     * 플레이어 조작 하나를 처리합니다. 키 입력(Tetris), aiStep(), 서버(TetrisServer)가 모두 이 함수로 조작합니다. aiMove()만 이 함수를
     * 거치지 않고 블록을 목표 위치에 바로 놓습니다.
     *
     * @param action 실행할 조작
     * @param targetX 폭탄을 놓을 열 (폭탄이 아니면 -1)
     * @param targetY 폭탄을 놓을 행 (폭탄이 아니면 -1)
     * @return 조작이 실제로 적용되었으면 true, 막혔거나 불가능하면 false
     */
    public synchronized boolean action(GameAction action, int targetX, int targetY) {
        lastEvent = ""; // 이번 조작에서 일어난 이벤트만 남기도록 비웁니다.
        // 일시정지는 대전(versus)에서는 쓸 수 없습니다. 대전의 PAUSE는 아래 switch의 default로 가서 false가 됩니다.
        if (action == GameAction.PAUSE && mode != GameMode.VERSUS && !dead && !completed) {
            paused = !paused;
            return true;
        }
        // 끝난 게임이나 일시정지 중에는 (위의 PAUSE 말고는) 아무 조작도 받지 않습니다.
        if (dead || paused || completed) {
            return false;
        }
        switch (action) {
            case LEFT:
                return moveSideways(-1);
            case RIGHT:
                return moveSideways(1);
            case CW:
                // 보드의 행은 아래로 커지므로, rotateLeft()가 화면에서는 시계 방향 회전이 됩니다.
                return rotate(piece.rotateLeft());
            case CCW:
                return rotate(piece.rotateRight());
            case SOFT:
                return softDrop();
            case DROP:
                return hardDrop();
            case HOLD:
                return hold();
            case DOUBLE:
                return useDouble();
            case FILL:
                return useFill();
            case BOMB:
                return bomb(targetX, targetY);
            default:
                return false;
        }
    }

    /**
     * 문자열로 받은 조작을 처리합니다. 테스트(EngineTest)가 조작을 문자열로 줄 때 씁니다. 화면과 서버는 enum 버전을 부릅니다.
     *
     * @param action left, right, cw, ccw, soft, drop, hold, double, fill, bomb, pause 중 하나
     * @param targetX 폭탄을 놓을 열 (폭탄이 아니면 -1)
     * @param targetY 폭탄을 놓을 행 (폭탄이 아니면 -1)
     * @return 조작이 실제로 적용되었으면 true, 모르는 조작이거나 막혔으면 false
     */
    public synchronized boolean action(String action, int targetX, int targetY) {
        GameAction parsed = GameAction.parse(action);
        if (parsed == null) {
            lastEvent = ""; // 거절해도 이전 조작의 이벤트가 남아 효과음이 다시 나지 않게 합니다.
            return false;
        }
        return action(parsed, targetX, targetY);
    }

    /**
     * 블록을 옆으로 한 칸 옮깁니다. dx가 -1이면 왼쪽, 1이면 오른쪽입니다.
     *
     * @param dx 옮길 방향 (-1 또는 1)
     * @return 옮겼으면 true, 벽이나 블록에 막혔으면 false
     */
    private boolean moveSideways(int dx) {
        if (!move(piece, x + dx, y)) {
            return false;
        }
        lastRotation = false; // 회전 뒤에 옆으로 움직였으면 T-Spin이 아닙니다.
        record();
        noteGroundContact();
        return true;
    }

    /**
     * 블록을 회전한 모양 rotated로 바꿉니다. 제자리에서 안 되면 월 킥 표의 순서대로 밀어 보고, 처음 들어가는 위치를 씁니다.
     *
     * @param rotated 회전한 뒤의 모양 (Shape.rotateLeft()/rotateRight()의 결과)
     * @return 회전했으면 true, 어느 위치에도 들어가지 않으면 false
     */
    private boolean rotate(Shape rotated) {
        // WALL_KICKS의 첫 항목 {0, 0}이 제자리 회전입니다.
        for (int[] kick : WALL_KICKS) {
            if (move(rotated, x + kick[0], y + kick[1])) {
                lastRotation = true; // T-Spin 판정용
                record();
                noteGroundContact();
                return true;
            }
        }
        return false;
    }

    /**
     * 소프트 드롭: 블록을 한 칸 내리고 1점을 줍니다. 날씨 이벤트 중에는 쓸 수 없습니다.
     *
     * @return 내렸으면 true, 날씨 중이거나 아래가 막혔으면 false
     */
    private boolean softDrop() {
        if (!weather.isEmpty()) {
            return false; // 날씨 이벤트 중에는 소프트 드롭을 막습니다.
        }
        if (!move(piece, x, y + 1)) {
            return false;
        }
        score += SOFT_DROP_SCORE; // 소프트 드롭은 칸당 1점
        gravity = 0; // 직접 내렸으므로 중력 누적 시간을 초기화
        lastRotation = false;
        checkMission(); // 점수가 올랐으므로 점수 미션 달성을 확인합니다.
        record();
        noteGroundContact();
        return true;
    }

    /**
     * 하드 드롭: 블록을 더 내려갈 수 없을 때까지 내리고 바로 고정합니다. 내린 칸당 2점입니다.
     *
     * @return 항상 true (이미 바닥이어도 그 자리에서 고정)
     */
    private boolean hardDrop() {
        int distance = 0;
        while (move(piece, x, y + 1)) {
            distance++; // 더 내려갈 수 없을 때까지 내립니다.
        }
        if (distance > 0) {
            lastRotation = false; // 회전 후 떨어뜨렸으면 T-Spin이 아닙니다.
        }
        score += distance * HARD_DROP_SCORE; // 하드 드롭은 칸당 2점
        lock();
        return true;
    }

    /**
     * 홀드: 현재 블록을 보관하고 보관해 둔 블록(없으면 다음 블록)을 꺼냅니다. 블록 하나당 한 번만 쓸 수 있습니다. 켜 둔 아이템(2배, 채우기)은 꺼낸 블록으로
     * 넘어갑니다.
     *
     * @return 홀드했으면 true, 이번 블록에서 이미 홀드했으면 false
     */
    private boolean hold() {
        if (holdUsed) {
            return false; // 블록 하나당 홀드는 한 번만
        }
        // spawn()이 아이템 상태를 지우므로, 홀드해도 아이템이 유지되도록 미리 저장해 둡니다.
        boolean keepDouble = doubleActive;
        boolean keepFill = fillActive;
        swapHeld();
        doubleActive = keepDouble;
        fillActive = keepFill;
        lastEvent = "hold";
        record();
        return true;
    }

    /** 현재 블록과 홀드 칸의 블록을 맞바꿉니다. 홀드 칸이 비어 있으면 다음 블록이 나옵니다. 플레이어의 홀드와 AI의 홀드가 같이 씁니다. */
    private void swapHeld() {
        Tetrominoes old = piece.getShape(); // spawn()이 piece를 새로 만들기 전에 현재 종류를 저장
        spawn(held == Tetrominoes.NoShape ? null : held);
        held = old;
        holdUsed = true; // lock()에서 풀릴 때까지 다시 홀드할 수 없습니다.
    }

    /**
     * 2배 아이템을 현재 블록에 켭니다. 아이템이 없거나 이미 켜져 있으면 false입니다. 효과는 이 블록을 고정할 때 stampPiece()와 clearLines()에서
     * 나타납니다.
     *
     * @return 아이템을 썼으면 true
     */
    private boolean useDouble() {
        if (doubleItems == 0 || doubleActive) {
            return false;
        }
        doubleItems--;
        doubleActive = true;
        message = "이 블록이 들어간 줄을 지우면 점수 2배";
        lastEvent = "item";
        record();
        return true;
    }

    /**
     * 채우기 아이템을 현재 블록에 켭니다. 아이템이 없거나 이미 켜져 있으면 false입니다. 효과는 이 블록을 고정할 때 fillAround()에서 나타납니다.
     *
     * @return 아이템을 썼으면 true
     */
    private boolean useFill() {
        if (fillItems == 0 || fillActive) {
            return false;
        }
        fillItems--;
        fillActive = true;
        message = "이 블록을 놓으면 주변 빈칸 " + FILL_CELLS + "칸을 채웁니다";
        lastEvent = "item";
        record();
        return true;
    }

    /**
     * 채우기 아이템: 방금 고정한 블록의 주변(좌우 1칸, 위 1칸, 아래 2칸까지) 빈칸을 아래쪽부터 최대 4칸 채웁니다. 바로 아래가 막혀 있는 칸만 채우므로 공중에 뜬
     * 칸은 생기지 않습니다.
     *
     * @return 실제로 채운 칸 수
     */
    private int fillAround() {
        List<int[]> candidates = fillCandidates();
        // 아래 행부터, 같은 행이면 블록에 가까운 칸부터 채웁니다. c[0]은 행, c[2]는 거리입니다.
        // 아래 칸을 먼저 채워야 그 위 칸이 받침을 얻어 함께 채워질 수 있습니다.
        candidates.sort(
                (a, b) -> a[0] != b[0] ? Integer.compare(b[0], a[0]) : Integer.compare(a[2], b[2]));
        int filled = 0;
        for (int[] c : candidates) {
            if (filled >= FILL_CELLS) {
                break;
            }
            int row = c[0];
            int col = c[1];
            // 맨 아래 줄이거나 바로 아래에 받침이 있을 때만 채웁니다.
            if (row == HEIGHT - 1 || board[row + 1][col] != ' ') {
                board[row][col] = 'F'; // 채우기 칸 표시 (화면에서 따로 색칠)
                filled++;
            }
        }
        return filled;
    }

    /**
     * 방금 고정한 블록 주변에서 채울 수 있는 빈칸을 모읍니다. 각 원소는 {행, 열, 블록과의 거리}입니다.
     *
     * @return 채우기 후보 목록 (정렬 전)
     */
    private List<int[]> fillCandidates() {
        List<int[]> candidates = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            // 블록 i번째 칸의 보드 좌표
            int px = x + piece.x(i);
            int py = y - piece.y(i);
            // 그 칸의 위 1줄 ~ 아래 2줄, 좌우 1열을 살펴봅니다. 거리는 맨해튼 거리(|dx| + |dy|)입니다.
            for (int dy = -1; dy <= 2; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    addFillCandidate(candidates, py + dy, px + dx, Math.abs(dx) + Math.abs(dy));
                }
            }
        }
        return candidates;
    }

    /**
     * (row, col)이 여유 줄 아래의 빈칸이고 아직 목록에 없으면 채우기 후보로 넣습니다.
     *
     * @param candidates 후보를 모으는 목록
     * @param row 행
     * @param col 열
     * @param distance 블록 칸과의 거리
     */
    private void addFillCandidate(List<int[]> candidates, int row, int col, int distance) {
        // 맨 위 여유 줄이나 보드 밖, 이미 찬 칸은 채우지 않습니다.
        if (row < HIDDEN_ROWS || !isFree(board, col, row)) {
            return;
        }
        // 블록 4칸의 주변 범위가 서로 겹치므로 같은 칸은 한 번만 넣습니다(처음 넣은 거리를 그대로 씀).
        for (int[] c : candidates) {
            if (c[0] == row && c[1] == col) {
                return;
            }
        }
        candidates.add(new int[] {row, col, distance});
    }

    /**
     * 폭탄 아이템: (targetX, targetY)를 중심으로 3×3 칸을 지웁니다. 지운 칸당 25점입니다. 범위 안에 블록이 하나도 없으면 사용하지 않고 아이템도 줄지
     * 않습니다.
     *
     * @param targetX 폭탄 중심의 열
     * @param targetY 폭탄 중심의 행
     * @return 폭탄을 실제로 사용했으면 true
     */
    private boolean bomb(int targetX, int targetY) {
        // 폭탄이 없거나 보드 밖(폭탄이 아닌 조작의 -1 포함)을 가리키면 거절합니다.
        if (bombItems == 0 || !inside(targetX, targetY)) {
            return false;
        }
        // 보드 밖으로 나가지 않게 자른 3×3 범위
        int top = Math.max(0, targetY - 1);
        int bottom = Math.min(HEIGHT - 1, targetY + 1);
        int left = Math.max(0, targetX - 1);
        int right = Math.min(WIDTH - 1, targetX + 1);
        int removed = 0;
        // 쌓인 블록 칸만 지우고 셉니다. 떨어지는 블록은 보드에 없으므로 지워지지 않습니다.
        for (int row = top; row <= bottom; row++) {
            for (int col = left; col <= right; col++) {
                if (board[row][col] != ' ') {
                    board[row][col] = ' ';
                    removed++;
                }
            }
        }
        if (removed == 0) {
            message = "폭탄은 블록이 있는 곳에 놓으세요";
            return false;
        }
        bombItems--;
        bombCells += removed;
        score += removed * BOMB_CELL_SCORE;
        message = "폭탄 " + removed + "칸 제거";
        lastEvent = "bomb";
        checkMission(); // 폭탄 미션(8칸)과 점수 미션을 확인합니다.
        record();
        return true;
    }

    /**
     * 현재 블록을 보드에 고정하고, 그 결과를 모두 처리합니다. 순서: 보드에 새기기 → T-Spin 판정 → 채우기 아이템 → 줄 제거·점수 → 공격 계산·방해 줄 상쇄
     * → 남은 방해 줄 추가 → 다음 블록 내보내기.
     */
    private void lock() {
        stampPiece();
        pieces++;
        // 줄을 지우면 모서리 칸이 바뀌므로 T-Spin은 줄 제거 전에 판정합니다.
        boolean spin = isTSpin();
        // 채운 칸으로도 줄이 완성될 수 있도록 줄 제거 전에 채웁니다.
        int filled = fillActive ? fillAround() : 0;
        fillActive = false;
        int cleared = clearLines(spin);
        // 줄도 지웠으면 clearLines()가 만든 문구 앞에 채운 칸 수를 붙입니다.
        if (filled > 0) {
            message = filled + "칸 채움" + (cleared > 0 ? " · " + message : "");
        }
        lastRotation = false;
        exchangeAttack(cleared);
        holdUsed = false; // 다음 블록부터 다시 홀드할 수 있습니다.
        // T-Spin 연습은 블록 하나로 성공해야 하므로, 고정했는데 미션 완료가 아니면 실패입니다.
        if (mode == GameMode.SPIN_PRACTICE && !completed && !dead) {
            dead = true;
            message = "T-Spin Double 실패 · 재도전하세요";
        }
        // 방해 줄로 넘쳤거나 미션이 끝났으면 새 블록을 내보내지 않습니다.
        if (!dead && !completed) {
            spawn(null);
        }
        // 미션 성공(win)처럼 이미 정해진 이벤트가 있으면 그대로 둡니다.
        if (lastEvent.isEmpty()) {
            lastEvent = lockEvent(cleared, filled);
        }
        record();
    }

    /** 현재 블록의 4칸을 보드에 새깁니다. 2배 아이템이 켜져 있으면 소문자로 새겨서, 나중에 줄을 지울 때 2배 블록인지 알 수 있게 합니다. */
    private void stampPiece() {
        char symbol = symbol(piece.getShape());
        if (doubleActive) {
            symbol = Character.toLowerCase(symbol);
        }
        // Shape의 y축은 위쪽이 +이므로 행 = y - 상대y입니다.
        for (int i = 0; i < 4; i++) {
            board[y - piece.y(i)][x + piece.x(i)] = symbol;
        }
    }

    /**
     * T-Spin 판정: T 블록이고, 마지막 동작이 회전이며, 중심의 네 모서리 중 3곳 이상이 막혀 있어야 합니다.
     *
     * @return T-Spin이면 true
     */
    private boolean isTSpin() {
        return piece.getShape() == Tetrominoes.TShape
                && lastRotation
                && tSpinCorners() >= TSPIN_CORNERS;
    }

    /**
     * 지운 줄 수로 공격 줄을 계산해 주고받습니다. 공격 줄 수 = (지운 줄 - 1), 콤보가 3 이상이면 1줄 추가. 받을 방해 줄이 있으면 내 공격으로 먼저 상쇄하고,
     * 남은 공격만 상대에게 보냅니다. 상쇄하고도 남은 방해 줄은 지금 보드 아래에 들어옵니다(한 번에 최대 8줄).
     *
     * @param cleared 이번 고정으로 지운 줄 수
     */
    private void exchangeAttack(int cleared) {
        int attack = Math.max(0, cleared - 1); // 1줄은 공격 없음, 2줄 → 1, 3줄 → 2, 4줄 → 3
        // 줄을 못 지우면 combo가 0이 되지만, cleared > 0도 함께 확인합니다.
        if (combo >= ATTACK_COMBO && cleared > 0) {
            attack++;
        }
        // 받을 방해 줄과 보낼 공격을 서로 지웁니다.
        int cancelled = Math.min(attack, pending);
        pending -= cancelled;
        outgoing += attack - cancelled;
        if (pending > 0) {
            addGarbage(pending);
        }
    }

    /**
     * 고정 결과에 맞는 효과음 이벤트 이름을 고릅니다: 줄을 지웠으면 clear, 채우기만 했으면 item, 아니면 lock.
     *
     * @param cleared 지운 줄 수
     * @param filled 채우기 아이템으로 채운 칸 수
     * @return 이벤트 이름
     */
    private static String lockEvent(int cleared, int filled) {
        if (cleared > 0) {
            return "clear";
        }
        if (filled > 0) {
            return "item";
        }
        return "lock";
    }

    /**
     * T 블록 중심의 대각선 네 모서리 중 막힌 곳(블록 또는 보드 밖)의 수를 셉니다. T 블록의 기준점 (x, y)가 곧 T의 중심 칸입니다.
     *
     * @return 막힌 모서리 수 (0~4)
     */
    private int tSpinCorners() {
        int occupied = 0;
        // (x±1, y±1) 네 칸을 봅니다. isFree()는 보드 밖을 false로 주므로 벽과 바닥도 막힌 것으로 셉니다.
        for (int dy : new int[] {-1, 1}) {
            for (int dx : new int[] {-1, 1}) {
                if (!isFree(board, x + dx, y + dy)) {
                    occupied++;
                }
            }
        }
        return occupied;
    }

    /**
     * 꽉 찬 줄을 지우고 점수, 콤보, 아이템 보충, 미션 달성을 처리합니다.
     *
     * @param spin 이번 고정이 T-Spin인지
     * @return 지운 줄 수
     */
    private int clearLines(boolean spin) {
        boolean doubled = fullRowHasBonusBlock(); // 줄을 지우기 전에 확인해야 합니다.
        int count = removeFullRows(board);
        if (count > 0) {
            scoreClearedLines(count, spin, doubled);
        } else {
            combo = 0; // 줄을 못 지우면 콤보가 끊깁니다.
            // 줄을 지우지 않은 T-Spin도 100 × 레벨 점수를 줍니다.
            if (spin) {
                score += scoreFor(0, combo, level(), true, false);
                message = "T-Spin +" + TSPIN_NO_LINE_SCORE * level();
            }
        }
        // T-Spin 통계: 횟수와, T-Spin 한 번으로 지운 최대 줄 수 (T-Spin 훈련은 2줄이 목표)
        if (spin) {
            tSpins++;
            spinLines = Math.max(spinLines, count);
        }
        checkMission();
        return count;
    }

    /**
     * 줄 row가 빈칸 없이 꽉 찼는지 확인합니다.
     *
     * @param row 한 줄의 칸들
     * @return 빈칸(' ')이 하나도 없으면 true
     */
    private static boolean isFull(char[] row) {
        for (char cell : row) {
            if (cell == ' ') {
                return false;
            }
        }
        return true;
    }

    /** 꽉 찬 줄 가운데 2배 블록(소문자 칸)이 들어 있는 줄이 있는지 확인합니다. */
    private boolean fullRowHasBonusBlock() {
        // 꽉 찬 줄만 골라, 2배 아이템으로 새긴 소문자 칸이 있는지 봅니다.
        for (char[] row : board) {
            if (!isFull(row)) {
                continue;
            }
            for (char cell : row) {
                if (Character.isLowerCase(cell)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 보드 cells에서 꽉 찬 줄을 모두 지우고 위의 줄들을 아래로 당깁니다. 실제 보드와 AI의 가상 보드에 같이 씁니다.
     *
     * @param cells 줄을 지울 보드 (그 자리에서 바뀜)
     * @return 지운 줄 수
     */
    static int removeFullRows(char[][] cells) {
        // read는 아래에서 위로 모든 행을 읽고, 꽉 차지 않은 행만 write 위치에 복사해 아래로 당깁니다.
        int write = HEIGHT - 1;
        int count = 0;
        for (int read = HEIGHT - 1; read >= 0; read--) {
            if (isFull(cells[read])) {
                count++;
            } else {
                cells[write] = cells[read].clone(); // 두 행이 같은 배열을 함께 가리키지 않도록 복사
                write--;
            }
        }
        // 지운 줄 수만큼 위쪽에 빈 줄을 채웁니다.
        while (write >= 0) {
            cells[write] = new char[WIDTH];
            Arrays.fill(cells[write], ' ');
            write--;
        }
        return count;
    }

    /**
     * 줄을 지웠을 때의 통계(줄 수, 콤보), 점수, 안내 문구, 아이템 보충을 처리합니다.
     *
     * @param count 지운 줄 수 (1 이상)
     * @param spin T-Spin인지
     * @param doubled 지운 줄에 2배 블록이 있었는지
     */
    private void scoreClearedLines(int count, boolean spin, boolean doubled) {
        int previousLines = lines; // 아이템 보충 지점을 새로 넘었는지 알기 위해 더하기 전 값을 둡니다.
        lines += count;
        combo++;
        maxCombo = Math.max(combo, maxCombo);
        int total = scoreFor(count, combo, level(), spin, doubled); // 레벨은 이번 점수를 더하기 전 점수로 계산
        score += total;
        message = (spin ? "T-Spin · " : "") + count + "줄 제거 +" + total + (doubled ? " (2배)" : "");
        refillItems(previousLines);
    }

    /**
     * 한 번의 고정으로 얻는 줄 제거 점수를 계산합니다. 점수 = (기본 점수 100/300/500/800 + 콤보 보너스 50×(콤보-1)) × 레벨 + T-Spin
     * 보너스(줄당 400 × 레벨)이고, 지운 줄에 2배 블록이 있었으면 전체를 2배로 합니다. 줄을 지우지 않은 T-Spin은 100 × 레벨입니다.
     *
     * @param count 지운 줄 수
     * @param combo 이번 줄 제거까지 포함한 연속 콤보 수 (처음 지우면 1)
     * @param level 현재 레벨
     * @param spin T-Spin인지
     * @param doubled 지운 줄에 2배 블록이 있었는지
     * @return 얻는 점수
     */
    static int scoreFor(int count, int combo, int level, boolean spin, boolean doubled) {
        if (count == 0) {
            return spin ? TSPIN_NO_LINE_SCORE * level : 0;
        }
        int base = LINE_SCORES[Math.min(count, LINE_SCORES.length - 1)]; // 4줄을 넘어도 4줄 점수
        int earned =
                (base + Math.max(0, combo - 1) * COMBO_BONUS) * level; // 첫 줄 제거(combo 1)는 콤보 보너스 없음
        int spinBonus = spin ? TSPIN_LINE_BONUS * count * level : 0;
        int total = earned + spinBonus;
        return doubled ? total * 2 : total;
    }

    /**
     * 누적 3줄마다 아이템 하나를 보충합니다: 폭탄 → 채우기 → 2배 순서, 종류별 최대 3개.
     *
     * @param previousLines 이번에 지우기 전의 누적 줄 수
     */
    private void refillItems(int previousLines) {
        // 이번에 새로 넘은 보충 지점(누적 3, 6, 9...줄)의 번호 범위. 한 번에 여러 지점을 넘을 수도 있습니다.
        int first = previousLines / ITEM_REFILL_LINES + 1;
        int last = lines / ITEM_REFILL_LINES;
        for (int milestone = first; milestone <= last; milestone++) {
            // 지점 번호 1, 4, 7...은 폭탄, 2, 5, 8...은 채우기, 3, 6, 9...는 2배
            switch (milestone % 3) {
                case 0:
                    doubleItems = Math.min(MAX_ITEMS, doubleItems + 1);
                    break;
                case 1:
                    bombItems = Math.min(MAX_ITEMS, bombItems + 1);
                    break;
                default:
                    fillItems = Math.min(MAX_ITEMS, fillItems + 1);
            }
        }
    }

    /**
     * 보드 아래에 방해 줄을 넣습니다. 한 번 고정할 때 최대 8줄까지만 넣고, 나머지는 다음 고정 때까지 대기합니다. 방해 줄은 모두 같은 열에 구멍 하나가 뚫려
     * 있습니다.
     *
     * @param amount 넣을 방해 줄 수 (pending 전체)
     */
    private void addGarbage(int amount) {
        int count = Math.min(amount, MAX_GARBAGE_PER_LOCK);
        int hole = random.nextInt(WIDTH); // 이번에 넣는 줄들의 공통 구멍 열
        // 위로 밀려 나갈 맨 위 줄들에 블록이 있으면 넘쳐서 게임 오버입니다.
        for (int row = 0; row < count; row++) {
            for (char cell : board[row]) {
                if (cell != ' ') {
                    dead = true;
                    message = "공격으로 게임 오버";
                    return;
                }
            }
        }
        // 기존 블록을 count줄만큼 위로 올립니다.
        for (int row = 0; row < HEIGHT - count; row++) {
            board[row] = board[row + count].clone();
        }
        // 비워진 아래쪽 줄을 구멍 하나 있는 방해 줄('G')로 채웁니다.
        for (int row = HEIGHT - count; row < HEIGHT; row++) {
            board[row] = new char[WIDTH];
            Arrays.fill(board[row], 'G');
            board[row][hole] = ' ';
        }
        pending -= count;
    }

    /**
     * 미션 모드의 성공 조건을 검사합니다. sprint: 10줄 제거, bomb: 폭탄으로 8칸 제거, score: 3,000점, spin_practice: T-Spin으로
     * 2줄 제거
     */
    private void checkMission() {
        if (completed) {
            return; // 이미 성공했으면 문구와 이벤트를 다시 만들지 않습니다.
        }
        // 모드마다 하나의 조건만 봅니다(&&가 ||보다 먼저 묶임). SOLO, VERSUS, PRACTICE는 미션이 없습니다.
        if (mode == GameMode.SPRINT && lines >= SPRINT_GOAL_LINES
                || mode == GameMode.BOMB && bombCells >= BOMB_GOAL_CELLS
                || mode == GameMode.SCORE && score >= SCORE_GOAL
                || mode == GameMode.SPIN_PRACTICE && spinLines >= SPIN_GOAL_LINES) {
            completed = true;
            message = "미션 성공!";
            lastEvent = "win";
        }
    }

    /**
     * 시간을 seconds만큼 진행합니다. 클라이언트의 게임 루프와 서버의 ticker가 주기적으로 부릅니다. 처리 내용: 날씨 이벤트 시작·종료, 강풍으로 블록 흔들기,
     * 중력으로 블록 내리기, 바닥에 0.5초 닿아 있으면 고정, 미션 제한 시간 검사.
     *
     * @param seconds 지난 호출 이후 흐른 시간(초)
     */
    public synchronized void tick(double seconds) {
        lastEvent = "";
        // 끝났거나 일시정지 중이면 시간도 흐르지 않습니다(제한 시간과 날씨 시각이 멈춤).
        if (dead || paused || completed) {
            return;
        }
        elapsed += seconds;
        if (weatherEnabled) {
            updateWeather(seconds);
        }
        // AI는 자기 속도에 맞춰 직접 블록을 놓습니다. AI 블록은 레벨과 상관없이 고정된 aiFall 속도로만(설정된 경우)
        // 내려오므로, 레벨이 올라도 aiStep()이 목표 위치로 옮기기 전에 떨어져 버리지 않습니다. 그래도 쌓인 블록이 높으면
        // 그 전에 바닥에 닿아 고정될 수 있고, 그때는 spawn()이 aiTarget을 지워 새 블록부터 다시 계획합니다.
        // T-Spin 연습 모드에는 중력이 없습니다.
        if (gravityApplies()) {
            applyGravity(seconds);
        }
        checkTimeLimit();
    }

    /**
     * 날씨 이벤트를 진행합니다: 지속 시간이 끝난 날씨를 해제하고, 때가 되면 새 날씨를 시작하고, 강풍 중이면 블록을 밉니다.
     *
     * @param seconds 이번 tick의 시간(초). 강풍 확률 계산에 씁니다.
     */
    private void updateWeather(double seconds) {
        if (!weather.isEmpty() && elapsed >= weatherUntil) {
            weather = ""; // 날씨 지속 시간이 끝나면 해제
        }
        if (elapsed >= nextWeather) {
            startWeather();
        }
        // 강풍: 초당 평균 2번 정도 블록을 왼쪽이나 오른쪽으로 한 칸 밉니다. (AI 블록은 제외)
        // tick마다 seconds × 2의 확률로 밀기 때문에 평균이 초당 2번이 됩니다. 밀 쪽이 막혀 있으면 밀지 않습니다.
        if (weather.equals(WIND)
                && !aiControlled
                && random.nextDouble() < seconds * WIND_PUSHES_PER_SECOND
                && move(piece, x + (random.nextBoolean() ? 1 : -1), y)) {
            lastRotation = false;
        }
    }

    /** 강풍, 지진, 정전 중 하나를 무작위로 골라 시작합니다. 지진은 2초, 나머지는 7초 동안 지속되고, 다음 날씨는 25~38초 뒤에 일어납니다. */
    private void startWeather() {
        weather = WEATHERS[random.nextInt(WEATHERS.length)];
        weatherUntil = elapsed + (weather.equals(QUAKE) ? QUAKE_SECONDS : WEATHER_SECONDS);
        // 다음 날씨까지 25 + (0~13)초. 날씨가 시작된 시각부터 세므로 지속 시간도 이 안에 들어갑니다.
        nextWeather = elapsed + WEATHER_GAP + random.nextInt(WEATHER_GAP_RANGE);
        lastEvent = "weather";
        // 지진은 시작할 때 한 번 보드를 흔듭니다. 강풍은 updateWeather()가, 정전은 previewText()와 화면이 처리합니다.
        if (weather.equals(QUAKE)) {
            quake();
        }
        record();
    }

    /**
     * 중력을 적용합니다. 아래가 비어 있으면 중력 시간을 누적해 한 칸 간격이 지날 때마다 한 칸씩 내리고, 바닥에 닿아 있으면 고정 지연(0.5초)이 지난 뒤 고정합니다.
     * 그 사이에 옆으로 밀어 넣을 수 있습니다.
     *
     * @param seconds 이번 tick의 시간(초)
     */
    private void applyGravity(double seconds) {
        if (fits(piece, x, y + 1)) {
            fall(seconds);
        } else {
            restOnGround(seconds);
        }
    }

    /**
     * 아래가 비어 있을 때: 중력 시간을 누적해 한 칸 간격이 지날 때마다 한 칸씩 내립니다. 허용 횟수를 다 쓴 블록은 바닥에 닿는 즉시 고정합니다.
     *
     * @param seconds 이번 tick의 시간(초)
     */
    private void fall(double seconds) {
        if (touchedGround) {
            touchedGround = false;
            restartLockDelay(); // 바닥에 닿았던 블록이 회전이나 이동으로 다시 떴습니다.
        }
        gravity += seconds;
        double step = aiControlled ? aiFall : interval(); // 한 칸 내려오는 간격: AI는 고정값, 사람은 레벨에 따라 짧아짐
        // tick 간격이 낙하 간격보다 길면 한 번에 여러 칸 내려갑니다. 도중에 바닥에 닿으면 멈춥니다.
        while (gravity >= step) {
            gravity -= step;
            if (!move(piece, x, y + 1)) {
                break;
            }
            lastRotation = false;
        }
        // 이번에 내려와 바닥에 닿았으면 표시만 하고, 고정 지연은 다음 tick의 restOnGround()에서 셉니다.
        if (!fits(piece, x, y + 1)) {
            touchedGround = true;
            if (lockResetsUsedUp) {
                lock();
            }
        }
    }

    /**
     * 바닥에 닿아 있을 때: 닿아 있던 시간을 누적하고, 고정 지연이 지났거나 허용 횟수를 다 쓴 블록이면 고정합니다.
     *
     * @param seconds 이번 tick의 시간(초)
     */
    private void restOnGround(double seconds) {
        touchedGround = true;
        gravity = 0; // 바닥에 있는 동안은 중력 시간이 쌓이지 않게 합니다.
        groundTime += seconds;
        if (lockResetsUsedUp || groundTime >= LOCK_DELAY) {
            lock();
        }
    }

    /**
     * 중력이 적용되는 블록인지 확인합니다. AI 블록은 aiFall이 설정된 경우에만 내려오고, T-Spin 연습 모드에는 중력이 없습니다.
     *
     * @return 중력(과 고정 지연)이 적용되면 true
     */
    private boolean gravityApplies() {
        return (!aiControlled || aiFall > 0) && mode != GameMode.SPIN_PRACTICE;
    }

    /**
     * 이동·회전·소프트 드롭 직후에 부릅니다. 블록이 바닥에 닿아 있으면 닿았다고 표시해 두어, 다음 tick() 전에 다시 뜨더라도 고정 지연을 다시 센 횟수에 들어가게
     * 합니다. 허용 횟수를 다 쓴 블록이면 그 자리에서 바로 고정합니다. 중력이 없는 블록(고정 지연도 없음)에는 아무것도 하지 않습니다.
     */
    private void noteGroundContact() {
        // 중력이 없거나, 게임이 끝났거나, 아직 공중에 떠 있으면 할 일이 없습니다.
        if (!gravityApplies() || dead || completed || fits(piece, x, y + 1)) {
            return;
        }
        touchedGround = true;
        if (lockResetsUsedUp) {
            lock();
        }
    }

    /**
     * 바닥에서 다시 뜬 블록의 고정 지연을 처음부터 다시 셉니다. 블록 하나당 MAX_LOCK_RESETS번까지만 허용합니다. 허용 횟수를 다 쓴 뒤에 또 뜨면 표시만 해
     * 두고, 그 블록은 다음에 바닥에 닿는 즉시 고정합니다. 바닥 접촉은 tick()과 조작 직후(noteGroundContact) 양쪽에서 확인하므로, 두 tick 사이에
     * 닿았다가 다시 뜨는 입력도 횟수에 들어갑니다. 그래서 회전을 아무리 반복해도 고정을 끝없이 미룰 수 없습니다.
     */
    private void restartLockDelay() {
        if (lockResets < MAX_LOCK_RESETS) {
            lockResets++;
            groundTime = 0;
        } else {
            lockResetsUsedUp = true;
        }
    }

    /** 미션 모드는 제한 시간이 지나면 실패로 끝냅니다. */
    private void checkTimeLimit() {
        double limit = timeLimit(); // 0이면 제한 시간이 없는 모드
        if (limit > 0 && elapsed >= limit && !completed && !dead) {
            dead = true;
            message = "시간 종료 · 미션 실패";
            record();
        }
    }

    /**
     * 모드별 제한 시간(초)을 돌려줍니다. sprint 120초, bomb·score 180초, 나머지는 0(제한 없음)입니다. 대전의 제한
     * 시간(MATCH_SECONDS)은 엔진이 아니라 화면과 서버가 셉니다.
     *
     * @return 제한 시간(초), 없으면 0
     */
    private double timeLimit() {
        switch (mode) {
            case SPRINT:
                return SPRINT_SECONDS;
            case BOMB:
            case SCORE:
                return MISSION_SECONDS;
            default:
                return 0;
        }
    }

    /** 지진 이벤트: 쌓인 블록 중 무작위로 최대 5칸을 옆으로 한 칸 밀고, 밀린 칸은 새 열에서 아래에 받침이 닿을 때까지 떨어져 내려앉습니다. */
    private void quake() {
        List<int[]> occupied = occupiedCells();
        Collections.shuffle(occupied, random); // random을 쓰므로 같은 시드면 같은 칸이 움직입니다.
        int moved = 0;
        // 섞은 순서대로 칸을 골라, 실제로 옮긴 칸이 QUAKE_MOVES개가 될 때까지 시도합니다.
        for (int[] cell : occupied) {
            if (moved >= QUAKE_MOVES) {
                break;
            }
            int row = cell[0];
            int col = cell[1];
            int direction = random.nextBoolean() ? 1 : -1;
            // 무작위 방향으로 먼저 시도하고, 막혀 있으면 반대 방향으로 시도합니다.
            if (shiftCell(row, col, direction) || shiftCell(row, col, -direction)) {
                moved++;
            }
        }
        message = "지진! 블록 " + moved + "칸 이동";
    }

    /**
     * 맨 위 3줄(블록이 나타나는 영역)을 제외한 모든 블록 칸을 {행, 열} 목록으로 모읍니다.
     *
     * @return 블록 칸 목록
     */
    private List<int[]> occupiedCells() {
        List<int[]> occupied = new ArrayList<>();
        for (int row = QUAKE_SAFE_ROWS; row < HEIGHT; row++) {
            for (int col = 0; col < WIDTH; col++) {
                if (board[row][col] != ' ') {
                    occupied.add(new int[] {row, col});
                }
            }
        }
        return occupied;
    }

    /**
     * (row, col)의 블록 칸을 옆(step이 1이면 오른쪽, -1이면 왼쪽)으로 한 칸 옮기고, 옮긴 칸 아래가 비어 있으면 받침을 만날 때까지 떨어뜨립니다.
     *
     * @param row 옮길 칸의 행
     * @param col 옮길 칸의 열
     * @param step 옮길 방향 (1 또는 -1)
     * @return 옮겼으면 true, 옆이 막혀 있거나 이미 비워진 칸이면 false
     */
    private boolean shiftCell(int row, int col, int step) {
        int dest = col + step;
        // 보드 밖, 앞선 이동으로 이미 빈 칸, 옆이 찬 칸, 떨어지는 블록과 겹치는 칸이면 옮기지 않습니다.
        if (dest < 0
                || dest >= WIDTH
                || board[row][col] == ' '
                || board[row][dest] != ' '
                || activeAt(dest, row)) {
            return false;
        }
        board[row][dest] = board[row][col];
        board[row][col] = ' ';
        int r = row;
        // 옮긴 칸 아래가 빈칸(떨어지는 블록 자리 제외)인 동안 한 칸씩 내려 받침 위에 올려 놓습니다.
        while (r + 1 < HEIGHT && board[r + 1][dest] == ' ' && !activeAt(dest, r + 1)) {
            board[r + 1][dest] = board[r][dest];
            board[r][dest] = ' ';
            r++;
        }
        return true;
    }

    /**
     * 상대에게 받은 방해 줄을 대기열(pending)에 더합니다. 최대 12줄까지 쌓입니다. 실제로는 다음 고정 때 들어옵니다.
     *
     * @param amount 받은 줄 수 (음수는 0으로 처리)
     */
    public synchronized void incoming(int amount) {
        pending = Math.min(MAX_PENDING, pending + Math.max(0, amount));
    }

    /**
     * 상대에게 보낼 공격 줄 수를 꺼내고 0으로 비웁니다. 게임 루프나 서버가 상대에게 전달합니다.
     *
     * @return 지난번 호출 이후 쌓인 공격 줄 수
     */
    public synchronized int drainAttack() {
        int result = outgoing;
        outgoing = 0;
        return result;
    }

    /** 게임 오버(탈락) 여부 */
    public synchronized boolean isDead() {
        return dead;
    }

    /** 미션 성공 여부 */
    public synchronized boolean isCompleted() {
        return completed;
    }

    /** 일시정지 여부 */
    public synchronized boolean isPaused() {
        return paused;
    }

    /**
     * AI가 조종하는 게임인지 설정합니다. AI 게임은 강풍의 영향을 받지 않고 중력도 aiFall을 따릅니다.
     *
     * @param value AI가 조종하면 true
     */
    public synchronized void setAiControlled(boolean value) {
        aiControlled = value;
    }

    /**
     * aiStep()이 블록을 옮기는 동안 AI 블록이 한 칸 내려오는 데 걸리는 시간(초)입니다. 0(기본값)이면 내려오지 않습니다.
     * setAiControlled(true)인 게임에만 쓰입니다.
     *
     * @param secondsPerRow 한 칸 내려오는 데 걸리는 시간(초)
     */
    public synchronized void setAiFall(double secondsPerRow) {
        aiFall = secondsPerRow;
    }

    /** 기권 처리합니다(온라인에서 방을 나가거나 연결이 끊긴 경우). */
    public synchronized void forfeit() {
        if (dead) {
            return; // 이미 탈락했으면 문구와 기록을 바꾸지 않습니다.
        }
        dead = true;
        message = "경기 포기";
        record();
    }

    /** 현재 레벨(1~20). 점수에 레벨이 곱해지므로 레벨 기준 점수도 제곱으로 커집니다: 250, 1000, 2250, 4000 ... */
    public synchronized int level() {
        // 레벨 = 1 + ⌊√(점수 / 250)⌋, 최대 20
        return Math.min(MAX_LEVEL, 1 + (int) Math.sqrt(score / LEVEL_SCORE_UNIT));
    }

    /** 중력으로 한 칸 내려오는 간격(초). 0.8초에서 레벨마다 0.85배씩 줄고, 최소 0.05초입니다. */
    public synchronized double interval() {
        return Math.max(MIN_INTERVAL, BASE_INTERVAL * Math.pow(INTERVAL_RATIO, level() - 1.0));
    }

    /** 마지막 action()/tick()에서 일어난 이벤트 이름 (효과음 선택용, 없으면 빈 문자열) */
    public synchronized String lastEvent() {
        return lastEvent;
    }

    /** 지금까지 기록한 리플레이 프레임의 복사본을 돌려줍니다. */
    public synchronized List<GameSnapshot> history() {
        return new ArrayList<>(history);
    }

    /**
     * 게임이 끝났을 때 결과 문구를 담은 마지막 프레임을 리플레이에 추가합니다.
     *
     * @param result 마지막 프레임에 보여 줄 결과 문구 (예: 승패 안내)
     */
    public synchronized void finishRecording(String result) {
        GameSnapshot finalFrame = snapshot();
        // 미션 성공이 아니면 dead로 표시합니다. 화면(Board)은 dead인 프레임에서 떨어지던 블록을 그리지 않습니다.
        finalFrame.dead = !completed;
        finalFrame.message = result;
        history.add(finalFrame);
        thinHistory();
    }

    /**
     * 현재 상태를 GameSnapshot 한 프레임으로 만듭니다. 화면 그리기, 서버 응답, 리플레이에 모두 씁니다. 보드는 220글자 문자열, 블록과 고스트는
     * "열:행:종류;" 목록 문자열로 담습니다.
     */
    public synchronized GameSnapshot snapshot() {
        GameSnapshot s = new GameSnapshot();
        int occupied = occupiedRows(); // 블록이 하나라도 있는 줄 수 (대전 판정값 계산용)
        s.board = boardText();
        s.active = coordinates(piece, x, y);
        // 고스트: 지금 떨어뜨리면 착지할 위치
        int ghostY = y;
        while (fits(piece, x, ghostY + 1)) {
            ghostY++;
        }
        s.ghost = coordinates(piece, x, ghostY);
        s.next = previewText();
        s.hold = held == Tetrominoes.NoShape ? "" : String.valueOf(symbol(held)); // 홀드가 비면 빈 문자열
        s.weather = weather;
        s.message = message;
        s.mode = mode.key();
        s.score = score;
        s.lines = lines;
        s.combo = combo;
        s.maxCombo = maxCombo;
        s.tSpins = tSpins;
        s.level = level();
        // metric(대전 판정값) = 제거한 줄 수 - 블록이 남은 줄 수
        s.remainingRows = occupied;
        s.metric = lines - occupied;
        s.pieces = pieces;
        s.bombCells = bombCells;
        s.pending = pending;
        s.fill = fillItems;
        s.bomb = bombItems;
        s.doubleItem = doubleItems;
        // 시간은 초 단위 정수로 내립니다. limit 0은 제한 시간 없음입니다.
        s.elapsed = (int) elapsed;
        s.limit = (int) timeLimit();
        s.dead = dead;
        s.paused = paused;
        s.completed = completed;
        s.doubleActive = doubleActive;
        s.fillActive = fillActive;
        return s;
    }

    /**
     * 보드 전체를 위에서 아래로, 왼쪽에서 오른쪽으로 이어 붙인 220글자 문자열로 만듭니다. (행, 열) 칸은 {@code 행 × 10 + 열}번째 글자입니다.
     *
     * @return 보드 문자열
     */
    private String boardText() {
        StringBuilder cells = new StringBuilder(HEIGHT * WIDTH);
        for (char[] row : board) {
            cells.append(row);
        }
        return cells.toString();
    }

    /**
     * 블록이 하나라도 있는 줄 수를 셉니다.
     *
     * @return 빈칸만 있지 않은 줄 수
     */
    private int occupiedRows() {
        int occupied = 0;
        // 빈칸은 ' '뿐이므로, 공백만으로 된(isBlank) 줄이 아니면 블록이 있는 줄입니다.
        for (char[] row : board) {
            if (!new String(row).isBlank()) {
                occupied++;
            }
        }
        return occupied;
    }

    /**
     * 미리 보기 큐의 블록들을 글자로 이어 붙입니다(5글자). 정전 중에는 다음 블록을 숨기므로 빈 문자열입니다. 화면은 이 중 앞의 4개만 그립니다.
     *
     * @return 미리 보기 문자열 (예: "TSZOI")
     */
    private String previewText() {
        StringBuilder preview = new StringBuilder();
        if (!weather.equals(BLACKOUT)) {
            for (Tetrominoes kind : next) {
                preview.append(symbol(kind));
            }
        }
        return preview.toString();
    }

    /**
     * 블록 칸 4개의 보드 좌표를 "열:행:종류;" 형식으로 이어 붙인 문자열로 만듭니다.
     *
     * @param shape 블록 모양
     * @param cx 블록 기준점의 열
     * @param cy 블록 기준점의 행
     * @return 예: "4:2:T;5:2:T;6:2:T;5:1:T;"
     */
    private String coordinates(Shape shape, int cx, int cy) {
        StringBuilder result = new StringBuilder();
        char kind = symbol(shape.getShape());
        for (int i = 0; i < 4; i++) {
            result.append(cx + shape.x(i))
                    .append(':')
                    .append(cy - shape.y(i))
                    .append(':')
                    .append(kind)
                    .append(';');
        }
        return result.toString();
    }

    /**
     * 블록 종류를 보드에 저장할 한 글자로 바꿉니다. LShape는 화면에서 발이 왼쪽을 향하므로 J, MirroredLShape는 오른쪽을 향하므로 L입니다.
     * ZShape와 SShape는 이름 그대로 'Z', 'S'를 쓰지만, 화면에 그려지는 모양은 각각 S와 Z입니다({@link Tetrominoes} 참고).
     *
     * @param kind 블록 종류
     * @return 보드 문자, NoShape이면 ' '
     */
    public static char symbol(Tetrominoes kind) {
        switch (kind) {
            case ZShape:
                return 'Z';
            case SShape:
                return 'S';
            case LineShape:
                return 'I';
            case TShape:
                return 'T';
            case SquareShape:
                return 'O';
            case LShape:
                return 'J';
            case MirroredLShape:
                return 'L';
            default:
                return ' ';
        }
    }

    /** 현재 상태를 리플레이 프레임으로 기록합니다. 상태가 바뀌는 동작마다 부릅니다. */
    private void record() {
        history.add(snapshot());
        thinHistory();
    }

    /** 프레임이 3,000개를 넘으면 하나 건너 하나씩만 남깁니다(마지막 프레임은 항상 유지). 긴 게임에서도 끝부분을 버리지 않고 전체를 고르게 남기기 위해서입니다. */
    private void thinHistory() {
        if (history.size() <= HISTORY_LIMIT) {
            return;
        }
        List<GameSnapshot> thinned = new ArrayList<>(history.size() / 2 + 1);
        // 마지막 프레임을 뺀 나머지에서 짝수 번째(0, 2, 4...)만 남기고, 마지막 프레임은 따로 붙입니다.
        for (int i = 0; i < history.size() - 1; i += 2) {
            thinned.add(history.get(i));
        }
        thinned.add(history.get(history.size() - 1));
        history = thinned;
    }

    // ===================== AI =====================

    /**
     * AI가 한 번에 블록 하나를 놓습니다(목표 위치로 바로 옮겨 고정). 서버의 온라인 AI가 씁니다. 다음 블록 하나를 내다보는 빔 서치를 하고, 다른 블록이 더 잘
     * 맞으면 홀드를 씁니다.
     */
    public synchronized void aiMove() {
        aiMove(true, true);
    }

    /**
     * 옵션을 끌 수 있는 버전으로, AI 비교 측정(test/AiBenchmark.java)용입니다. 실제 게임은 항상 내다보기와 홀드를 모두 씁니다.
     *
     * @param lookahead 다음 블록까지 내다볼지
     * @param useHold 홀드를 쓸지
     */
    synchronized void aiMove(boolean lookahead, boolean useHold) {
        if (dead || completed || paused) {
            return;
        }
        aiTarget = null; // aiStep()으로 진행하던 계획이 있었다면 버립니다.
        TetrisAi.Plan current = aiPlan(lookahead, useHold);
        if (current == null) {
            return; // aiPlan()이 이미 탈락 처리했습니다.
        }
        // 이동·회전 입력 없이 목표 모양과 위치로 바로 옮겨 고정합니다. TetrisAi가 놓을 수 있다고 확인한 자리입니다.
        piece = current.placement.shape;
        x = current.placement.x;
        y = current.placement.y;
        lastRotation = false; // AI의 배치는 T-Spin으로 치지 않습니다.
        lock();
    }

    /**
     * AI가 사람처럼 한 번 호출에 입력 하나씩 조작합니다. 오프라인 AI 대전에서 일정한 박자로 부릅니다. 첫 호출에서 목표 위치를 정하고(더 나으면 먼저 홀드), 이후
     * 호출마다 회전 → 좌우 한 칸 이동 → 하드 드롭 순으로 진행합니다.
     *
     * @return 블록이 고정되었으면 true
     */
    public synchronized boolean aiStep() {
        if (dead || completed || paused) {
            return false;
        }
        // 새 블록이면 이번 호출은 계획만 세우고, 입력은 다음 호출부터 합니다.
        if (aiTarget == null) {
            TetrisAi.Plan plan = aiPlan(true, true);
            if (plan == null) {
                return true; // 놓을 곳이 없어 aiPlan()이 탈락 처리했습니다.
            }
            aiTarget = plan.placement;
            // 오른쪽으로 세 번 도는 것은 왼쪽으로 한 번 도는 것과 같습니다.
            aiTurns = aiTarget.turns == 3 ? -1 : aiTarget.turns;
            return false;
        }
        GameAction input = nextAiInput();
        if (input == GameAction.DROP) {
            aiTarget = null;
            return action(GameAction.DROP, -1, -1);
        }
        if (action(input, -1, -1)) {
            // 회전에 성공했으면 남은 회전 수를 0 쪽으로 하나 줄입니다(이동 중에는 aiTurns가 0이라 그대로).
            aiTurns -= Integer.signum(aiTurns);
            return false;
        }
        // 길이 막혔으면(쌓인 블록이 너무 높아 회전·이동이 안 되거나, 지진으로 보드가 바뀐 경우) 사람처럼,
        // 쌓인 블록을 뚫고 목표 위치로 옮기지 않고 지금 자리에서 그대로 떨어뜨립니다.
        aiTarget = null;
        return action(GameAction.DROP, -1, -1);
    }

    /**
     * aiStep()이 이번에 할 입력을 고릅니다: 남은 회전이 있으면 회전, 없으면 목표 열 쪽으로 이동, 목표 열에 도착하면 드롭. 회전을 먼저 하므로 월 킥으로 열이
     * 바뀌어도 그 뒤의 이동에서 목표 열로 맞춰집니다.
     *
     * @return 이번에 할 조작
     */
    private GameAction nextAiInput() {
        if (aiTurns > 0) {
            return GameAction.CCW;
        }
        if (aiTurns < 0) {
            return GameAction.CW;
        }
        if (x < aiTarget.x) {
            return GameAction.RIGHT;
        }
        if (x > aiTarget.x) {
            return GameAction.LEFT;
        }
        return GameAction.DROP;
    }

    /**
     * 가장 좋은 배치를 고릅니다. 홀드한 블록(또는 다음 블록)이 더 잘 맞으면 실제로 홀드를 먼저 합니다.
     *
     * @param lookahead 다음 블록까지 내다볼지
     * @param useHold 홀드를 고려할지
     * @return 선택한 계획, AI가 더 놓을 곳이 없어 탈락하면 null
     */
    private TetrisAi.Plan aiPlan(boolean lookahead, boolean useHold) {
        // 정전 중에는 다음 블록이 안 보이므로 AI도 내다보지 않습니다(공정성).
        boolean blind = weather.equals(BLACKOUT) || !lookahead;
        Tetrominoes[] queue = next.toArray(new Tetrominoes[0]); // 미리 보기 큐 (queue[0]이 다음 블록)
        Tetrominoes look = blind ? null : queue[0];
        TetrisAi.Plan current = TetrisAi.plan(board, piece.getShape(), look);
        TetrisAi.Plan swapped = null;
        // 홀드 칸이 비어 있으면 홀드했을 때 다음 블록이 나오므로, 다음 블록을 볼 수 없는(blind) 때는 홀드를 검토하지 않습니다.
        if (useHold && !holdUsed && (held != Tetrominoes.NoShape || !blind)) {
            swapped = holdPlan(queue, look);
        }
        // 홀드 쪽이 0.5점 넘게 더 좋을 때만 홀드합니다(사소한 차이로 홀드를 남발하지 않도록).
        if (swapped != null && (current == null || swapped.value > current.value + HOLD_MARGIN)) {
            swapHeld();
            // 홀드로 꺼낸 블록이 나타날 자리가 막혀 있으면 spawn()이 게임 오버로 만듭니다.
            if (dead) {
                record();
                return null;
            }
            current = swapped;
            record(); // 홀드한 장면도 리플레이에 남깁니다.
        }
        // 지금 블록을 놓을 수 있는 자리가 하나도 없으면 AI는 탈락합니다.
        if (current == null) {
            dead = true;
            message = "AI 게임 오버";
            record();
            return null;
        }
        return current;
    }

    /**
     * 홀드했을 때의 계획을 세웁니다. 홀드 칸이 차 있으면 홀드한 블록이 나오고, 비어 있으면 다음 블록이 나옵니다.
     *
     * @param queue 미리 보기 큐 (queue[0]이 다음 블록)
     * @param look 내다볼 다음 블록 (정전이거나 내다보지 않으면 null)
     * @return 홀드했을 때의 최선 계획, 놓을 곳이 없으면 null
     */
    private TetrisAi.Plan holdPlan(Tetrominoes[] queue, Tetrominoes look) {
        // 홀드한 블록이 나오면 다음 블록은 그대로 queue[0]입니다.
        if (held != Tetrominoes.NoShape) {
            return TetrisAi.plan(board, held, look);
        }
        // 홀드 칸이 비었으면 queue[0]이 나오고 그다음 블록은 queue[1]이 됩니다. aiPlan()은 이 경우를 blind가 아닐 때만 부릅니다.
        return TetrisAi.plan(board, queue[0], queue[1]);
    }
}
