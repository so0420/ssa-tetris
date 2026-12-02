package kr.ac.jbnu.se.tetris;

/**
 * 게임 모드의 종류입니다. 코드 안에서는 이 enum을 쓰고, 최고 점수 저장 키("best.모드")나 리플레이, 스냅샷에 넣을 때만 {@link #key()} 문자열로
 * 바꿉니다. AI와 LOCAL2는 화면(Tetris)에서 고르는 모드이고, 이때 엔진은 VERSUS 모드로 만듭니다.
 */
public enum GameMode {
    SOLO("solo"), // 혼자 하는 일반 게임 (제한 시간·목표 없음)
    PRACTICE("practice"), // 튜토리얼: 따라 하기
    SPIN_PRACTICE("spin_practice"), // 튜토리얼: T-Spin Double 훈련 (중력 없음, 블록 하나로 성공해야 함)
    AI("ai"), // 화면 전용: AI 대전 (엔진은 VERSUS)
    LOCAL2("local2"), // 화면 전용: 한 PC 2인 대전 (엔진은 VERSUS)
    SPRINT("sprint"), // 챕터 1 미션: 120초 안에 10줄 제거
    BOMB("bomb"), // 챕터 2 미션: 180초 안에 폭탄으로 8칸 제거 (폭탄 2개로 시작)
    SCORE("score"), // 챕터 3 미션: 180초 안에 3,000점
    VERSUS("versus"); // 대전 엔진 모드 (AI 대전, 2인 대전, 온라인). 일시정지 불가

    // 저장 데이터와 스냅샷에 쓰는 문자열
    private final String key;

    /**
     * 모드 상수를 만듭니다.
     *
     * @param key 저장 데이터와 스냅샷에 쓰는 소문자 문자열
     */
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
        // 모든 모드의 문자열과 차례로 비교하고, 맞는 것이 없으면 예외를 던집니다.
        for (GameMode mode : values()) {
            if (mode.key.equals(key)) {
                return mode;
            }
        }
        throw new IllegalArgumentException("알 수 없는 게임 모드입니다: " + key);
    }
}
