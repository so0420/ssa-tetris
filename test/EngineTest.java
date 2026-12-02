package kr.ac.jbnu.se.tetris;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashSet;

/**
 * {@link GameEngine}의 규칙 테스트입니다. 다시 고장 나기 쉬운 규칙(7-bag, 홀드, 아이템, 회전, T-Spin, 방해 줄, 미션, 고정 지연, 점수 계산,
 * AI, 조작·모드 enum)을 차례로 확인합니다. 화면이나 네트워크 없이 엔진만 직접 돌리므로 빠르고, 같은 시드를 쓰므로 결과가 항상 같습니다.
 *
 * <p>실행: {@code java -ea -cp build/classes:out kr.ac.jbnu.se.tetris.EngineTest} (README의 검증 절차).
 * 검사는 자바의 assert가 아니라 {@link #check}가 직접 AssertionError를 던지므로 -ea가 없어도 실패를 잡습니다. 첫 실패에서 메시지와 함께
 * 멈추고, 모두 통과하면 "EngineTest OK"를 출력합니다. 엔진 내부 상태(블록 위치, 보드 배열, 고정 지연 카운터 등)는 리플렉션으로 직접 읽고 바꿉니다. 테스트
 * 클래스가 같은 패키지에 있으므로 package-private 메서드(scoreFor, aiMove(boolean, boolean) 등)는 바로 부릅니다.
 */
public final class EngineTest {
    /**
     * 조건이 거짓이면 테스트를 실패시킵니다.
     *
     * @param condition 참이어야 하는 조건
     * @param message 실패했을 때 보여 줄 설명 (무엇이 깨졌는지와 실제 값)
     * @throws AssertionError condition이 false일 때
     */
    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    /**
     * GameEngine의 private 필드를 읽고 쓸 수 있게 꺼냅니다.
     *
     * @param name 필드 이름 (예: "board", "piece", "lockResets")
     * @return 접근이 허용된 Field
     * @throws Exception 그런 이름의 필드가 없을 때 (엔진 필드 이름이 바뀌면 여기서 바로 실패)
     */
    private static Field field(String name) throws Exception {
        Field f = GameEngine.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    /**
     * 회전하지 않은 기본 방향의 블록을 새로 만듭니다.
     *
     * @param kind 블록 종류
     * @return 새 Shape
     */
    private static Shape piece(Tetrominoes kind) {
        Shape s = new Shape();
        s.setShape(kind);
        return s;
    }

    /**
     * 게임의 현재 블록을 원하는 종류와 위치로 바꿔 놓습니다. 블록 순서를 기다리지 않고 원하는 상황을 바로 만들기 위해서이며, 겹침 검사는 하지 않습니다.
     *
     * @param game 바꿀 게임
     * @param kind 놓을 블록 종류 (기본 방향)
     * @param x 블록 기준 칸의 열
     * @param y 블록 기준 칸의 행 (Shape 좌표의 y가 +1인 칸은 화면에서 이 행보다 한 줄 위)
     */
    private static void place(GameEngine game, Tetrominoes kind, int x, int y) throws Exception {
        field("piece").set(game, piece(kind));
        field("x").setInt(game, x);
        field("y").setInt(game, y);
    }

    /**
     * 스냅샷의 active 문자열("열:행:종류;" 목록)에서 현재 블록의 가장 아래 칸의 행 번호를 구합니다.
     *
     * @return 가장 아래 칸의 행 (블록이 없으면 -1)
     */
    private static int lowestRow(GameEngine game) {
        int lowest = -1;
        for (String cell : game.snapshot().active.split(";")) {
            // split 결과의 빈 조각은 건너뛰고, "열:행:종류"의 가운데(행)만 비교
            if (!cell.isEmpty()) {
                lowest = Math.max(lowest, Integer.parseInt(cell.split(":")[1]));
            }
        }
        return lowest;
    }

    /**
     * 빈 보드에서 블록 하나를 0.05초 단위로 떨어뜨리면서 keys를 every초마다 차례로 입력합니다. 블록이 바닥 줄에 처음 닿은 때부터 고정될 때까지 걸린
     * 시간(초)을 돌려주고, 120초 안에 고정되지 않으면 -1을 돌려줍니다.
     *
     * @param kind 떨어뜨릴 블록
     * @param keys 차례로 되풀이할 조작 문자열 (빈 배열이면 아무 입력도 하지 않음)
     * @param every 입력 간격(초)
     */
    private static double secondsToLock(Tetrominoes kind, String[] keys, double every)
            throws Exception {
        GameEngine game = new GameEngine("solo", 1L, false);
        place(game, kind, 5, 2);
        double time = 0;
        double sinceInput = 0;
        double firstTouch = -1;
        int presses = 0;
        while (time < 120) {
            game.tick(.05);
            time += .05;
            sinceInput += .05;
            // 놓은 블록 수가 0보다 커지면 고정된 것
            if (game.snapshot().pieces > 0) {
                return time - firstTouch;
            }
            // 처음으로 맨 아래 줄(HEIGHT - 1)에 닿은 시각을 기록
            if (firstTouch < 0 && lowestRow(game) == GameEngine.HEIGHT - 1) {
                firstTouch = time;
            }
            // every초가 지났으면 다음 키 입력 (1e-9는 0.05를 더해 가며 생기는 부동소수 오차 보정)
            if (keys.length > 0 && sinceInput >= every - 1e-9) {
                sinceInput = 0;
                game.action(keys[presses % keys.length], -1, -1);
                presses++;
            }
        }
        return -1;
    }

    /**
     * 매 tick 직전에, 블록이 바닥에 닿아 있으면(현재 위치 = 착지 예상 위치) 뜰 때까지 최대 4번 회전해 띄웁니다. 고정을 미루려는 가장 끈질긴 입력을 흉내
     * 냅니다. 블록이 고정될 때까지 걸린 전체 시간(초)을 돌려주고, 200초 안에 고정되지 않으면 -1을 돌려줍니다.
     *
     * @param kind 떨어뜨릴 블록
     */
    private static double secondsToLockAgainstLifting(Tetrominoes kind) throws Exception {
        GameEngine game = new GameEngine("solo", 1L, false);
        place(game, kind, 5, 2);
        for (double time = 0; time < 200; time += .05) {
            // active와 ghost가 같으면 더 내려갈 수 없는 상태(바닥에 닿음) → 회전해서 띄워 봄
            for (int tries = 0; tries < 4; tries++) {
                GameSnapshot now = game.snapshot();
                if (!now.active.equals(now.ghost)) {
                    break;
                }
                game.action("cw", -1, -1);
            }
            game.tick(.05);
            if (game.snapshot().pieces > 0) {
                return time;
            }
        }
        return -1;
    }

    /**
     * 현재 블록을 바닥에서 띄워 고정 지연을 다시 센 횟수(private lockResets)를 읽습니다.
     *
     * @return 이번 블록이 쓴 고정 지연 재시작 횟수 (최대 15)
     */
    private static int lockResets(GameEngine game) throws Exception {
        return field("lockResets").getInt(game);
    }

    /**
     * 모든 엔진 테스트를 차례로 실행합니다. 하나라도 실패하면 AssertionError로 멈춥니다.
     *
     * @param args 쓰지 않음
     * @throws Exception 리플렉션 실패 (검사 실패는 AssertionError로 멈춤)
     */
    public static void main(String[] args) throws Exception {
        Field boardField = field("board"); // 보드 배열 char[행][열]을 직접 꾸미는 데 씀

        // 7-bag: 블록 7종이 한 가방에 한 번씩만 나와야 합니다.
        // 시작 직후 현재 블록 1개 + 미리 보기 5개 = 첫 가방의 6개, 여기에 draw()로 1개를 더 꺼내 7개를 모음
        GameEngine bagGame = new GameEngine("solo", 1234L, false);
        GameSnapshot initial = bagGame.snapshot();
        // active "x:y:종류;x:y:종류;..."를 ':'로 나눈 세 번째 조각("종류;x")의 첫 글자가 현재 블록 종류
        String first = initial.active.split(":")[2].substring(0, 1) + initial.next;
        Method draw = GameEngine.class.getDeclaredMethod("draw");
        draw.setAccessible(true);
        first += GameEngine.symbol((Tetrominoes) draw.invoke(bagGame));
        check(
                first.length() == 7
                        && new HashSet<>(first.chars().mapToObj(c -> (char) c).toList()).size()
                                == 7,
                "each bag contains seven unique pieces");
        // 이어서 꺼내는 7개(두 번째 가방)도 7종이 모두 달라야 함
        StringBuilder second = new StringBuilder();
        for (int i = 0; i < 7; i++) {
            second.append(GameEngine.symbol((Tetrominoes) draw.invoke(bagGame)));
        }
        check(
                new HashSet<>(second.chars().mapToObj(c -> (char) c).toList()).size() == 7,
                "next bag also contains seven unique pieces");
        // 날씨가 난수를 써도 블록 순서는 그대로여야 합니다(블록 순서 전용 난수 bagRandom을 따로 쓰기 때문).
        // 같은 시드로 날씨를 켠 게임과 끈 게임을 만들고, 켠 쪽만 30초 진행해 날씨를 일으킨 뒤 블록 28개(4가방)를 비교
        GameEngine weatherBag = new GameEngine("solo", 888L, true);
        GameEngine plainBag = new GameEngine("solo", 888L, false);
        weatherBag.tick(30);
        for (int i = 0; i < 28; i++) {
            check(
                    draw.invoke(weatherBag).equals(draw.invoke(plainBag)),
                    "weather random choices cannot change the piece sequence");
        }

        // 홀드, 홀드해도 유지되는 2배 아이템, 폭탄
        GameEngine game = new GameEngine("solo", 42L, false);
        // 홀드는 블록 하나당 한 번만 (고정해야 다시 쓸 수 있음)
        check(game.action("hold", -1, -1), "first hold works");
        check(!game.action("hold", -1, -1), "cannot hold twice before lock");
        game.action("drop", -1, -1);
        check(game.snapshot().pieces == 1, "hard drop locks a piece");
        // 2배 아이템을 켠 뒤 홀드해도 새로 나온 블록에 2배가 그대로 걸려 있어야 함
        check(
                game.action("double", -1, -1) && game.snapshot().doubleActive,
                "double item activates");
        check(
                game.action("hold", -1, -1) && game.snapshot().doubleActive,
                "double item survives hold");
        // 빈칸만 있는 곳(왼쪽 위 0열 0행)의 폭탄은 거절되고 아이템도 줄지 않아야 함
        check(!game.action("bomb", 0, 0), "bomb on empty cells is refused");
        check(game.snapshot().bomb == 1, "refused bomb keeps the item");
        // 5열 21행 주변 3×3에는 방금 떨어뜨린 블록이 있으므로 사용되고 개수가 1 → 0
        check(game.action("bomb", 5, 21), "bomb consumes a click that hits blocks");
        check(game.snapshot().bomb == 0, "bomb inventory decreases");

        // 회전 방향: cw는 서 있는 T(돌기가 위)를 화면에서 시계 방향으로 돌려 돌기가 오른쪽을 향하게 합니다.
        // 회전 후 블록이 기준 칸의 오른쪽 칸(6:5)에는 있고 왼쪽 칸(4:5)에는 없어야 함
        GameEngine rotation = new GameEngine("solo", 3L, false);
        place(rotation, Tetrominoes.TShape, 5, 5);
        rotation.action("cw", -1, -1);
        String turned = rotation.snapshot().active;
        check(
                turned.contains("6:5:T") && !turned.contains("4:5:T"),
                "cw is clockwise on screen: " + turned);

        // 채우기: 켜 두면 다음에 고정하는 블록 주변의 받침 있는 빈칸을 채웁니다.
        // 아래 두 줄을 방해 줄로 채우고 구멍 3칸(21행 0열, 20행 0~1열)을 남김. 21행 1열은 2배 블록('t')
        GameEngine filler = new GameEngine("solo", 19L, false);
        char[][] cells = (char[][]) boardField.get(filler);
        java.util.Arrays.fill(cells[21], 'G');
        cells[21][0] = ' ';
        java.util.Arrays.fill(cells[20], 'G');
        cells[20][0] = ' ';
        cells[20][1] = ' ';
        cells[21][1] = 't';
        check(
                filler.action("fill", -1, -1) && filler.snapshot().fillActive,
                "fill arms for the current piece");
        place(
                filler,
                Tetrominoes.SquareShape,
                1,
                18); // O는 1~2열에 놓이고, 떨어뜨리면 2열 아래 방해 줄에 걸려 구멍 바로 위인 18~19행에 멈춤
        filler.action("drop", -1, -1);
        GameSnapshot filled = filler.snapshot();
        // 채운 칸('F')이 남아 있거나, 채운 덕분에 줄이 지워졌으면 채우기가 동작한 것
        check(
                filled.board.chars().filter(c -> c == 'F').count() > 0 || filled.lines > 0,
                "fill placed cells around the locked piece");
        check(!filled.fillActive && filled.fill == 0, "fill is consumed at lock");
        // 구멍이 채워져 두 줄이 지워지고, 지운 줄에 2배 블록('t')이 있었으므로 점수가 두 배(1줄 100점의 2배 이상)
        check(
                filled.lines >= 1 && filled.score >= 200,
                "filled line clears and the 2x block doubles it: " + filled.score);

        // 채우기 아이템을 켜는 것만으로는 콤보가 끊기지 않습니다(블록을 고정하지 않았으므로).
        // 고정했는데 줄을 지우지 못하면 다른 블록과 똑같이 콤보가 0이 되며, 그 경우는 여기서 확인하지 않음
        GameEngine comboKeep = new GameEngine("solo", 5L, false);
        field("combo").setInt(comboKeep, 2);
        comboKeep.action("fill", -1, -1);
        check(comboKeep.snapshot().combo == 2, "arming fill keeps the combo");

        // 방해 줄은 고정 한 번에 최대 8줄만 들어오고 나머지는 대기열에 남습니다.
        // 12줄(대기열 최대치)을 받고 블록 하나를 놓으면 8줄이 들어오고 4줄이 남아야 하며, 빈 보드라 넘치지 않음
        GameEngine attacked = new GameEngine("versus", 51L, false);
        attacked.incoming(12);
        attacked.action("drop", -1, -1);
        check(
                !attacked.isDead() && attacked.snapshot().pending == 4,
                "rows above eight per lock stay pending: " + attacked.snapshot().pending);

        // T-Spin: 세 모서리가 막힌 틈으로 회전해 넣으면 인정되고, 위에서 회전한 뒤 떨어뜨리면 인정되지 않습니다.
        // 맨 아래 줄은 5열만, 그 위 줄은 4~6열이 비고, 19행 6열이 막힌 T자 틈을 만듦
        GameEngine spin = new GameEngine("solo", 7L, false);
        char[][] spinBoard = (char[][]) boardField.get(spin);
        java.util.Arrays.fill(spinBoard[21], 'G');
        spinBoard[21][5] = ' ';
        java.util.Arrays.fill(spinBoard[20], 'G');
        spinBoard[20][4] = spinBoard[20][5] = spinBoard[20][6] = ' ';
        spinBoard[19][6] = 'G';
        place(spin, Tetrominoes.TShape, 5, 20);
        field("piece").set(spin, piece(Tetrominoes.TShape).rotateRight()); // 세운 T, 돌기가 왼쪽을 향함
        // ccw 회전으로 틈에 들어간 뒤 그 자리에서 드롭(이동 거리 0이라 마지막 동작은 여전히 회전)
        check(spin.action("ccw", -1, -1), "T piece rotates into corner setup");
        spin.action("drop", -1, -1);
        check(
                spin.snapshot().tSpins == 1 && spin.snapshot().score >= 100,
                "three-corner T-spin scores bonus");
        // 착지할 자리의 모서리를 막아 두어도, 맨 위에서 회전한 뒤 떨어뜨리면(드롭 거리 > 0) 마지막 동작이 회전이 아니므로 T-Spin이 아님
        GameEngine falseSpin = new GameEngine("solo", 7L, false);
        char[][] falseBoard = (char[][]) boardField.get(falseSpin);
        falseBoard[21][4] = 'G';
        falseBoard[21][6] = 'G';
        falseBoard[19][4] = 'G';
        falseBoard[19][6] = 'G';
        field("piece").set(falseSpin, piece(Tetrominoes.TShape));
        falseSpin.action("cw", -1, -1);
        falseSpin.action("drop", -1, -1);
        check(falseSpin.snapshot().tSpins == 0, "rotating at the top and dropping is not a T-spin");

        // T-Spin Double 훈련: T를 세우고, 소프트 드롭으로 끝까지 내리고, 한 번 더 회전한 뒤 드롭하면 성공
        GameEngine training = GameEngine.spinPractice();
        check(training.action("cw", -1, -1), "training T stands up");
        while (training.action("soft", -1, -1)) {} // 더 내려갈 수 없을 때까지 소프트 드롭
        check(training.action("cw", -1, -1), "training T turns into the slot");
        training.action("drop", -1, -1);
        check(
                training.isCompleted()
                        && training.snapshot().lines == 2
                        && training.snapshot().tSpins == 1,
                "T-spin training clears two rows and completes");
        // 회전 없이 바로 떨어뜨리면 훈련은 실패(탈락)로 끝나야 함
        GameEngine missed = GameEngine.spinPractice();
        missed.action("drop", -1, -1);
        check(
                missed.isDead() && !missed.isCompleted(),
                "dropping without the spin fails the training");

        // 미션: sprint는 120초 제한. 121초(0.05초 × 2420) 동안 돌리되, 블록이 쌓여 먼저 게임 오버되지 않도록
        // 매 tick 보드를 비워 시간 종료로만 끝나게 함
        GameEngine mission = new GameEngine("sprint", 8L, false);
        for (int i = 0; i < 2420 && !mission.isDead(); i++) {
            mission.tick(.05);
            char[][] b = (char[][]) boardField.get(mission);
            for (int row = 0; row < 22; row++) {
                java.util.Arrays.fill(b[row], ' ');
            }
        }
        check(
                mission.isDead() && mission.snapshot().message.startsWith("시간 종료"),
                "sprint ends at time limit");
        // 승부값 = 지운 줄 − 블록이 남은 줄, 그리고 properties → from 왕복 뒤에도 보드가 그대로인지
        GameSnapshot s = mission.snapshot();
        check(s.metric == s.lines - s.remainingRows, "result metric subtracts occupied rows");
        check(
                GameSnapshot.from(s.properties("g."), "g.").board.equals(s.board),
                "snapshot round trip");
        // score 미션(3,000점): 2,999점에서 소프트 드롭 1점을 얻는 순간 바로 성공해야 함
        GameEngine scoreMission = new GameEngine("score", 9L, false);
        field("score").setInt(scoreMission, 2999);
        scoreMission.action("soft", -1, -1);
        check(
                scoreMission.isCompleted(),
                "score mission completes the moment the score is reached");

        // 소프트 드롭은 바닥에 닿아도 바로 고정하지 않고, 고정 지연(0.5초)이 지나야 고정합니다.
        GameEngine soft = new GameEngine("solo", 10L, false);
        while (soft.action("soft", -1, -1)) {} // 바닥까지 소프트 드롭
        check(soft.snapshot().pieces == 0, "soft drop on the floor does not lock");
        soft.tick(.3); // 0.3초: 아직 지연 안
        check(soft.snapshot().pieces == 0, "still sliding inside the lock delay");
        soft.tick(.3); // 누적 0.6초 ≥ 0.5초 → 고정
        check(soft.snapshot().pieces == 1, "piece locks after the lock delay");

        // 레벨 곡선: 1에서 시작하고, 레벨 20(점수 250 × 19²)에서 중력이 가장 빠른 간격(최소 0.05초)이 됩니다.
        check(new GameEngine("solo", 1L, false).level() == 1, "level starts at 1");
        GameEngine fast = new GameEngine("solo", 1L, false);
        field("score").setInt(fast, 250 * 19 * 19);
        check(fast.level() == 20 && fast.interval() < .06, "level 20 is the fastest gravity");

        // J/L 글자는 화면에 보이는 모양과 맞아야 합니다(J는 발이 왼쪽, L은 발이 오른쪽).
        // LShape의 발 칸은 기준 칸의 왼쪽 아래(4:6)에 있으므로 'J'로 그려져야 함
        GameEngine jl = new GameEngine("solo", 11L, false);
        place(jl, Tetrominoes.LShape, 5, 5);
        check(
                jl.snapshot().active.contains("4:6:J"),
                "LShape draws as a J: " + jl.snapshot().active);

        // 줄 제거 점수: 기본 점수표, 콤보 보너스, T-Spin 보너스, 2배 블록
        // scoreFor(지운 줄, 콤보, 레벨, T-Spin, 2배) = ((기본 + 50 × (콤보 − 1)) × 레벨 + T-Spin 400 × 줄 × 레벨) ×
        // (2배면 2)
        check(
                GameEngine.scoreFor(1, 1, 1, false, false) == 100
                        && GameEngine.scoreFor(2, 1, 1, false, false) == 300
                        && GameEngine.scoreFor(3, 1, 1, false, false) == 500
                        && GameEngine.scoreFor(4, 1, 1, false, false) == 800,
                "1/2/3/4 lines at level 1 score 100/300/500/800");
        // (300 + 50 × 2) × 2 = 800
        check(
                GameEngine.scoreFor(2, 3, 2, false, false) == 800,
                "combo 3 adds 2 x 50 before the level multiplier");
        // 300 + 400 × 2 = 1100
        check(GameEngine.scoreFor(2, 1, 1, true, false) == 1100, "T-spin double adds 400 per line");
        // 100 × 2 = 200, (300 × 3 + 400 × 2 × 3) × 2 = 6600
        check(
                GameEngine.scoreFor(1, 1, 1, false, true) == 200
                        && GameEngine.scoreFor(2, 1, 3, true, true) == 6600,
                "a 2x block doubles the whole clear, T-spin bonus included");
        // 줄 없는 T-Spin은 100 × 레벨, 줄 없는 일반 고정은 0점
        check(
                GameEngine.scoreFor(0, 0, 3, true, false) == 300
                        && GameEngine.scoreFor(0, 0, 3, false, false) == 0,
                "a T-spin without lines scores 100 x level, nothing otherwise");

        // 고정 지연은 바닥에서 회전을 반복해도 끝없이 미룰 수 없습니다.
        // 입력이 없으면 바닥에 닿은 뒤 약 0.5초(tick 간격 0.05초 오차 허용)에 고정
        double untouched = secondsToLock(Tetrominoes.TShape, new String[0], 1);
        check(
                untouched > .44 && untouched < .61,
                "a piece with no input locks 0.5 s after landing: " + untouched);
        // 0.45초마다(고정 지연 0.5초보다 짧게) 회전해 계속 띄워도 재시작 허용 횟수(15번)를 다 쓰면 고정되어야 함
        double spinningLine = secondsToLock(Tetrominoes.LineShape, new String[] {"cw"}, .45);
        check(
                spinningLine >= 0 && spinningLine < 40,
                "I piece rotated every 0.45 s still locks: " + spinningLine);
        double wigglingT = secondsToLock(Tetrominoes.TShape, new String[] {"cw", "ccw"}, .45);
        check(
                wigglingT >= 0 && wigglingT < 40,
                "T piece alternating cw/ccw every 0.45 s still locks: " + wigglingT);

        // 모양이 다른 블록 4종으로, 매 tick 바닥에서 띄우는 가장 끈질긴 입력도 결국 고정되는지 확인
        for (Tetrominoes kind :
                new Tetrominoes[] {
                    Tetrominoes.TShape,
                    Tetrominoes.LineShape,
                    Tetrominoes.SShape,
                    Tetrominoes.LShape
                }) {
            double lifted = secondsToLockAgainstLifting(kind);
            check(
                    lifted >= 0 && lifted < 60,
                    kind + " lifted off the floor on every tick still locks: " + lifted);
        }
        // 재시작 허용 횟수는 블록 하나당 정확히 15번입니다.
        // I 블록을 9 tick(0.45초)마다 회전시키며 고정될 때까지 lockResets의 최댓값을 기록
        GameEngine capped = new GameEngine("solo", 1L, false);
        place(capped, Tetrominoes.LineShape, 5, 2);
        int mostResets = 0;
        for (int step = 0; step < 4000 && capped.snapshot().pieces == 0; step++) {
            if (step % 9 == 0) {
                capped.action("cw", -1, -1);
            }
            mostResets = Math.max(mostResets, lockResets(capped));
            capped.tick(.05);
        }
        check(capped.snapshot().pieces > 0, "rotated I piece locks");
        check(mostResets == 15, "lock delay restarts at most 15 times per piece: " + mostResets);
        // 다음 블록은 횟수와 "다 씀" 표시가 초기화된 상태로 시작해야 함 (앞 블록의 제한이 넘어오면 안 됨)
        check(lockResets(capped) == 0, "the next piece starts with a fresh allowance");
        check(
                !field("lockResetsUsedUp").getBoolean(capped),
                "the next piece is not marked as used up");
        capped.tick(.05);
        check(lockResets(capped) == 0, "a new piece in the air has used no restarts");
        // 다음 블록을 바닥이나 쌓인 블록에 닿을 때까지 떨어뜨린 뒤, 이 블록도 0.5초 고정 지연을 온전히 받는지 확인
        for (int step = 0; step < 4000; step++) {
            GameSnapshot now = capped.snapshot();
            if (now.active.equals(now.ghost)) {
                break;
            }
            capped.tick(.05);
        }
        capped.tick(.3);
        check(capped.snapshot().pieces == 1, "the next piece still gets the 0.5 s lock delay");
        capped.tick(.3);
        check(capped.snapshot().pieces == 2, "the next piece locks once the delay is over");
        // 허용 횟수를 다 쓴 블록은 소프트 드롭으로 바닥에 닿는 순간(다음 tick을 기다리지 않고) 고정
        GameEngine usedUp = new GameEngine("solo", 1L, false);
        place(usedUp, Tetrominoes.TShape, 5, 20);
        field("lockResetsUsedUp").setBoolean(usedUp, true);
        check(usedUp.action("soft", -1, -1), "soft drop puts the T on the floor");
        check(
                usedUp.snapshot().pieces == 1,
                "a used-up piece put down by a soft drop locks at once");
        // 이미 바닥에 놓인 블록이 허용 횟수를 다 썼다면 바로 다음 tick에 고정
        GameEngine resting = new GameEngine("solo", 1L, false);
        place(resting, Tetrominoes.TShape, 5, 20);
        check(resting.action("soft", -1, -1), "soft drop puts the T on the floor");
        field("lockResetsUsedUp").setBoolean(resting, true);
        resting.tick(.05);
        check(
                resting.snapshot().pieces == 1,
                "a used-up piece resting on the floor locks on the next tick");
        // 턱 위로 옆걸음: 오른쪽(6~9열) 아래 두 줄을 막아 턱을 만들고, 공중에 있는 O를 옆으로 밀어 턱 위에 올림.
        // 옆 이동 직후(다음 tick 전에) 바닥 접촉(touchedGround)이 기록되어야 함
        GameEngine ledge = new GameEngine("solo", 1L, false);
        char[][] ledgeBoard = (char[][]) boardField.get(ledge);
        for (int col = 6; col < GameEngine.WIDTH; col++) {
            ledgeBoard[20][col] = 'G';
            ledgeBoard[21][col] = 'G';
        }
        place(ledge, Tetrominoes.SquareShape, 3, 10);
        // O의 아래 칸이 19행(턱 바로 위 높이)에 올 때까지 내림. 3~4열 아래는 비어 있으므로 아직 공중
        while (lowestRow(ledge) < 19) {
            ledge.action("soft", -1, -1);
        }
        check(!field("touchedGround").getBoolean(ledge), "the O above the floor is in the air");
        for (int moves = 0; moves < 6; moves++) {
            GameSnapshot now = ledge.snapshot();
            if (now.active.equals(now.ghost)) {
                break;
            }
            ledge.action("right", -1, -1);
        }
        check(
                ledge.snapshot().active.equals(ledge.snapshot().ghost)
                        && field("touchedGround").getBoolean(ledge),
                "sliding onto a ledge counts as touching the ground before the next tick");

        // 두 tick 사이에 바닥에 닿았다가 다시 뜨는 입력도 재시작 횟수에 들어갑니다.
        // I를 세운 뒤, 두 tick 사이에 cw → ccw 두 번 회전(떴다가 다시 닿음)을 0.5초(10 tick)마다 되풀이해도 60초 안에 고정되어야 함
        GameEngine betweenTicks = new GameEngine("solo", 1L, false);
        place(betweenTicks, Tetrominoes.LineShape, 5, 2);
        betweenTicks.action("cw", -1, -1);
        for (int step = 0; step < 1200 && betweenTicks.snapshot().pieces == 0; step++) {
            betweenTicks.tick(.05);
            if (step % 10 == 9) {
                betweenTicks.action("cw", -1, -1);
                betweenTicks.action("ccw", -1, -1);
            }
        }
        check(
                betweenTicks.snapshot().pieces > 0,
                "I piece rotated twice between two ticks every 0.5 s locks within 60 s");
        // T가 바닥 한 줄 위에 있을 때마다 소프트 드롭으로 바닥에 닿게 한 뒤 cw → ccw로 다시 띄우는 입력
        GameEngine softAndSpin = new GameEngine("solo", 1L, false);
        place(softAndSpin, Tetrominoes.TShape, 5, 2);
        for (int step = 0; step < 1200 && softAndSpin.snapshot().pieces == 0; step++) {
            softAndSpin.tick(.05);
            if (softAndSpin.snapshot().pieces == 0
                    && lowestRow(softAndSpin) == GameEngine.HEIGHT - 2) {
                softAndSpin.action("soft", -1, -1);
                softAndSpin.action("cw", -1, -1);
                softAndSpin.action("ccw", -1, -1);
            }
        }
        check(
                softAndSpin.snapshot().pieces > 0,
                "T piece soft-dropped and rotated twice between two ticks locks within 60 s");
        // 모르는 모드 이름으로는 엔진을 만들 수 없어야 함
        boolean rejected = false;
        try {
            new GameEngine("nope", 1L, false);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "an unknown mode key is rejected");

        // AI: 즉시 배치(aiMove)로도 살아남고, 실제 서버처럼(중력 없음, 1초에 한 수) 돌려도 180초를 버팁니다.
        // 날씨 없이 100수를 바로 두면 블록 30개 이상, 줄 1개 이상
        GameEngine ai = new GameEngine("versus", 14L, false);
        for (int i = 0; i < 100 && !ai.isDead(); i++) {
            ai.aiMove();
        }
        check(
                ai.snapshot().pieces >= 30 && ai.snapshot().lines > 0,
                "offline AI survives and clears lines");
        // 시드 5개, 날씨 켬: 0.05초 tick으로 180초를 돌리며 1초마다 aiMove (서버 AI_PACE와 같은 박자)
        // aiFall을 정하지 않았으므로 AI 블록에는 중력이 없음. 살아남고 40줄 이상 지워야 통과
        for (long seed = 1; seed <= 5; seed++) {
            GameEngine loop = new GameEngine("versus", seed, true);
            loop.setAiControlled(true);
            double clock = 0;
            for (int i = 0; i < 180 * 20; i++) {
                loop.tick(.05);
                clock += .05;
                if (clock >= 1.0) {
                    clock -= 1.0;
                    loop.aiMove();
                }
            }
            check(
                    !loop.isDead() && loop.snapshot().lines >= 40,
                    "AI survives a 180 s match (seed " + seed + "): " + loop.snapshot().lines);
        }

        // 한 입력씩 두는 AI(오프라인 AI 대전, aiStep): 블록이 고정 전에 눈에 보이게 움직여야 하고, 그래도 잘 두어야 합니다.
        // 오프라인 AI 대전처럼 aiFall 0.8초(레벨 1 중력)로 블록이 내려오는 상태에서 확인
        for (long seed = 1; seed <= 5; seed++) {
            GameEngine stepper = new GameEngine("versus", seed, true);
            stepper.setAiControlled(true);
            stepper.setAiFall(.8);
            int moves = 0, locks = 0; // 블록이 처음 위치에서 벗어나 보인 입력 횟수, 고정한 블록 수
            String spawned = stepper.snapshot().active;
            for (int i = 0; i < 180 * 20; i++) {
                stepper.tick(.05);
                if (i % 4 != 3) {
                    continue; // 0.2초마다 입력 하나: 보통 난이도의 박자
                }
                boolean locked = stepper.aiStep();
                if (locked) {
                    locks++;
                    spawned = stepper.snapshot().active; // 새 블록의 처음 위치를 다시 기억
                } else if (!stepper.snapshot().active.equals(spawned)) {
                    moves++;
                }
            }
            check(
                    !stepper.isDead() && stepper.snapshot().lines >= 40,
                    "step AI survives 180 s (seed " + seed + "): " + stepper.snapshot().lines);
            // 순간 이동해 바로 고정하지 않고 실제로 옮겨 가며 둔다면, 움직여 보인 횟수가 고정한 블록 수보다 많아야 함
            check(
                    moves > locks,
                    "step AI moves pieces before locking (seed "
                            + seed
                            + "): "
                            + moves
                            + " frames, "
                            + locks
                            + " pieces");
        }

        // 조작·모드 enum: 문자열과 서로 바뀌고, 모르는 문자열은 조용히 거절됩니다.
        // (GameAction.parse는 null, GameMode.fromKey는 IllegalArgumentException)
        for (GameAction action : GameAction.values()) {
            check(GameAction.parse(action.key()) == action, "action round trip: " + action);
        }
        check(GameAction.parse("nope") == null, "unknown action parses to null");
        check(GameAction.parse("LEFT") == null, "action keys are case sensitive");
        for (GameMode mode : GameMode.values()) {
            check(GameMode.fromKey(mode.key()) == mode, "mode round trip: " + mode);
        }
        boolean unknownModeRejected = false;
        try {
            GameMode.fromKey("nope");
        } catch (IllegalArgumentException ex) {
            unknownModeRejected = true;
        }
        check(unknownModeRejected, "unknown mode is rejected");
        // 블록을 하나 놓아 lastEvent가 "lock"인 상태에서 모르는 조작을 보내면: 거절, 이벤트는 빈 문자열, 상태는 그대로
        GameEngine unknown = new GameEngine("solo", 21L, false);
        unknown.action("drop", -1, -1);
        check(!unknown.action("nope", -1, -1), "unknown action is refused");
        check(unknown.lastEvent().isEmpty(), "unknown action clears the last event");
        check(unknown.snapshot().pieces == 1, "unknown action changes nothing");

        // 같은 시드라면 enum으로 만든 엔진과 문자열로 만든 엔진이 똑같이 움직입니다.
        // 일시정지 켜기/끄기를 포함한 조작 11개를 5번 되풀이하며, 매 조작의 결과·이벤트와 마지막 상태 전체를 비교
        GameEngine byEnum = new GameEngine(GameMode.SPRINT, 77L, true);
        GameEngine byName = new GameEngine("sprint", 77L, true);
        check(byEnum.snapshot().mode.equals("sprint"), "snapshot keeps the mode string");
        GameAction[] script = {
            GameAction.LEFT, GameAction.CW, GameAction.SOFT, GameAction.HOLD, GameAction.RIGHT,
            GameAction.CCW, GameAction.DROP, GameAction.PAUSE, GameAction.LEFT, GameAction.PAUSE,
            GameAction.DROP
        };
        for (int round = 0; round < 5; round++) {
            for (GameAction step : script) {
                check(
                        byEnum.action(step, -1, -1) == byName.action(step.key(), -1, -1),
                        "enum and string actions return the same result: " + step);
                check(
                        byEnum.lastEvent().equals(byName.lastEvent()),
                        "enum and string actions raise the same event: " + step);
                byEnum.tick(.05);
                byName.tick(.05);
            }
        }
        // 모든 필드를 Properties로 바꿔 한꺼번에 비교
        check(
                byEnum.snapshot().properties("p.").equals(byName.snapshot().properties("p.")),
                "enum and string engines end in the same state");
        System.out.println("EngineTest OK");
    }
}
