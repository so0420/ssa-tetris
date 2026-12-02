package kr.ac.jbnu.se.tetris;

import java.util.ArrayList;
import java.util.List;

/**
 * AI의 배치 탐색입니다. 보드를 인자로 받아 계산만 하고 게임 상태는 바꾸지 않습니다. {@link GameEngine}이 aiMove()/aiStep()에서 계획을 받아
 * 실제 조작을 합니다.
 */
final class TetrisAi {
    // 후보 평가: 지운 줄당 더하는 점수
    private static final int LINE_REWARD = 9;
    // 보드 평가의 벌점: 구멍 1개당, 열 높이 합에 곱하는 값, 이웃 열 높이 차이 합에 곱하는 값
    private static final int HOLE_PENALTY = 4;
    private static final double HEIGHT_PENALTY = .33;
    private static final double ROUGHNESS_PENALTY = .5;
    // 가장 높은 열이 이 높이를 넘으면 넘은 칸당 벌점을 줍니다.
    private static final int SAFE_HEIGHT = 12;
    private static final int OVER_HEIGHT_PENALTY = 2;
    // 다음 블록까지 내다볼 상위 후보 수
    private static final int BEAM_WIDTH = 6;
    // 다음 블록의 최선 점수를 반영하는 비율, 다음 블록을 놓을 자리가 없을 때의 벌점
    private static final double LOOKAHEAD_WEIGHT = .7;
    private static final int DEAD_END_PENALTY = -10000;
    // 블록을 떨어뜨리기 시작하는 행, 보드 좌우 밖으로 더 살펴보는 열 수
    private static final int START_ROW = GameEngine.SPAWN_Y;
    private static final int SIDE_MARGIN = 2;

    /**
     * AI가 검토하는 후보 배치 하나: 블록 모양과 위치, 놓은 뒤의 보드, 그 보드의 평가 점수. GameEngine은 이 값을 보고 블록을 옮기고(aiMove),
     * aiStep()은 x와 turns를 목표로 입력을 하나씩 만듭니다.
     */
    static final class Placement {
        Shape shape; // 놓을 때의 (회전한) 블록 모양
        int x; // 블록 기준점의 열
        int y; // 블록 기준점의 행 (끝까지 떨어뜨린 위치)
        int turns; // 처음 나온 방향에서 rotateRight()를 몇 번 했는지
        char[][] board; // 이 위치에 놓고 줄까지 지운 뒤의 보드
        double quality; // 평가 점수 (높을수록 좋음)
    }

    /** AI가 고른 최종 계획: 놓을 위치와, 다음 블록까지 고려한 총점. GameEngine.aiPlan()이 현재 블록과 홀드 쪽 계획을 이 총점으로 비교합니다. */
    static final class Plan {
        Placement placement; // 이번 블록을 놓을 후보
        double value; // placement.quality + 다음 블록 내다보기 점수 (높을수록 좋음)
    }

    /** 정적 메서드만 있는 클래스라 객체를 만들지 않습니다. */
    private TetrisAi() {}

    /**
     * 블록 kind를 놓을 수 있는 모든 경우(회전 4방향 × 모든 열)를 떨어뜨려 보고, 각 결과를 평가합니다.
     *
     * @param cells 기준이 되는 보드 (바꾸지 않음)
     * @param kind 놓아 볼 블록 종류
     * @return 평가 점수가 높은 순으로 정렬한 후보 목록
     */
    private static List<Placement> placements(char[][] cells, Tetrominoes kind) {
        List<Placement> results = new ArrayList<>();
        Shape rotation = new Shape();
        rotation.setShape(kind);
        int turns = kind == Tetrominoes.SquareShape ? 1 : 4; // O 블록은 회전해도 같으므로 1방향만
        for (int turn = 0; turn < turns; turn++) {
            // turn번째 방향 = 처음 방향에서 rotateRight()(반시계)를 turn번 한 모양. aiStep()은 이 횟수만큼 CCW를 누릅니다.
            if (turn > 0) {
                rotation = rotation.rotateRight();
            }
            // 블록 기준점이 보드 밖에 있어도 칸이 안에 들어갈 수 있어 넓게 봅니다.
            for (int col = -SIDE_MARGIN; col < GameEngine.WIDTH + SIDE_MARGIN; col++) {
                Placement p = dropAt(cells, rotation, col, turn);
                if (p != null) {
                    results.add(p);
                }
            }
        }
        results.sort((a, b) -> Double.compare(b.quality, a.quality)); // b와 a를 바꿔 비교해 내림차순
        return results;
    }

    /**
     * 모양 rotation을 col 열에서 하드 드롭처럼 끝까지 내려 놓은 결과를 만듭니다. 보드를 복사해 블록을 놓고, 꽉 찬 줄을 지운 뒤 평가합니다. 시작 행에서 곧장
     * 아래로만 내려 보므로, 내려온 뒤 옆으로 밀거나 돌려 넣어야 하는 자리(T-Spin 등)는 후보에 들어가지 않습니다.
     *
     * @param cells 기준이 되는 보드 (바꾸지 않음)
     * @param rotation 놓을 블록 모양
     * @param col 블록 기준점의 열 (보드 밖일 수도 있음)
     * @param turn rotation이 처음 방향에서 반시계로 몇 번 돈 모양인지
     * @return 후보 배치, 그 열에 블록이 들어갈 수 없으면 null
     */
    private static Placement dropAt(char[][] cells, Shape rotation, int col, int turn) {
        int row = START_ROW;
        // 블록이 나타나는 행에서부터 들어가지 않으면 이 열·방향으로는 놓을 수 없습니다.
        if (!GameEngine.fitsOn(cells, rotation, col, row)) {
            return null;
        }
        // 한 칸 아래가 들어갈 수 있는 동안 계속 내려 착지 행을 찾습니다.
        while (GameEngine.fitsOn(cells, rotation, col, row + 1)) {
            row++;
        }
        Placement p = new Placement();
        p.shape = rotation;
        p.x = col;
        p.y = row;
        p.turns = turn;
        // 원래 보드를 바꾸지 않도록 행마다 복사한 보드에 놓아 봅니다.
        p.board = new char[GameEngine.HEIGHT][GameEngine.WIDTH];
        for (int i = 0; i < GameEngine.HEIGHT; i++) {
            p.board[i] = cells[i].clone();
        }
        // 'A'는 가상 블록 표시입니다. 줄 제거와 평가는 빈칸(' ')인지만 보므로 어떤 글자든 상관없습니다.
        for (int i = 0; i < 4; i++) {
            p.board[row - rotation.y(i)][col + rotation.x(i)] = 'A';
        }
        int cleared = GameEngine.removeFullRows(p.board);
        p.quality = cleared * LINE_REWARD + boardQuality(p.board); // 지운 줄당 +9점에 보드 모양 평가를 더합니다.
        return p;
    }

    /**
     * AI 평가 함수: 보드 모양이 얼마나 좋은지 점수로 매깁니다(0에 가까울수록 좋음, 항상 0 이하). 벌점: 구멍 1개당 4, 열 높이 합 × 0.33, 이웃 열 높이
     * 차이 합(울퉁불퉁함) × 0.5, 가장 높은 열이 12칸을 넘으면 넘은 칸당 2.
     *
     * @param cells 평가할 보드
     * @return 보드 평가 점수 (0 이하)
     */
    private static double boardQuality(char[][] cells) {
        int holes = 0;
        int heightSum = 0;
        int roughness = 0;
        int previous = 0; // 바로 왼쪽 열의 높이
        int maxHeight = 0;
        // 열마다 높이와 구멍을 세고, 왼쪽 열과의 높이 차이를 울퉁불퉁함에 더합니다.
        for (int col = 0; col < GameEngine.WIDTH; col++) {
            int height = columnHeight(cells, col);
            holes += columnHoles(cells, col);
            heightSum += height;
            maxHeight = Math.max(maxHeight, height);
            if (col > 0) {
                roughness += Math.abs(height - previous);
            }
            previous = height;
        }
        return -holes * HOLE_PENALTY
                - heightSum * HEIGHT_PENALTY
                - roughness * ROUGHNESS_PENALTY
                - Math.max(0, maxHeight - SAFE_HEIGHT) * OVER_HEIGHT_PENALTY;
    }

    /** col 열에서 가장 위 블록의 높이(바닥부터의 칸 수)를 구합니다. 열이 비어 있으면 0입니다. */
    private static int columnHeight(char[][] cells, int col) {
        // 위에서부터 내려가다 처음 만난 블록의 행으로 높이를 계산합니다(행 번호는 아래로 커짐).
        for (int row = 0; row < GameEngine.HEIGHT; row++) {
            if (cells[row][col] != ' ') {
                return GameEngine.HEIGHT - row;
            }
        }
        return 0;
    }

    /** col 열에서 블록 아래에 있는 빈칸(구멍) 수를 셉니다. */
    private static int columnHoles(char[][] cells, int col) {
        int holes = 0;
        boolean seen = false; // 위에서부터 내려오며 블록을 이미 만났는지
        // 블록을 한 번 만난 뒤 나오는 빈칸은 위가 막힌 구멍입니다.
        for (int row = 0; row < GameEngine.HEIGHT; row++) {
            if (cells[row][col] != ' ') {
                seen = true;
            } else if (seen) {
                holes++;
            }
        }
        return holes;
    }

    /**
     * 블록 {@code kind}의 상위 6개 후보마다, 다음 블록 {@code look}을 가장 잘 놓았을 때의 점수까지 더해 최선을 고릅니다. (한 수 앞을 내다보는 빔
     * 서치. look이 null이면 현재 블록만 봅니다.)
     *
     * @param cells 현재 보드 (바꾸지 않음)
     * @param kind 이번에 놓을 블록 종류
     * @param look 다음 블록 종류, 내다보지 않으면 null
     * @return 가장 좋은 계획, 놓을 블록이 없으면 null
     */
    static Plan plan(char[][] cells, Tetrominoes kind, Tetrominoes look) {
        if (kind == null || kind == Tetrominoes.NoShape) {
            return null;
        }
        List<Placement> options = placements(cells, kind);
        Plan best = null;
        // options는 점수순으로 정렬되어 있으므로 앞의 BEAM_WIDTH개만 다음 블록까지 계산합니다(계산량 절약).
        for (int i = 0; i < Math.min(BEAM_WIDTH, options.size()); i++) {
            Placement option = options.get(i);
            double value = option.quality;
            if (look != null) {
                value += lookaheadValue(option.board, look);
            }
            // 총점이 같으면 먼저 나온(현재 블록만 봤을 때 점수가 같거나 더 높은) 후보를 그대로 둡니다.
            if (best == null || value > best.value) {
                best = new Plan();
                best.placement = option;
                best.value = value;
            }
        }
        return best;
    }

    /**
     * 다음 블록 look을 보드 cells에 가장 잘 놓았을 때의 점수의 70%를 돌려줍니다. 놓을 자리가 없으면 큰 벌점입니다.
     *
     * @param cells 이번 블록을 놓은 뒤의 보드
     * @param look 다음 블록 종류
     * @return 내다보기 점수, 놓을 자리가 없으면 -10000
     */
    private static double lookaheadValue(char[][] cells, Tetrominoes look) {
        List<Placement> future = placements(cells, look);
        if (future.isEmpty()) {
            return DEAD_END_PENALTY;
        }
        return LOOKAHEAD_WEIGHT * future.get(0).quality; // 정렬되어 있으므로 0번이 최선
    }
}
