package kr.ac.jbnu.se.tetris;

import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;

import javax.swing.JPanel;

/**
 * 게임 화면을 그리는 패널(뷰). 게임 규칙은 전혀 모르고, 받은 {@link GameSnapshot}을 그리기만 합니다. 혼자 하기, 1PC 2인 대전, 온라인 방, 관전
 * 화면을 모두 이 클래스가 그립니다. 입력으로는 폭탄 위치를 고르는 마우스 클릭만 받고, 처리는 {@link BombTarget}에 넘깁니다.
 *
 * <p>{@link Tetris}가 showState / showDuel / updatePlayer로 그릴 스냅샷을 넘기면, 필드에 보관했다가 Swing이
 * paintComponent를 부를 때 그립니다. 리플레이 창도 Board를 따로 하나 만들어 저장된 프레임을 그립니다. Swing 컴포넌트이므로 모든 메서드는 화면
 * 스레드(EDT)에서 부르는 것을 전제로 합니다.
 */
public final class Board extends JPanel {
    // CELL: 칸 하나의 픽셀 크기, LEFT/TOP: 내 보드의 왼쪽 위 위치, DUEL_RIGHT: 2인 대전에서 오른쪽(2P) 보드의 x 위치
    private static final int CELL = 24;
    private static final int LEFT = 24;
    private static final int TOP = 22;
    private static final int DUEL_RIGHT = 560;
    private static final String FONT = "SansSerif"; // 모든 글자에 쓰는 글꼴 (한글이 나오는 논리 글꼴)
    // NEXT 칸에 그리는 다음 블록 수 (엔진의 미리 보기 큐 5개 중 앞의 4개)
    private static final int SHOWN_NEXT = 4;
    // 보드 칸 수는 엔진과 같은 값을 씁니다.
    private static final int COLS = GameEngine.WIDTH;
    private static final int ROWS = GameEngine.HEIGHT;

    /**
     * (x, y)가 보드 칸 범위 안인지 확인합니다.
     *
     * @param x 열 번호 (0 ~ COLS-1이면 안쪽)
     * @param y 행 번호 (0 ~ ROWS-1이면 안쪽)
     * @return 보드 안이면 true
     */
    private static boolean inBoard(int x, int y) {
        return x >= 0 && x < COLS && y >= 0 && y < ROWS;
    }

    /**
     * 폭탄 위치가 클릭되었을 때 호출되는 콜백. player는 0(왼쪽 / 혼자) 또는 1(대전의 오른쪽)이고, x, y는 클릭한 보드 칸 좌표입니다. 폭탄을 실제로
     * 놓았으면 true를 돌려줍니다.
     */
    public interface BombTarget {
        /**
         * 클릭한 칸에 폭탄을 놓아 봅니다. Tetris가 이 콜백을 등록해 해당 플레이어의 게임(또는 서버)에 "bomb" 조작을 보냅니다.
         *
         * @param player 0 = 왼쪽(혼자, 1P), 1 = 2인 대전의 오른쪽(2P)
         * @param x 클릭한 칸의 열
         * @param y 클릭한 칸의 행
         * @return 폭탄이 실제로 놓였으면 true (false면 계속 위치를 고를 수 있음)
         */
        boolean at(int player, int x, int y);
    }

    private final GameSnapshot[] states = new GameSnapshot[2]; // [0] 내(1P) 화면, [1] 2인 대전의 2P 화면
    private final String[] names = {"나", ""}; // 각 보드 위에 표시할 이름
    // 보드 위에 덮어 띄우는 결과 문구 ([0] 왼쪽 보드, [1] 오른쪽 보드, null이면 자동 오버레이 사용)
    private final String[] overlayTitle = new String[2];
    private final String[] overlaySubtitle = new String[2];
    private final List<GameSnapshot> opponents = new ArrayList<>(); // AI 대전, 온라인에서 작게 그릴 상대 보드들
    private final List<String> opponentNames = new ArrayList<>(); // opponents와 같은 순서의 상대 이름
    private boolean unfocused; // 창이 비활성화됨
    private boolean duel; // 2인 대전 화면(보드 두 개를 같은 크기로)
    private int bombPlayer = -1; // 폭탄 위치를 고르는 중인 플레이어(-1 = 없음)
    private int best = -1; // 이 모드 최고 점수(-1 = 표시 안 함)
    private String roomInfo = ""; // 상단 안내 문구
    private String bombHint = ""; // 폭탄 사용 안내
    private BombTarget bombAction; // 폭탄 클릭을 넘길 콜백 (Tetris가 등록, 등록 전에는 null)
    // 약 0.033초(초당 약 30번)마다 화면을 다시 그립니다. 날씨 애니메이션(지진 흔들림, 바람, 정전 깜빡임)이 계속 움직이게 합니다.
    private final javax.swing.Timer weatherTimer = new javax.swing.Timer(33, e -> repaint());

    /** 패널이 화면(창)에 붙을 때 호출됩니다. 다시 그리기 타이머를 시작합니다. */
    @Override
    public void addNotify() {
        super.addNotify();
        weatherTimer.start();
    }

    /** 패널이 화면에서 떨어질 때 호출됩니다. 타이머를 멈춰 쓸데없는 다시 그리기를 막습니다. */
    @Override
    public void removeNotify() {
        weatherTimer.stop();
        super.removeNotify();
    }

    /** 배경색을 정하고, 폭탄 위치를 고르는 마우스 클릭 처리기를 등록합니다. */
    public Board() {
        setBackground(new Color(13, 19, 32));
        setFocusable(true); // 포커스를 받을 수 있게 함 (Tetris가 requestFocusInWindow로 이 패널에 키보드 포커스를 둠)
        // 익명 클래스(Board$1): 마우스 클릭 중 폭탄 위치 선택만 처리하는 리스너
        addMouseListener(
                new MouseAdapter() {
                    /** 폭탄 대기 중일 때 클릭한 픽셀 위치를 보드 칸 좌표로 바꿔 콜백에 넘깁니다. */
                    @Override
                    public void mouseClicked(MouseEvent e) {
                        if (bombPlayer < 0 || bombAction == null) {
                            return; // 폭탄을 고르는 중이 아니면 무시
                        }
                        int left = bombPlayer == 1 ? DUEL_RIGHT : LEFT; // 2P면 오른쪽 보드 기준
                        // 픽셀 → 칸. floorDiv는 음수를 아래로 내림하므로 보드 왼쪽/위쪽 바깥 클릭이 0칸으로 잘못 읽히지 않습니다.
                        int x = Math.floorDiv(e.getX() - left, CELL);
                        int y = Math.floorDiv(e.getY() - TOP, CELL);
                        // 보드 안을 클릭했고 폭탄이 실제로 놓였으면 대기 상태를 끝냄 (실패하면 계속 고를 수 있음)
                        if (inBoard(x, y) && bombAction.at(bombPlayer, x, y)) {
                            bombPlayer = -1;
                        }
                        repaint();
                    }
                });
    }

    /**
     * 폭탄 클릭을 처리할 콜백을 등록합니다 (Tetris가 설정).
     *
     * @param action 클릭한 칸에 폭탄을 놓는 콜백
     */
    public void setBombAction(BombTarget action) {
        bombAction = action;
    }

    /**
     * 플레이어의 폭탄을 대기 상태로 만들거나, 다시 누르면 취소합니다. 대기 중에 그 플레이어 보드를 클릭하면 폭탄이 놓입니다.
     *
     * @param player 폭탄을 쓰려는 플레이어 (0 = 왼쪽/혼자, 1 = 2P)
     * @param hint 대기 중에 그 플레이어의 정보 칸에 보여 줄 안내 문구
     */
    public void armBomb(int player, String hint) {
        // 같은 플레이어가 다시 누르면 취소(-1), 아니면 그 플레이어로 대기 상태를 옮김
        bombPlayer = bombPlayer == player ? -1 : player;
        bombHint = hint;
        repaint();
    }

    /** 폭탄 대기 상태를 취소합니다. */
    public void disarmBomb() {
        bombPlayer = -1;
        repaint();
    }

    /**
     * 내 화면만 새 스냅샷으로 바꿉니다 (온라인에서 조작 응답을 받았을 때 바로 반영). 상대 보드와 안내 문구는 다음 상태 조회 때까지 그대로 둡니다.
     *
     * @param snapshot 서버가 돌려준 내 최신 상태
     */
    public void updatePlayer(GameSnapshot snapshot) {
        states[0] = snapshot;
        repaint();
    }

    /**
     * 창 비활성화 여부를 정합니다. true면 보드 위에 안내 문구가 뜹니다.
     *
     * @param value 창이 포커스를 잃었으면 true
     */
    public void setUnfocused(boolean value) {
        unfocused = value;
        repaint();
    }

    /**
     * 오른쪽 정보 칸에 보여 줄 이 모드의 최고 점수 (-1이면 표시 안 함). 다시 그리기는 하지 않으므로 다음 화면 갱신 때 반영됩니다.
     *
     * @param value 최고 점수, 또는 -1
     */
    public void setBest(int value) {
        best = value;
    }

    /**
     * 제목이 null이 아니면 그 보드의 자동 오버레이(게임 오버 / 일시정지)를 대신해 이 문구를 띄웁니다.
     *
     * @param player 문구를 띄울 보드 (0 = 왼쪽, 1 = 오른쪽)
     * @param title 큰 제목 (null이면 지정 문구를 지우고 자동 오버레이로 돌아감)
     * @param subtitle 제목 아래 작은 설명 (null이나 빈 문자열이면 그리지 않음)
     */
    public void setOverlay(int player, String title, String subtitle) {
        overlayTitle[player] = title;
        overlaySubtitle[player] = subtitle;
        repaint();
    }

    /** 두 보드의 오버레이 문구를 모두 지웁니다. 직접 다시 그리지는 않으므로, 뒤이은 호출(disarmBomb, showState 등)의 다시 그리기 때 반영됩니다. */
    public void clearOverlays() {
        overlayTitle[0] = overlayTitle[1] = overlaySubtitle[0] = overlaySubtitle[1] = null;
    }

    /**
     * 일반 화면으로 그립니다: 내 보드를 크게 하나 그리고, 상대들(AI, 온라인 참가자)은 오른쪽에 작게 그립니다.
     *
     * @param snapshot 내 보드 상태 (null이면 "모드를 선택하세요" 안내만 그림)
     * @param playerName 내 보드 위에 표시할 이름
     * @param info 상단에 보일 안내 문구 (모드 이름, 남은 시간 등)
     * @param other 작게 그릴 상대 보드들 (앞의 4개까지만 그림)
     * @param otherNames other와 같은 순서의 상대 이름
     */
    public void showState(
            GameSnapshot snapshot,
            String playerName,
            String info,
            List<GameSnapshot> other,
            List<String> otherNames) {
        duel = false;
        states[0] = snapshot;
        states[1] = null;
        names[0] = playerName;
        roomInfo = info;
        // 호출한 쪽 목록을 그대로 쥐지 않고 복사해 둠 (List.of 같은 불변 목록도 받을 수 있음)
        opponents.clear();
        opponents.addAll(other);
        opponentNames.clear();
        opponentNames.addAll(otherNames);
        repaint();
    }

    /**
     * 1PC 2인 대전 화면으로 그립니다: 같은 크기의 보드 두 개를 왼쪽(1P), 오른쪽(2P)에 나란히 놓습니다.
     *
     * @param left 1P 상태
     * @param right 2P 상태
     * @param leftName 왼쪽 보드 위 이름
     * @param rightName 오른쪽 보드 위 이름
     * @param info 1P 이름 옆에 붙일 안내 문구 (남은 시간 등)
     */
    public void showDuel(
            GameSnapshot left, GameSnapshot right, String leftName, String rightName, String info) {
        duel = true;
        states[0] = left;
        states[1] = right;
        names[0] = leftName;
        names[1] = rightName;
        roomInfo = info;
        opponents.clear();
        opponentNames.clear();
        repaint();
    }

    /**
     * 칸 문자에 맞는 색을 돌려줍니다. 2배 블록(소문자)도 같은 색이고, 빈칸은 어두운 배경색입니다.
     *
     * @param kind 보드 칸 문자 (' ', 블록 7종 'IOTSZJL', 'G' 방해 줄, 'F' 채우기 칸, 소문자 = 2배 블록)
     * @return 그 칸을 칠할 색
     */
    private static Color color(char kind) {
        // 소문자(2배 블록)도 대문자와 같은 색을 쓰도록 먼저 대문자로 바꿈
        switch (Character.toUpperCase(kind)) {
            case 'I':
                return new Color(58, 218, 224); // 하늘색
            case 'O':
                return new Color(251, 208, 71); // 노랑
            case 'T':
                return new Color(182, 111, 238); // 보라
            case 'S':
                return new Color(83, 211, 133); // 초록
            case 'Z':
                return new Color(242, 91, 106); // 빨강
            case 'J':
                return new Color(78, 125, 231); // 파랑
            case 'L':
                return new Color(245, 153, 72); // 주황
            case 'G':
                return new Color(93, 104, 127); // 방해 줄: 회색
            case 'F':
                return new Color(249, 140, 194); // 채우기 아이템 칸: 분홍
            default:
                return new Color(28, 38, 58); // 빈칸
        }
    }

    /**
     * 칸 하나를 (x, y) 픽셀 위치에 size 크기로 그립니다. alpha는 불투명도입니다(1 = 완전히 불투명, 고스트는 0.27). 블록이면 위쪽에 밝은 줄을 그어
     * 입체감을 주고, 2배 블록(소문자)이면 금색 테두리를 덧그립니다.
     *
     * @param g 그릴 그래픽 객체
     * @param x 칸 왼쪽 위의 픽셀 x
     * @param y 칸 왼쪽 위의 픽셀 y
     * @param size 칸 한 변의 픽셀 크기
     * @param kind 칸 문자 ({@link #color(char)} 참고)
     * @param alpha 불투명도 (0~1)
     */
    private static void cell(Graphics2D g, int x, int y, int size, char kind, float alpha) {
        Composite previous = g.getComposite(); // 원래 투명도 설정을 기억했다가 마지막에 되돌림
        g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha));
        g.setColor(color(kind));
        // 칸 사이에 1픽셀 틈을 두고, 모서리 반지름은 칸 크기의 1/5 (작은 칸에서도 최소 2픽셀)
        g.fillRoundRect(
                x + 1, y + 1, size - 2, size - 2, Math.max(2, size / 5), Math.max(2, size / 5));
        if (kind != ' ') {
            g.setColor(new Color(255, 255, 255, 70));
            g.drawLine(x + 3, y + 2, x + size - 4, y + 2);
        } // 위쪽 하이라이트
        if (Character.isLowerCase(kind)) { // 2배 아이템이 걸린 블록
            g.setColor(new Color(255, 225, 125));
            g.drawRoundRect(x + 2, y + 2, size - 4, size - 4, 3, 3);
        }
        g.setComposite(previous);
    }

    /**
     * 10×22 게임판 하나를 (left, top) 위치에 칸 크기 size로 그립니다. 큰 내 보드와 작은 상대 보드 모두 이 메서드를 씁니다. 그리는 순서: 테두리 →
     * 쌓인 블록 → 고스트(착지 예상 위치) → 현재 블록 → 바람 효과 → 정전 어둠. 날씨 효과: - 지진: 판 전체를 그리는 위치를 sin/cos으로 조금씩 흔듭니다.
     * - 정전: 쌓인 블록을 1.3초마다 0.3초만 보여 주고, 고스트는 숨깁니다. 현재 블록은 계속 보입니다(어둡게 덮일 뿐). 날씨 애니메이션은 일시정지, 게임 오버,
     * 미션 성공 상태에서는 멈춥니다(정전의 블록 숨김은 계속됨).
     *
     * @param g 그릴 그래픽 객체
     * @param s 그릴 상태
     * @param left 게임판 왼쪽 픽셀 x
     * @param top 게임판 위쪽 픽셀 y
     * @param size 칸 한 변의 픽셀 크기 (큰 보드 24, 작은 상대 보드 10)
     */
    private static void board(Graphics2D g, GameSnapshot s, int left, int top, int size) {

        Graphics2D scene = (Graphics2D) g.create(); // 흔들림(translate)이 다른 그림에 영향을 주지 않도록 복사본에 그림

        // 지진 중에는 게임판을 그리는 위치를 조금씩 바꿉니다.
        if (GameEngine.QUAKE.equals(s.weather) && !s.paused && !s.dead && !s.completed) {

            double seconds = System.nanoTime() / 1_000_000_000.0; // 현재 시각(초): 애니메이션 위상
            double strength = size / 8.0; // 흔들림 폭: 칸 크기의 1/8

            // x, y를 서로 다른 속도로 흔들어 불규칙하게 보이게 함 (세로는 가로의 0.6배 폭)
            double offsetX = Math.sin(seconds * 45) * strength;
            double offsetY = Math.cos(seconds * 37) * strength * 0.6;

            scene.translate(offsetX, offsetY);
        }

        // 게임판 테두리(배경): 판보다 사방 4픽셀 크게
        scene.setColor(new Color(34, 47, 70));
        scene.fillRoundRect(left - 4, top - 4, size * COLS + 8, size * ROWS + 8, 8, 8);

        // 정전 중에는 쌓인 블록을 숨깁니다.
        boolean blackout = GameEngine.BLACKOUT.equals(s.weather);

        // 1.3초 주기: 0.3초 표시 + 1초 숨김 (밀리초 단위 시각을 1300으로 나눈 나머지)
        long phase = Math.floorMod(System.nanoTime() / 1_000_000L, 1300L);

        // 평소에는 표시하고, 정전 중에는 잠깐씩만 표시합니다.
        boolean showStack = !blackout || phase < 300L;

        drawStack(scene, s, left, top, size, showStack);
        // 게임 오버된 보드에는 떨어지던 블록과 고스트를 그리지 않음
        if (!s.dead) {
            drawPieces(scene, s, left, top, size, blackout);
        }

        drawWind(scene, s, left, top, size);
        drawBlackout(scene, s, left, top, size);

        scene.dispose();
    }

    /**
     * 쌓인 블록을 한 칸씩 그립니다. showStack이 false면(정전 중 숨김 구간) 모든 칸을 빈칸으로 그립니다.
     *
     * @param showStack false면 블록 대신 빈칸만 그림
     */
    private static void drawStack(
            Graphics2D g, GameSnapshot s, int left, int top, int size, boolean showStack) {
        for (int row = 0; row < ROWS; row++) {
            for (int col = 0; col < COLS; col++) {
                int at = row * COLS + col; // board 문자열은 한 줄(10칸)씩 이어 붙인 형태
                char kind = ' ';
                // board 문자열이 짧으면(빈 스냅샷 등) 모자란 칸은 빈칸으로 그림
                if (showStack && at < s.board.length()) {
                    kind = s.board.charAt(at);
                }
                cell(g, left + col * size, top + row * size, size, kind, 1);
            }
        }
    }

    /**
     * 고스트(착지 예상 위치)와 현재 블록을 그립니다. 정전 중에는 고스트를 숨기고 현재 블록만 그립니다. 고스트를 먼저 그려서, 둘이 겹치면 현재 블록이 위에 보입니다.
     *
     * @param blackout 정전 중이면 true (고스트를 그리지 않음)
     */
    private static void drawPieces(
            Graphics2D g, GameSnapshot s, int left, int top, int size, boolean blackout) {
        if (!blackout) {
            // ghost / active는 "x:y:종류;" 조각 4개를 이어 붙인 문자열
            for (String part : s.ghost.split(";")) {
                drawCoord(g, part, left, top, size, .27f); // 반투명하게
            }
        }
        for (String part : s.active.split(";")) {
            // 2배 아이템이 켜져 있으면 소문자로 바꿔 금색 테두리로 그림
            String shown = s.doubleActive ? part.toLowerCase(java.util.Locale.ROOT) : part;
            drawCoord(g, shown, left, top, size, 1);
        }
    }

    /** 강풍 효과: 게임판 위로 반투명한 사선 18개가 시간에 따라 오른쪽으로 흘러가게 그립니다. 선마다 길이와 속도를 조금씩 다르게 해서 자연스럽게 보이게 합니다. */
    private static void drawWind(Graphics2D g, GameSnapshot s, int left, int top, int size) {

        // 강풍이 아니거나 게임이 멈춘 상태이면 그리지 않습니다.
        if (!GameEngine.WIND.equals(s.weather) || s.paused || s.dead || s.completed) {
            return;
        }

        // 게임판의 픽셀 크기
        int width = size * COLS;
        int height = size * ROWS;

        // 바람 효과 전용 그래픽을 만듭니다.
        Graphics2D wind = (Graphics2D) g.create();

        // 바람 선이 게임판 밖으로 나가지 않도록 제한합니다.
        wind.clipRect(left, top, width, height);

        // 반투명한 하늘색 선을 사용합니다. 선 굵기는 칸 크기의 1/12 (최소 1픽셀), 끝은 둥글게
        wind.setColor(new Color(180, 225, 255, 110));
        wind.setStroke(
                new BasicStroke(
                        Math.max(1f, size / 12f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));

        double seconds = System.nanoTime() / 1_000_000_000.0;

        for (int i = 0; i < 18; i++) {
            int length = size * (2 + i % 3); // 선 길이: 2~4칸
            double speed = (double) size * (8 + i % 4); // 이동 속도: 초당 8~11칸

            // 시간이 지날수록 선이 오른쪽으로 이동합니다. (판 너비를 넘으면 나머지 연산으로 왼쪽에서 다시 나타남)
            // i * 47은 선마다 출발점을 어긋나게 하는 값, 마지막 - length는 선이 왼쪽 밖에서 들어오게 함
            int x = left + (int) ((seconds * speed + i * 47) % (width + length)) - length;

            // 선들을 서로 다른 높이에 배치합니다. (73, 19는 높이가 겹치지 않게 흩어 놓는 임의의 수)
            int y = top + (i * 73 + 19) % height;

            wind.drawLine(x, y, x + length, y - size / 3); // 오른쪽 위로 살짝 기운 선
        }

        wind.dispose();
    }

    /** 정전 효과: 게임판 전체를 어둡게 덮고(어두운 정도가 천천히 출렁임), 주황색 테두리를 그립니다. */
    private static void drawBlackout(Graphics2D g, GameSnapshot s, int left, int top, int size) {

        // 정전이 아니거나 게임이 멈춘 상태이면 그리지 않습니다.
        if (!GameEngine.BLACKOUT.equals(s.weather) || s.paused || s.dead || s.completed) {
            return;
        }

        Graphics2D dark = (Graphics2D) g.create();

        int width = size * COLS;
        int height = size * ROWS;

        double seconds = System.nanoTime() / 1_000_000_000.0;

        // 어두운 정도가 부드럽게 변하도록 설정합니다. (불투명도 85~115 사이)
        int alpha = 100 + (int) (15 * Math.sin(seconds * 3));

        dark.setColor(new Color(3, 7, 18, alpha));
        dark.fillRect(left, top, width, height);

        // 정전 중임을 보여주는 주황색 테두리입니다.
        dark.setColor(new Color(250, 170, 70, 180));
        dark.setStroke(new BasicStroke(Math.max(1f, size / 12f)));
        // drawRect는 너비+1픽셀을 그리므로 1을 빼서 게임판 안쪽에 맞춤
        dark.drawRect(left, top, width - 1, height - 1);

        dark.dispose();
    }

    /**
     * HOLD / NEXT 칸에 블록 하나를 작게 그립니다. kind는 블록 문자('T', 'I' 등)입니다. 블록의 가장 왼쪽 위가 (left, top)에 오도록 위치를
     * 맞춥니다.
     *
     * @param kind 블록 문자 (모르는 문자면 아무것도 그리지 않음)
     * @param size 칸 한 변의 픽셀 크기 (HOLD와 바로 다음 블록 16, 그 뒤 블록 8)
     */
    private static void preview(Graphics2D g, char kind, int left, int top, int size) {
        Shape shape = new Shape();
        Tetrominoes type = Tetrominoes.NoShape;
        // 엔진의 symbol()을 거꾸로 찾아, 화면 글자(J/L 포함)와 블록 종류가 엔진과 똑같이 대응되게 함
        for (Tetrominoes candidate : Tetrominoes.values()) {
            if (GameEngine.symbol(candidate) == kind) {
                type = candidate; // 문자 → 블록 종류
            }
        }
        if (type == Tetrominoes.NoShape) {
            return;
        }
        shape.setShape(type);
        // Shape의 y는 위쪽이 +이므로 -y가 화면의 행 방향. 가장 위 칸이 top에 오도록 최소값을 구함
        int minY = Integer.MAX_VALUE;
        for (int i = 0; i < 4; i++) {
            minY = Math.min(minY, -shape.y(i));
        }
        // 가장 왼쪽 칸(minX)과 가장 위 칸(minY)을 0으로 당겨 그림
        for (int i = 0; i < 4; i++) {
            cell(
                    g,
                    left + (shape.x(i) - shape.minX()) * size,
                    top + (-shape.y(i) - minY) * size,
                    size,
                    kind,
                    1);
        }
    }

    /**
     * "x:y:종류" 형식의 칸 하나(스냅샷의 active / ghost 조각)를 해석해서 그립니다. 형식이 잘못되었거나 보드 밖이면 그리지 않습니다.
     *
     * @param part "열:행:종류" 조각 하나 (빈 문자열도 들어올 수 있음)
     * @param alpha 불투명도 (현재 블록 1, 고스트 0.27)
     */
    private static void drawCoord(
            Graphics2D g, String part, int left, int top, int size, float alpha) {
        String[] split = part.split(":");
        // 열, 행, 종류 세 부분이 아니면(빈 조각 등) 무시
        if (split.length != 3) {
            return;
        }
        try {
            int x = Integer.parseInt(split[0]);
            int y = Integer.parseInt(split[1]);
            if (inBoard(x, y)) {
                cell(g, left + x * size, top + y * size, size, split[2].charAt(0), alpha);
            }
        } catch (NumberFormatException ignored) {
            // 잘못된 데이터는 그리지 않고 넘어갑니다.
        }
    }

    /**
     * 보드 하나와 그 오른쪽의 정보 칸을 그립니다. {@code player}에 따라 어느 오버레이와 폭탄 안내를 쓸지 정합니다. 정보 칸 내용: 점수, 레벨/제거 줄,
     * 콤보, 남은 줄/T-Spin, 승부값, 시간과 공격 대기, 최고 점수, HOLD와 NEXT 미리보기(다음 블록 1개는 크게, 그 뒤 3개는 작게), 아이템 개수, 날씨
     * 설명, 안내 메시지.
     *
     * @param state 그릴 상태
     * @param left 게임판 왼쪽 픽셀 x (정보 칸은 그 오른쪽 268픽셀 위치)
     * @param player 0 = 왼쪽 보드, 1 = 오른쪽 보드
     */
    private void panel(Graphics2D g, GameSnapshot state, int left, int player) {
        board(g, state, left, TOP, CELL);
        int side = left + 268; // 정보 칸의 x 위치 (게임판 너비 240픽셀 + 여백)
        int line = 26; // 줄 간격
        g.setColor(new Color(239, 245, 255));
        g.setFont(new Font(FONT, Font.BOLD, 22));
        g.drawString(String.format("%,d 점", state.score), side, 52);
        g.setFont(new Font(FONT, Font.PLAIN, 15));
        int y = 52 + line + 4; // 다음 글줄을 그릴 y 위치 (한 줄 그릴 때마다 line만큼 내려감)
        g.drawString("레벨 " + state.level + "    제거 " + state.lines + "줄", side, y);
        y += line;
        g.drawString("콤보 " + state.combo + "    최고 콤보 " + state.maxCombo, side, y);
        y += line;
        g.drawString("남은 줄 " + state.remainingRows + "    T-Spin " + state.tSpins, side, y);
        y += line;
        g.drawString("승부값 " + state.metric + " (제거−남은 줄)", side, y);
        y += line;
        String time = "시간 " + state.elapsed + "초";
        if (state.limit > 0) {
            time += " · 남은 " + Math.max(0, state.limit - state.elapsed) + "초"; // 미션 모드면 남은 시간도 표시
        }
        g.drawString(time + (state.pending > 0 ? "   공격 대기 " + state.pending : ""), side, y);
        y += line;
        // 최고 점수는 2인 대전이 아니고 값이 있을 때만 그림. 그려지지 않아도 아래 배치가 흔들리지 않게 한 줄은 비워 둠
        if (!duel && best >= 0) {
            g.drawString("이 모드 최고 " + String.format("%,d", best) + "점", side, y);
        }
        y += line;
        // HOLD / NEXT 제목과 미리보기 블록 (미리보기 영역 높이는 약 118픽셀)
        g.setColor(new Color(145, 182, 220));
        g.drawString("HOLD", side, y + 6);
        g.drawString("NEXT", side + 92, y + 6);
        int previewTop = y + 20;
        drawPreviews(g, state, side, previewTop);
        y = previewTop + 118;
        g.setColor(new Color(206, 220, 242));
        g.drawString(
                "아이템  채우기 " + state.fill + "  폭탄 " + state.bomb + "  2배 " + state.doubleItem,
                side,
                y);
        y += line;
        // 현재 블록에 걸린 아이템 효과 안내 (켜진 것만 한 줄씩)
        if (state.doubleActive) {
            g.drawString("✦ 현재 블록 점수 2배", side, y);
            y += line;
        }
        if (state.fillActive) {
            g.drawString("✦ 놓으면 주변 빈칸 채움", side, y);
            y += line;
        }
        // 날씨 이벤트 중이면 주황색으로 날씨 설명
        if (!state.weather.isEmpty()) {
            g.setColor(new Color(250, 194, 107));
            g.drawString(weatherText(state.weather), side, y);
            y += line;
        }
        // 엔진이 남긴 안내 문구 (줄 제거 점수, 폭탄 결과 등)
        g.setColor(new Color(175, 195, 222));
        g.drawString(state.message, side, y);
        y += line;
        if (bombPlayer == player) {
            g.setColor(new Color(252, 176, 86));
            g.drawString(bombHint, side, y);
        } // 폭탄 위치 고르는 중 안내
        overlay(g, state, left, player);
    }

    /**
     * HOLD 블록과 NEXT 블록들을 그립니다. 바로 다음 블록은 크게, 그다음 3개는 작게 세로로 놓습니다. 정전 중에는 NEXT 대신 "정전"을 표시합니다.
     *
     * @param side 정보 칸의 왼쪽 픽셀 x
     * @param previewTop 미리보기 블록을 그리기 시작할 픽셀 y
     */
    private static void drawPreviews(Graphics2D g, GameSnapshot state, int side, int previewTop) {
        if (!state.hold.isEmpty()) {
            preview(g, state.hold.charAt(0), side + 4, previewTop, 16);
        }
        if (!state.next.isEmpty()) {
            preview(g, state.next.charAt(0), side + 92, previewTop, 16);
        }
        // 두 번째 ~ 네 번째 다음 블록: 오른쪽 열에 40픽셀 간격으로 작게
        for (int i = 1; i < Math.min(SHOWN_NEXT, state.next.length()); i++) {
            preview(g, state.next.charAt(i), side + 168, previewTop - 6 + (i - 1) * 40, 8);
        }
        // 엔진은 정전 중에 next를 빈 문자열로 보내므로, 빈 자리에 이유를 표시
        if (state.next.isEmpty() && state.weather.equals(GameEngine.BLACKOUT)) {
            g.setColor(new Color(250, 194, 107));
            g.drawString("정전", side + 92, previewTop + 30);
        }
    }

    /**
     * 날씨 이름에 맞는 설명 문구를 돌려줍니다.
     *
     * @param weather "wind", "quake", "blackout" 중 하나 (빈 문자열이 아닐 때만 부름)
     * @return 정보 칸에 보일 설명 (그 밖의 값이면 정전 설명)
     */
    private static String weatherText(String weather) {
        if (weather.equals(GameEngine.WIND)) {
            return "강풍 · 블록이 흔들립니다";
        }
        if (weather.equals(GameEngine.QUAKE)) {
            return "지진 · 쌓인 블록 이동";
        }
        return "정전 · 다음 블록 숨김";
    }

    /**
     * 보드 가운데에 반투명 상자와 큰 문구를 덮어 그립니다. 우선순위: 창 비활성화 > setOverlay로 지정한 문구 > 일시정지 > 미션 성공 > 게임 오버. 해당
     * 없으면 그리지 않습니다.
     *
     * @param left 덮을 게임판의 왼쪽 픽셀 x
     * @param player 어느 보드의 지정 문구(overlayTitle)를 쓸지 (0 또는 1)
     */
    private void overlay(Graphics2D g, GameSnapshot state, int left, int player) {
        String title = overlayTitle[player];
        String subtitle = overlaySubtitle[player];
        // 지정 문구가 없을 때(title == null)만 스냅샷 상태로 자동 문구를 고름
        if (unfocused) {
            title = "창이 비활성화됨";
            subtitle = "게임 창을 클릭해 조작하세요";
        } else if (title == null && state.paused) {
            title = "일시정지";
            subtitle = "일시정지 키를 다시 누르세요";
        } else if (title == null && state.completed) {
            title = "미션 성공!";
            subtitle = "";
        } else if (title == null && state.dead) {
            title = "게임 오버";
            subtitle = "";
        }
        if (title == null) {
            return;
        }
        // 게임판 가운데쯤(위에서 170픽셀부터 160픽셀 높이)에 반투명 검은 띠를 깔고 글자를 씀
        g.setColor(new Color(5, 9, 20, 185));
        g.fillRect(left, TOP + 170, CELL * COLS, 160);
        g.setColor(Color.WHITE);
        g.setFont(new Font(FONT, Font.BOLD, 22));
        g.drawString(title, left + 18, TOP + 235);
        g.setFont(new Font(FONT, Font.PLAIN, 13));
        if (subtitle != null && !subtitle.isEmpty()) {
            g.drawString(subtitle, left + 18, TOP + 265);
        }
    }

    /**
     * Swing이 화면을 다시 그릴 때 호출하는 메서드 (repaint()를 부르면 나중에 이 메서드가 실행됨). 세 가지 경우로 나눠 그립니다. 1) 아직 게임이 없음:
     * "모드를 선택하세요" 안내만 표시 2) 2인 대전(duel): 1P, 2P 보드를 같은 크기로 좌우에 그림 3) 그 밖(혼자 / AI / 온라인): 내 보드를 크게
     * 그리고, 상대 보드를 최대 4개까지 오른쪽에 2×2로 작게 그림
     *
     * @param graphics Swing이 넘겨 주는 그래픽 객체 (복사본을 만들어 쓰고 버림)
     */
    @Override
    protected void paintComponent(Graphics graphics) {
        super.paintComponent(graphics); // 배경 지우기
        // 설정(안티에일리어싱, 글꼴)을 바꿔도 Swing의 원본 그래픽에 남지 않도록 복사본에 그림
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); // 모서리를 부드럽게
        g.setFont(new Font(FONT, Font.PLAIN, 15));
        g.setColor(new Color(206, 220, 242));
        // 1) 아직 게임이 없음
        if (states[0] == null) {
            g.drawString(names[0], LEFT, 16);
            g.drawString("모드를 선택하세요", LEFT + 40, 100);
            if (unfocused) {
                g.drawString("창이 비활성화됨 · 게임 창을 클릭하세요", LEFT + 40, 130);
            }
            g.dispose();
            return;
        }
        // 2) 2인 대전
        if (duel) {
            g.drawString(names[0] + (roomInfo.isEmpty() ? "" : "  ·  " + roomInfo), LEFT, 16);
            g.drawString(names[1], DUEL_RIGHT, 16);
            panel(g, states[0], LEFT, 0);
            if (states[1] != null) {
                panel(g, states[1], DUEL_RIGHT, 1);
            }
            g.dispose();
            return;
        }
        // 3) 일반 화면: 내 보드 + 오른쪽에 작은 상대 보드 (최대 4개)
        g.drawString(names[0] + (roomInfo.isEmpty() ? "" : "  ·  " + roomInfo), LEFT, 16);
        panel(g, states[0], LEFT, 0);
        for (int i = 0; i < opponents.size() && i < 4; i++) {
            // 2열로 배치: i가 짝수면 왼쪽 열, 홀수면 오른쪽 열 (열 간격 250, 행 간격 306픽셀)
            int ox = 555 + (i % 2) * 250;
            int oy = 28 + (i / 2) * 306;
            g.setColor(new Color(206, 220, 242));
            g.setFont(new Font(FONT, Font.BOLD, 14));
            GameSnapshot other = opponents.get(i);
            // 상대 이름 · 승부값 / 점수 (탈락했으면 표시)
            g.drawString(
                    opponentNames.get(i)
                            + "  "
                            + other.metric
                            + " / "
                            + other.score
                            + "점"
                            + (other.dead ? " · 탈락" : ""),
                    ox,
                    oy - 8);
            board(g, other, ox, oy, 10); // 칸 크기 10픽셀로 작게
        }
        g.dispose();
    }
}
