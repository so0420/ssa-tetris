package kr.ac.jbnu.se.tetris;

/**
 * 클라이언트(Tetris)와 서버(TetrisServer)가 주고받는 문자열을 한 곳에 모은 상수 모음입니다. 양쪽이 같은 상수를 쓰므로 한쪽만 바뀌어 어긋나는 일이 없습니다.
 * 이미 배포된 서버·클라이언트와 통신해야 하므로 값은 바꾸면 안 됩니다.
 */
final class Protocol {
    // 방 상태(응답의 status): waiting → running → ended 순서로 바뀜. 재대결하면 다시 waiting
    static final String WAITING = "waiting"; // 대기실(참가자 모집 중)
    static final String RUNNING = "running"; // 경기 중
    static final String ENDED = "ended"; // 경기 끝(결과 표시, 재대결 가능)

    // 방 종류(응답의 type)
    static final String TYPE_PRIVATE = "private"; // 방 코드를 알려 주고 모이는 초대 방(방장이 시작)
    static final String TYPE_MATCH = "match"; // 빠른 매칭 방(2명 이상 모이면 자동 시작)
    static final String TYPE_AI = "ai"; // 서버 AI와 겨루는 방(만들자마자 시작)

    // 서버 명령(요청의 cmd)
    static final String CMD_LOGOUT = "logout"; // 세션 종료
    static final String CMD_GUEST = "guest"; // 손님 세션 발급(로그인 불필요)
    static final String CMD_REGISTER = "register"; // 회원가입(name, password)
    static final String CMD_LOGIN = "login"; // 로그인(name, password)
    static final String CMD_LEADERBOARD = "leaderboard"; // 랭킹 조회(로그인 불필요)
    static final String CMD_DELETE = "delete"; // 회원 탈퇴(password)
    static final String CMD_PROFILE = "profile"; // 내 정보(최고 점수, 승리, 경기 수)
    static final String CMD_CREATE = "create"; // 초대 방 만들기(선택 필드 max: 최대 인원)
    static final String CMD_AI = "ai"; // AI 대전 방 만들기
    static final String CMD_MATCH = "match"; // 빠른 매칭 참가(max는 새 방을 만들 때만 반영)
    static final String CMD_JOIN = "join"; // 방 코드로 대기 중인 방에 참가(room)
    static final String CMD_SPECTATE = "spectate"; // 방 관전(room)
    static final String CMD_STATE = "state"; // 방 상태 폴링(room), 연결 유지 신호도 겸함
    static final String CMD_REMATCH = "rematch"; // 끝난 방에서 재대결 준비(room)
    static final String CMD_START = "start"; // 방장이 경기 시작(room)
    static final String CMD_ACTION = "action"; // 게임 조작 한 번(room, action, 폭탄이면 x, y)
    static final String CMD_LEAVE = "leave"; // 방 나가기(room), 경기 중이면 기권
    static final String CMD_REPLAY = "replay"; // 리플레이 프레임 받기(room)

    /** 클라이언트가 처음 접속하는 기본 서버 주소(끝의 / 없이). */
    static final String DEFAULT_SERVER = "https://server.so4.kr";

    /** 상수만 모은 클래스라 객체를 만들지 못하게 막습니다. */
    private Protocol() {}
}
