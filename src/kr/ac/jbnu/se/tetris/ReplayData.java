package kr.ac.jbnu.se.tetris;

import java.io.Serializable;
import java.util.List;

/**
 * 파일로 저장하는 리플레이 한 판의 데이터.
 * 자바 직렬화로 {@code ~/.tetris2026/replays}에 저장하고, 리플레이 창에서 프레임을 하나씩 다시 그립니다.
 */
public final class ReplayData implements Serializable {
    private static final long serialVersionUID = 1L;  // 직렬화 버전. 바꾸면 예전 리플레이 파일을 읽지 못함
    public final String title;                // 목록에 보일 제목 (예: "AI 대전")
    public final List<GameSnapshot> frames;   // 시간 순서대로 기록된 화면 프레임들
    public final GameSnapshot result;         // 게임 종료 시점의 최종 상태 (점수, 줄 수 등)
    /** 모드별 최고 점수에 쓰는 로컬 모드 키. 이 필드가 생기기 전에 저장된 리플레이에서는 null입니다. */
    public final String mode;

    /** 리플레이 데이터를 만듭니다. 만든 뒤에는 값이 바뀌지 않습니다(모든 필드 final). */
    public ReplayData(String title, List<GameSnapshot> frames, GameSnapshot result, String mode) {
        this.title = title;
        this.frames = frames;
        this.result = result;
        this.mode = mode;
    }
}
