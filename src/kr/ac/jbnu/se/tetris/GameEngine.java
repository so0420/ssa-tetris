package kr.ac.jbnu.se.tetris;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * 테트리스 한 판의 규칙을 모두 처리하는 엔진입니다. 모든 조작은 여기서 검사합니다. 온라인 서버는 클라이언트가 보낸 보드나 점수를 절대 받지 않고, 이 엔진을 직접 돌려
 * 결과를 계산합니다. Swing에 의존하지 않으므로 오프라인 클라이언트, AI, 서버가 같은 코드를 씁니다.
 */
public final class GameEngine {
    // 보드 크기: 가로 10칸, 세로 22칸 (맨 위 2줄은 블록이 나타나는 여유 공간)
    public static final int WIDTH = 10, HEIGHT = 22;
    // 날씨 이름 (GameSnapshot.weather에 그대로 실려 화면과 서버로 전달됩니다)
    static final String WIND = "wind";
    static final String QUAKE = "quake";
    static final String BLACKOUT = "blackout";
    // 바닥에 닿은 뒤 고정되기까지 기다리는 시간(초)
    private static final double LOCK_DELAY = .5;
    // 리플레이 최대 프레임 수, 채우기 아이템이 채우는 칸 수, 한 번 고정할 때 들어오는 방해 줄 최대 수
    private static final int HISTORY_LIMIT = 3000, FILL_CELLS = 4, MAX_GARBAGE_PER_LOCK = 8;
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
    // 보드: board[행][열], ' '은 빈칸, 'Z','S','I','T','O','J','L'은 블록, 'G'는 방해 줄, 'F'는 채우기 칸, 소문자는 2배 블록
    private final char[][] board = new char[HEIGHT][WIDTH];
    // bag: 7-bag에서 아직 꺼내지 않은 블록, next: 미리 보기에 보이는 다음 블록들
    private final ArrayDeque<Tetrominoes> bag = new ArrayDeque<>(), next = new ArrayDeque<>();
    // random: 날씨·방해 줄 구멍 등 기타 난수, bagRandom: 블록 순서 전용 난수 (같은 시드면 같은 순서)
    private final Random random, bagRandom;
    private final String
            mode; // 게임 모드 이름 (solo, versus, sprint, bomb, score, practice, spin_practice 등)
    private final boolean weatherEnabled; // 날씨 이벤트 사용 여부
    private List<GameSnapshot> history = new ArrayList<>(); // 리플레이용 프레임 기록
    private Shape piece = new Shape(); // 현재 떨어지는 블록
    private Tetrominoes held = Tetrominoes.NoShape; // 홀드(보관)된 블록
    // x, y: 현재 블록의 기준 위치(열, 행) / 점수·줄·콤보 통계 / pending: 받을 방해 줄 / outgoing: 보낼 공격 줄
    private int x,
            y,
            score,
            lines,
            combo,
            maxCombo,
            tSpins,
            spinLines,
            pieces,
            bombCells,
            pending,
            outgoing;
    // 아이템 보유 개수 (각각 1개로 시작, 종류별 최대 3개)
    private int fillItems = 1, bombItems = 1, doubleItems = 1;
    // 상태 플래그: 이번 블록에서 홀드 사용 여부, 아이템 활성화, 게임 오버/일시정지/미션 완료, 마지막 동작이 회전인지, AI 조종 여부
    private boolean holdUsed,
            doubleActive,
            fillActive,
            dead,
            paused,
            completed,
            lastRotation,
            aiControlled;
    private String weather = "", message = ""; // 현재 날씨, 화면에 띄울 안내 문구
    // 경과 시간, 중력 누적 시간, 바닥에 닿아 있던 시간, 다음 날씨 시각, 날씨 끝나는 시각, AI 블록 낙하 간격
    private double elapsed, gravity, groundTime, nextWeather = 10, weatherUntil, aiFall;
    private String lastEvent = ""; // 마지막 동작에서 일어난 이벤트 (효과음 재생용)
    private Placement aiTarget; // aiStep()이 현재 블록을 옮기고 있는 목표 위치
    private int aiTurns; // aiStep()이 아직 해야 하는 회전 수: 양수면 반시계, 음수면 시계 방향

    /** 무작위 시드로 새 게임을 만듭니다. 튜토리얼(practice, spin_practice)에서는 날씨를 끕니다. */
    public GameEngine(String mode) {
        this(
                mode,
                new Random().nextLong(),
                !mode.equals("practice") && !mode.equals("spin_practice"));
    }

    /** T-Spin Double 연습용 보드를 만듭니다. T를 세워 틈에 밀어 넣은 뒤, 떨어뜨리기 전에 한 번 더 회전해야 성공합니다. */
    public static GameEngine spinPractice() {
        GameEngine game = new GameEngine("spin_practice");
        // 아래 두 줄을 방해 줄로 채우고 T 모양 틈을 남깁니다.
        java.util.Arrays.fill(game.board[21], 'G');
        game.board[21][5] = ' ';
        java.util.Arrays.fill(game.board[20], 'G');
        game.board[20][4] = game.board[20][5] = game.board[20][6] = ' ';
        game.board[19][4] = 'G'; // 틈 위를 덮는 칸: 그냥 떨어뜨리면 들어갈 수 없게 만듭니다.
        game.piece = new Shape();
        game.piece.setShape(Tetrominoes.TShape);
        game.x = 5;
        game.y = 2;
        game.message = "T를 세워 틈에 내린 뒤 한 번 더 회전해 T-Spin Double!";
        game.history.clear();
        game.record();
        return game;
    }

    /**
     * 시드를 지정해 새 게임을 만듭니다. 대전에서는 같은 시드를 줘서 두 사람이 같은 블록 순서를 받게 합니다.
     *
     * @param mode 게임 모드 이름
     * @param seed 블록 순서와 기타 난수의 시드
     * @param weatherEnabled 날씨 이벤트를 켤지 여부
     */
    public GameEngine(String mode, long seed, boolean weatherEnabled) {
        this.mode = mode;
        this.bagRandom = new Random(seed);
        // 날씨 등의 난수는 다른 값에서 시작해, 날씨가 일어나도 블록 순서는 달라지지 않게 합니다.
        this.random = new Random(seed ^ 0x5DEECE66DL);
        this.weatherEnabled = weatherEnabled;
        if (mode.equals("bomb")) bombItems = 2; // 챕터 2(폭탄 미션)는 폭탄 2개로 시작
        for (int i = 0; i < HEIGHT; i++) java.util.Arrays.fill(board[i], ' ');
        for (int i = 0; i < 5; i++) next.add(draw()); // 미리 보기 큐를 5개 채웁니다.
        spawn(null);
        record();
    }

    /** 7-bag에서 블록 하나를 꺼냅니다. 가방이 비면 7종을 섞어 다시 채웁니다. */
    private Tetrominoes draw() {
        if (bag.isEmpty()) {
            List<Tetrominoes> shuffled = new ArrayList<>(java.util.Arrays.asList(TYPES));
            Collections.shuffle(shuffled, bagRandom);
            bag.addAll(shuffled);
        }
        return bag.removeFirst();
    }

    /**
     * 새 블록을 맨 위(5열, 2행)에 내보냅니다. 블록별 상태(아이템, 회전 여부, 중력 등)를 초기화합니다. 나타날 자리가 이미 막혀 있으면 게임 오버입니다.
     *
     * @param kind 내보낼 블록 종류. null이면 미리 보기 큐에서 꺼냅니다(홀드에서 꺼낼 때는 종류를 지정).
     */
    private void spawn(Tetrominoes kind) {
        piece = new Shape();
        if (kind == null) {
            kind = next.removeFirst();
            next.addLast(draw());
        }
        piece.setShape(kind);
        x = 5;
        y = 2;
        doubleActive = false;
        fillActive = false;
        lastRotation = false;
        gravity = 0;
        groundTime = 0;
        aiTarget = null; // aiStep()이 끝나기 전에 중력으로 블록이 고정될 수 있으므로, 새 블록은 처음부터 다시 계획합니다.
        if (!fits(piece, x, y)) {
            dead = true;
            message = "게임 오버";
        }
    }

    /** 블록을 (nx, ny)에 놓았을 때 보드 밖으로 나가거나 다른 블록과 겹치지 않는지 검사합니다. */
    private boolean fits(Shape shape, int nx, int ny) {
        for (int i = 0; i < 4; i++) {
            // Shape의 y축은 위쪽이 +, 보드의 행 번호는 아래로 커지므로 y를 빼서 행을 구합니다.
            int cx = nx + shape.x(i), cy = ny - shape.y(i);
            if (cx < 0 || cx >= WIDTH || cy < 0 || cy >= HEIGHT || board[cy][cx] != ' ')
                return false;
        }
        return true;
    }

    /** 블록이 들어갈 수 있으면 그 모양과 위치로 옮기고 true를 돌려줍니다. 막혀 있으면 아무것도 바꾸지 않고 false입니다. */
    private boolean move(Shape shape, int nx, int ny) {
        if (!fits(shape, nx, ny)) return false;
        piece = shape;
        x = nx;
        y = ny;
        return true;
    }

    /** (col, row) 칸이 지금 떨어지고 있는 블록의 일부인지 확인합니다. 지진 때 블록끼리 겹치지 않게 하는 데 씁니다. */
    private boolean activeAt(int col, int row) {
        for (int i = 0; i < 4; i++) if (x + piece.x(i) == col && y - piece.y(i) == row) return true;
        return false;
    }

    /**
     * 플레이어 조작 하나를 처리합니다. 키 입력, AI, 서버가 모두 이 함수로 조작합니다.
     *
     * @param action left, right, cw, ccw, soft, drop, hold, double, fill, bomb, pause 중 하나
     * @param targetX 폭탄을 놓을 열 (폭탄이 아니면 -1)
     * @param targetY 폭탄을 놓을 행 (폭탄이 아니면 -1)
     * @return 조작이 실제로 적용되었으면 true, 막혔거나 불가능하면 false
     */
    public synchronized boolean action(String action, int targetX, int targetY) {
        lastEvent = "";
        // 일시정지는 대전(versus)에서는 쓸 수 없습니다.
        if ("pause".equals(action) && !mode.equals("versus") && !dead && !completed) {
            paused = !paused;
            return true;
        }
        if (dead || paused || completed) return false;
        switch (action) {
            case "left":
            case "right":
                if (!move(piece, x + (action.equals("left") ? -1 : 1), y)) return false;
                lastRotation = false;
                record();
                return true;
            case "cw":
            case "ccw":
                {
                    // 보드의 행은 아래로 커지므로, rotateLeft()가 화면에서는 시계 방향 회전이 됩니다.
                    Shape rotated = action.equals("cw") ? piece.rotateLeft() : piece.rotateRight();
                    // 월 킥: 제자리에서 안 되면 좌우 1~2칸, 위로 1칸 등으로 밀어 보면서 처음 들어가는 위치를 씁니다.
                    for (int[] kick :
                            new int[][] {
                                {0, 0}, {-1, 0}, {1, 0}, {-2, 0}, {2, 0}, {0, -1}, {-1, -1}, {1, -1}
                            })
                        if (move(rotated, x + kick[0], y + kick[1])) {
                            lastRotation = true;
                            record();
                            return true;
                        }
                    return false;
                }
            case "soft":
                if (!weather.isEmpty()) return false; // 날씨 이벤트 중에는 소프트 드롭을 막습니다.
                if (!move(piece, x, y + 1)) return false;
                score++; // 소프트 드롭은 칸당 1점
                gravity = 0; // 직접 내렸으므로 중력 누적 시간을 초기화
                lastRotation = false;
                checkMission();
                record();
                return true;
            case "drop":
                int distance = 0;
                while (move(piece, x, y + 1)) distance++; // 더 내려갈 수 없을 때까지 내립니다.
                if (distance > 0) lastRotation = false; // 회전 후 떨어뜨렸으면 T-Spin이 아닙니다.
                score += distance * 2; // 하드 드롭은 칸당 2점
                lock();
                return true;
            case "hold":
                {
                    if (holdUsed) return false; // 블록 하나당 홀드는 한 번만
                    Tetrominoes old = piece.getShape();
                    // spawn()이 아이템 상태를 지우므로, 홀드해도 아이템이 유지되도록 미리 저장해 둡니다.
                    boolean keepDouble = doubleActive, keepFill = fillActive;
                    spawn(held == Tetrominoes.NoShape ? null : held);
                    held = old;
                    holdUsed = true;
                    doubleActive = keepDouble;
                    fillActive = keepFill;
                    lastEvent = "hold";
                    record();
                    return true;
                }
            case "double":
                if (doubleItems == 0 || doubleActive) return false;
                doubleItems--;
                doubleActive = true;
                message = "이 블록이 들어간 줄을 지우면 점수 2배";
                lastEvent = "item";
                record();
                return true;
            case "fill":
                if (fillItems == 0 || fillActive) return false;
                fillItems--;
                fillActive = true;
                message = "이 블록을 놓으면 주변 빈칸 " + FILL_CELLS + "칸을 채웁니다";
                lastEvent = "item";
                record();
                return true;
            case "bomb":
                return bomb(targetX, targetY);
            default:
                return false;
        }
    }

    /**
     * 채우기 아이템: 방금 고정한 블록의 주변(좌우 1칸, 위 1칸, 아래 2칸까지) 빈칸을 아래쪽부터 최대 4칸 채웁니다. 바로 아래가 막혀 있는 칸만 채우므로 공중에 뜬
     * 칸은 생기지 않습니다.
     *
     * @return 실제로 채운 칸 수
     */
    private int fillAround() {
        List<int[]> candidates = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            int px = x + piece.x(i), py = y - piece.y(i);
            for (int dy = -1; dy <= 2; dy++)
                for (int dx = -1; dx <= 1; dx++) {
                    int col = px + dx, row = py + dy;
                    if (col < 0
                            || col >= WIDTH
                            || row < 2
                            || row >= HEIGHT
                            || board[row][col] != ' ') continue;
                    boolean seen = false;
                    for (int[] c : candidates) if (c[0] == row && c[1] == col) seen = true;
                    if (!seen)
                        candidates.add(
                                new int[] {
                                    row, col, Math.abs(dx) + Math.abs(dy)
                                }); // {행, 열, 블록과의 거리}
                }
        }
        // 아래 행부터, 같은 행이면 블록에 가까운 칸부터 채웁니다.
        candidates.sort(
                (a, b) -> a[0] != b[0] ? Integer.compare(b[0], a[0]) : Integer.compare(a[2], b[2]));
        int filled = 0;
        for (int[] c : candidates) {
            if (filled >= FILL_CELLS) break;
            int row = c[0], col = c[1];
            // 맨 아래 줄이거나 바로 아래에 받침이 있을 때만 채웁니다.
            if (row == HEIGHT - 1 || board[row + 1][col] != ' ') {
                board[row][col] = 'F';
                filled++;
            }
        }
        return filled;
    }

    /**
     * 폭탄 아이템: (targetX, targetY)를 중심으로 3×3 칸을 지웁니다. 지운 칸당 25점입니다. 범위 안에 블록이 하나도 없으면 사용하지 않고 아이템도 줄지
     * 않습니다.
     *
     * @return 폭탄을 실제로 사용했으면 true
     */
    private boolean bomb(int targetX, int targetY) {
        if (bombItems == 0 || targetX < 0 || targetX >= WIDTH || targetY < 0 || targetY >= HEIGHT)
            return false;
        int removed = 0;
        // 먼저 3×3 범위 안의 블록 수를 셉니다.
        for (int row = Math.max(0, targetY - 1); row <= Math.min(HEIGHT - 1, targetY + 1); row++)
            for (int col = Math.max(0, targetX - 1); col <= Math.min(WIDTH - 1, targetX + 1); col++)
                if (board[row][col] != ' ') removed++;
        if (removed == 0) {
            message = "폭탄은 블록이 있는 곳에 놓으세요";
            return false;
        }
        bombItems--;
        for (int row = Math.max(0, targetY - 1); row <= Math.min(HEIGHT - 1, targetY + 1); row++)
            for (int col = Math.max(0, targetX - 1); col <= Math.min(WIDTH - 1, targetX + 1); col++)
                board[row][col] = ' ';
        bombCells += removed;
        score += removed * 25;
        message = "폭탄 " + removed + "칸 제거";
        lastEvent = "bomb";
        checkMission();
        record();
        return true;
    }

    /**
     * 현재 블록을 보드에 고정하고, 그 결과를 모두 처리합니다. 순서: 보드에 새기기 → T-Spin 판정 → 채우기 아이템 → 줄 제거·점수 → 공격 계산·방해 줄 상쇄
     * → 남은 방해 줄 추가 → 다음 블록 내보내기.
     */
    private void lock() {
        char symbol = symbol(piece.getShape());
        // 2배 아이템이 켜져 있으면 소문자로 새겨서, 나중에 줄을 지울 때 2배 블록인지 알 수 있게 합니다.
        for (int i = 0; i < 4; i++)
            board[y - piece.y(i)][x + piece.x(i)] =
                    doubleActive ? Character.toLowerCase(symbol) : symbol;
        pieces++;
        // T-Spin: T 블록이고, 마지막 동작이 회전이며, 중심의 네 모서리 중 3곳 이상이 막혀 있어야 합니다.
        boolean spin =
                piece.getShape() == Tetrominoes.TShape && lastRotation && tSpinCorners() >= 3;
        int filled = fillActive ? fillAround() : 0;
        fillActive = false;
        int cleared = clearLines(spin);
        if (filled > 0) message = filled + "칸 채움" + (cleared > 0 ? " · " + message : "");
        lastRotation = false;
        // 공격 줄 수 = (지운 줄 - 1), 콤보가 3 이상이면 1줄 추가
        int attack = Math.max(0, cleared - 1) + (combo >= 3 && cleared > 0 ? 1 : 0);
        // 받을 방해 줄이 있으면 내 공격으로 먼저 상쇄하고, 남은 공격만 상대에게 보냅니다.
        int cancelled = Math.min(attack, pending);
        pending -= cancelled;
        outgoing += attack - cancelled;
        if (pending > 0) addGarbage(pending); // 상쇄하고 남은 방해 줄은 지금 보드 아래에 들어옵니다.
        holdUsed = false;
        // T-Spin 연습은 블록 하나로 성공해야 하므로, 고정했는데 미션 완료가 아니면 실패입니다.
        if (mode.equals("spin_practice") && !completed && !dead) {
            dead = true;
            message = "T-Spin Double 실패 · 재도전하세요";
        }
        if (!dead && !completed) spawn(null);
        if (lastEvent.isEmpty()) lastEvent = cleared > 0 ? "clear" : filled > 0 ? "item" : "lock";
        record();
    }

    /** T 블록 중심의 대각선 네 모서리 중 막힌 곳(블록 또는 보드 밖)의 수를 셉니다. */
    private int tSpinCorners() {
        int occupied = 0;
        for (int dy : new int[] {-1, 1})
            for (int dx : new int[] {-1, 1}) {
                int cx = x + dx, cy = y + dy;
                if (cx < 0 || cx >= WIDTH || cy < 0 || cy >= HEIGHT || board[cy][cx] != ' ')
                    occupied++;
            }
        return occupied;
    }

    /**
     * 꽉 찬 줄을 지우고 점수, 콤보, 아이템 보충, 미션 달성을 처리합니다. 점수 = (기본 점수 100/300/500/800 + 콤보 보너스 50×(콤보-1)) × 레벨
     * + T-Spin 보너스, 지운 줄에 2배 블록이 있었으면 전체를 2배로 합니다.
     *
     * @param spin 이번 고정이 T-Spin인지
     * @return 지운 줄 수
     */
    private int clearLines(boolean spin) {
        // read는 아래에서 위로 모든 행을 읽고, 꽉 차지 않은 행만 write 위치에 복사해 아래로 당깁니다.
        int write = HEIGHT - 1, count = 0;
        boolean bonusBlockCleared = false;
        for (int read = HEIGHT - 1; read >= 0; read--) {
            boolean full = true;
            for (char cell : board[read])
                if (cell == ' ') {
                    full = false;
                    break;
                }
            if (full) {
                count++;
                for (char cell : board[read])
                    if (Character.isLowerCase(cell)) bonusBlockCleared = true; // 2배 블록 포함 여부
            } else board[write--] = board[read].clone();
        }
        // 지운 줄 수만큼 위쪽에 빈 줄을 채웁니다.
        while (write >= 0) {
            board[write] = new char[WIDTH];
            java.util.Arrays.fill(board[write--], ' ');
        }
        if (count > 0) {
            int previousLines = lines;
            lines += count;
            combo++;
            maxCombo = Math.max(combo, maxCombo);
            int[] base = {0, 100, 300, 500, 800}; // 1~4줄 기본 점수
            int earned = (base[Math.min(count, 4)] + Math.max(0, combo - 1) * 50) * level();
            int spinBonus = spin ? 400 * count * level() : 0; // T-Spin 보너스: 지운 줄당 400 × 레벨
            int total = (earned + spinBonus) * (bonusBlockCleared ? 2 : 1);
            score += total;
            message =
                    (spin ? "T-Spin · " : "")
                            + count
                            + "줄 제거 +"
                            + total
                            + (bonusBlockCleared ? " (2배)" : "");
            // 누적 3줄마다 아이템 하나 보충: 폭탄 → 채우기 → 2배 순서, 종류별 최대 3개
            for (int milestone = previousLines / 3 + 1; milestone <= lines / 3; milestone++) {
                switch (milestone % 3) {
                    case 0:
                        doubleItems = Math.min(3, doubleItems + 1);
                        break;
                    case 1:
                        bombItems = Math.min(3, bombItems + 1);
                        break;
                    default:
                        fillItems = Math.min(3, fillItems + 1);
                }
            }
        } else {
            combo = 0; // 줄을 못 지우면 콤보가 끊깁니다.
            // 줄을 지우지 않은 T-Spin도 100 × 레벨 점수를 줍니다.
            if (spin) {
                score += 100 * level();
                message = "T-Spin +" + 100 * level();
            }
        }
        if (spin) {
            tSpins++;
            spinLines = Math.max(spinLines, count);
        }
        checkMission();
        return count;
    }

    /**
     * 보드 아래에 방해 줄을 넣습니다. 한 번 고정할 때 최대 8줄까지만 넣고, 나머지는 다음 고정 때까지 대기합니다. 방해 줄은 모두 같은 열에 구멍 하나가 뚫려
     * 있습니다.
     */
    private void addGarbage(int amount) {
        int count = Math.min(amount, MAX_GARBAGE_PER_LOCK), hole = random.nextInt(WIDTH);
        // 위로 밀려 나갈 맨 위 줄들에 블록이 있으면 넘쳐서 게임 오버입니다.
        for (int row = 0; row < count; row++)
            for (char cell : board[row])
                if (cell != ' ') {
                    dead = true;
                    message = "공격으로 게임 오버";
                    return;
                }
        // 기존 블록을 count줄만큼 위로 올립니다.
        for (int row = 0; row < HEIGHT - count; row++) board[row] = board[row + count].clone();
        // 비워진 아래쪽 줄을 구멍 하나 있는 방해 줄('G')로 채웁니다.
        for (int row = HEIGHT - count; row < HEIGHT; row++) {
            board[row] = new char[WIDTH];
            java.util.Arrays.fill(board[row], 'G');
            board[row][hole] = ' ';
        }
        pending -= count;
    }

    /**
     * 미션 모드의 성공 조건을 검사합니다. sprint: 10줄 제거, bomb: 폭탄으로 8칸 제거, score: 3,000점, spin_practice: T-Spin으로
     * 2줄 제거
     */
    private void checkMission() {
        if (completed) return;
        if (mode.equals("sprint") && lines >= 10
                || mode.equals("bomb") && bombCells >= 8
                || mode.equals("score") && score >= 3000
                || mode.equals("spin_practice") && spinLines >= 2) {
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
        if (dead || paused || completed) return;
        elapsed += seconds;
        if (weatherEnabled) {
            if (!weather.isEmpty() && elapsed >= weatherUntil) weather = ""; // 날씨 지속 시간이 끝나면 해제
            if (elapsed >= nextWeather) {
                // 강풍, 지진, 정전 중 하나를 무작위로 고릅니다. 지진은 2초, 나머지는 7초 동안 지속되고,
                // 다음 날씨는 25~38초 뒤에 일어납니다.
                weather = new String[] {"wind", "quake", "blackout"}[random.nextInt(3)];
                weatherUntil = elapsed + (weather.equals("quake") ? 2 : 7);
                nextWeather = elapsed + 25 + random.nextInt(14);
                lastEvent = "weather";
                if (weather.equals("quake")) quake();
                record();
            }
            // 강풍: 초당 평균 2번 정도 블록을 왼쪽이나 오른쪽으로 한 칸 밉니다. (AI 블록은 제외)
            if (weather.equals("wind") && !aiControlled && random.nextDouble() < seconds * 2)
                if (move(piece, x + (random.nextBoolean() ? 1 : -1), y)) lastRotation = false;
        }
        // AI는 자기 속도에 맞춰 직접 블록을 놓습니다. AI 블록은 고정된 aiFall 속도로만(설정된 경우) 내려오므로,
        // 레벨이 높아도 aiStep()이 목표 위치로 옮기기 전에 고정되는 일이 없습니다.
        // T-Spin 연습 모드에는 중력이 없습니다.
        if ((!aiControlled || aiFall > 0) && !mode.equals("spin_practice")) {
            if (fits(piece, x, y + 1)) {
                // 아래가 비어 있으면 중력 시간을 누적하고, 한 칸 간격(step)이 지날 때마다 한 칸씩 내립니다.
                groundTime = 0;
                gravity += seconds;
                double step = aiControlled ? aiFall : interval();
                while (gravity >= step) {
                    gravity -= step;
                    if (!move(piece, x, y + 1)) break;
                    lastRotation = false;
                }
            } else {
                // 바닥에 닿아 있으면 고정 지연(0.5초)이 지난 뒤 고정합니다. 그 사이에 옆으로 밀어 넣을 수 있습니다.
                gravity = 0;
                groundTime += seconds;
                if (groundTime >= LOCK_DELAY) lock();
            }
        }
        // 미션 모드는 제한 시간이 지나면 실패로 끝납니다.
        double limit = timeLimit();
        if (limit > 0 && elapsed >= limit && !completed && !dead) {
            dead = true;
            message = "시간 종료 · 미션 실패";
            record();
        }
    }

    /** 모드별 제한 시간(초)을 돌려줍니다. sprint 120초, bomb·score 180초, 나머지는 0(제한 없음)입니다. */
    private double timeLimit() {
        return mode.equals("sprint") ? 120 : mode.equals("bomb") || mode.equals("score") ? 180 : 0;
    }

    /** 지진 이벤트: 쌓인 블록 중 무작위로 최대 5칸을 옆으로 한 칸 밀고, 밀린 칸은 새 열에서 아래가 빌 때까지 떨어져 내려앉습니다. */
    private void quake() {
        // 맨 위 3줄(블록이 나타나는 영역)을 제외한 모든 블록 칸을 모아 섞습니다.
        List<int[]> occupied = new ArrayList<>();
        for (int row = 3; row < HEIGHT; row++)
            for (int col = 0; col < WIDTH; col++)
                if (board[row][col] != ' ') occupied.add(new int[] {row, col});
        Collections.shuffle(occupied, random);
        int moved = 0;
        for (int[] cell : occupied) {
            if (moved >= 5) break;
            int row = cell[0], col = cell[1], direction = random.nextBoolean() ? 1 : -1;
            // 무작위 방향으로 먼저 시도하고, 막혀 있으면 반대 방향으로 시도합니다.
            for (int step : new int[] {direction, -direction}) {
                int dest = col + step;
                if (dest < 0
                        || dest >= WIDTH
                        || board[row][col] == ' '
                        || board[row][dest] != ' '
                        || activeAt(dest, row)) continue;
                board[row][dest] = board[row][col];
                board[row][col] = ' ';
                moved++;
                int r = row;
                // 옮긴 칸 아래가 비어 있으면 받침을 만날 때까지 떨어뜨립니다.
                while (r + 1 < HEIGHT && board[r + 1][dest] == ' ' && !activeAt(dest, r + 1)) {
                    board[r + 1][dest] = board[r][dest];
                    board[r][dest] = ' ';
                    r++;
                }
                break;
            }
        }
        message = "지진! 블록 " + moved + "칸 이동";
    }

    /** 상대에게 받은 방해 줄을 대기열(pending)에 더합니다. 최대 12줄까지 쌓입니다. 실제로는 다음 고정 때 들어옵니다. */
    public synchronized void incoming(int amount) {
        pending = Math.min(12, pending + Math.max(0, amount));
    }

    /** 상대에게 보낼 공격 줄 수를 꺼내고 0으로 비웁니다. 게임 루프나 서버가 상대에게 전달합니다. */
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

    /** AI가 조종하는 게임인지 설정합니다. AI 게임은 강풍의 영향을 받지 않고 중력도 aiFall을 따릅니다. */
    public synchronized void setAiControlled(boolean value) {
        aiControlled = value;
    }

    /** aiStep()이 블록을 옮기는 동안 AI 블록이 한 칸 내려오는 데 걸리는 시간(초)입니다. 0(기본값)이면 내려오지 않습니다. */
    public synchronized void setAiFall(double secondsPerRow) {
        aiFall = secondsPerRow;
    }

    /** 기권 처리합니다(온라인에서 방을 나가거나 연결이 끊긴 경우). */
    public synchronized void forfeit() {
        if (dead) return;
        dead = true;
        message = "경기 포기";
        record();
    }

    /** 현재 레벨(1~20). 점수에 레벨이 곱해지므로 레벨 기준 점수도 제곱으로 커집니다: 250, 1000, 2250, 4000 ... */
    public synchronized int level() {
        return Math.min(20, 1 + (int) Math.sqrt(score / 250.0));
    }

    /** 중력으로 한 칸 내려오는 간격(초). 0.8초에서 레벨마다 0.85배씩 줄고, 최소 0.05초입니다. */
    public synchronized double interval() {
        return Math.max(.05, .8 * Math.pow(.85, level() - 1));
    }

    /** 마지막 action()/tick()에서 일어난 이벤트 이름 (효과음 선택용, 없으면 빈 문자열) */
    public synchronized String lastEvent() {
        return lastEvent;
    }

    /** 지금까지 기록한 리플레이 프레임의 복사본을 돌려줍니다. */
    public synchronized List<GameSnapshot> history() {
        return new ArrayList<>(history);
    }

    /** 게임이 끝났을 때 결과 문구를 담은 마지막 프레임을 리플레이에 추가합니다. */
    public synchronized void finishRecording(String result) {
        GameSnapshot finalFrame = snapshot();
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
        StringBuilder cells = new StringBuilder(HEIGHT * WIDTH);
        int occupied = 0; // 블록이 하나라도 있는 줄 수 (대전 판정값 계산용)
        for (int row = 0; row < HEIGHT; row++) {
            boolean any = false;
            for (int col = 0; col < WIDTH; col++) {
                cells.append(board[row][col]);
                if (board[row][col] != ' ') any = true;
            }
            if (any) occupied++;
        }
        s.board = cells.toString();
        s.active = coordinates(piece, x, y);
        // 고스트: 지금 떨어뜨리면 착지할 위치
        int ghostY = y;
        while (fits(piece, x, ghostY + 1)) ghostY++;
        s.ghost = coordinates(piece, x, ghostY);
        StringBuilder preview = new StringBuilder();
        if (!weather.equals("blackout"))
            for (Tetrominoes kind : next) preview.append(symbol(kind)); // 정전 중에는 다음 블록을 숨깁니다.
        s.next = preview.toString();
        s.hold = held == Tetrominoes.NoShape ? "" : String.valueOf(symbol(held));
        s.weather = weather;
        s.message = message;
        s.mode = mode;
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
        s.elapsed = (int) elapsed;
        s.limit = (int) timeLimit();
        s.dead = dead;
        s.paused = paused;
        s.completed = completed;
        s.doubleActive = doubleActive;
        s.fillActive = fillActive;
        return s;
    }

    /** 블록 칸 4개의 보드 좌표를 "열:행:종류;" 형식으로 이어 붙인 문자열로 만듭니다. */
    private String coordinates(Shape shape, int cx, int cy) {
        StringBuilder result = new StringBuilder();
        char kind = symbol(shape.getShape());
        for (int i = 0; i < 4; i++)
            result.append(cx + shape.x(i))
                    .append(':')
                    .append(cy - shape.y(i))
                    .append(':')
                    .append(kind)
                    .append(';');
        return result.toString();
    }

    /** 블록 종류를 보드에 저장할 한 글자로 바꿉니다. LShape는 화면에서 발이 왼쪽을 향하므로 J, MirroredLShape는 오른쪽을 향하므로 L입니다. */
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
        if (history.size() <= HISTORY_LIMIT) return;
        List<GameSnapshot> thinned = new ArrayList<>(history.size() / 2 + 1);
        for (int i = 0; i < history.size() - 1; i += 2) thinned.add(history.get(i));
        thinned.add(history.get(history.size() - 1));
        history = thinned;
    }

    // ===================== AI =====================

    /** AI가 검토하는 후보 배치 하나: 블록 모양과 위치, 놓은 뒤의 보드, 그 보드의 평가 점수 */
    private static final class Placement {
        Shape shape;
        int x, y, turns; // turns = 처음 나온 방향에서 rotateRight()를 몇 번 했는지
        char[][] board; // 이 위치에 놓고 줄까지 지운 뒤의 보드
        double quality; // 평가 점수 (높을수록 좋음)
    }

    /** fits()와 같은 검사를 임의의 보드(cells)에 대해 합니다. AI가 가상 보드에서 시뮬레이션할 때 씁니다. */
    private static boolean fitsOn(char[][] cells, Shape shape, int x, int y) {
        for (int i = 0; i < 4; i++) {
            int cx = x + shape.x(i), cy = y - shape.y(i);
            if (cx < 0 || cx >= WIDTH || cy < 0 || cy >= HEIGHT || cells[cy][cx] != ' ')
                return false;
        }
        return true;
    }

    /**
     * 블록 kind를 놓을 수 있는 모든 경우(회전 4방향 × 모든 열)를 떨어뜨려 보고, 각 결과를 평가합니다.
     *
     * @return 평가 점수가 높은 순으로 정렬한 후보 목록
     */
    private static List<Placement> placements(char[][] cells, Tetrominoes kind) {
        List<Placement> results = new ArrayList<>();
        Shape rotation = new Shape();
        rotation.setShape(kind);
        for (int turn = 0;
                turn < (kind == Tetrominoes.SquareShape ? 1 : 4);
                turn++) { // O 블록은 회전해도 같으므로 1방향만
            if (turn > 0) rotation = rotation.rotateRight();
            for (int col = -2; col < WIDTH + 2; col++) { // 블록 기준점이 보드 밖에 있어도 칸이 안에 들어갈 수 있어 넓게 봅니다.
                int row = 2;
                if (!fitsOn(cells, rotation, col, row)) continue;
                while (fitsOn(cells, rotation, col, row + 1)) row++; // 하드 드롭처럼 끝까지 내립니다.
                // 보드를 복사해 블록을 놓고, 꽉 찬 줄을 지운 결과 보드를 만듭니다.
                Placement p = new Placement();
                p.shape = rotation;
                p.x = col;
                p.y = row;
                p.turns = turn;
                p.board = new char[HEIGHT][WIDTH];
                for (int i = 0; i < HEIGHT; i++) p.board[i] = cells[i].clone();
                for (int i = 0; i < 4; i++) p.board[row - rotation.y(i)][col + rotation.x(i)] = 'A';
                int write = HEIGHT - 1, cleared = 0;
                for (int read = HEIGHT - 1; read >= 0; read--) {
                    boolean full = true;
                    for (char c : p.board[read])
                        if (c == ' ') {
                            full = false;
                            break;
                        }
                    if (full) cleared++;
                    else p.board[write--] = p.board[read].clone();
                }
                while (write >= 0) {
                    p.board[write] = new char[WIDTH];
                    java.util.Arrays.fill(p.board[write--], ' ');
                }
                p.quality = cleared * 9 + boardQuality(p.board); // 지운 줄당 +9점에 보드 모양 평가를 더합니다.
                results.add(p);
            }
        }
        results.sort((a, b) -> Double.compare(b.quality, a.quality));
        return results;
    }

    /**
     * AI 평가 함수: 보드 모양이 얼마나 좋은지 점수로 매깁니다(0에 가까울수록 좋음, 항상 0 이하). 벌점: 구멍 1개당 4, 열 높이 합 × 0.33, 이웃 열 높이
     * 차이 합(울퉁불퉁함) × 0.5, 가장 높은 열이 12칸을 넘으면 넘은 칸당 2.
     */
    private static double boardQuality(char[][] cells) {
        int holes = 0, heightSum = 0, roughness = 0, previous = 0, maxHeight = 0;
        // 열마다 가장 위 블록의 높이와, 그 아래에 있는 빈칸(구멍) 수를 셉니다.
        for (int col = 0; col < WIDTH; col++) {
            int top = HEIGHT;
            boolean seen = false;
            for (int row = 0; row < HEIGHT; row++) {
                if (cells[row][col] != ' ') {
                    if (!seen) top = row;
                    seen = true;
                } else if (seen) holes++;
            }
            int height = HEIGHT - top;
            heightSum += height;
            maxHeight = Math.max(maxHeight, height);
            if (col > 0) roughness += Math.abs(height - previous);
            previous = height;
        }
        return -holes * 4 - heightSum * .33 - roughness * .5 - Math.max(0, maxHeight - 12) * 2;
    }

    /** AI가 고른 최종 계획: 놓을 위치와, 다음 블록까지 고려한 총점 */
    private static final class Plan {
        Placement placement;
        double value;
    }

    /**
     * 블록 {@code kind}의 상위 6개 후보마다, 다음 블록 {@code look}을 가장 잘 놓았을 때의 점수까지 더해 최선을 고릅니다. (한 수 앞을 내다보는 빔
     * 서치. look이 null이면 현재 블록만 봅니다.)
     *
     * @return 가장 좋은 계획, 놓을 블록이 없으면 null
     */
    private static Plan plan(char[][] cells, Tetrominoes kind, Tetrominoes look) {
        if (kind == null || kind == Tetrominoes.NoShape) return null;
        List<Placement> options = placements(cells, kind);
        Plan best = null;
        for (int i = 0; i < Math.min(6, options.size()); i++) {
            Placement option = options.get(i);
            double value = option.quality;
            if (look != null) {
                List<Placement> future = placements(option.board, look);
                // 다음 블록을 놓을 자리가 없으면 큰 벌점, 있으면 최선 점수의 70%를 더합니다.
                value += future.isEmpty() ? -10000 : .7 * future.get(0).quality;
            }
            if (best == null || value > best.value) {
                best = new Plan();
                best.placement = option;
                best.value = value;
            }
        }
        return best;
    }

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
        if (dead || completed || paused) return;
        aiTarget = null;
        Plan current = aiPlan(lookahead, useHold);
        if (current == null) return;
        piece = current.placement.shape;
        x = current.placement.x;
        y = current.placement.y;
        lastRotation = false;
        lock();
    }

    /**
     * AI가 사람처럼 한 번 호출에 입력 하나씩 조작합니다. 오프라인 AI 대전에서 일정한 박자로 부릅니다. 첫 호출에서 목표 위치를 정하고(더 나으면 먼저 홀드), 이후
     * 호출마다 회전 → 좌우 한 칸 이동 → 하드 드롭 순으로 진행합니다.
     *
     * @return 블록이 고정되었으면 true
     */
    public synchronized boolean aiStep() {
        if (dead || completed || paused) return false;
        if (aiTarget == null) {
            Plan plan = aiPlan(true, true);
            if (plan == null) return true;
            aiTarget = plan.placement;
            // 오른쪽으로 세 번 도는 것은 왼쪽으로 한 번 도는 것과 같습니다.
            aiTurns = aiTarget.turns == 3 ? -1 : aiTarget.turns;
            return false;
        }
        // 이번에 할 입력: 남은 회전이 있으면 회전, 없으면 목표 열 쪽으로 이동, 목표 열에 도착하면 드롭
        String input =
                aiTurns > 0
                        ? "ccw"
                        : aiTurns < 0
                                ? "cw"
                                : x < aiTarget.x ? "right" : x > aiTarget.x ? "left" : "drop";
        if (input.equals("drop")) {
            aiTarget = null;
            return action("drop", -1, -1);
        }
        if (action(input, -1, -1)) {
            aiTurns -= Integer.signum(aiTurns);
            return false;
        }
        // 길이 막혔으면(쌓인 블록이 너무 높아 회전·이동이 안 되거나, 지진으로 보드가 바뀐 경우) 사람처럼
        // 블록을 쌓인 블록을 뚫고 목표 위치로 옮기지 않고, 지금 자리에서 그대로 떨어뜨립니다.
        aiTarget = null;
        return action("drop", -1, -1);
    }

    /**
     * 가장 좋은 배치를 고릅니다. 홀드한 블록(또는 다음 블록)이 더 잘 맞으면 실제로 홀드를 먼저 합니다.
     *
     * @return 선택한 계획, AI가 더 놓을 곳이 없어 탈락하면 null
     */
    private Plan aiPlan(boolean lookahead, boolean useHold) {
        // 정전 중에는 다음 블록이 안 보이므로 AI도 내다보지 않습니다(공정성).
        boolean blind = weather.equals("blackout") || !lookahead;
        Tetrominoes[] queue = next.toArray(new Tetrominoes[0]);
        Plan current = plan(board, piece.getShape(), blind ? null : queue[0]);
        // 홀드했을 때의 계획: 홀드 칸이 비어 있으면 다음 블록이 나오고, 차 있으면 홀드한 블록이 나옵니다.
        Plan swapped = null;
        if (useHold && !holdUsed && (held != Tetrominoes.NoShape || !blind))
            swapped =
                    held != Tetrominoes.NoShape
                            ? plan(board, held, blind ? null : queue[0])
                            : plan(board, queue[0], queue[1]);
        // 홀드 쪽이 0.5점 넘게 더 좋을 때만 홀드합니다(사소한 차이로 홀드를 남발하지 않도록).
        if (swapped != null && (current == null || swapped.value > current.value + .5)) {
            Tetrominoes old = piece.getShape();
            spawn(held == Tetrominoes.NoShape ? null : held);
            held = old;
            holdUsed = true;
            if (dead) {
                record();
                return null;
            }
            current = swapped;
            record();
        }
        if (current == null) {
            dead = true;
            message = "AI 게임 오버";
            record();
            return null;
        }
        return current;
    }
}
