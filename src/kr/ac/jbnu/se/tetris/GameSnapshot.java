package kr.ac.jbnu.se.tetris;

import java.io.Serializable;
import java.util.Properties;

/**
 * 게임 상태를 찍어 둔 작은 "한 프레임" 데이터. 화면 그리기, 서버와의 통신, 리플레이 저장에 함께 씁니다. 보드 행은 위에서 아래 순서입니다. 필드가 public이라 고칠
 * 수는 있지만, 한 번 만든 뒤에는 바꾸지 않고 읽기만 하는 용도로 씁니다.
 *
 * <p>{@link GameEngine#snapshot()}이 만들고, {@link Board}가 그리며, 서버는 {@link #properties}로 응답에 싣고 클라이언트는
 * {@link #from}으로 되살립니다. 리플레이 파일({@link ReplayData})에는 자바 직렬화로 그대로 저장됩니다.
 */
public final class GameSnapshot implements Serializable {
    private static final long serialVersionUID = 1L; // 직렬화 버전 (리플레이 파일 호환용)

    // 서버와 주고받는 필드 이름 목록. 저장(properties)과 복원(from)이 같은 목록을 쓰므로, 새 필드는 public 필드로 선언하고 이름을
    // 알맞은 목록에 넣기만 하면 양쪽에 함께 반영됩니다. 이름은 아래 필드 이름과 정확히 같아야 합니다(리플렉션으로 찾음).
    private static final String[] STRING_FIELDS = {
        "board", "active", "ghost", "next", "hold", "weather", "message", "mode"
    };
    private static final String[] INT_FIELDS = {
        "score", "lines", "combo", "maxCombo", "tSpins", "level", "remainingRows", "metric",
        "pieces", "bombCells", "pending", "fill", "bomb", "doubleItem", "elapsed", "limit"
    };
    private static final String[] BOOLEAN_FIELDS = {
        "dead", "paused", "completed", "doubleActive", "fillActive"
    };
    // board: 22×10 = 220글자, 행 순서대로 이어 붙인 보드 (' ' 빈칸, 'G' 방해 줄, 'F' 채우기 칸, 소문자 = 2배 블록)
    // active / ghost: 현재 블록과 착지 예상 위치. "x:y:종류;" 4개를 이어 붙인 문자열
    // next: 다음 블록 문자들 (보통 5개, 정전 중에는 빈 문자열), hold: 보관한 블록 문자 한 개 또는 ""
    // weather: "", "wind"(강풍), "quake"(지진), "blackout"(정전) / message: 화면에 띄울 안내 문구 / mode: 게임 모드 키
    public String board = "";
    public String active = "";
    public String ghost = "";
    public String next = "";
    public String hold = "";
    public String weather = "";
    public String message = "";
    public String mode = "";
    // score: 점수, lines: 지운 줄 수, combo / maxCombo: 현재 / 최고 연속 줄 제거 수, tSpins: T-Spin 횟수, level:
    // 레벨(1~20)
    // remainingRows: 블록이 하나라도 있는 줄 수, metric: 대전 승부값(제거한 줄 − remainingRows),
    // pieces: 놓은 블록 수, bombCells: 폭탄으로 지운 칸 수, pending: 아직 들어오지 않은 방해 줄 수
    public int score;
    public int lines;
    public int combo;
    public int maxCombo;
    public int tSpins;
    public int level;
    public int remainingRows;
    public int metric;
    public int pieces;
    public int bombCells;
    public int pending;
    // fill / bomb / doubleItem: 남은 아이템 개수(0~3), elapsed: 경과 초(소수점 버림), limit: 제한 시간(초, 없으면 0)
    public int fill;
    public int bomb;
    public int doubleItem;
    public int elapsed;
    public int limit;
    // dead: 탈락/실패, paused: 일시정지 중, completed: 미션 성공, doubleActive / fillActive: 현재 블록에 아이템이 걸려 있는지
    public boolean dead;
    public boolean paused;
    public boolean completed;
    public boolean doubleActive;
    public boolean fillActive;

    /**
     * 서버 응답으로 보내기 위해 모든 필드를 Properties(키=값 텍스트)로 바꿉니다. prefix를 키 앞에 붙여서(예: "self.score",
     * "p1.score") 한 응답에 여러 플레이어를 담을 수 있습니다. 모든 필드는 이름 목록(STRING_FIELDS, INT_FIELDS,
     * BOOLEAN_FIELDS)을 돌며 리플렉션(getField)으로 읽습니다.
     *
     * @param prefix 모든 키 앞에 붙일 접두사 (예: "self.", "p0.", 리플레이 프레임은 "f0.")
     * @return 접두사가 붙은 키와 문자열 값의 목록
     * @throws IllegalStateException 목록의 이름과 맞는 public 필드가 없을 때 (프로그래밍 오류)
     */
    public Properties properties(String prefix) {
        Properties p = new Properties();
        // 문자열 필드들
        for (String name : STRING_FIELDS) {
            try {
                p.setProperty(prefix + name, (String) getClass().getField(name).get(this));
            } catch (ReflectiveOperationException ex) {
                throw new IllegalStateException(ex);
            }
        }
        // int 필드들: 이름으로 필드를 찾아 값을 문자열로 저장
        for (String name : INT_FIELDS) {
            try {
                p.setProperty(
                        prefix + name, String.valueOf(getClass().getField(name).getInt(this)));
            } catch (ReflectiveOperationException ex) {
                throw new IllegalStateException(ex);
            } // 필드 이름 오타 등 프로그래밍 오류
        }
        // boolean 필드들: "true" / "false" 문자열로 저장
        for (String name : BOOLEAN_FIELDS) {
            try {
                p.setProperty(
                        prefix + name, String.valueOf(getClass().getField(name).getBoolean(this)));
            } catch (ReflectiveOperationException ex) {
                throw new IllegalStateException(ex);
            }
        }
        return p;
    }

    /**
     * {@link #properties}의 반대: 서버 응답(Properties)에서 prefix가 붙은 값을 읽어 스냅샷을 만듭니다. 응답에 없는 값은 기본값("", 0,
     * false)으로 채웁니다.
     *
     * @param p 서버 응답 (여러 플레이어의 값이 접두사로 섞여 있어도 됨)
     * @param prefix 읽을 플레이어의 접두사 (예: "self.", "p0.")
     * @return 새로 만든 스냅샷
     * @throws NumberFormatException int 필드 값이 숫자가 아닐 때
     */
    public static GameSnapshot from(Properties p, String prefix) {
        GameSnapshot s = new GameSnapshot();
        // 문자열 필드들
        for (String name : STRING_FIELDS) {
            try {
                s.getClass().getField(name).set(s, p.getProperty(prefix + name, ""));
            } catch (ReflectiveOperationException ex) {
                throw new IllegalStateException(ex);
            }
        }
        // int 필드들: 없으면 "0"으로 보고 정수로 바꿈
        for (String name : INT_FIELDS) {
            try {
                s.getClass()
                        .getField(name)
                        .setInt(s, Integer.parseInt(p.getProperty(prefix + name, "0")));
            } catch (ReflectiveOperationException ex) {
                throw new IllegalStateException(ex);
            }
        }
        // boolean 필드들: "true"(대소문자 무시)만 true, 없거나 다른 값이면 false
        for (String name : BOOLEAN_FIELDS) {
            try {
                s.getClass()
                        .getField(name)
                        .setBoolean(s, Boolean.parseBoolean(p.getProperty(prefix + name, "false")));
            } catch (ReflectiveOperationException ex) {
                throw new IllegalStateException(ex);
            }
        }
        return s;
    }
}
