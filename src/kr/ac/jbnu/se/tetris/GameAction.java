package kr.ac.jbnu.se.tetris;

/**
 * 게임 조작의 종류입니다. 코드 안에서는 이 enum을 쓰고, 서버와 주고받거나 설정에 저장할 때만 {@link #key()} 문자열로 바꿉니다. 선언 순서는 키 설정 화면에
 * 보이는 순서이므로 바꾸지 않습니다.
 */
public enum GameAction {
    LEFT("left"), // 왼쪽으로 한 칸 이동
    RIGHT("right"), // 오른쪽으로 한 칸 이동
    SOFT("soft"), // 소프트 드롭: 한 칸 내리기 (칸당 1점)
    DROP("drop"), // 하드 드롭: 끝까지 내려 바로 고정 (칸당 2점)
    CW("cw"), // 시계 방향 회전
    CCW("ccw"), // 반시계 방향 회전
    HOLD("hold"), // 홀드: 현재 블록 보관/꺼내기 (블록 하나당 한 번)
    PAUSE("pause"), // 일시정지/재개 (대전 모드에서는 쓸 수 없음)
    FILL("fill"), // 채우기 아이템 켜기
    BOMB("bomb"), // 폭탄 아이템: 보드의 한 칸을 함께 지정해야 함
    DOUBLE("double"); // 2배 아이템 켜기

    // 서버 요청과 Preferences 키에 쓰는 문자열
    private final String key;

    /**
     * 조작 상수를 만듭니다.
     *
     * @param key 서버 요청과 설정 저장에 쓰는 소문자 문자열
     */
    GameAction(String key) {
        this.key = key;
    }

    /** 서버로 보내거나 설정에 저장할 때 쓰는 문자열(예: "left", "cw")을 돌려줍니다. */
    public String key() {
        return key;
    }

    /**
     * 문자열을 조작으로 바꿉니다.
     *
     * @param text "left", "cw" 같은 조작 문자열
     * @return 해당 조작. 모르는 문자열이나 null이면 null
     */
    public static GameAction parse(String text) {
        // 모든 조작의 문자열과 차례로 비교합니다. text가 null이면 equals가 false라 끝까지 돌고 null을 돌려줍니다.
        for (GameAction action : values()) {
            if (action.key.equals(text)) {
                return action;
            }
        }
        return null;
    }
}
