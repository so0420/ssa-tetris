package kr.ac.jbnu.se.tetris;

import java.util.Map;
import java.util.Properties;

/**
 * 이미 실행 중인 서버에 실제 HTTP로 접속해 보는 연결 테스트입니다. 로컬 서버나 공개 HTTPS 도메인 모두에 쓸 수 있습니다. 손님 발급 → AI 방 만들기 → 상태
 * 조회 → 조작 한 번 → 방 나가기의 기본 흐름이 {@link NetworkClient}를 거쳐 끝까지 되는지 확인합니다.
 *
 * <p>실행: {@code java -cp build/classes:out kr.ac.jbnu.se.tetris.ServerSmokeTest [서버 주소]} (주소를 생략하면
 * http://localhost:1235). 통과하면 "ServerSmokeTest OK on 주소"를 출력합니다.
 */
public final class ServerSmokeTest {
    /**
     * 서버와 기본 흐름을 한 번 주고받습니다.
     *
     * @param args [0] 서버 주소 (선택, 예: https://server.so4.kr)
     * @throws Exception 접속 실패, 서버의 거절 응답(IllegalArgumentException), 또는 검사 실패(AssertionError)
     */
    public static void main(String[] args) throws Exception {
        NetworkClient client = new NetworkClient();
        client.setBase(args.length == 0 ? "http://localhost:1235" : args[0]);
        // 손님 토큰 발급: 응답의 token을 NetworkClient가 기억해 이후 요청에 자동으로 붙임
        client.call("guest", Map.of());
        // AI 방은 만들자마자 시작하므로, 상태가 running이고 참가자가 나와 AI 2명이어야 함
        String room = client.call("ai", Map.of()).getProperty("room");
        Properties before = client.call("state", Map.of("room", room));
        if (!before.getProperty("status").equals("running")
                || !before.getProperty("count").equals("2"))
            throw new AssertionError("AI room did not start");
        // 하드 드롭 한 번을 보낸 뒤, 서버가 계산한 내 상태(방을 만든 내가 p0)에 블록이 놓였는지 확인
        client.call("action", Map.of("room", room, "action", "drop"));
        Properties after = client.call("state", Map.of("room", room));
        GameSnapshot mine = GameSnapshot.from(after, "p0.");
        if (mine.pieces < 1 || mine.score < 0)
            throw new AssertionError("server did not apply move");
        // 방에서 나감 (경기 중이므로 서버에서는 기권 처리되고, AI만 남아 그 경기는 끝남)
        client.call("leave", Map.of("room", room));
        System.out.println("ServerSmokeTest OK on " + client.base());
    }
}
