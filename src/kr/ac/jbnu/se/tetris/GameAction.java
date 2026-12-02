package kr.ac.jbnu.se.tetris;

/**
 * 게임 조작의 종류입니다. 코드 안에서는 이 enum을 쓰고, 서버와 주고받거나 설정에 저장할 때만 {@link #key()} 문자열로 바꿉니다. 선언 순서는 키 설정 화면에
 * 보이는 순서이므로 바꾸지 않습니다.
 */
public enum GameAction {
    LEFT("left"),
    RIGHT("right"),
    SOFT("soft"),
    DROP("drop"),
    CW("cw"),
    CCW("ccw"),
    HOLD("hold"),
    PAUSE("pause"),
    FILL("fill"),
    BOMB("bomb"),
    DOUBLE("double");

    // 서버 요청과 Preferences 키에 쓰는 문자열
    private final String key;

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
        for (GameAction action : values()) {
            if (action.key.equals(text)) {
                return action;
            }
        }
        return null;
    }
}
