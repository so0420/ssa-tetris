package kr.ac.jbnu.se.tetris;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

/**
 * {@link TetrisServer}의 규칙 테스트입니다. 방(인원, 관전, 방장 넘기기, 재대결), 승자 판정, 계정(가입, 로그인 제한, 탈퇴), 입력 검사(조작 종류,
 * 조작 속도, 명령 검사 순서), 서버 타이머(tickRooms)를 확인합니다.
 *
 * <p>네트워크나 실제 시간 대기 없이 돌리기 위해, HTTP를 거치지 않고 private 메서드 command(Map)를 리플렉션으로 직접 부릅니다. 그래서
 * serveApi()가 붙이는 _ip, _secure 필드는 테스트가 필요할 때 직접 넣습니다(없으면 IP는 "local", HTTPS 검사는 통과). 시간이 걸리는
 * 상황(180초 경기 종료 등)은 방의 elapsed 같은 내부 필드를 바꿔 만듭니다. 계정 파일은 임시 폴더에 만들고 끝나면 지웁니다. 실행: {@code java -ea
 * -cp build/classes:out kr.ac.jbnu.se.tetris.ServerRulesTest}, 통과하면 "ServerRulesTest OK"를 출력합니다.
 */
public final class ServerRulesTest {
    private static final Method COMMAND; // TetrisServer의 private command(Map<String, String>) 메서드

    // 클래스를 불러올 때 command 메서드를 한 번 찾아 둡니다. 서버 코드에서 이름이나 인자가 바뀌면 여기서 바로 실패합니다.
    static {
        try {
            COMMAND = TetrisServer.class.getDeclaredMethod("command", Map.class);
            COMMAND.setAccessible(true);
        } catch (Exception ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    /**
     * 서버에 요청 하나를 보낸 것처럼 command()를 직접 부릅니다.
     *
     * @param server 요청을 받을 서버
     * @param pairs 요청 필드를 "이름", "값", "이름", "값" ... 순서로 나열 (예: "cmd", "join", "room", 코드)
     * @return 서버 응답
     * @throws Exception 서버가 던진 예외를 리플렉션 포장(InvocationTargetException)을 벗겨 그대로 던짐 (거절은
     *     IllegalArgumentException)
     */
    private static Properties call(TetrisServer server, String... pairs) throws Exception {
        Map<String, String> fields = new HashMap<>();
        // 두 개씩 묶어 이름 → 값으로 넣음
        for (int i = 0; i < pairs.length; i += 2) {
            fields.put(pairs[i], pairs[i + 1]);
        }
        try {
            return (Properties) COMMAND.invoke(server, fields);
        } catch (InvocationTargetException ex) {
            // 테스트가 서버의 실제 예외(IllegalArgumentException 등)를 잡을 수 있도록 원인 예외로 바꿔 던짐
            throw (Exception) ex.getCause();
        }
    }

    /**
     * 요청이 거절(IllegalArgumentException)되는지 확인합니다. 받아들여지면 테스트를 실패시킵니다.
     *
     * @param pairs {@link #call}과 같은 형식의 요청 필드
     * @throws AssertionError 요청이 받아들여졌을 때
     */
    private static void rejected(TetrisServer server, String... pairs) throws Exception {
        try {
            call(server, pairs);
            throw new AssertionError("invalid request was accepted");
        } catch (IllegalArgumentException expected) {
            // 기대한 거절
        }
    }

    /**
     * 요청이 정해진 오류 문구로 거절되는지 확인합니다. 어느 검사에서 걸렸는지까지 확인할 때 씁니다.
     *
     * @param message 서버가 돌려줘야 하는 오류 문구 (정확히 같아야 함)
     * @param pairs {@link #call}과 같은 형식의 요청 필드
     * @throws AssertionError 받아들여졌거나 다른 문구로 거절되었을 때
     */
    private static void rejectedWith(TetrisServer server, String message, String... pairs)
            throws Exception {
        try {
            call(server, pairs);
            throw new AssertionError("invalid request was accepted");
        } catch (IllegalArgumentException expected) {
            check(message.equals(expected.getMessage()), "error message: " + expected.getMessage());
        }
    }

    /**
     * owner의 private 필드 값을 읽습니다 (서버의 rooms, 방의 games 등).
     *
     * @param owner 필드를 가진 객체 (그 객체의 실제 클래스에 선언된 필드만 찾음)
     * @param name 필드 이름
     * @return 필드 값
     */
    private static Object field(Object owner, String name) throws Exception {
        Field f = owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(owner);
    }

    /**
     * owner의 private 숫자 필드에 값을 넣습니다. 줄 수, 점수, 경과 시간 등을 바꿔 원하는 상황을 바로 만듭니다.
     *
     * @param name 필드 이름
     * @param value 넣을 값 (int 필드에는 Integer, double 필드에는 Double을 넘김)
     */
    private static void number(Object owner, String name, Number value) throws Exception {
        Field f = owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(owner, value);
    }

    /**
     * 조건이 거짓이면 테스트를 실패시킵니다.
     *
     * @param value 참이어야 하는 조건
     * @param message 실패했을 때 보여 줄 설명
     * @throws AssertionError value가 false일 때
     */
    private static void check(boolean value, String message) {
        if (!value) {
            throw new AssertionError(message);
        }
    }

    /**
     * 모든 서버 규칙 테스트를 차례로 실행합니다. 계정 파일은 임시 폴더에 만들고, 성공하든 실패하든 마지막에 지웁니다.
     *
     * @param args 쓰지 않음
     * @throws Exception 리플렉션 실패, 예상하지 못한 서버 예외, 또는 검사 실패(AssertionError)
     */
    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("tetris-rules-");
        try {
            // 5인 방: 손님 6명 중 5명이 방을 채우고, 6번째는 참가가 거절되어 관전만 할 수 있어야 함
            TetrisServer server = new TetrisServer(dir.resolve("accounts.properties"));
            Properties[] guests = new Properties[6];
            for (int i = 0; i < guests.length; i++) {
                guests[i] = call(server, "cmd", "guest");
            }
            String host = guests[0].getProperty("token");
            String code = call(server, "cmd", "create", "token", host).getProperty("room");
            for (int i = 1; i < 5; i++) {
                call(server, "cmd", "join", "token", guests[i].getProperty("token"), "room", code);
            }
            String observer = guests[5].getProperty("token");
            rejected(server, "cmd", "join", "token", observer, "room", code); // 최대 인원(5명) 초과
            call(server, "cmd", "spectate", "token", observer, "room", code);
            call(server, "cmd", "start", "token", host, "room", code);
            Properties state = call(server, "cmd", "state", "token", host, "room", code);
            check(state.getProperty("count").equals("5"), "five-player room");
            // 방 시드를 공유하므로 모든 참가자의 다음 블록 목록이 같아야 함
            check(
                    state.getProperty("p0.next").equals(state.getProperty("p1.next")),
                    "same initial sequence for opponents");
            // 관전자는 조작할 수 없고, 정해진 조작 이름이 아닌 요청(점수 조작 시도 등)은 거절
            rejected(server, "cmd", "action", "token", observer, "room", code, "action", "drop");
            rejected(server, "cmd", "action", "token", host, "room", code, "action", "setScore");

            // 시간 종료 승자: 점수가 아니라 승부값(지운 줄 − 블록이 남은 줄)으로 정해야 함
            // 방장: 10줄, 9999점, 4줄에 블록 → 승부값 6 / 두 번째 참가자: 9줄, 100점, 1줄에 블록 → 승부값 8 (승리)
            Map<String, Object> rooms = (Map<String, Object>) field(server, "rooms");
            Object room = rooms.get(code);
            Map<String, GameEngine> games = (Map<String, GameEngine>) field(room, "games");
            GameEngine first = games.get(host), second = games.get(guests[1].getProperty("token"));
            number(first, "lines", 10);
            number(first, "score", 9999);
            char[][] firstBoard = (char[][]) field(first, "board");
            for (int row = 18; row < 22; row++) {
                firstBoard[row][0] = 'G';
            }
            number(second, "lines", 9);
            number(second, "score", 100);
            ((char[][]) field(second, "board"))[21][0] = 'G';
            // 경과 시간을 180초로 바꾸고 finish()를 직접 불러 시간 종료 판정을 실행
            number(room, "elapsed", 180.0);
            Method finish = room.getClass().getDeclaredMethod("finish");
            finish.setAccessible(true);
            finish.invoke(room);
            state = call(server, "cmd", "state", "token", observer, "room", code);
            check(
                    state.getProperty("result").equals(guests[1].getProperty("name") + " 승리"),
                    "timeout winner uses cleared minus remaining rows");

            // 대기 중인 방에서 방장이 나가면 남은 사람에게 방장이 넘어가야 함
            String transfer = call(server, "cmd", "create", "token", host).getProperty("room");
            String nextHost = guests[1].getProperty("token");
            call(server, "cmd", "join", "token", nextHost, "room", transfer);
            call(server, "cmd", "leave", "token", host, "room", transfer);
            check(
                    call(server, "cmd", "state", "token", nextHost, "room", transfer)
                            .getProperty("host")
                            .equals("true"),
                    "host transfers on leave");

            // 회원 계정: 같은 계정의 두 번째 로그인(duplicate)으로는 같은 방에 또 들어갈 수 없음
            String username = "rules_user", password = "rules_password_123";
            String account =
                    call(server, "cmd", "register", "name", username, "password", password)
                            .getProperty("token");
            String accountRoom =
                    call(server, "cmd", "create", "token", account).getProperty("room");
            String duplicate =
                    call(server, "cmd", "login", "name", username, "password", password)
                            .getProperty("token");
            rejected(server, "cmd", "join", "token", duplicate, "room", accountRoom);
            call(server, "cmd", "join", "token", host, "room", accountRoom);
            call(server, "cmd", "start", "token", account, "room", accountRoom);
            // 경기 중에 탈퇴하면: 그 계정의 모든 토큰이 무효가 되고, 방 기록의 이름은 "탈퇴한 사용자"로 가려지고,
            // 랭킹에서 빠지고, 계정 파일에서도 지워져 서버를 다시 시작해도 로그인할 수 없어야 함
            call(server, "cmd", "delete", "token", account, "password", password);
            rejected(server, "cmd", "profile", "token", duplicate);
            check(
                    call(server, "cmd", "state", "token", host, "room", accountRoom)
                            .getProperty("p0.name")
                            .equals("탈퇴한 사용자"),
                    "deletion anonymizes room history");
            check(
                    !call(server, "cmd", "leaderboard").getProperty("ranking").contains(username),
                    "deletion removes ranking");
            TetrisServer restarted = new TetrisServer(dir.resolve("accounts.properties"));
            rejected(restarted, "cmd", "login", "name", username, "password", password);

            // 3인 방: 기권한 사람은 시간 종료 판정에서 이길 수 없음 (계정 파일을 따로 쓰는 새 서버)
            TetrisServer rules = new TetrisServer(dir.resolve("rules.properties"));
            String[] t = new String[3], n = new String[3]; // 세 손님의 토큰과 이름
            for (int i = 0; i < 3; i++) {
                Properties g = call(rules, "cmd", "guest");
                t[i] = g.getProperty("token");
                n[i] = g.getProperty("name");
            }
            String three = call(rules, "cmd", "create", "token", t[0]).getProperty("room");
            call(rules, "cmd", "join", "token", t[1], "room", three);
            call(rules, "cmd", "join", "token", t[2], "room", three);
            call(rules, "cmd", "start", "token", t[0], "room", three);
            Object threeRoom = ((Map<String, Object>) field(rules, "rooms")).get(three);
            Map<String, GameEngine> threeGames =
                    (Map<String, GameEngine>) field(threeRoom, "games");
            // 1줄 공격 4번은 두 상대에게 번갈아 가야 함 (한 사람에게 몰리면 안 됨) → 각각 대기 줄 2
            Method distribute =
                    threeRoom.getClass().getDeclaredMethod("distribute", String.class, int.class);
            distribute.setAccessible(true);
            for (int i = 0; i < 4; i++) {
                distribute.invoke(threeRoom, t[0], 1);
            }
            check(
                    threeGames.get(t[1]).snapshot().pending == 2
                            && threeGames.get(t[2]).snapshot().pending == 2,
                    "single-line attacks rotate between opponents");
            // 승부값이 가장 큰 t[0](20줄)이 경기 중에 나가 기권 → 살아 있는 사람 중 승부값이 큰 t[1](3줄)이 이겨야 함
            number(threeGames.get(t[0]), "lines", 20);
            call(rules, "cmd", "leave", "token", t[0], "room", three);
            number(threeGames.get(t[1]), "lines", 3);
            number(threeRoom, "elapsed", 180.0);
            Method finishThree = threeRoom.getClass().getDeclaredMethod("finish");
            finishThree.setAccessible(true);
            finishThree.invoke(threeRoom);
            check(
                    call(rules, "cmd", "state", "token", t[1], "room", three)
                            .getProperty("result")
                            .equals(n[1] + " 승리"),
                    "forfeited player is not ranked at the time limit");

            // 재대결은 아직 방에 있는 사람들로 같은 방을 다시 엽니다.
            // 나간 t[0]은 빠지고(2명), 요청한 t[1]이 방장이 되며, 방은 대기 상태로 돌아가야 함
            call(rules, "cmd", "rematch", "token", t[1], "room", three);
            state = call(rules, "cmd", "state", "token", t[1], "room", three);
            check(
                    state.getProperty("status").equals("waiting")
                            && state.getProperty("count").equals("2")
                            && state.getProperty("host").equals("true"),
                    "rematch keeps remaining players");
            rejected(rules, "cmd", "spectate", "token", t[1], "room", three); // 참가자는 자기 방을 관전할 수 없음

            // 계정 보호
            // "손님"으로 시작하는 이름은 가입 금지 (손님 계정으로 오해하지 않게)
            rejected(rules, "cmd", "register", "name", "손님99", "password", "abcdefgh1");
            // HTTPS가 아닌 경로(_secure=false)로 온 가입은 거절
            rejected(
                    rules,
                    "cmd",
                    "register",
                    "name",
                    "plain_user",
                    "password",
                    "abcdefgh1",
                    "_secure",
                    "false");
            String member =
                    call(
                                    rules,
                                    "cmd",
                                    "register",
                                    "name",
                                    "plain_user",
                                    "password",
                                    "abcdefgh1",
                                    "_ip",
                                    "1.1.1.1")
                            .getProperty("token");
            // 다른 IP(6.6.6.6)에서 틀린 비밀번호로 13번 시도 → 1분 12회 제한에 걸림
            for (int i = 0; i < 13; i++) {
                try {
                    call(
                            rules,
                            "cmd",
                            "login",
                            "name",
                            "plain_user",
                            "password",
                            "wrong-password",
                            "_ip",
                            "6.6.6.6");
                } catch (IllegalArgumentException ignored) {
                    // 비밀번호 오류 또는 횟수 제한: 어느 쪽이든 거절이면 됨
                }
            }
            // 그 IP에서는 맞는 비밀번호도 막히지만, 제한은 IP+이름 단위이므로 원래 주인(1.1.1.1)은 계속 로그인할 수 있어야 함
            rejected(
                    rules,
                    "cmd",
                    "login",
                    "name",
                    "plain_user",
                    "password",
                    "abcdefgh1",
                    "_ip",
                    "6.6.6.6");
            call(
                    rules,
                    "cmd",
                    "login",
                    "name",
                    "plain_user",
                    "password",
                    "abcdefgh1",
                    "_ip",
                    "1.1.1.1");
            // 로그아웃한 토큰은 더 이상 쓸 수 없음
            call(rules, "cmd", "logout", "token", member);
            rejected(rules, "cmd", "profile", "token", member);

            // command 안의 검사 순서: HTTPS → 세션 → 방 → 모르는 명령. 오류 문구로 어느 단계에서 걸렸는지 확인
            String visitor = call(rules, "cmd", "guest").getProperty("token");
            // 토큰이 없으면 명령 이름이 틀려도 먼저 "로그인 필요"
            rejectedWith(rules, "로그인이 필요합니다", "cmd", "profile");
            rejectedWith(rules, "로그인이 필요합니다", "cmd", "nonsense");
            // 토큰이 없어도 HTTPS 검사가 세션 검사보다 먼저
            rejectedWith(rules, "계정 작업은 HTTPS 주소로만 할 수 있습니다", "cmd", "delete", "_secure", "false");
            // 세션이 있으면, 방 코드가 없거나 틀린 경우 명령 이름보다 방 확인이 먼저
            rejectedWith(rules, "방을 찾을 수 없습니다", "cmd", "nonsense", "token", visitor);
            rejectedWith(
                    rules, "방을 찾을 수 없습니다", "cmd", "state", "token", visitor, "room", "ZZZZZZZ");
            // 방이 있어야 비로소 모르는 명령, 참가하지 않은 방 같은 오류가 나옴
            rejectedWith(rules, "알 수 없는 요청입니다", "cmd", "nonsense", "token", visitor, "room", three);
            rejectedWith(rules, "방에 참여하지 않았습니다", "cmd", "state", "token", visitor, "room", three);
            // 랭킹 조회는 로그인 없이 됨
            check(
                    call(rules, "cmd", "leaderboard").getProperty("ranking").contains("plain_user"),
                    "leaderboard needs no session");

            // AI 방은 만들자마자 경기 시간 전체(180초)로 시작하고, 방 코드는 대소문자를 가리지 않습니다(소문자로 조회).
            String aiRoom = call(rules, "cmd", "ai", "token", visitor).getProperty("room");
            state =
                    call(
                            rules,
                            "cmd",
                            "state",
                            "token",
                            visitor,
                            "room",
                            aiRoom.toLowerCase(java.util.Locale.ROOT));
            check(
                    state.getProperty("status").equals("running")
                            && state.getProperty("type").equals("ai")
                            && state.getProperty("count").equals("2")
                            && state.getProperty("seconds").equals("180")
                            && state.getProperty("p1.name").equals("AI"),
                    "ai room is running with 180 seconds left");
            // 온라인에는 일시정지가 없음 (허용 조작 목록에 pause가 없고, 속도 제한 횟수에도 들어가지 않음)
            rejectedWith(
                    rules,
                    "알 수 없는 조작입니다",
                    "cmd",
                    "action",
                    "token",
                    visitor,
                    "room",
                    aiRoom,
                    "action",
                    "pause");
            // 조작 속도 제한: 1초 창에 40번까지는 받고, 곧바로 보낸 41번째는 거절 (40번이 1초 안에 끝난다고 가정)
            for (int i = 0; i < 40; i++) {
                call(rules, "cmd", "action", "token", visitor, "room", aiRoom, "action", "left");
            }
            rejectedWith(
                    rules,
                    "조작 속도가 너무 빠릅니다",
                    "cmd",
                    "action",
                    "token",
                    visitor,
                    "room",
                    aiRoom,
                    "action",
                    "left");

            // 타이머 한 번이 시간이 다 된 경기를 끝내고, 회원 기록은 한 번만 남겨야 합니다.
            // 경과 시간을 180초로 바꾼 뒤 tickRooms를 두 번 부름: 첫 번째에 끝나고, 두 번째에는 다시 기록하지 않아야 함
            Method tickRooms = TetrisServer.class.getDeclaredMethod("tickRooms");
            tickRooms.setAccessible(true);
            String ranked =
                    call(
                                    rules,
                                    "cmd",
                                    "login",
                                    "name",
                                    "plain_user",
                                    "password",
                                    "abcdefgh1",
                                    "_ip",
                                    "1.1.1.1")
                            .getProperty("token");
            String rankedRoom = call(rules, "cmd", "ai", "token", ranked).getProperty("room");
            number(((Map<String, Object>) field(rules, "rooms")).get(rankedRoom), "elapsed", 180.0);
            tickRooms.invoke(rules);
            tickRooms.invoke(rules);
            state = call(rules, "cmd", "state", "token", ranked, "room", rankedRoom);
            check(
                    state.getProperty("status").equals("ended")
                            && !state.getProperty("result").isEmpty()
                            && state.getProperty("seconds").equals("0"),
                    "timer step finishes the match at the time limit");
            check(
                    call(rules, "cmd", "profile", "token", ranked).getProperty("games").equals("1"),
                    "finished match is recorded once");

            // 진행 중 예외가 나는 방은 기록하고 건너뛰며, 그 뒤의 방들은 계속 진행되어야 합니다.
            // 서버가 남기는 오류 로그가 테스트 출력을 어지럽히지 않도록 잠시 로그를 끔
            java.util.logging.Logger serverLog =
                    java.util.logging.Logger.getLogger(TetrisServer.class.getName());
            serverLog.setLevel(java.util.logging.Level.OFF);
            String brokenOwner = call(rules, "cmd", "guest", "_ip", "2.2.2.1").getProperty("token");
            String healthyOwner =
                    call(rules, "cmd", "guest", "_ip", "2.2.2.2").getProperty("token");
            // rooms는 만든 순서를 지키므로(LinkedHashMap) 고장 난 방이 정상 방보다 먼저 처리됨
            String brokenRoom = call(rules, "cmd", "ai", "token", brokenOwner).getProperty("room");
            String healthyRoom =
                    call(rules, "cmd", "ai", "token", healthyOwner).getProperty("room");
            Map<String, Object> ruleRooms = (Map<String, Object>) field(rules, "rooms");
            // 게임 자리에 null을 넣어 방 진행(tick) 중 NullPointerException이 나게 만듦
            ((Map<String, GameEngine>) field(ruleRooms.get(brokenRoom), "games"))
                    .put(brokenOwner, null);
            tickRooms.invoke(rules);
            check(
                    (Double) field(ruleRooms.get(healthyRoom), "elapsed") > 0,
                    "a failing room does not stop the rooms after it");
            // 뒷정리: 고장 난 방을 지우고 로그 수준을 원래대로(null = 부모 로거 설정을 따름) 되돌림
            ruleRooms.remove(brokenRoom);
            serverLog.setLevel(null);
            System.out.println("ServerRulesTest OK");
        } finally {
            // 임시 폴더 정리: 깊은 경로부터(역순 정렬) 지워야 폴더보다 안의 파일이 먼저 지워짐
            try (java.util.stream.Stream<Path> files = Files.walk(dir)) {
                for (Path p : files.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }
}
