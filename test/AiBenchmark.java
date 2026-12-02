package kr.ac.jbnu.se.tetris;

/**
 * Compares the offline AI variants on identical seeds (java -cp ...
 * kr.ac.jbnu.se.tetris.AiBenchmark). Each game places up to 500 pieces; every 8th piece the board
 * receives two garbage rows to simulate a versus opponent.
 */
public final class AiBenchmark {
    public static void main(String[] args) {
        String[] names = {"평가함수만 (탐색 깊이 1)", "+ 다음 블록 1수 탐색", "+ 1수 탐색 + 홀드 (게임에 적용)"};
        boolean[][] variants = {{false, false}, {true, false}, {true, true}};
        int seeds = args.length > 0 ? Integer.parseInt(args[0]) : 20;
        System.out.println("변형 | 평균 제거 줄 | 생존(500수) | 평균 공격 줄 | 평균 계산 시간(ms/수)");
        for (int v = 0; v < variants.length; v++) {
            long lines = 0, attack = 0, nanos = 0, moves = 0;
            int survived = 0;
            for (long seed = 1; seed <= seeds; seed++) {
                GameEngine game = new GameEngine("versus", seed, false);
                game.setAiControlled(true);
                for (int piece = 0; piece < 500 && !game.isDead(); piece++) {
                    if (piece % 8 == 7) {
                        game.incoming(2);
                    }
                    long start = System.nanoTime();
                    game.aiMove(variants[v][0], variants[v][1]);
                    nanos += System.nanoTime() - start;
                    moves++;
                    attack += game.drainAttack();
                }
                lines += game.snapshot().lines;
                if (!game.isDead()) {
                    survived++;
                }
            }
            System.out.printf(
                    "%s | %.1f | %d/%d | %.1f | %.2f%n",
                    names[v],
                    (double) lines / seeds,
                    survived,
                    seeds,
                    (double) attack / seeds,
                    nanos / 1e6 / moves);
        }
    }
}
