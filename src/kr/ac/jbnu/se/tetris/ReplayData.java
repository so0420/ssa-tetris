package kr.ac.jbnu.se.tetris;

import java.io.Serializable;
import java.util.List;

/**
 * 파일로 저장하는 리플레이 한 판의 데이터. 자바 직렬화로 {@code ~/.tetris2026/replays}에 저장하고, 리플레이 창에서 프레임을 하나씩 다시 그립니다.
 * 저장과 읽기는 ReplayStore가 하고, 화면은 Tetris의 리플레이 창이 그립니다. 필드는 모두 직렬화되므로 필드를 바꾸면 이미 저장된 파일과 호환이 깨질 수
 * 있습니다.
 */
public final class ReplayData implements Serializable {
    private static final long serialVersionUID = 1L; // 직렬화 버전. 바꾸면 예전 리플레이 파일을 읽지 못함
    // 리플레이 창 제목과 첫 장면의 보드 위쪽 안내에 보일 제목: 저장 시각 + 라벨 (예: "2026-11-30 14:05 AI 대전").
    // 리플레이 목록에는 이 값이 아니라 파일 이름(ReplayStore.displayName)이 보입니다.
    public final String title;
    public final List<GameSnapshot> frames; // 시간 순서대로 기록된 화면 프레임들(리플레이 창 슬라이더의 장면들)
    public final GameSnapshot result; // 게임 종료 시점의 최종 상태 (점수, 줄 수 등). 리플레이 창 아래 요약에 씀

    /**
     * 모드별 최고 점수("best." + 모드)를 찾을 때 쓰는 모드 키. 오프라인은 GameMode.key()(예: "sprint"), 온라인 경기는 "online"이고,
     * mode 필드가 없던 형식의 파일을 읽으면 null입니다.
     */
    public final String mode;

    /**
     * 리플레이 데이터를 만듭니다. 만든 뒤에는 필드가 다른 값을 가리키지 않습니다(모든 필드 final). 목록과 스냅샷은 복사하지 않고 그대로 담습니다.
     *
     * @param title 리플레이 제목(저장 시각 + 라벨)
     * @param frames 시간 순서의 프레임 목록
     * @param result 최종 상태 스냅샷
     * @param mode 모드 키(오프라인 GameMode.key(), 온라인 "online")
     */
    public ReplayData(String title, List<GameSnapshot> frames, GameSnapshot result, String mode) {
        this.title = title;
        this.frames = frames;
        this.result = result;
        this.mode = mode;
    }
}
