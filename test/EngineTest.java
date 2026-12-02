package kr.ac.jbnu.se.tetris;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashSet;

/** Run with java -ea. Covers the rules most likely to regress. */
public final class EngineTest {
    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static Field field(String name) throws Exception {
        Field f = GameEngine.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static Shape piece(Tetrominoes kind) {
        Shape s = new Shape();
        s.setShape(kind);
        return s;
    }

    private static void place(GameEngine game, Tetrominoes kind, int x, int y) throws Exception {
        field("piece").set(game, piece(kind));
        field("x").setInt(game, x);
        field("y").setInt(game, y);
    }

    /** 스냅샷의 active 문자열("열:행:종류;" 목록)에서 현재 블록의 가장 아래 칸의 행 번호를 구합니다. */
    private static int lowestRow(GameEngine game) {
        int lowest = -1;
        for (String cell : game.snapshot().active.split(";")) {
            if (!cell.isEmpty()) {
                lowest = Math.max(lowest, Integer.parseInt(cell.split(":")[1]));
            }
        }
        return lowest;
    }

    /**
     * 빈 보드에서 블록 하나를 0.05초 단위로 떨어뜨리면서 keys를 every초마다 차례로 입력합니다. 블록이 바닥 줄에 처음 닿은 때부터 고정될 때까지 걸린
     * 시간(초)을 돌려주고, 120초 안에 고정되지 않으면 -1을 돌려줍니다.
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
            if (game.snapshot().pieces > 0) {
                return time - firstTouch;
            }
            if (firstTouch < 0 && lowestRow(game) == GameEngine.HEIGHT - 1) {
                firstTouch = time;
            }
            if (keys.length > 0 && sinceInput >= every - 1e-9) {
                sinceInput = 0;
                game.action(keys[presses % keys.length], -1, -1);
                presses++;
            }
        }
        return -1;
    }

    /**
     * tick 경계에서 닿아 있을 때마다 띄우는 입력: 0.05초 tick마다, 블록이 바닥에 닿아 있으면(현재 위치 = 착지 예상 위치) 뜰 때까지 회전합니다. 블록이
     * 고정될 때까지 걸린 전체 시간(초)을 돌려주고, 200초 안에 고정되지 않으면 -1을 돌려줍니다.
     */
    private static double secondsToLockAgainstLifting(Tetrominoes kind) throws Exception {
        GameEngine game = new GameEngine("solo", 1L, false);
        place(game, kind, 5, 2);
        for (double time = 0; time < 200; time += .05) {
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

    /** 현재 블록을 바닥에서 띄워 고정 지연을 다시 센 횟수(private lockResets)를 읽습니다. */
    private static int lockResets(GameEngine game) throws Exception {
        return field("lockResets").getInt(game);
    }

    public static void main(String[] args) throws Exception {
        Field boardField = field("board");

        // 7-bag
        GameEngine bagGame = new GameEngine("solo", 1234L, false);
        GameSnapshot initial = bagGame.snapshot();
        String first = initial.active.split(":")[2].substring(0, 1) + initial.next;
        Method draw = GameEngine.class.getDeclaredMethod("draw");
        draw.setAccessible(true);
        first += GameEngine.symbol((Tetrominoes) draw.invoke(bagGame));
        check(
                first.length() == 7
                        && new HashSet<>(first.chars().mapToObj(c -> (char) c).toList()).size()
                                == 7,
                "each bag contains seven unique pieces");
        StringBuilder second = new StringBuilder();
        for (int i = 0; i < 7; i++) {
            second.append(GameEngine.symbol((Tetrominoes) draw.invoke(bagGame)));
        }
        check(
                new HashSet<>(second.chars().mapToObj(c -> (char) c).toList()).size() == 7,
                "next bag also contains seven unique pieces");
        GameEngine weatherBag = new GameEngine("solo", 888L, true);
        GameEngine plainBag = new GameEngine("solo", 888L, false);
        weatherBag.tick(30);
        for (int i = 0; i < 28; i++) {
            check(
                    draw.invoke(weatherBag).equals(draw.invoke(plainBag)),
                    "weather random choices cannot change the piece sequence");
        }

        // hold, double kept through hold, bomb
        GameEngine game = new GameEngine("solo", 42L, false);
        check(game.action("hold", -1, -1), "first hold works");
        check(!game.action("hold", -1, -1), "cannot hold twice before lock");
        game.action("drop", -1, -1);
        check(game.snapshot().pieces == 1, "hard drop locks a piece");
        check(
                game.action("double", -1, -1) && game.snapshot().doubleActive,
                "double item activates");
        check(
                game.action("hold", -1, -1) && game.snapshot().doubleActive,
                "double item survives hold");
        check(!game.action("bomb", 0, 0), "bomb on empty cells is refused");
        check(game.snapshot().bomb == 1, "refused bomb keeps the item");
        check(game.action("bomb", 5, 21), "bomb consumes a click that hits blocks");
        check(game.snapshot().bomb == 0, "bomb inventory decreases");

        // rotation direction: cw turns an upright T (nub up) so the nub points right on screen
        GameEngine rotation = new GameEngine("solo", 3L, false);
        place(rotation, Tetrominoes.TShape, 5, 5);
        rotation.action("cw", -1, -1);
        String turned = rotation.snapshot().active;
        check(
                turned.contains("6:5:T") && !turned.contains("4:5:T"),
                "cw is clockwise on screen: " + turned);

        // fill: arm, then the next locked piece fills nearby supported holes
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
                18); // O covers columns 1-2, rows 18-19 next to the holes
        filler.action("drop", -1, -1);
        GameSnapshot filled = filler.snapshot();
        check(
                filled.board.chars().filter(c -> c == 'F').count() > 0 || filled.lines > 0,
                "fill placed cells around the locked piece");
        check(!filled.fillActive && filled.fill == 0, "fill is consumed at lock");
        check(
                filled.lines >= 1 && filled.score >= 200,
                "filled line clears and the 2x block doubles it: " + filled.score);

        // a fill that clears no line does not break the combo
        GameEngine comboKeep = new GameEngine("solo", 5L, false);
        field("combo").setInt(comboKeep, 2);
        comboKeep.action("fill", -1, -1);
        check(comboKeep.snapshot().combo == 2, "arming fill keeps the combo");

        // garbage beyond eight rows stays pending
        GameEngine attacked = new GameEngine("versus", 51L, false);
        attacked.incoming(12);
        attacked.action("drop", -1, -1);
        check(
                !attacked.isDead() && attacked.snapshot().pending == 4,
                "rows above eight per lock stay pending: " + attacked.snapshot().pending);

        // T-Spin: rotate into a three-corner slot counts; rotating high and dropping does not
        GameEngine spin = new GameEngine("solo", 7L, false);
        char[][] spinBoard = (char[][]) boardField.get(spin);
        java.util.Arrays.fill(spinBoard[21], 'G');
        spinBoard[21][5] = ' ';
        java.util.Arrays.fill(spinBoard[20], 'G');
        spinBoard[20][4] = spinBoard[20][5] = spinBoard[20][6] = ' ';
        spinBoard[19][6] = 'G';
        place(spin, Tetrominoes.TShape, 5, 20);
        field("piece")
                .set(
                        spin,
                        piece(Tetrominoes.TShape).rotateRight()); // standing T, nub pointing left
        check(spin.action("ccw", -1, -1), "T piece rotates into corner setup");
        spin.action("drop", -1, -1);
        check(
                spin.snapshot().tSpins == 1 && spin.snapshot().score >= 100,
                "three-corner T-spin scores bonus");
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

        // T-Spin Double training: stand the T up, slide it down, rotate once more, drop
        GameEngine training = GameEngine.spinPractice();
        check(training.action("cw", -1, -1), "training T stands up");
        while (training.action("soft", -1, -1)) {}
        check(training.action("cw", -1, -1), "training T turns into the slot");
        training.action("drop", -1, -1);
        check(
                training.isCompleted()
                        && training.snapshot().lines == 2
                        && training.snapshot().tSpins == 1,
                "T-spin training clears two rows and completes");
        GameEngine missed = GameEngine.spinPractice();
        missed.action("drop", -1, -1);
        check(
                missed.isDead() && !missed.isCompleted(),
                "dropping without the spin fails the training");

        // missions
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
        GameSnapshot s = mission.snapshot();
        check(s.metric == s.lines - s.remainingRows, "result metric subtracts occupied rows");
        check(
                GameSnapshot.from(s.properties("g."), "g.").board.equals(s.board),
                "snapshot round trip");
        GameEngine scoreMission = new GameEngine("score", 9L, false);
        field("score").setInt(scoreMission, 2999);
        scoreMission.action("soft", -1, -1);
        check(
                scoreMission.isCompleted(),
                "score mission completes the moment the score is reached");

        // soft drop does not lock instantly; the lock delay does
        GameEngine soft = new GameEngine("solo", 10L, false);
        while (soft.action("soft", -1, -1)) {}
        check(soft.snapshot().pieces == 0, "soft drop on the floor does not lock");
        soft.tick(.3);
        check(soft.snapshot().pieces == 0, "still sliding inside the lock delay");
        soft.tick(.3);
        check(soft.snapshot().pieces == 1, "piece locks after the lock delay");

        // level curve stays playable and gravity speeds up through level 20
        check(new GameEngine("solo", 1L, false).level() == 1, "level starts at 1");
        GameEngine fast = new GameEngine("solo", 1L, false);
        field("score").setInt(fast, 250 * 19 * 19);
        check(fast.level() == 20 && fast.interval() < .06, "level 20 is the fastest gravity");

        // J/L symbols match their on-screen shape (J foot left, L foot right)
        GameEngine jl = new GameEngine("solo", 11L, false);
        place(jl, Tetrominoes.LShape, 5, 5);
        check(
                jl.snapshot().active.contains("4:6:J"),
                "LShape draws as a J: " + jl.snapshot().active);

        // line-clear score: base table, combo bonus, T-spin bonus and the 2x block
        check(
                GameEngine.scoreFor(1, 1, 1, false, false) == 100
                        && GameEngine.scoreFor(2, 1, 1, false, false) == 300
                        && GameEngine.scoreFor(3, 1, 1, false, false) == 500
                        && GameEngine.scoreFor(4, 1, 1, false, false) == 800,
                "1/2/3/4 lines at level 1 score 100/300/500/800");
        check(
                GameEngine.scoreFor(2, 3, 2, false, false) == 800,
                "combo 3 adds 2 x 50 before the level multiplier");
        check(GameEngine.scoreFor(2, 1, 1, true, false) == 1100, "T-spin double adds 400 per line");
        check(
                GameEngine.scoreFor(1, 1, 1, false, true) == 200
                        && GameEngine.scoreFor(2, 1, 3, true, true) == 6600,
                "a 2x block doubles the whole clear, T-spin bonus included");
        check(
                GameEngine.scoreFor(0, 0, 3, true, false) == 300
                        && GameEngine.scoreFor(0, 0, 3, false, false) == 0,
                "a T-spin without lines scores 100 x level, nothing otherwise");

        // lock delay cannot be postponed forever by rotating on the floor
        double untouched = secondsToLock(Tetrominoes.TShape, new String[0], 1);
        check(
                untouched > .44 && untouched < .61,
                "a piece with no input locks 0.5 s after landing: " + untouched);
        double spinningLine = secondsToLock(Tetrominoes.LineShape, new String[] {"cw"}, .45);
        check(
                spinningLine >= 0 && spinningLine < 40,
                "I piece rotated every 0.45 s still locks: " + spinningLine);
        double wigglingT = secondsToLock(Tetrominoes.TShape, new String[] {"cw", "ccw"}, .45);
        check(
                wigglingT >= 0 && wigglingT < 40,
                "T piece alternating cw/ccw every 0.45 s still locks: " + wigglingT);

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
        // the reset allowance is exactly 15 per piece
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
        check(lockResets(capped) == 0, "the next piece starts with a fresh allowance");
        check(
                !field("lockResetsUsedUp").getBoolean(capped),
                "the next piece is not marked as used up");
        capped.tick(.05);
        check(lockResets(capped) == 0, "a new piece in the air has used no restarts");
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
        GameEngine usedUp = new GameEngine("solo", 1L, false);
        place(usedUp, Tetrominoes.TShape, 5, 20);
        field("lockResetsUsedUp").setBoolean(usedUp, true);
        check(usedUp.action("soft", -1, -1), "soft drop puts the T on the floor");
        check(
                usedUp.snapshot().pieces == 1,
                "a used-up piece put down by a soft drop locks at once");
        GameEngine resting = new GameEngine("solo", 1L, false);
        place(resting, Tetrominoes.TShape, 5, 20);
        check(resting.action("soft", -1, -1), "soft drop puts the T on the floor");
        field("lockResetsUsedUp").setBoolean(resting, true);
        resting.tick(.05);
        check(
                resting.snapshot().pieces == 1,
                "a used-up piece resting on the floor locks on the next tick");
        GameEngine ledge = new GameEngine("solo", 1L, false);
        char[][] ledgeBoard = (char[][]) boardField.get(ledge);
        for (int col = 6; col < GameEngine.WIDTH; col++) {
            ledgeBoard[20][col] = 'G';
            ledgeBoard[21][col] = 'G';
        }
        place(ledge, Tetrominoes.SquareShape, 3, 10);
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

        // touching the ground and lifting off again between two ticks also counts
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
        boolean rejected = false;
        try {
            new GameEngine("nope", 1L, false);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "an unknown mode key is rejected");

        // AI: instant search survives, and in the real loop (gravity ignored, 1 move/s) it lasts
        // 180 s
        GameEngine ai = new GameEngine("versus", 14L, false);
        for (int i = 0; i < 100 && !ai.isDead(); i++) {
            ai.aiMove();
        }
        check(
                ai.snapshot().pieces >= 30 && ai.snapshot().lines > 0,
                "offline AI survives and clears lines");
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

        // AI step by step (the offline AI match): the piece visibly moves before it locks, and the
        // AI still plays well
        for (long seed = 1; seed <= 5; seed++) {
            GameEngine stepper = new GameEngine("versus", seed, true);
            stepper.setAiControlled(true);
            stepper.setAiFall(.8);
            int moves = 0, locks = 0;
            String spawned = stepper.snapshot().active;
            for (int i = 0; i < 180 * 20; i++) {
                stepper.tick(.05);
                if (i % 4 != 3) {
                    continue; // one input every 0.2 s, the normal difficulty's rhythm
                }
                boolean locked = stepper.aiStep();
                if (locked) {
                    locks++;
                    spawned = stepper.snapshot().active;
                } else if (!stepper.snapshot().active.equals(spawned)) {
                    moves++;
                }
            }
            check(
                    !stepper.isDead() && stepper.snapshot().lines >= 40,
                    "step AI survives 180 s (seed " + seed + "): " + stepper.snapshot().lines);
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
        GameEngine unknown = new GameEngine("solo", 21L, false);
        unknown.action("drop", -1, -1);
        check(!unknown.action("nope", -1, -1), "unknown action is refused");
        check(unknown.lastEvent().isEmpty(), "unknown action clears the last event");
        check(unknown.snapshot().pieces == 1, "unknown action changes nothing");

        // 같은 시드라면 enum으로 만든 엔진과 문자열로 만든 엔진이 똑같이 움직입니다.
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
        check(
                byEnum.snapshot().properties("p.").equals(byName.snapshot().properties("p.")),
                "enum and string engines end in the same state");
        System.out.println("EngineTest OK");
    }
}
