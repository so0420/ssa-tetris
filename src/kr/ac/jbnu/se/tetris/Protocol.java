package kr.ac.jbnu.se.tetris;

/**
 * 클라이언트(Tetris)와 서버(TetrisServer)가 주고받는 문자열을 한 곳에 모은 상수 모음입니다. 양쪽이 같은 상수를 쓰므로 한쪽만 바뀌어 어긋나는 일이 없습니다.
 * 이미 배포된 서버·클라이언트와 통신해야 하므로 값은 바꾸면 안 됩니다.
 */
final class Protocol {
    // 방 상태(응답의 status)
    static final String WAITING = "waiting";
    static final String RUNNING = "running";
    static final String ENDED = "ended";

    // 방 종류(응답의 type)
    static final String TYPE_PRIVATE = "private";
    static final String TYPE_MATCH = "match";
    static final String TYPE_AI = "ai";

    // 서버 명령(요청의 cmd)
    static final String CMD_LOGOUT = "logout";
    static final String CMD_GUEST = "guest";
    static final String CMD_REGISTER = "register";
    static final String CMD_LOGIN = "login";
    static final String CMD_LEADERBOARD = "leaderboard";
    static final String CMD_DELETE = "delete";
    static final String CMD_PROFILE = "profile";
    static final String CMD_CREATE = "create";
    static final String CMD_AI = "ai";
    static final String CMD_MATCH = "match";
    static final String CMD_JOIN = "join";
    static final String CMD_SPECTATE = "spectate";
    static final String CMD_STATE = "state";
    static final String CMD_REMATCH = "rematch";
    static final String CMD_START = "start";
    static final String CMD_ACTION = "action";
    static final String CMD_LEAVE = "leave";
    static final String CMD_REPLAY = "replay";

    /** 클라이언트가 처음 접속하는 기본 서버 주소(끝의 / 없이). */
    static final String DEFAULT_SERVER = "https://server.so4.kr";

    private Protocol() {}
}
