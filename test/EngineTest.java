package kr.ac.jbnu.se.tetris;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashSet;

/** Run with java -ea. Covers the rules most likely to regress. */
public final class EngineTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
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
        for (int i = 0; i < 7; i++)
            second.append(GameEngine.symbol((Tetrominoes) draw.invoke(bagGame)));
        check(
                new HashSet<>(second.chars().mapToObj(c -> (char) c).toList()).size() == 7,
                "next bag also contains seven unique pieces");
        GameEngine weatherBag = new GameEngine("solo", 888L, true);
        GameEngine plainBag = new GameEngine("solo", 888L, false);
        weatherBag.tick(30);
        for (int i = 0; i < 28; i++)
            check(
                    draw.invoke(weatherBag).equals(draw.invoke(plainBag)),
                    "weather random choices cannot change the piece sequence");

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
            for (int row = 0; row < 22; row++) java.util.Arrays.fill(b[row], ' ');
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

        // AI: instant search survives, and in the real loop (gravity ignored, 1 move/s) it lasts
        // 180 s
        GameEngine ai = new GameEngine("versus", 14L, false);
        for (int i = 0; i < 100 && !ai.isDead(); i++) ai.aiMove();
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
                if (i % 4 != 3) continue; // one input every 0.2 s, the normal difficulty's rhythm
                boolean locked = stepper.aiStep();
                if (locked) {
                    locks++;
                    spawned = stepper.snapshot().active;
                } else if (!stepper.snapshot().active.equals(spawned)) moves++;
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
        System.out.println("EngineTest OK");
    }
}
