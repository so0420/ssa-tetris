package kr.ac.jbnu.se.tetris;

/**
 * 게임 모드의 종류입니다. 코드 안에서는 이 enum을 쓰고, 최고 점수 저장 키("best.모드")나 리플레이, 스냅샷에 넣을 때만 {@link #key()} 문자열로
 * 바꿉니다. AI와 LOCAL2는 화면(Tetris)에서 고르는 모드이고, 이때 엔진은 VERSUS 모드로 만듭니다.
 */
public enum GameMode {
    SOLO("solo"),
    PRACTICE("practice"),
    SPIN_PRACTICE("spin_practice"),
    AI("ai"),
    LOCAL2("local2"),
    SPRINT("sprint"),
    BOMB("bomb"),
    SCORE("score"),
    VERSUS("versus");

    // 저장 데이터와 스냅샷에 쓰는 문자열
    private final String key;

    GameMode(String key) {
        this.key = key;
    }

    /** 저장 키와 스냅샷에 쓰는 문자열(예: "solo", "spin_practice")을 돌려줍니다. */
    public String key() {
        return key;
    }

    /** 튜토리얼 모드(따라 하기, T-Spin 훈련)인지 알려 줍니다. 튜토리얼에서는 날씨 이벤트를 끕니다. */
    public boolean isTutorial() {
        return this == PRACTICE || this == SPIN_PRACTICE;
    }

    /**
     * 문자열을 모드로 바꿉니다.
     *
     * @param key "solo", "versus" 같은 모드 문자열
     * @return 해당 모드
     * @throws IllegalArgumentException 모르는 모드 문자열일 때
     */
    public static GameMode fromKey(String key) {
        for (GameMode mode : values()) {
            if (mode.key.equals(key)) {
                return mode;
            }
        }
        throw new IllegalArgumentException("알 수 없는 게임 모드입니다: " + key);
    }
}
