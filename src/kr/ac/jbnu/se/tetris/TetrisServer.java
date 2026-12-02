package kr.ac.jbnu.se.tetris;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import kr.ac.jbnu.se.tetris.AccountStore.Account;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Java만으로 만든 온라인 대전용 HTTP 서버입니다. 게임과 따로 실행하며, 오프라인 1인 게임은 이 서버에 접속하지 않습니다. 클라이언트는 조작 명령만 보내고, 서버가
 * 플레이어마다 GameEngine을 직접 돌려 점수와 보드를 계산합니다.
 */
public final class TetrisServer {
    private static final System.Logger LOG = System.getLogger(TetrisServer.class.getName());

    // AI 참가자 키. 방 상태(status), 방 종류(type), 명령 이름은 클라이언트와 같이 쓰는 Protocol에 있습니다.
    private static final String AI = "AI";

    // 요청과 응답에 쓰는 필드 이름
    private static final String FIELD_TOKEN = "token";
    private static final String FIELD_NAME = "name";
    private static final String FIELD_ROOM = "room";
    private static final String FIELD_PASSWORD = "password";
    private static final String CONTENT_TYPE = "Content-Type";

    private static final String NOT_IN_ROOM = "방에 참여하지 않았습니다";

    private static final long SESSION_IDLE_MS = 24L * 60 * 60 * 1000; // 하루 동안 안 쓴 세션은 만료
    private static final double AI_PACE = 1.0; // 온라인 AI는 1초에 블록 하나를 놓음

    // 요청 횟수 제한
    private static final int GUEST_LIMIT_PER_MINUTE = 20; // IP당 손님 발급
    private static final int REGISTER_LIMIT_PER_MINUTE = 5; // IP당 회원가입
    private static final int LOGIN_LIMIT_PER_MINUTE = 12; // IP+이름당 로그인/가입 시도
    private static final int ACTION_LIMIT_PER_SECOND = 40; // 토큰당 게임 조작
    private static final long ACTION_WINDOW_MS = 1000; // 조작 횟수를 세는 창 길이
    private static final long LIMIT_WINDOW_MS = 60_000; // 1분 단위 제한의 창 길이
    private static final long LIMIT_KEEP_MS = 120_000; // 이보다 오래된 제한 기록은 삭제

    // 방 진행 시간(초)
    private static final int DISCONNECT_SECONDS = 20; // 이만큼 요청이 없으면 연결이 끊긴 것으로 봄
    private static final int MATCH_START_DELAY_SECONDS = 3; // 빠른 매칭: 마지막 입장 뒤 시작까지 대기
    private static final int REMATCH_ABSENT_SECONDS = 5; // 재대결 때 이만큼 폴링이 끊긴 사람은 제외
    private static final int ENDED_ROOM_KEEP_SECONDS = 3600; // 끝난 방을 남겨 두는 시간
    private static final int WAITING_ROOM_KEEP_SECONDS = 1800; // 대기만 하는 방을 남겨 두는 시간
    private static final double NANOS_PER_SECOND = 1e9;

    private static final int MIN_ROOM_PLAYERS = 2;
    private static final int MAX_ROOM_PLAYERS = 5;
    private static final int RANKED_MIN_PIECES = 5; // 승리를 인정받으려면 상대가 놓아야 하는 블록 수
    private static final int LEADERBOARD_SIZE = 20;
    private static final int MAX_REPLAY_FRAMES = 1500;
    private static final int ROOM_CODE_LENGTH = 6;
    private static final int MAX_BODY_BYTES = 4096; // 요청 본문은 최대 4KB까지만 읽음(과도한 요청 방지)

    private static final int DEFAULT_PORT = 1235;
    private static final long TICK_MS = 50; // 게임 진행 타이머 주기(20Hz)
    private static final double TICK_SECONDS = TICK_MS / 1000.0; // 한 주기를 초로 바꾼 값

    /** 온라인에서 받는 조작 목록입니다(온라인에는 pause가 없음). */
    private static final Set<GameAction> ALLOWED_ACTIONS =
            Set.of(
                    GameAction.LEFT,
                    GameAction.RIGHT,
                    GameAction.CW,
                    GameAction.CCW,
                    GameAction.SOFT,
                    GameAction.DROP,
                    GameAction.HOLD,
                    GameAction.DOUBLE,
                    GameAction.FILL,
                    GameAction.BOMB);

    private static final SecureRandom RANDOM = new SecureRandom(); // 토큰과 방 시드 생성용 보안 난수

    // 계정과 세션: 회원 계정 저장소, 토큰 -> 이름, 토큰 -> 마지막 요청 시각(ms), 회원으로 로그인한 토큰 목록
    private final AccountStore accountStore; // 계정 목록, 계정 파일 읽기/쓰기, 비밀번호 해시 담당
    private final Map<String, String> sessions = new HashMap<>();
    private final Map<String, Long> sessionSeen = new HashMap<>();
    private final Set<String> authenticatedTokens = new HashSet<>();
    // 방 코드 -> 방 (만든 순서 유지)
    private final Map<String, Room> rooms = new LinkedHashMap<>();
    // 요청 횟수 제한 창 {창 시작 시각, 횟수}: 토큰별 조작, IP+이름별 로그인, IP+명령별 손님 발급/가입
    private final Map<String, long[]> limits = new HashMap<>();
    private final Map<String, long[]> authLimits = new HashMap<>();
    private final Map<String, long[]> ipLimits = new HashMap<>();
    private int guestCount; // 손님 이름 번호(손님1, 손님2, ...)

    /**
     * 온라인 대전 방 하나. 참가자 토큰마다 GameEngine을 하나씩 갖고, 모두 같은 시드로 같은 블록 순서를 받습니다. status는 "waiting"(대기) →
     * "running"(경기 중) → "ended"(종료) 순서로 바뀝니다. type은 "private"(초대 방), "match"(빠른 매칭), "ai"(AI
     * 대전)입니다.
     */
    private static final class Room {
        String code;
        String host; // 방장 토큰
        String status = Protocol.WAITING;
        String type = Protocol.TYPE_PRIVATE;
        String winner = ""; // 승자 토큰(없으면 빈 문자열)
        String result = "";
        int max = MAX_ROOM_PLAYERS; // 최대 참가 인원(2~5)
        long seed = RANDOM.nextLong(); // 블록 순서 시드(참가자 모두 공유)
        double elapsed; // 경기 경과 시간(초)
        long endedAt; // 종료 시각(nanoTime), 오래된 방 정리용
        final LinkedHashMap<String, GameEngine> games =
                new LinkedHashMap<>(); // 토큰 -> 그 사람의 게임 ("AI" 키는 AI)
        final Map<String, String> names = new HashMap<>(); // 토큰 -> 표시 이름
        final Set<String> spectators = new HashSet<>(); // 관전자 토큰
        final Map<String, Long> lastSeen = new HashMap<>(); // 토큰 -> 마지막 요청 시각(nanoTime), 연결 끊김 판정용
        double aiClock; // AI가 다음 수를 둘 때까지 쌓인 시간
        int attackTurn; // 공격을 돌아가며 보낼 때 다음 대상 순번
        long waitingSince = System.nanoTime(); // 대기 시작(또는 마지막 입장) 시각

        /** 경기를 시작합니다. 모든 참가자의 마지막 응답 시각을 지금으로 맞춰 시작하자마자 기권 처리되지 않게 합니다. */
        void start() {
            status = Protocol.RUNNING;
            elapsed = 0;
            for (String player : games.keySet()) {
                lastSeen.put(player, System.nanoTime());
            }
        }

        /**
         * 서버 타이머가 0.05초마다 부르는 방 진행 함수입니다. 대기 중: 응답이 끊긴 사람을 내보내고, 빠른 매칭은 2명 이상 모인 뒤 3초가 지나면 자동으로
         * 시작합니다. 경기 중: 각 게임의 시간을 진행하고, 20초 넘게 응답이 없는 사람은 기권 처리하며, 공격 줄을 나눠 보냅니다. 180초가 지나거나 살아 있는
         * 사람이 1명 이하가 되면 finish()로 경기를 끝냅니다.
         */
        void tick(double dt) {
            if (status.equals(Protocol.WAITING)) {
                dropIdleWaitingPlayers();
            }
            if (readyToAutoStart()) {
                start();
            }
            if (!status.equals(Protocol.RUNNING)) {
                return;
            }
            elapsed += dt;
            advanceGames(dt);
            stepAi(dt);
            // 종료 조건: 180초 경과, 또는 2명 이상인 방에서 살아남은 사람이 1명 이하
            if (elapsed >= GameEngine.MATCH_SECONDS
                    || (games.size() >= MIN_ROOM_PLAYERS && aliveCount() <= 1)) {
                finish();
            }
        }

        /**
         * 대기실에서 응답이 끊긴 사람을 뺍니다. 방을 나가지 않고 클라이언트를 닫은 사람은 상태 요청(폴링)이 끊기므로 20초가 지나면 내보내고, 방장이 빠졌으면 다음
         * 사람에게 방장을 넘깁니다.
         */
        private void dropIdleWaitingPlayers() {
            games.keySet()
                    .removeIf(
                            player -> {
                                boolean gone = disconnected(player);
                                if (gone) {
                                    names.remove(player);
                                    lastSeen.remove(player);
                                }
                                return gone;
                            });
            if (!games.isEmpty() && !games.containsKey(host)) {
                host = firstPlayer();
            }
        }

        /** 빠른 매칭 방이 자동으로 시작할 때가 됐는지 봅니다(2명 이상이 모이고 마지막 입장 뒤 3초 경과). */
        private boolean readyToAutoStart() {
            return status.equals(Protocol.WAITING)
                    && type.equals(Protocol.TYPE_MATCH)
                    && games.size() >= MIN_ROOM_PLAYERS
                    && secondsBetween(waitingSince, System.nanoTime()) >= MATCH_START_DELAY_SECONDS;
        }

        /** 모든 참가자의 게임 시간을 dt초 진행하고, 연결이 끊긴 사람은 기권시키며, 새로 생긴 공격 줄을 상대들에게 보냅니다. */
        private void advanceGames(double dt) {
            for (Map.Entry<String, GameEngine> entry : games.entrySet()) {
                GameEngine game = entry.getValue();
                // 경기 중 20초 넘게 요청이 없으면(연결 끊김) 기권 처리
                if (!game.isDead() && disconnected(entry.getKey())) {
                    game.forfeit();
                }
                game.tick(dt);
                distribute(entry.getKey(), game.drainAttack()); // 이번에 생긴 공격 줄을 상대들에게 보냄
            }
        }

        /** 사람 참가자가 20초 넘게 요청을 보내지 않았는지 봅니다. AI는 끊기지 않습니다. */
        private boolean disconnected(String player) {
            if (player.equals(AI)) {
                return false;
            }
            long now = System.nanoTime();
            return secondsBetween(lastSeen.getOrDefault(player, now), now) > DISCONNECT_SECONDS;
        }

        /** AI 대전 방이면 AI_PACE(1초)마다 AI가 블록 하나를 바로 최적 위치에 놓게 합니다. */
        private void stepAi(double dt) {
            if (!games.containsKey(AI)) {
                return;
            }
            aiClock += dt;
            if (aiClock >= AI_PACE) {
                aiClock -= AI_PACE;
                GameEngine ai = games.get(AI);
                ai.aiMove();
                distribute(AI, ai.drainAttack());
            }
        }

        /** 아직 탈락하지 않은 참가자 수입니다. */
        private long aliveCount() {
            return games.values().stream().filter(g -> !g.isDead()).count();
        }

        /** 참가자 목록의 첫 번째 토큰입니다(방장을 넘겨받을 사람). 참가자가 한 명 이상 있을 때만 부릅니다. */
        private String firstPlayer() {
            return games.keySet().iterator().next();
        }

        /** 대기 중인 방에서 참가자 한 명을 빼고, 그 사람이 방장이었으면 다음 사람에게 방장을 넘깁니다. */
        void removeWaitingPlayer(String token) {
            games.remove(token);
            names.remove(token);
            if (token.equals(host) && !games.isEmpty()) {
                host = firstPlayer();
            }
        }

        /**
         * from이 보낸 공격 amount줄을 살아 있는 다른 참가자들에게 1줄씩 돌아가며 나눠 줍니다. 받은 줄은 바로 들어가지 않고 상대 엔진의 pending(대기
         * 중인 방해 줄)에 쌓입니다.
         */
        void distribute(String from, int amount) {
            if (amount <= 0) {
                return;
            }
            List<String> targets = new ArrayList<>();
            for (String key : games.keySet()) {
                if (!key.equals(from) && !games.get(key).isDead()) {
                    targets.add(key);
                }
            }
            if (targets.isEmpty()) {
                return;
            }
            // 시작 대상을 계속 돌려서, 1줄짜리 공격이 늘 같은 상대에게만 가지 않게 합니다.
            for (int i = 0; i < amount; i++) {
                games.get(targets.get(attackTurn++ % targets.size())).incoming(1);
            }
        }

        /**
         * 경기를 끝내고 승자를 정합니다. 180초 전에 한 명만 살아남았으면 그 사람이 승리합니다. 그렇지 않으면(시간 종료) 승부값 metric(제거한 줄 − 블록이
         * 남은 줄)이 가장 큰 사람이 이기고, 같으면 무승부입니다. 마지막으로 모든 게임의 리플레이 기록에 결과를 남깁니다.
         */
        void finish() {
            if (status.equals(Protocol.ENDED)) {
                return;
            }
            status = Protocol.ENDED;
            endedAt = System.nanoTime();
            if (elapsed < GameEngine.MATCH_SECONDS && aliveCount() == 1) {
                winner = lastSurvivor();
                result = names.get(winner) + " 승리";
            } else {
                winner = decideWinnerByMetric();
                result = winner.isEmpty() ? "무승부" : names.get(winner) + " 승리";
            }
            recordResult();
        }

        /** 시간 안에 한 명만 남았을 때 그 살아남은 사람의 토큰을 돌려줍니다. */
        private String lastSurvivor() {
            String survivor = winner;
            for (Map.Entry<String, GameEngine> entry : games.entrySet()) {
                if (!entry.getValue().isDead()) {
                    survivor = entry.getKey();
                }
            }
            return survivor;
        }

        /**
         * 시간 종료 때 승부값 metric이 가장 큰 사람의 토큰을 돌려줍니다. 살아 있는 사람끼리만 비교하고, 모두 탈락했다면 전원을 비교합니다. 최고값이 여럿이면
         * 무승부라서 빈 문자열을 돌려줍니다.
         */
        private String decideWinnerByMetric() {
            String best = winner;
            int high = Integer.MIN_VALUE;
            boolean tie = false;
            boolean anyAlive = games.values().stream().anyMatch(g -> !g.isDead());
            for (Map.Entry<String, GameEngine> entry : games.entrySet()) {
                if (anyAlive && entry.getValue().isDead()) {
                    continue;
                }
                int metric = entry.getValue().snapshot().metric;
                if (metric > high) {
                    high = metric;
                    best = entry.getKey();
                    tie = false;
                } else if (metric == high) {
                    tie = true;
                }
            }
            return tie ? "" : best;
        }

        /** 방의 모든 게임 리플레이에 경기 결과 문구를 마지막 프레임으로 남깁니다. */
        private void recordResult() {
            for (GameEngine game : games.values()) {
                game.finishRecording(result);
            }
        }

        /**
         * 승리를 랭킹에 인정할 경기인지 판단합니다. AI 대전이거나, 승자 말고 다른 사람이 실제로 블록을 5개 이상 놓았어야 합니다. 상대가 바로 기권하는 경기로 승리
         * 수를 쌓는 것(손님 토큰 여러 개로 승리 부풀리기)을 막습니다.
         */
        boolean contested(String winnerToken) {
            if (games.containsKey(AI)) {
                return true;
            }
            for (Map.Entry<String, GameEngine> e : games.entrySet()) {
                if (!e.getKey().equals(winnerToken)
                        && e.getValue().snapshot().pieces >= RANKED_MIN_PIECES) {
                    return true;
                }
            }
            return false;
        }

        /** 같은 참가자로 재대결을 준비합니다. 보드를 새로 만들고 새 블록 순서(시드)를 쓰며, 요청한 사람이 방장이 됩니다. */
        void rematch(String requester) {
            seed = RANDOM.nextLong();
            long now = System.nanoTime();
            // 이미 나가서 폴링이 5초 넘게 끊긴 사람은 재대결에 다시 끌어들이지 않습니다.
            games.keySet()
                    .removeIf(
                            player ->
                                    !player.equals(requester)
                                            && !player.equals(AI)
                                            && secondsBetween(
                                                            lastSeen.getOrDefault(player, 0L), now)
                                                    > REMATCH_ABSENT_SECONDS);
            names.keySet().retainAll(games.keySet());
            for (String player : new ArrayList<>(games.keySet())) {
                games.put(player, new GameEngine(GameMode.VERSUS, seed, true));
            }
            status = Protocol.WAITING;
            winner = "";
            result = "";
            elapsed = 0;
            aiClock = 0;
            attackTurn = 0;
            host = requester;
            waitingSince = System.nanoTime();
            for (String player : games.keySet()) {
                lastSeen.put(player, System.nanoTime());
            }
        }
    }

    /** 서버를 만들고 dataFile에 저장된 계정 정보를 불러옵니다. */
    public TetrisServer(Path dataFile) throws IOException {
        accountStore = new AccountStore(dataFile);
    }

    /** 두 nanoTime 시각 사이의 간격을 초로 바꿉니다. */
    private static double secondsBetween(long from, long to) {
        return (to - from) / NANOS_PER_SECOND;
    }

    /** 추측할 수 없는 세션 토큰을 만듭니다(보안 난수 24바이트를 URL에 안전한 Base64 문자열로 변환). 방 코드 생성에도 씁니다. */
    private String token() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** "a=1&b=2" 형식의 폼 요청 본문을 URL 디코딩해 이름 -> 값 맵으로 바꿉니다. */
    private static Map<String, String> parse(String body) {
        Map<String, String> p = new HashMap<>();
        for (String field : body.split("&")) {
            int equal = field.indexOf('=');
            if (equal > 0) {
                p.put(
                        URLDecoder.decode(field.substring(0, equal), StandardCharsets.UTF_8),
                        URLDecoder.decode(field.substring(equal + 1), StandardCharsets.UTF_8));
            }
        }
        return p;
    }

    /** 요청 필드 값을 앞뒤 공백을 빼고 돌려줍니다. 없으면 빈 문자열입니다. */
    private static String value(Map<String, String> p, String name) {
        return p.getOrDefault(name, "").trim();
    }

    /** 요청 필드를 정수로 읽습니다. 없거나 숫자가 아니면 fallback을 돌려줍니다. */
    private static int integer(Map<String, String> p, String name, int fallback) {
        try {
            return Integer.parseInt(value(p, name));
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    /**
     * /api 요청 하나를 처리하는 중심 함수입니다. 필드 cmd에 따라 계정, 랭킹, 방, 게임 조작 명령을 실행하고 응답을 Properties로 돌려줍니다. 실패는
     * IllegalArgumentException으로 던지고, serveApi()가 이를 {ok=false, error=메시지} 응답으로 바꿉니다.
     * synchronized이므로 모든 요청과 서버 타이머(main의 ticker)가 락 하나를 공유해 한 번에 하나씩 처리됩니다. p에는 클라이언트가 보낸 필드 외에
     * serveApi()가 붙인 _ip(접속자 IP)와 _secure(HTTPS 경로 여부)가 들어 있습니다.
     *
     * <p>검사 순서가 중요합니다: 요청 횟수 제한 → HTTPS 확인 → 로그인 없이 되는 명령 → 로그인 확인 → 방이 필요 없는 명령 → 방 확인 → 방 명령.
     */
    private synchronized Properties command(Map<String, String> p) throws GeneralSecurityException {
        String command = value(p, "cmd");
        String token = value(p, FIELD_TOKEN);
        String username = sessions.get(token); // 토큰이 없거나 틀리면 username은 null
        String ip = p.getOrDefault("_ip", "local");
        long nowMs = System.currentTimeMillis();
        if (username != null) {
            sessionSeen.put(token, nowMs); // 세션 만료 시계를 다시 시작
        }
        checkIpLimit(command, ip);
        checkSecure(command, p);
        switch (command) {
            case Protocol.CMD_LOGOUT:
                return logout(token);
            case Protocol.CMD_GUEST:
                return guest(nowMs);
            case Protocol.CMD_REGISTER:
                return register(p, ip, nowMs);
            case Protocol.CMD_LOGIN:
                return login(p, ip, nowMs);
            case Protocol.CMD_LEADERBOARD:
                return leaderboard();
            default:
                return sessionCommand(command, token, username, p);
        }
    }

    /** 성공 응답의 기본 형태({ok=true})를 새로 만듭니다. 명령 메서드마다 여기에 자기 필드를 더해 돌려줍니다. */
    private static Properties okReply() {
        Properties result = new Properties();
        result.setProperty("ok", "true");
        return result;
    }

    /** 성공 응답에 방 코드(room)를 담아 돌려줍니다. */
    private static Properties roomReply(Room room) {
        Properties result = okReply();
        result.setProperty(FIELD_ROOM, room.code);
        return result;
    }

    /** 손님 발급은 IP당 1분에 20회, 가입은 5회까지만 허용합니다. 다른 명령은 검사하지 않습니다. */
    private void checkIpLimit(String command, String ip) {
        String message = "요청이 너무 많습니다. 잠시 뒤 다시 시도하세요";
        if (command.equals(Protocol.CMD_GUEST)) {
            limit(
                    ipLimits,
                    ip + "|" + command,
                    GUEST_LIMIT_PER_MINUTE,
                    LIMIT_WINDOW_MS,
                    false,
                    message);
        }
        if (command.equals(Protocol.CMD_REGISTER)) {
            limit(
                    ipLimits,
                    ip + "|" + command,
                    REGISTER_LIMIT_PER_MINUTE,
                    LIMIT_WINDOW_MS,
                    false,
                    message);
        }
    }

    /** 비밀번호가 오가는 계정 작업은 HTTPS 경로로 온 요청만 받습니다(평문 HTTP로 비밀번호가 새는 것을 막음). */
    private static void checkSecure(String command, Map<String, String> p) {
        boolean accountWork =
                command.equals(Protocol.CMD_REGISTER)
                        || command.equals(Protocol.CMD_LOGIN)
                        || command.equals(Protocol.CMD_DELETE);
        if (accountWork && "false".equals(p.get("_secure"))) {
            throw new IllegalArgumentException("계정 작업은 HTTPS 주소로만 할 수 있습니다");
        }
    }

    /** 유효한 토큰(손님 또는 회원)이 있어야 하는 명령을 처리합니다. 방 코드가 필요한 명령은 roomCommand()로 넘깁니다. */
    private Properties sessionCommand(
            String command, String token, String username, Map<String, String> p)
            throws GeneralSecurityException {
        if (username == null) {
            throw new IllegalArgumentException("로그인이 필요합니다");
        }
        switch (command) {
            case Protocol.CMD_DELETE:
                return delete(token, username, p);
            case Protocol.CMD_PROFILE:
                return profile(token, username);
            case Protocol.CMD_CREATE:
                return createPrivateRoom(token, username, p);
            case Protocol.CMD_AI:
                return createAiRoom(token, username, p);
            case Protocol.CMD_MATCH:
                return quickMatch(token, username, p);
            default:
                return roomCommand(command, token, username, p);
        }
    }

    /** 기존 방 코드(room 필드)가 필요한 명령을 처리합니다. 방이 없으면 명령 종류와 상관없이 먼저 거부합니다. */
    private Properties roomCommand(
            String command, String token, String username, Map<String, String> p) {
        Room room = rooms.get(value(p, FIELD_ROOM).toUpperCase(Locale.ROOT));
        if (room == null) {
            throw new IllegalArgumentException("방을 찾을 수 없습니다");
        }
        switch (command) {
            case Protocol.CMD_JOIN:
                return joinRoom(room, token, username);
            case Protocol.CMD_SPECTATE:
                return spectateRoom(room, token);
            case Protocol.CMD_STATE:
                return state(room, token);
            case Protocol.CMD_REMATCH:
                return rematch(room, token);
            case Protocol.CMD_START:
                return start(room, token);
            case Protocol.CMD_ACTION:
                return action(room, token, p);
            case Protocol.CMD_LEAVE:
                return leave(room, token);
            case Protocol.CMD_REPLAY:
                return replay(room, token);
            default:
                throw new IllegalArgumentException("알 수 없는 요청입니다");
        }
    }

    /** [logout] 세션과 관련 기록을 모두 지웁니다. */
    private Properties logout(String token) {
        sessionSeen.remove(token);
        forgetSession(token);
        return okReply();
    }

    /** 토큰의 세션, 회원 표시, 조작 횟수 기록을 지웁니다. */
    private void forgetSession(String token) {
        sessions.remove(token);
        authenticatedTokens.remove(token);
        limits.remove(token);
    }

    /** [guest] 로그인 없이 쓸 손님 세션을 발급합니다(손님1, 손님2 ...). 손님은 랭킹에 기록되지 않습니다. */
    private Properties guest(long nowMs) {
        String guest = "손님" + (++guestCount);
        return sessionReply(openSession(guest, nowMs), guest);
    }

    /** name 사용자의 새 세션 토큰을 만들어 등록하고, 만든 토큰을 돌려줍니다. */
    private String openSession(String name, long nowMs) {
        String id = token();
        sessions.put(id, name);
        sessionSeen.put(id, nowMs);
        return id;
    }

    /** 성공 응답에 새로 발급한 토큰(token)과 이름(name)을 담아 돌려줍니다. */
    private static Properties sessionReply(String id, String name) {
        Properties result = okReply();
        result.setProperty(FIELD_TOKEN, id);
        result.setProperty(FIELD_NAME, name);
        return result;
    }

    /** [register] 회원가입. 아직 없는 이름이면 계정을 만들어 저장하고 회원 토큰을 발급합니다. */
    private Properties register(Map<String, String> p, String ip, long nowMs)
            throws GeneralSecurityException {
        String name = value(p, FIELD_NAME);
        String password = p.getOrDefault(FIELD_PASSWORD, "");
        checkCredentials(name, password);
        // 손님, AI, 탈퇴한 사용자와 헷갈리는 이름은 가입 금지(대소문자 무시)
        if (name.matches("(?iu)(손님|AI|탈퇴).*")) {
            throw new IllegalArgumentException("'손님', 'AI', '탈퇴'로 시작하는 이름은 쓸 수 없습니다");
        }
        checkLoginLimit(ip, name);
        if (accountStore.find(name) != null) {
            throw new IllegalArgumentException("이미 사용 중인 이름입니다");
        }
        accountStore.register(name, password);
        return openMemberSession(name, nowMs);
    }

    /** [login] 로그인. 이름과 비밀번호가 맞으면 회원 토큰을 발급합니다. */
    private Properties login(Map<String, String> p, String ip, long nowMs)
            throws GeneralSecurityException {
        String name = value(p, FIELD_NAME);
        String password = p.getOrDefault(FIELD_PASSWORD, "");
        checkCredentials(name, password);
        checkLoginLimit(ip, name);
        if (!accountStore.passwordMatches(name, password)) {
            throw new IllegalArgumentException("이름 또는 비밀번호가 맞지 않습니다");
        }
        return openMemberSession(name, nowMs);
    }

    /** 가입과 로그인에 공통인 형식 검사입니다. 이름: 영문/숫자/한글/_ 3~16자, 비밀번호: 8~128자. */
    private static void checkCredentials(String name, String password) {
        if (!name.matches("[a-zA-Z0-9가-힣_]{3,16}")
                || password.length() < 8
                || password.length() > 128) {
            throw new IllegalArgumentException("이름은 3~16자, 비밀번호는 8~128자로 입력하세요");
        }
    }

    /** IP와 이름 조합마다 가입/로그인 시도를 1분에 12회까지만 받습니다. 한 주소에서 틀려도 다른 사람의 같은 계정 로그인은 막히지 않습니다. */
    private void checkLoginLimit(String ip, String name) {
        limit(
                authLimits,
                ip + "|" + name,
                LOGIN_LIMIT_PER_MINUTE,
                LIMIT_WINDOW_MS,
                false,
                "로그인 시도가 너무 많습니다. 잠시 뒤 다시 시도하세요");
    }

    /** name 회원의 세션을 열고 그 토큰을 회원 토큰으로 표시한 뒤 응답을 만듭니다. */
    private Properties openMemberSession(String name, long nowMs) {
        String id = openSession(name, nowMs);
        authenticatedTokens.add(id);
        return sessionReply(id, name);
    }

    /** [leaderboard] 최고 점수 순 상위 20명 랭킹 텍스트를 돌려줍니다(로그인 없이도 조회 가능). */
    private Properties leaderboard() {
        List<String> ranking = accountStore.ranking(LEADERBOARD_SIZE);
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < ranking.size(); i++) {
            String name = ranking.get(i);
            Account account = accountStore.find(name);
            text.append(i + 1)
                    .append(". ")
                    .append(name)
                    .append("  ")
                    .append(account.best())
                    .append("점  승")
                    .append(account.wins())
                    .append("/경기")
                    .append(account.games())
                    .append('\n');
        }
        Properties result = okReply();
        result.setProperty("ranking", text.toString());
        return result;
    }

    /** [delete] 회원 탈퇴: 비밀번호를 다시 확인한 뒤 그 계정의 모든 세션, 방 참가 정보, 계정을 정리합니다. */
    private Properties delete(String token, String username, Map<String, String> p)
            throws GeneralSecurityException {
        if (!authenticatedTokens.contains(token)) {
            throw new IllegalArgumentException("회원 계정으로 로그인하세요");
        }
        if (!accountStore.passwordMatches(username, p.getOrDefault(FIELD_PASSWORD, ""))) {
            throw new IllegalArgumentException("비밀번호가 맞지 않습니다");
        }
        // 같은 계정으로 로그인한 모든 토큰(다른 PC 포함)을 찾아 함께 정리
        Set<String> deleted = new HashSet<>();
        for (Map.Entry<String, String> e : sessions.entrySet()) {
            if (e.getValue().equals(username) && authenticatedTokens.contains(e.getKey())) {
                deleted.add(e.getKey());
            }
        }
        for (Room active : rooms.values()) {
            for (String id : deleted) {
                removeDeletedPlayer(active, id);
            }
        }
        for (String id : deleted) {
            forgetSession(id);
        }
        rooms.entrySet().removeIf(e -> e.getValue().games.isEmpty()); // 아무도 안 남은 방 삭제
        authLimits.keySet().removeIf(key -> key.endsWith("|" + username)); // 그 이름의 로그인 시도 기록도 삭제
        accountStore.remove(username);
        return okReply();
    }

    /** 탈퇴한 회원의 토큰 하나를 방에서 정리합니다. 대기 중인 방에서는 빼고, 진행 중이거나 끝난 방에서는 이름만 가립니다. */
    private static void removeDeletedPlayer(Room room, String id) {
        room.spectators.remove(id);
        room.lastSeen.remove(id);
        if (room.status.equals(Protocol.WAITING)) { // 대기 중인 방: 그냥 빼고 필요하면 방장 넘김
            room.removeWaitingPlayer(id);
        } else if (room.games.containsKey(id)) { // 진행 중/끝난 방: 이름만 가리고, 진행 중이면 기권
            room.names.put(id, "탈퇴한 사용자");
            if (room.status.equals(Protocol.RUNNING)) {
                room.games.get(id).forfeit();
            }
        }
    }

    /** [profile] 내 정보(이름, 최고 점수, 승리, 경기 수)를 돌려줍니다. 손님은 모두 0입니다. */
    private Properties profile(String token, String username) {
        Account a = authenticatedTokens.contains(token) ? accountStore.find(username) : null;
        Properties result = okReply();
        result.setProperty(FIELD_NAME, username);
        result.setProperty("best", String.valueOf(a == null ? 0 : a.best()));
        result.setProperty("wins", String.valueOf(a == null ? 0 : a.wins()));
        result.setProperty("games", String.valueOf(a == null ? 0 : a.games()));
        return result;
    }

    /** [create] 초대 방을 만들고 만든 사람을 방장으로 참가시킵니다. */
    private Properties createPrivateRoom(String token, String username, Map<String, String> p) {
        Room room = newRoom(Protocol.TYPE_PRIVATE, token, requestedMax(p));
        join(room, token, username);
        return roomReply(room);
    }

    /** [ai] AI 대전 방을 만들고, AI를 같은 시드로 참가시킨 뒤 바로 시작합니다. */
    private Properties createAiRoom(String token, String username, Map<String, String> p) {
        Room room = newRoom(Protocol.TYPE_AI, token, requestedMax(p));
        join(room, token, username);
        GameEngine ai = new GameEngine(GameMode.VERSUS, room.seed, true);
        ai.setAiControlled(true);
        room.games.put(AI, ai);
        room.names.put(AI, AI);
        room.start();
        return roomReply(room);
    }

    /** [match] 빠른 매칭: 빈자리 있는 매칭 방에 들어가고, 없으면 새 매칭 방을 만듭니다. */
    private Properties quickMatch(String token, String username, Map<String, String> p) {
        Room room = findOpenMatchRoom();
        if (room == null) {
            room = newRoom(Protocol.TYPE_MATCH, token, requestedMax(p));
        }
        join(room, token, username);
        return roomReply(room);
    }

    /** 요청의 max 필드(방 최대 인원)를 읽습니다. 없거나 숫자가 아니면 5입니다. */
    private static int requestedMax(Map<String, String> p) {
        return integer(p, "max", MAX_ROOM_PLAYERS);
    }

    /** 대기 중이고 자리가 남은 빠른 매칭 방 가운데 가장 먼저 만든 방을 찾습니다. 없으면 null입니다. */
    private Room findOpenMatchRoom() {
        for (Room candidate : rooms.values()) {
            if (candidate.type.equals(Protocol.TYPE_MATCH)
                    && candidate.status.equals(Protocol.WAITING)
                    && candidate.games.size() < candidate.max) {
                return candidate;
            }
        }
        return null;
    }

    /** 겹치지 않는 6자리 방 코드를 가진 type 종류의 새 방을 만들어 등록합니다. 만든 사람이 방장이고, 인원은 2~5명으로 맞춥니다. */
    private Room newRoom(String type, String hostToken, int max) {
        Room room = new Room();
        do {
            room.code = token().substring(0, ROOM_CODE_LENGTH).toUpperCase(Locale.ROOT);
        } while (rooms.containsKey(room.code));
        room.host = hostToken;
        room.type = type;
        room.max = Math.max(MIN_ROOM_PLAYERS, Math.min(MAX_ROOM_PLAYERS, max));
        rooms.put(room.code, room);
        return room;
    }

    /** [join] 대기 중인 방에 참가합니다. */
    private Properties joinRoom(Room room, String token, String username) {
        join(room, token, username);
        return roomReply(room);
    }

    /** [spectate] 방의 관전자가 됩니다. 그 방에 참가 중인 사람은 관전할 수 없습니다. */
    private Properties spectateRoom(Room room, String token) {
        if (room.games.containsKey(token)) {
            throw new IllegalArgumentException("참가 중인 방은 관전할 수 없습니다");
        }
        room.spectators.add(token);
        return roomReply(room);
    }

    /** [state] 클라이언트가 주기적으로 부르는 폴링 요청. 방 상태와 참가자 전원의 스냅샷(p0., p1., ... 접두사)을 돌려줍니다. */
    private Properties state(Room room, String token) {
        requireInRoom(room, token);
        room.lastSeen.put(token, System.nanoTime()); // 살아 있다는 신호(연결 끊김 판정에 사용)
        Properties result = roomReply(room);
        result.setProperty("status", room.status);
        result.setProperty("type", room.type);
        result.setProperty("result", room.result);
        result.setProperty(
                "seconds",
                String.valueOf(Math.max(0, GameEngine.MATCH_SECONDS - (int) room.elapsed)));
        result.setProperty("host", String.valueOf(room.host.equals(token)));
        result.setProperty("spectator", String.valueOf(room.spectators.contains(token)));
        result.setProperty("count", String.valueOf(room.games.size()));
        int i = 0;
        for (Map.Entry<String, GameEngine> e : room.games.entrySet()) {
            String prefix = "p" + i + ".";
            result.setProperty(prefix + "name", room.names.get(e.getKey()));
            result.setProperty(prefix + "self", String.valueOf(e.getKey().equals(token)));
            result.putAll(e.getValue().snapshot().properties(prefix));
            i++;
        }
        return result;
    }

    /** token이 방의 참가자도 관전자도 아니면 요청을 거부합니다. */
    private static void requireInRoom(Room room, String token) {
        if (!room.games.containsKey(token) && !room.spectators.contains(token)) {
            throw new IllegalArgumentException(NOT_IN_ROOM);
        }
    }

    /** [rematch] 끝난 방에서 같은 사람들끼리 재대결을 준비합니다(이미 다른 사람이 눌러 대기 중이면 그대로 둠). */
    private Properties rematch(Room room, String token) {
        if (!room.games.containsKey(token)) {
            throw new IllegalArgumentException(NOT_IN_ROOM);
        }
        if (room.status.equals(Protocol.ENDED)) {
            room.rematch(token);
        } else if (!room.status.equals(Protocol.WAITING)) {
            throw new IllegalArgumentException("경기가 끝난 뒤에 재대결할 수 있습니다");
        }
        room.lastSeen.put(token, System.nanoTime());
        return roomReply(room);
    }

    /** [start] 방장이 2명 이상 모였을 때 경기를 시작합니다. */
    private Properties start(Room room, String token) {
        if (!room.host.equals(token)
                || !room.status.equals(Protocol.WAITING)
                || room.games.size() < MIN_ROOM_PLAYERS) {
            throw new IllegalArgumentException("방장만 2명 이상일 때 시작할 수 있습니다");
        }
        room.start();
        return okReply();
    }

    /** [action] 게임 조작 한 번. 서버의 GameEngine이 직접 실행하므로 클라이언트는 점수나 보드를 보낼 수 없습니다. */
    private Properties action(Room room, String token, Map<String, String> p) {
        if (!room.status.equals(Protocol.RUNNING) || !room.games.containsKey(token)) {
            throw new IllegalArgumentException("플레이 중이 아닙니다");
        }
        GameAction action = GameAction.parse(value(p, "action"));
        if (action == null || !ALLOWED_ACTIONS.contains(action)) {
            throw new IllegalArgumentException("알 수 없는 조작입니다");
        }
        // 조작 속도 제한: 토큰마다 1초 창에 40회까지만 받습니다(매크로 등 비정상 입력 방지).
        limit(limits, token, ACTION_LIMIT_PER_SECOND, ACTION_WINDOW_MS, true, "조작 속도가 너무 빠릅니다");
        GameEngine game = room.games.get(token);
        room.lastSeen.put(token, System.nanoTime());
        game.action(action, integer(p, "x", -1), integer(p, "y", -1)); // x, y는 폭탄 위치(그 밖의 조작은 -1)
        room.distribute(token, game.drainAttack());
        Properties result = okReply();
        result.putAll(game.snapshot().properties("self.")); // 조작 결과를 바로 돌려줘 화면 반응을 빠르게 함
        return result;
    }

    /** [leave] 방 나가기. 대기 중이면 그냥 빠지고, 경기 중이면 기권 처리합니다. 아무도 안 남으면 방을 지웁니다. */
    private Properties leave(Room room, String token) {
        room.spectators.remove(token);
        if (room.status.equals(Protocol.WAITING)) {
            room.removeWaitingPlayer(token);
        } else if (room.games.containsKey(token)) {
            room.games.get(token).forfeit();
            room.lastSeen.remove(token);
        }
        if (room.games.isEmpty()) {
            rooms.remove(room.code);
        }
        return okReply();
    }

    /** [replay] 내 게임의 리플레이 프레임(f0., f1., ... 접두사)을 돌려줍니다. 관전자는 첫 번째 참가자의 리플레이를 받습니다. */
    private Properties replay(Room room, String token) {
        requireInRoom(room, token);
        GameEngine game = room.games.getOrDefault(token, room.games.values().iterator().next());
        List<GameSnapshot> frames = sampleFrames(game.history());
        Properties result = okReply();
        result.setProperty("frames", String.valueOf(frames.size()));
        for (int i = 0; i < frames.size(); i++) {
            result.putAll(frames.get(i).properties("f" + i + "."));
        }
        return result;
    }

    /** 응답 크기를 줄이려고 고른 간격으로 최대 1500프레임만 고릅니다(마지막 프레임은 항상 포함). */
    private static List<GameSnapshot> sampleFrames(List<GameSnapshot> all) {
        List<GameSnapshot> frames = new ArrayList<>();
        int step = Math.max(1, (all.size() + MAX_REPLAY_FRAMES - 1) / MAX_REPLAY_FRAMES);
        for (int i = 0; i < all.size(); i += step) {
            frames.add(all.get(i));
        }
        if (!all.isEmpty() && frames.get(frames.size() - 1) != all.get(all.size() - 1)) {
            frames.add(all.get(all.size() - 1));
        }
        return frames;
    }

    /**
     * 요청 횟수 제한. table[key]에 {창 시작 시각, 횟수}를 두고, windowMs가 지나면 새 창을 시작합니다. 한 창 안에서 max회를 넘으면 message로
     * 예외를 던져 요청을 거부합니다. restartAtBoundary가 true면 정확히 windowMs가 된 순간부터, false면 windowMs를 넘긴 뒤부터 새
     * 창으로 봅니다(조작 제한은 true, 1분 단위 제한은 false).
     */
    private static void limit(
            Map<String, long[]> table,
            String key,
            int max,
            long windowMs,
            boolean restartAtBoundary,
            String message) {
        long now = System.currentTimeMillis();
        long[] window = table.computeIfAbsent(key, ignored -> new long[] {now, 0});
        long age = now - window[0];
        boolean windowOver = restartAtBoundary ? age >= windowMs : age > windowMs;
        if (windowOver) {
            window[0] = now;
            window[1] = 0;
        }
        if (++window[1] > max) {
            throw new IllegalArgumentException(message);
        }
    }

    /** 하루 동안 쓰지 않았고 어느 방에도 없는 세션을 지우고, 2분 넘게 지난 요청 제한 기록도 정리합니다. 서버 타이머가 0.05초마다 부릅니다. */
    private void expireSessions() {
        long now = System.currentTimeMillis();
        Set<String> active = new HashSet<>();
        for (Room room : rooms.values()) {
            active.addAll(room.games.keySet());
            active.addAll(room.spectators);
        }
        sessionSeen
                .entrySet()
                .removeIf(
                        e -> {
                            boolean idle =
                                    now - e.getValue() > SESSION_IDLE_MS
                                            && !active.contains(e.getKey());
                            if (idle) {
                                forgetSession(e.getKey());
                            }
                            return idle;
                        });
        authLimits.values().removeIf(w -> now - w[0] > LIMIT_KEEP_MS);
        ipLimits.values().removeIf(w -> now - w[0] > LIMIT_KEEP_MS);
    }

    /**
     * token 사용자를 방에 참가시킵니다. 대기 중이고 자리가 남은 방만 가능하며, 같은 회원 계정이 한 방에 두 번 들어갈 수 없습니다. 참가자에게는 방 시드로 만든 새
     * GameEngine을 줘서 모두 같은 블록 순서를 받게 합니다.
     */
    private void join(Room room, String token, String username) {
        if (room.games.containsKey(token)) {
            return; // 이미 참가 중이면 아무 일도 안 함
        }
        if (!room.status.equals(Protocol.WAITING) || room.games.size() >= room.max) {
            throw new IllegalArgumentException("입장할 수 없는 방입니다");
        }
        if (authenticatedTokens.contains(token) && room.names.containsValue(username)) {
            throw new IllegalArgumentException("같은 계정은 한 방에 한 번만 참가할 수 있습니다");
        }
        room.games.put(token, new GameEngine(GameMode.VERSUS, room.seed, true));
        room.names.put(token, username);
        room.lastSeen.put(token, System.nanoTime());
        room.waitingSince = System.nanoTime(); // 빠른 매칭의 3초 대기를 다시 시작
    }

    /**
     * 모든 HTTP 요청의 입구입니다. "/"는 서버 안내 HTML, "/client.jar"는 클라이언트 JAR 다운로드, "/health"는 동작 확인용 응답입니다. 그
     * 밖에는 "POST /api"만 받아 폼 본문을 파싱하고 command()로 넘긴 뒤, 결과를 Properties 텍스트로 응답합니다. 오류가 나면 400 상태와
     * {ok=false, error=메시지}로 응답합니다.
     */
    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (path.equals("/")) {
            serveHome(exchange);
        } else if (path.equals("/client.jar")) {
            serveClientJar(exchange);
        } else if (path.equals("/health")) {
            // 서버가 살아 있는지 확인하는 용도
            send(exchange, 200, null, "Tetris Java server OK".getBytes(StandardCharsets.UTF_8));
        } else {
            serveApi(exchange);
        }
    }

    /** 응답 한 건을 보냅니다. contentType이 null이면 Content-Type 헤더를 붙이지 않습니다. */
    private static void send(HttpExchange exchange, int status, String contentType, byte[] bytes)
            throws IOException {
        if (contentType != null) {
            exchange.getResponseHeaders().set(CONTENT_TYPE, contentType);
        }
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    /** 브라우저로 서버 주소를 열었을 때 보여 줄 안내 페이지를 보냅니다. */
    private static void serveHome(HttpExchange exchange) throws IOException {
        String html =
                "<!doctype html><html lang='ko'><meta charset='utf-8'><title>Tetris 2026</title>"
                        + "<style>body{background:#0d1320;color:#e7f0ff;font:18px sans-serif;max-width:650px;margin:10vh auto;line-height:1.8}"
                        + "a{color:#50d9e0}code{color:#ffd47a}</style><h1>Tetris 2026 · Java 서버</h1>"
                        + "<p>서버가 실행 중입니다. 게임은 Java 17 데스크톱 앱에서 실행됩니다. 1인용은 인터넷 없이 플레이할 수 있습니다.</p>"
                        + "<p><a href='/client.jar'>Java 클라이언트 다운로드</a></p>"
                        + "<p><code>java -jar tetris2026.jar</code> · 온라인 설정에서 이 서버 주소를 입력하세요.</p></html>";
        send(exchange, 200, "text/html; charset=UTF-8", html.getBytes(StandardCharsets.UTF_8));
    }

    /** 서버 실행 폴더의 tetris2026.jar를 클라이언트로 내려줍니다. 파일이 없으면 404로 응답합니다. */
    private static void serveClientJar(HttpExchange exchange) throws IOException {
        Path jar = Path.of("tetris2026.jar");
        if (Files.exists(jar)) {
            send(exchange, 200, "application/java-archive", Files.readAllBytes(jar));
        } else {
            exchange.sendResponseHeaders(404, -1);
        }
    }

    /** "POST /api" 요청을 command()로 처리하고 결과를 Properties 텍스트로 응답합니다. 오류는 400 상태로 응답합니다. */
    private void serveApi(HttpExchange exchange) throws IOException {
        Properties reply = new Properties();
        int status = 200;
        try {
            if (!exchange.getRequestMethod().equals("POST")
                    || !exchange.getRequestURI().getPath().equals("/api")) {
                throw new IllegalArgumentException("POST /api를 사용하세요");
            }
            byte[] bytes = exchange.getRequestBody().readNBytes(MAX_BODY_BYTES);
            Map<String, String> fields = parse(new String(bytes, StandardCharsets.UTF_8));
            // 서버가 직접 판단한 값으로 덮어씀: 클라이언트가 _ip, _secure를 보내 속일 수 없음
            fields.put("_ip", clientAddress(exchange)); // 클라이언트가 보낸 값이 있어도 덮어씀
            fields.put("_secure", String.valueOf(secure(exchange)));
            reply = command(fields);
        } catch (Exception ex) {
            status = 400;
            reply.setProperty("ok", "false");
            reply.setProperty("error", ex.getMessage() == null ? "요청 오류" : ex.getMessage());
        }
        // Properties.store는 ISO-8859-1로 쓰고 한글은 유니코드 이스케이프로 바꿔 쓰므로 클라이언트의 Properties.load로 그대로 읽힘
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        reply.store(output, "Tetris protocol");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        send(exchange, status, "text/plain; charset=ISO-8859-1", output.toByteArray());
    }

    /**
     * 요청이 HTTPS 경로로 들어왔는지 판단합니다. HTTPS 역방향 프록시(https://server.so4.kr -> 1235번 포트)를 거친 요청은
     * X-Forwarded-* 헤더가 붙어 있거나 같은 컴퓨터에 있는 프록시에서 옵니다. 다른 컴퓨터가 평문 HTTP로 직접 접속한 요청에는 둘 다 없습니다.
     */
    private static boolean secure(HttpExchange exchange) {
        String proto = exchange.getRequestHeaders().getFirst("X-Forwarded-Proto");
        if (proto != null) {
            return proto.trim().toLowerCase(Locale.ROOT).startsWith("https"); // 프록시가 알려 준 원래 프로토콜
        }
        if (exchange.getRequestHeaders().getFirst("X-Forwarded-For") != null) {
            return true; // 프록시를 거친 요청
        }
        return exchange.getRemoteAddress().getAddress().isLoopbackAddress(); // 같은 컴퓨터(localhost)
    }

    /**
     * 요청 횟수 제한에 쓸 접속자 IP를 구합니다. Cloudflare의 CF-Connecting-IP가 있으면 그것을, 프록시를 거쳤으면 X-Forwarded-For의
     * 마지막 값(프록시가 직접 본 주소)을, 둘 다 없으면 실제 소켓 상대 주소를 씁니다.
     */
    private static String clientAddress(HttpExchange exchange) {
        String cloudflare = exchange.getRequestHeaders().getFirst("CF-Connecting-IP");
        if (cloudflare != null && !cloudflare.isBlank()) {
            return cloudflare.trim();
        }
        String forwarded = exchange.getRequestHeaders().getFirst("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            String[] hops = forwarded.split(",");
            return hops[hops.length - 1].trim(); // 앞쪽 값은 클라이언트가 위조할 수 있으므로 마지막 값을 씀
        }
        return exchange.getRemoteAddress().getAddress().getHostAddress();
    }

    /**
     * 서버 타이머가 0.05초마다 부르는 함수입니다. 모든 방의 게임을 진행하고, 막 끝난 경기의 결과를 랭킹에 반영하고, 오래된 세션과 방을 정리합니다.
     * command()와 같은 락(이 서버 객체)을 잡아 요청 처리와 동시에 상태를 바꾸지 않습니다. 한 방에서 예외가 나도 그 방만 기록하고 건너뛰어, 나머지 방과
     * 세션·방 정리는 그대로 진행합니다.
     */
    private synchronized void tickRooms() {
        for (Room room : rooms.values()) {
            try {
                tickRoom(room);
            } catch (RuntimeException ex) {
                LOG.log(System.Logger.Level.ERROR, "방 " + room.code + " 진행 중 오류가 났습니다", ex);
            }
        }
        expireSessions();
        purgeOldRooms();
    }

    /** 방 하나의 게임을 한 주기 진행하고, 이번에 경기가 막 끝났다면 회원들의 최고 점수, 경기 수, 승리 수를 갱신해 저장합니다. */
    private void tickRoom(Room room) {
        String previous = room.status;
        room.tick(TICK_SECONDS);
        if (!previous.equals(Protocol.ENDED) && room.status.equals(Protocol.ENDED)) {
            recordRankings(room);
        }
    }

    /** 끝난 방의 결과를 회원 계정에 반영하고 저장합니다(최고 점수, 경기 수, 승리 수). 손님과 AI는 기록하지 않습니다. */
    private void recordRankings(Room room) {
        for (Map.Entry<String, GameEngine> e : room.games.entrySet()) {
            String name = room.names.get(e.getKey());
            // 회원 토큰이고 계정이 남아 있는 사람만 기록
            if (authenticatedTokens.contains(e.getKey()) && accountStore.find(name) != null) {
                boolean won = e.getKey().equals(room.winner) && room.contested(room.winner);
                accountStore.recordResult(name, e.getValue().snapshot().score, won);
            }
        }
        accountStore.save();
    }

    /** 끝난 지 1시간 지난 방과 30분 넘게 대기만 한 방을 삭제합니다. */
    private void purgeOldRooms() {
        long now = System.nanoTime();
        rooms.values().removeIf(room -> expired(room, now));
    }

    /** 방이 정리 대상인지 봅니다(끝난 지 1시간 초과, 또는 대기만 30분 초과). */
    private static boolean expired(Room room, long now) {
        if (room.status.equals(Protocol.ENDED)) {
            return secondsBetween(room.endedAt, now) > ENDED_ROOM_KEEP_SECONDS;
        }
        if (room.status.equals(Protocol.WAITING)) {
            return secondsBetween(room.waitingSince, now) > WAITING_ROOM_KEEP_SECONDS;
        }
        return false;
    }

    /**
     * 타이머 스레드가 실제로 실행하는 함수입니다. ScheduledExecutorService는 작업에서 예외가 한 번 나가면 이후 실행을 조용히 취소하므로, 예외를 여기서
     * 잡아 기록만 하고 다음 주기에 계속 돌게 합니다.
     */
    private void safeTick() {
        try {
            tickRooms();
        } catch (RuntimeException ex) {
            LOG.log(System.Logger.Level.ERROR, "게임 진행 타이머에서 오류가 났습니다", ex);
        }
    }

    /**
     * 서버 시작 지점입니다(실행: java -jar tetris2026.jar server [포트], 포트 기본값 1235). 0.0.0.0:포트에서 HTTP 요청을 받고,
     * 별도 타이머 스레드(ticker)가 0.05초마다 모든 방의 게임을 진행합니다.
     */
    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : DEFAULT_PORT;
        Path data =
                Path.of(
                        System.getProperty("user.home"),
                        ".tetris2026",
                        "server-accounts.properties");
        TetrisServer app = new TetrisServer(data);
        HttpServer server = HttpServer.create(new InetSocketAddress("0.0.0.0", port), 0);
        server.createContext("/", app::handle);
        server.setExecutor(Executors.newCachedThreadPool()); // 요청마다 스레드 풀에서 처리
        // 게임 진행 타이머: 0.05초(20Hz)마다 실행
        ScheduledExecutorService ticker = Executors.newSingleThreadScheduledExecutor();
        ticker.scheduleAtFixedRate(app::safeTick, TICK_MS, TICK_MS, TimeUnit.MILLISECONDS);
        server.start();
        System.out.println("Tetris Java server listening on 0.0.0.0:" + port);
    }
}
