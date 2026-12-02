package kr.ac.jbnu.se.tetris;

/**
 * 오프라인 AI의 변형들을 같은 시드에서 비교하는 측정 프로그램입니다(실행: {@code java -cp build/classes:out
 * kr.ac.jbnu.se.tetris.AiBenchmark [시드 수]}, 기본 시드 20개). 게임마다 블록을 최대 500개 놓고, 8번째 블록마다 방해 줄 2줄을 보내
 * 대전 상대를 흉내 냅니다. 합격/불합격을 판정하는 테스트가 아니라, README의 AI 비교 표를 만드는 데 쓰는 결과 표를 출력합니다.
 *
 * <p>비교하는 변형: (1) 평가 함수만 쓰고 현재 블록만 탐색, (2) 다음 블록까지 한 수 더 탐색, (3) 한 수 탐색 + 홀드(실제 게임이 쓰는 설정). 같은 시드는
 * 같은 블록 순서이므로 세 변형이 똑같은 조건에서 비교됩니다.
 */
public final class AiBenchmark {
    /**
     * 세 변형을 시드마다 한 판씩 돌리고, 변형별 평균 제거 줄, 500수 생존 판 수, 평균 공격 줄, 한 수 평균 계산 시간을 표로 출력합니다.
     *
     * @param args [0] 시드 개수 (선택, 기본 20). 시드는 1부터 차례로 씀
     * @throws NumberFormatException args[0]이 정수가 아닐 때
     */
    public static void main(String[] args) {
        // 변형 이름과, aiMove(lookahead, useHold)에 넘길 {다음 블록 탐색, 홀드 사용} 설정 (같은 순서)
        String[] names = {"평가함수만 (탐색 깊이 1)", "+ 다음 블록 1수 탐색", "+ 1수 탐색 + 홀드 (게임에 적용)"};
        boolean[][] variants = {{false, false}, {true, false}, {true, true}};
        int seeds = args.length > 0 ? Integer.parseInt(args[0]) : 20;
        System.out.println("변형 | 평균 제거 줄 | 생존(500수) | 평균 공격 줄 | 평균 계산 시간(ms/수)");
        for (int v = 0; v < variants.length; v++) {
            // 변형 하나의 합계: 제거 줄, 보낸 공격 줄, 계산에 걸린 나노초, 둔 수, 살아남은 판 수
            long lines = 0, attack = 0, nanos = 0, moves = 0;
            int survived = 0;
            for (long seed = 1; seed <= seeds; seed++) {
                // 날씨 없는 대전 모드. tick을 부르지 않으므로 중력·시간 없이 aiMove로만 진행
                GameEngine game = new GameEngine("versus", seed, false);
                game.setAiControlled(true);
                for (int piece = 0; piece < 500 && !game.isDead(); piece++) {
                    // 8수마다 방해 줄 2줄: 대기열에 들어가고, 다음 고정 때 공격으로 상쇄되지 않은 만큼 들어옴
                    if (piece % 8 == 7) {
                        game.incoming(2);
                    }
                    // AI 한 수(탐색 + 배치 + 고정)에 걸린 시간만 잼
                    long start = System.nanoTime();
                    game.aiMove(variants[v][0], variants[v][1]);
                    nanos += System.nanoTime() - start;
                    moves++;
                    attack += game.drainAttack(); // 이번 수로 상대에게 보낼 공격 줄
                }
                lines += game.snapshot().lines;
                if (!game.isDead()) {
                    survived++;
                }
            }
            // 판당 평균, 한 수당 평균 시간(나노초 → 밀리초)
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
