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
 */
public final class Board extends JPanel {
    // CELL: 칸 하나의 픽셀 크기, LEFT/TOP: 내 보드의 왼쪽 위 위치, DUEL_RIGHT: 2인 대전에서 오른쪽(2P) 보드의 x 위치
    private static final int CELL = 24;
    private static final int LEFT = 24;
    private static final int TOP = 22;
    private static final int DUEL_RIGHT = 560;
    private static final String FONT = "SansSerif";
    // NEXT 칸에 그리는 다음 블록 수 (엔진의 미리 보기 큐 5개 중 앞의 4개)
    private static final int SHOWN_NEXT = 4;
    // 보드 칸 수는 엔진과 같은 값을 씁니다.
    private static final int COLS = GameEngine.WIDTH;
    private static final int ROWS = GameEngine.HEIGHT;

    /** (x, y)가 보드 칸 범위 안인지. */
    private static boolean inBoard(int x, int y) {
        return x >= 0 && x < COLS && y >= 0 && y < ROWS;
    }

    /**
     * 폭탄 위치가 클릭되었을 때 호출되는 콜백. player는 0(왼쪽 / 혼자) 또는 1(대전의 오른쪽)이고, x, y는 클릭한 보드 칸 좌표입니다. 폭탄을 실제로
     * 놓았으면 true를 돌려줍니다.
     */
    public interface BombTarget {
        boolean at(int player, int x, int y);
    }

    private final GameSnapshot[] states = new GameSnapshot[2]; // [0] 내(1P) 화면, [1] 2인 대전의 2P 화면
    private final String[] names = {"나", ""}; // 각 보드 위에 표시할 이름
    // 보드 위에 덮어 띄우는 결과 문구
    private final String[] overlayTitle = new String[2];
    private final String[] overlaySubtitle = new String[2];
    private final List<GameSnapshot> opponents = new ArrayList<>(); // AI 대전, 온라인에서 작게 그릴 상대 보드들
    private final List<String> opponentNames = new ArrayList<>();
    private boolean unfocused; // 창이 비활성화됨
    private boolean duel; // 2인 대전 화면(보드 두 개를 같은 크기로)
    private int bombPlayer = -1; // 폭탄 위치를 고르는 중인 플레이어(-1 = 없음)
    private int best = -1; // 이 모드 최고 점수(-1 = 표시 안 함)
    private String roomInfo = ""; // 상단 안내 문구
    private String bombHint = ""; // 폭탄 사용 안내
    private BombTarget bombAction;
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
        setFocusable(true);
        addMouseListener(
                new MouseAdapter() {
                    /** 폭탄 대기 중일 때 클릭한 픽셀 위치를 보드 칸 좌표로 바꿔 콜백에 넘깁니다. */
                    @Override
                    public void mouseClicked(MouseEvent e) {
                        if (bombPlayer < 0 || bombAction == null) {
                            return; // 폭탄을 고르는 중이 아니면 무시
                        }
                        int left = bombPlayer == 1 ? DUEL_RIGHT : LEFT; // 2P면 오른쪽 보드 기준
                        // 픽셀 → 칸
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

    /** 폭탄 클릭을 처리할 콜백을 등록합니다 (Tetris가 설정). */
    public void setBombAction(BombTarget action) {
        bombAction = action;
    }

    /** 플레이어의 폭탄을 대기 상태로 만들거나, 다시 누르면 취소합니다. 대기 중에 그 플레이어 보드를 클릭하면 폭탄이 놓입니다. */
    public void armBomb(int player, String hint) {
        bombPlayer = bombPlayer == player ? -1 : player;
        bombHint = hint;
        repaint();
    }

    /** 폭탄 대기 상태를 취소합니다. */
    public void disarmBomb() {
        bombPlayer = -1;
        repaint();
    }

    /** 내 화면만 새 스냅샷으로 바꿉니다 (온라인에서 조작 응답을 받았을 때 바로 반영). */
    public void updatePlayer(GameSnapshot snapshot) {
        states[0] = snapshot;
        repaint();
    }

    /** 창 비활성화 여부를 정합니다. true면 보드 위에 안내 문구가 뜹니다. */
    public void setUnfocused(boolean value) {
        unfocused = value;
        repaint();
    }

    /** 오른쪽 정보 칸에 보여 줄 이 모드의 최고 점수 (-1이면 표시 안 함). */
    public void setBest(int value) {
        best = value;
    }

    /** 제목이 null이 아니면 그 보드의 자동 오버레이(게임 오버 / 일시정지)를 대신해 이 문구를 띄웁니다. */
    public void setOverlay(int player, String title, String subtitle) {
        overlayTitle[player] = title;
        overlaySubtitle[player] = subtitle;
        repaint();
    }

    /** 두 보드의 오버레이 문구를 모두 지웁니다. */
    public void clearOverlays() {
        overlayTitle[0] = overlayTitle[1] = overlaySubtitle[0] = overlaySubtitle[1] = null;
    }

    /**
     * 일반 화면으로 그립니다: 내 보드를 크게 하나 그리고, 상대들(AI, 온라인 참가자)은 오른쪽에 작게 그립니다.
     *
     * @param info 상단에 보일 안내 문구 (모드 이름, 남은 시간 등)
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
        opponents.clear();
        opponents.addAll(other);
        opponentNames.clear();
        opponentNames.addAll(otherNames);
        repaint();
    }

    /** 1PC 2인 대전 화면으로 그립니다: 같은 크기의 보드 두 개를 왼쪽(1P), 오른쪽(2P)에 나란히 놓습니다. */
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

    /** 칸 문자에 맞는 색을 돌려줍니다. 2배 블록(소문자)도 같은 색이고, 빈칸은 어두운 배경색입니다. */
    private static Color color(char kind) {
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
     * 칸 하나를 (x, y) 픽셀 위치에 size 크기로 그립니다. alpha는 투명도입니다(고스트는 0.27). 블록이면 위쪽에 밝은 줄을 그어 입체감을 주고, 2배
     * 블록(소문자)이면 금색 테두리를 덧그립니다.
     */
    private static void cell(Graphics2D g, int x, int y, int size, char kind, float alpha) {
        Composite previous = g.getComposite(); // 원래 투명도 설정을 기억했다가 마지막에 되돌림
        g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha));
        g.setColor(color(kind));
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
     * - 정전: 쌓인 블록을 1.3초마다 0.3초만 보여 주고, 고스트는 숨깁니다. 현재 블록은 계속 보입니다.
     */
    private static void board(Graphics2D g, GameSnapshot s, int left, int top, int size) {

        Graphics2D scene = (Graphics2D) g.create(); // 흔들림(translate)이 다른 그림에 영향을 주지 않도록 복사본에 그림

        // 지진 중에는 게임판을 그리는 위치를 조금씩 바꿉니다.
        if (GameEngine.QUAKE.equals(s.weather) && !s.paused && !s.dead && !s.completed) {

            double seconds = System.nanoTime() / 1_000_000_000.0;
            double strength = size / 8.0; // 흔들림 폭: 칸 크기의 1/8

            // x, y를 서로 다른 속도로 흔들어 불규칙하게 보이게 함
            double offsetX = Math.sin(seconds * 45) * strength;
            double offsetY = Math.cos(seconds * 37) * strength * 0.6;

            scene.translate(offsetX, offsetY);
        }

        // 게임판 테두리(배경)
        scene.setColor(new Color(34, 47, 70));
        scene.fillRoundRect(left - 4, top - 4, size * COLS + 8, size * ROWS + 8, 8, 8);

        // 정전 중에는 쌓인 블록을 숨깁니다.
        boolean blackout = GameEngine.BLACKOUT.equals(s.weather);

        // 1.3초 주기: 0.3초 표시 + 1초 숨김
        long phase = Math.floorMod(System.nanoTime() / 1_000_000L, 1300L);

        // 평소에는 표시하고, 정전 중에는 잠깐씩만 표시합니다.
        boolean showStack = !blackout || phase < 300L;

        drawStack(scene, s, left, top, size, showStack);
        if (!s.dead) {
            drawPieces(scene, s, left, top, size, blackout);
        }

        drawWind(scene, s, left, top, size);
        drawBlackout(scene, s, left, top, size);

        scene.dispose();
    }

    /** 쌓인 블록을 한 칸씩 그립니다. showStack이 false면(정전 중 숨김 구간) 모든 칸을 빈칸으로 그립니다. */
    private static void drawStack(
            Graphics2D g, GameSnapshot s, int left, int top, int size, boolean showStack) {
        for (int row = 0; row < ROWS; row++) {
            for (int col = 0; col < COLS; col++) {
                int at = row * COLS + col; // board 문자열은 한 줄(10칸)씩 이어 붙인 형태
                char kind = ' ';
                if (showStack && at < s.board.length()) {
                    kind = s.board.charAt(at);
                }
                cell(g, left + col * size, top + row * size, size, kind, 1);
            }
        }
    }

    /** 고스트(착지 예상 위치)와 현재 블록을 그립니다. 정전 중에는 고스트를 숨기고 현재 블록만 그립니다. */
    private static void drawPieces(
            Graphics2D g, GameSnapshot s, int left, int top, int size, boolean blackout) {
        if (!blackout) {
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

        int width = size * COLS;
        int height = size * ROWS;

        // 바람 효과 전용 그래픽을 만듭니다.
        Graphics2D wind = (Graphics2D) g.create();

        // 바람 선이 게임판 밖으로 나가지 않도록 제한합니다.
        wind.clipRect(left, top, width, height);

        // 반투명한 하늘색 선을 사용합니다.
        wind.setColor(new Color(180, 225, 255, 110));
        wind.setStroke(
                new BasicStroke(
                        Math.max(1f, size / 12f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));

        double seconds = System.nanoTime() / 1_000_000_000.0;

        for (int i = 0; i < 18; i++) {
            int length = size * (2 + i % 3); // 선 길이: 2~4칸
            double speed = (double) size * (8 + i % 4); // 이동 속도: 초당 8~11칸

            // 시간이 지날수록 선이 오른쪽으로 이동합니다. (판 너비를 넘으면 나머지 연산으로 왼쪽에서 다시 나타남)
            int x = left + (int) ((seconds * speed + i * 47) % (width + length)) - length;

            // 선들을 서로 다른 높이에 배치합니다.
            int y = top + (i * 73 + 19) % height;

            wind.drawLine(x, y, x + length, y - size / 3); // 오른쪽 위로 살짝 기운 선
        }

        wind.dispose();
    }

    /** 정전 효과: 게임판 전체를 어둡게 덮고(어두운 정도가 천천히 출렁임), 주황색 테두리를 그립니다. */
    private static void drawBlackout(Graphics2D g, GameSnapshot s, int left, int top, int size) {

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
        dark.drawRect(left, top, width - 1, height - 1);

        dark.dispose();
    }

    /**
     * HOLD / NEXT 칸에 블록 하나를 작게 그립니다. kind는 블록 문자('T', 'I' 등)입니다. 블록의 가장 왼쪽 위가 (left, top)에 오도록 위치를
     * 맞춥니다.
     */
    private static void preview(Graphics2D g, char kind, int left, int top, int size) {
        Shape shape = new Shape();
        Tetrominoes type = Tetrominoes.NoShape;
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

    /** "x:y:종류" 형식의 칸 하나(스냅샷의 active / ghost 조각)를 해석해서 그립니다. 형식이 잘못되었거나 보드 밖이면 그리지 않습니다. */
    private static void drawCoord(
            Graphics2D g, String part, int left, int top, int size, float alpha) {
        String[] split = part.split(":");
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
     */
    private void panel(Graphics2D g, GameSnapshot state, int left, int player) {
        board(g, state, left, TOP, CELL);
        int side = left + 268; // 정보 칸의 x 위치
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
        if (!duel && best >= 0) {
            g.drawString("이 모드 최고 " + String.format("%,d", best) + "점", side, y);
        }
        y += line;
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
        if (state.doubleActive) {
            g.drawString("✦ 현재 블록 점수 2배", side, y);
            y += line;
        }
        if (state.fillActive) {
            g.drawString("✦ 놓으면 주변 빈칸 채움", side, y);
            y += line;
        }
        if (!state.weather.isEmpty()) {
            g.setColor(new Color(250, 194, 107));
            g.drawString(weatherText(state.weather), side, y);
            y += line;
        }
        g.setColor(new Color(175, 195, 222));
        g.drawString(state.message, side, y);
        y += line;
        if (bombPlayer == player) {
            g.setColor(new Color(252, 176, 86));
            g.drawString(bombHint, side, y);
        } // 폭탄 위치 고르는 중 안내
        overlay(g, state, left, player);
    }

    /** HOLD 블록과 NEXT 블록들을 그립니다. 바로 다음 블록은 크게, 그다음 3개는 작게 세로로 놓습니다. 정전 중에는 NEXT 대신 "정전"을 표시합니다. */
    private static void drawPreviews(Graphics2D g, GameSnapshot state, int side, int previewTop) {
        if (!state.hold.isEmpty()) {
            preview(g, state.hold.charAt(0), side + 4, previewTop, 16);
        }
        if (!state.next.isEmpty()) {
            preview(g, state.next.charAt(0), side + 92, previewTop, 16);
        }
        for (int i = 1; i < Math.min(SHOWN_NEXT, state.next.length()); i++) {
            preview(g, state.next.charAt(i), side + 168, previewTop - 6 + (i - 1) * 40, 8);
        }
        if (state.next.isEmpty() && state.weather.equals(GameEngine.BLACKOUT)) {
            g.setColor(new Color(250, 194, 107));
            g.drawString("정전", side + 92, previewTop + 30);
        }
    }

    /** 날씨 이름에 맞는 설명 문구를 돌려줍니다. */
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
     */
    private void overlay(Graphics2D g, GameSnapshot state, int left, int player) {
        String title = overlayTitle[player];
        String subtitle = overlaySubtitle[player];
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
     */
    @Override
    protected void paintComponent(Graphics graphics) {
        super.paintComponent(graphics); // 배경 지우기
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); // 모서리를 부드럽게
        g.setFont(new Font(FONT, Font.PLAIN, 15));
        g.setColor(new Color(206, 220, 242));
        if (states[0] == null) {
            g.drawString(names[0], LEFT, 16);
            g.drawString("모드를 선택하세요", LEFT + 40, 100);
            if (unfocused) {
                g.drawString("창이 비활성화됨 · 게임 창을 클릭하세요", LEFT + 40, 130);
            }
            g.dispose();
            return;
        }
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
        g.drawString(names[0] + (roomInfo.isEmpty() ? "" : "  ·  " + roomInfo), LEFT, 16);
        panel(g, states[0], LEFT, 0);
        for (int i = 0; i < opponents.size() && i < 4; i++) {
            // 2열로 배치: i가 짝수면 왼쪽 열, 홀수면 오른쪽 열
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
