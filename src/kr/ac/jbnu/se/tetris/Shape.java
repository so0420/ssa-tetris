package kr.ac.jbnu.se.tetris;

/**
 * 블록 하나의 모양: 4칸 각각이 기준점(회전 중심)에서 얼마나 떨어져 있는지 (x, y) 상대 좌표로 저장합니다.
 *
 * <p>좌표계: x는 오른쪽이 +, y는 <b>위쪽이 +</b>입니다. 보드 행 번호는 아래로 갈수록 커지므로 {@link GameEngine}은 칸의 실제 위치를 {@code
 * 열 = 기준x + x(i)}, {@code 행 = 기준y - y(i)}로 계산합니다.
 */
public class Shape {

    private Tetrominoes pieceShape; // 현재 블록 종류
    private int coords[][]; // [칸 번호 0~3][0 = x, 1 = y] 상대 좌표
    private int[][][] coordsTable; // 블록 종류별 기본(처음 나올 때) 좌표 표

    /** 빈 모양(NoShape)으로 초기화된 블록을 만듭니다. */
    public Shape() {
        coords = new int[4][2];
        setShape(Tetrominoes.NoShape);
    }

    /**
     * 블록 종류를 정하고, 그 종류의 기본 좌표 4개를 coords에 복사합니다. 표의 순서는 {@link Tetrominoes} 선언 순서(ordinal)와 같습니다.
     */
    public void setShape(Tetrominoes shape) {

        // 순서: NoShape, Z, S, I(Line), T, O(Square), J(LShape), L(MirroredLShape)
        coordsTable =
                new int[][][] {
                    {{0, 0}, {0, 0}, {0, 0}, {0, 0}},
                    {{0, -1}, {0, 0}, {-1, 0}, {-1, 1}},
                    {{0, -1}, {0, 0}, {1, 0}, {1, 1}},
                    {{0, -1}, {0, 0}, {0, 1}, {0, 2}},
                    {{-1, 0}, {0, 0}, {1, 0}, {0, 1}},
                    {{0, 0}, {1, 0}, {0, 1}, {1, 1}},
                    {{-1, -1}, {0, -1}, {0, 0}, {0, 1}},
                    {{1, -1}, {0, -1}, {0, 0}, {0, 1}}
                };

        for (int i = 0; i < 4; i++) {
            for (int j = 0; j < 2; ++j) {
                coords[i][j] = coordsTable[shape.ordinal()][i][j];
            }
        }
        pieceShape = shape;
    }

    /** index번째 칸의 x 좌표를 바꿉니다 (회전 결과를 만들 때만 사용). */
    private void setX(int index, int x) {
        coords[index][0] = x;
    }

    /** index번째 칸의 y 좌표를 바꿉니다 (회전 결과를 만들 때만 사용). */
    private void setY(int index, int y) {
        coords[index][1] = y;
    }

    /** index번째(0~3) 칸의 상대 x 좌표 (오른쪽이 +). */
    public int x(int index) {
        return coords[index][0];
    }

    /** index번째(0~3) 칸의 상대 y 좌표 (위쪽이 +). */
    public int y(int index) {
        return coords[index][1];
    }

    /** 이 블록의 종류를 돌려줍니다. */
    public Tetrominoes getShape() {
        return pieceShape;
    }

    /** 4칸 중 가장 작은 x 값. 미리보기를 왼쪽에 맞춰 그릴 때 씁니다. */
    public int minX() {
        int m = coords[0][0];
        for (int i = 0; i < 4; i++) {
            m = Math.min(m, coords[i][0]);
        }
        return m;
    }

    /** 4칸 중 가장 작은 y 값 (가장 아래쪽 칸). */
    public int minY() {
        int m = coords[0][1];
        for (int i = 0; i < 4; i++) {
            m = Math.min(m, coords[i][1]);
        }
        return m;
    }

    /**
     * 90도 회전한 <b>새</b> 블록을 돌려줍니다 (자기 자신은 바꾸지 않음). 각 칸을 (x, y) → (y, -x)로 옮깁니다. y가 위쪽이 +인 좌표계라서
     * 화면에서는 <b>시계 방향</b> 회전입니다. 그래서 GameEngine은 "cw"(시계 방향) 입력에 이 메서드를 씁니다. O 블록은 돌려도 모양이 같으므로 그대로
     * 돌려줍니다.
     */
    public Shape rotateLeft() {
        if (pieceShape == Tetrominoes.SquareShape) return this;

        Shape result = new Shape();
        result.pieceShape = pieceShape;

        for (int i = 0; i < 4; ++i) {
            result.setX(i, y(i));
            result.setY(i, -x(i));
        }
        return result;
    }

    /**
     * 90도 회전한 <b>새</b> 블록을 돌려줍니다 (자기 자신은 바꾸지 않음). 각 칸을 (x, y) → (-y, x)로 옮기며, 화면에서는 <b>반시계 방향</b>
     * 회전입니다("ccw" 입력). O 블록은 그대로 돌려줍니다.
     */
    public Shape rotateRight() {
        if (pieceShape == Tetrominoes.SquareShape) return this;

        Shape result = new Shape();
        result.pieceShape = pieceShape;

        for (int i = 0; i < 4; ++i) {
            result.setX(i, -y(i));
            result.setY(i, x(i));
        }
        return result;
    }
}
