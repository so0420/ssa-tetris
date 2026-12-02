package kr.ac.jbnu.se.tetris;

import java.io.Serializable;
import java.util.Properties;

/**
 * 게임 상태를 찍어 둔 작은 "한 프레임" 데이터. 화면 그리기, 서버와의 통신, 리플레이 저장에 함께 씁니다. 보드 행은 위에서 아래 순서입니다. 필드가 public이라 고칠
 * 수는 있지만, 한 번 만든 뒤에는 바꾸지 않고 읽기만 하는 용도로 씁니다.
 */
public final class GameSnapshot implements Serializable {
    private static final long serialVersionUID = 1L; // 직렬화 버전 (리플레이 파일 호환용)
    // board: 22×10 = 220글자, 행 순서대로 이어 붙인 보드 (' ' 빈칸, 'G' 방해 줄, 'F' 채우기 칸, 소문자 = 2배 블록)
    // active / ghost: 현재 블록과 착지 예상 위치. "x:y:종류;" 4개를 이어 붙인 문자열
    // next: 다음 블록 문자들 (정전 중에는 빈 문자열), hold: 보관한 블록 문자 한 개 또는 ""
    // weather: "", "wind"(강풍), "quake"(지진), "blackout"(정전) / message: 화면에 띄울 안내 문구 / mode: 게임 모드 키
    public String board = "",
            active = "",
            ghost = "",
            next = "",
            hold = "",
            weather = "",
            message = "",
            mode = "";
    // remainingRows: 블록이 하나라도 있는 줄 수, metric: 대전 승부값(제거한 줄 − remainingRows),
    // pieces: 놓은 블록 수, bombCells: 폭탄으로 지운 칸 수, pending: 아직 들어오지 않은 방해 줄 수
    public int score,
            lines,
            combo,
            maxCombo,
            tSpins,
            level,
            remainingRows,
            metric,
            pieces,
            bombCells,
            pending;
    // fill / bomb / doubleItem: 남은 아이템 개수, elapsed: 경과 초, limit: 제한 시간(초, 없으면 0)
    public int fill, bomb, doubleItem, elapsed, limit;
    // dead: 탈락/실패, completed: 미션 성공, doubleActive / fillActive: 현재 블록에 아이템이 걸려 있는지
    public boolean dead, paused, completed, doubleActive, fillActive;

    /**
     * 서버 응답으로 보내기 위해 모든 필드를 Properties(키=값 텍스트)로 바꿉니다. prefix를 키 앞에 붙여서(예: "self.score",
     * "p1.score") 한 응답에 여러 플레이어를 담을 수 있습니다. 숫자와 불리언 필드는 이름으로 리플렉션(getField)을 써서 읽습니다.
     */
    public Properties properties(String prefix) {
        Properties p = new Properties();
        p.setProperty(prefix + "board", board);
        p.setProperty(prefix + "active", active);
        p.setProperty(prefix + "ghost", ghost);
        p.setProperty(prefix + "next", next);
        p.setProperty(prefix + "hold", hold);
        p.setProperty(prefix + "weather", weather);
        p.setProperty(prefix + "message", message);
        p.setProperty(prefix + "mode", mode);
        // int 필드들: 이름으로 필드를 찾아 값을 문자열로 저장
        for (String name :
                new String[] {
                    "score",
                    "lines",
                    "combo",
                    "maxCombo",
                    "tSpins",
                    "level",
                    "remainingRows",
                    "metric",
                    "pieces",
                    "bombCells",
                    "pending",
                    "fill",
                    "bomb",
                    "doubleItem",
                    "elapsed",
                    "limit"
                }) {
            try {
                p.setProperty(
                        prefix + name, String.valueOf(getClass().getField(name).getInt(this)));
            } catch (ReflectiveOperationException ex) {
                throw new IllegalStateException(ex);
            } // 필드 이름 오타 등 프로그래밍 오류
        }
        // boolean 필드들
        for (String name :
                new String[] {"dead", "paused", "completed", "doubleActive", "fillActive"}) {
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
     */
    public static GameSnapshot from(Properties p, String prefix) {
        GameSnapshot s = new GameSnapshot();
        // 문자열 필드들
        for (String name :
                new String[] {
                    "board", "active", "ghost", "next", "hold", "weather", "message", "mode"
                }) {
            try {
                s.getClass().getField(name).set(s, p.getProperty(prefix + name, ""));
            } catch (ReflectiveOperationException ex) {
                throw new IllegalStateException(ex);
            }
        }
        // int 필드들
        for (String name :
                new String[] {
                    "score",
                    "lines",
                    "combo",
                    "maxCombo",
                    "tSpins",
                    "level",
                    "remainingRows",
                    "metric",
                    "pieces",
                    "bombCells",
                    "pending",
                    "fill",
                    "bomb",
                    "doubleItem",
                    "elapsed",
                    "limit"
                }) {
            try {
                s.getClass()
                        .getField(name)
                        .setInt(s, Integer.parseInt(p.getProperty(prefix + name, "0")));
            } catch (ReflectiveOperationException ex) {
                throw new IllegalStateException(ex);
            }
        }
        // boolean 필드들
        for (String name :
                new String[] {"dead", "paused", "completed", "doubleActive", "fillActive"}) {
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
