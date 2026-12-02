package kr.ac.jbnu.se.tetris;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * Java만으로 만든 온라인 대전용 HTTP 서버입니다. 게임과 따로 실행하며, 오프라인 1인 게임은 이 서버에 접속하지 않습니다. 클라이언트는 조작 명령만 보내고, 서버가
 * 플레이어마다 GameEngine을 직접 돌려 점수와 보드를 계산합니다.
 */
public final class TetrisServer {
    // 계정과 세션: 이름 -> 계정, 토큰 -> 이름, 토큰 -> 마지막 요청 시각(ms), 회원으로 로그인한 토큰 목록
    private final Map<String, Account> accounts = new HashMap<>();
    private final Map<String, String> sessions = new HashMap<>();
    private final Map<String, Long> sessionSeen = new HashMap<>();
    private final Set<String> authenticatedTokens = new HashSet<>();
    // 방 코드 -> 방 (만든 순서 유지)
    private final Map<String, Room> rooms = new LinkedHashMap<>();
    // 요청 횟수 제한 창 {창 시작 시각, 횟수}: 토큰별 조작, IP+이름별 로그인, IP+명령별 손님 발급/가입
    private final Map<String, long[]> limits = new HashMap<>();
    private final Map<String, long[]> authLimits = new HashMap<>();
    private final Map<String, long[]> ipLimits = new HashMap<>();
    private static final long SESSION_IDLE_MS = 24L * 60 * 60 * 1000; // 하루 동안 안 쓴 세션은 만료
    private static final double AI_PACE = 1.0; // 온라인 AI는 1초에 블록 하나를 놓음
    private final SecureRandom random = new SecureRandom(); // 토큰과 salt 생성용 보안 난수
    private final Path dataFile; // 계정 저장 파일 경로
    private int guestCount; // 손님 이름 번호(손님1, 손님2, ...)

    /** 회원 한 명의 정보: 비밀번호 salt와 해시, 최고 점수, 승리 수, 경기 수. */
    private static final class Account {
        String salt, hash;
        int best, wins, games;
    }

    /**
     * 온라인 대전 방 하나. 참가자 토큰마다 GameEngine을 하나씩 갖고, 모두 같은 시드로 같은 블록 순서를 받습니다. status는 "waiting"(대기) →
     * "running"(경기 중) → "ended"(종료) 순서로 바뀝니다. type은 "private"(초대 방), "match"(빠른 매칭), "ai"(AI
     * 대전)입니다.
     */
    private static final class Room {
        String code,
                host,
                status = "waiting",
                type = "private",
                winner = "",
                result = ""; // host와 winner는 토큰
        int max = 5; // 최대 참가 인원(2~5)
        long seed = new SecureRandom().nextLong(); // 블록 순서 시드(참가자 모두 공유)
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
            status = "running";
            elapsed = 0;
            for (String player : games.keySet()) lastSeen.put(player, System.nanoTime());
        }

        /**
         * 서버 타이머가 0.05초마다 부르는 방 진행 함수입니다. 대기 중: 응답이 끊긴 사람을 내보내고, 빠른 매칭은 2명 이상 모인 뒤 3초가 지나면 자동으로
         * 시작합니다. 경기 중: 각 게임의 시간을 진행하고, 20초 넘게 응답이 없는 사람은 기권 처리하며, 공격 줄을 나눠 보냅니다. 180초가 지나거나 살아 있는
         * 사람이 1명 이하가 되면 finish()로 경기를 끝냅니다.
         */
        void tick(double dt) {
            if (status.equals("waiting")) {
                // 방을 나가지 않고 클라이언트를 닫은 사람은 상태 요청(폴링)이 끊기므로, 20초가 지나면 대기실에서 뺍니다.
                long now = System.nanoTime();
                games.keySet()
                        .removeIf(
                                player -> {
                                    boolean gone =
                                            !player.equals("AI")
                                                    && (now - lastSeen.getOrDefault(player, now))
                                                                    / 1e9
                                                            > 20;
                                    if (gone) {
                                        names.remove(player);
                                        lastSeen.remove(player);
                                    }
                                    return gone;
                                });
                if (!games.isEmpty() && !games.containsKey(host))
                    host = games.keySet().iterator().next(); // 방장이 나가면 다음 사람이 방장
            }
            // 빠른 매칭: 2명 이상이 모이고 마지막 입장 뒤 3초가 지나면 자동 시작
            if (status.equals("waiting")
                    && type.equals("match")
                    && games.size() >= 2
                    && (System.nanoTime() - waitingSince) / 1e9 >= 3) start();
            if (!status.equals("running")) return;
            elapsed += dt;
            for (Map.Entry<String, GameEngine> entry : games.entrySet()) {
                GameEngine game = entry.getValue();
                // 경기 중 20초 넘게 요청이 없으면(연결 끊김) 기권 처리
                if (!game.isDead()
                        && !entry.getKey().equals("AI")
                        && (System.nanoTime()
                                                - lastSeen.getOrDefault(
                                                        entry.getKey(), System.nanoTime()))
                                        / 1e9
                                > 20) game.forfeit();
                game.tick(dt);
                distribute(entry.getKey(), game.drainAttack()); // 이번에 생긴 공격 줄을 상대들에게 보냄
            }
            // AI 대전 방: AI_PACE(1초)마다 AI가 블록 하나를 바로 최적 위치에 놓음
            if (games.containsKey("AI")) {
                aiClock += dt;
                if (aiClock >= AI_PACE) {
                    aiClock -= AI_PACE;
                    GameEngine ai = games.get("AI");
                    ai.aiMove();
                    distribute("AI", ai.drainAttack());
                }
            }
            // 종료 조건: 180초 경과, 또는 2명 이상인 방에서 살아남은 사람이 1명 이하
            long alive = games.values().stream().filter(g -> !g.isDead()).count();
            if (elapsed >= 180 || (games.size() >= 2 && alive <= 1)) finish();
        }

        /**
         * from이 보낸 공격 amount줄을 살아 있는 다른 참가자들에게 1줄씩 돌아가며 나눠 줍니다. 받은 줄은 바로 들어가지 않고 상대 엔진의 pending(대기
         * 중인 방해 줄)에 쌓입니다.
         */
        void distribute(String from, int amount) {
            if (amount <= 0) return;
            List<String> targets = new ArrayList<>();
            for (String key : games.keySet())
                if (!key.equals(from) && !games.get(key).isDead()) targets.add(key);
            if (targets.isEmpty()) return;
            // 시작 대상을 계속 돌려서, 1줄짜리 공격이 늘 같은 상대에게만 가지 않게 합니다.
            for (int i = 0; i < amount; i++)
                games.get(targets.get(attackTurn++ % targets.size())).incoming(1);
        }

        /**
         * 경기를 끝내고 승자를 정합니다. 180초 전에 한 명만 살아남았으면 그 사람이 승리합니다. 그렇지 않으면(시간 종료) 승부값 metric(제거한 줄 − 블록이
         * 남은 줄)이 가장 큰 사람이 이기고, 같으면 무승부입니다. 마지막으로 모든 게임의 리플레이 기록에 결과를 남깁니다.
         */
        void finish() {
            if (status.equals("ended")) return;
            status = "ended";
            endedAt = System.nanoTime();
            // 시간 안에 한 명만 남은 경우: 살아남은 사람이 승리
            if (elapsed < 180 && games.values().stream().filter(g -> !g.isDead()).count() == 1) {
                for (Map.Entry<String, GameEngine> entry : games.entrySet())
                    if (!entry.getValue().isDead()) winner = entry.getKey();
                result = names.get(winner) + " 승리";
                recordResult();
                return;
            }
            int high = Integer.MIN_VALUE;
            boolean tie = false;
            // 시간 종료 시에는 살아 있는 사람끼리만 비교하고, 모두 탈락했다면 전원을 비교합니다.
            boolean anyAlive = games.values().stream().anyMatch(g -> !g.isDead());
            for (Map.Entry<String, GameEngine> entry : games.entrySet()) {
                if (anyAlive && entry.getValue().isDead()) continue;
                int metric = entry.getValue().snapshot().metric;
                if (metric > high) {
                    high = metric;
                    winner = entry.getKey();
                    tie = false;
                } else if (metric == high) tie = true;
            }
            if (tie) winner = "";
            result = winner.isEmpty() ? "무승부" : names.get(winner) + " 승리";
            recordResult();
        }

        /** 방의 모든 게임 리플레이에 경기 결과 문구를 마지막 프레임으로 남깁니다. */
        private void recordResult() {
            for (GameEngine game : games.values()) game.finishRecording(result);
        }

        /**
         * 승리를 랭킹에 인정할 경기인지 판단합니다. AI 대전이거나, 승자 말고 다른 사람이 실제로 블록을 5개 이상 놓았어야 합니다. 상대가 바로 기권하는 경기로 승리
         * 수를 쌓는 것(손님 토큰 여러 개로 승리 부풀리기)을 막습니다.
         */
        boolean contested(String winnerToken) {
            if (games.containsKey("AI")) return true;
            for (Map.Entry<String, GameEngine> e : games.entrySet())
                if (!e.getKey().equals(winnerToken) && e.getValue().snapshot().pieces >= 5)
                    return true;
            return false;
        }

        /** 같은 참가자로 재대결을 준비합니다. 보드를 새로 만들고 새 블록 순서(시드)를 쓰며, 요청한 사람이 방장이 됩니다. */
        void rematch(String requester) {
            seed = new SecureRandom().nextLong();
            long now = System.nanoTime();
            // 이미 나가서 폴링이 5초 넘게 끊긴 사람은 재대결에 다시 끌어들이지 않습니다.
            games.keySet()
                    .removeIf(
                            player ->
                                    !player.equals(requester)
                                            && !player.equals("AI")
                                            && (now - lastSeen.getOrDefault(player, 0L)) / 1e9 > 5);
            names.keySet().retainAll(games.keySet());
            for (String player : new ArrayList<>(games.keySet()))
                games.put(player, new GameEngine("versus", seed, true));
            status = "waiting";
            winner = "";
            result = "";
            elapsed = 0;
            aiClock = 0;
            attackTurn = 0;
            host = requester;
            waitingSince = System.nanoTime();
            for (String player : games.keySet()) lastSeen.put(player, System.nanoTime());
        }
    }

    /** 서버를 만들고 dataFile에 저장된 계정 정보를 불러옵니다. */
    public TetrisServer(Path dataFile) throws IOException {
        this.dataFile = dataFile;
        loadAccounts();
    }

    /** 계정 파일을 읽어 accounts에 채웁니다. 파일이 없으면 아무 일도 하지 않습니다. 한 줄 형식: 이름=salt:해시:최고점수:승리수:경기수 */
    private void loadAccounts() throws IOException {
        if (!Files.exists(dataFile)) return;
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(dataFile)) {
            p.load(in);
        }
        for (String key : p.stringPropertyNames()) {
            String[] fields = p.getProperty(key).split(":", -1);
            if (fields.length != 5) continue; // 형식이 깨진 줄은 건너뜀
            Account a = new Account();
            a.salt = fields[0];
            a.hash = fields[1];
            a.best = Integer.parseInt(fields[2]);
            a.wins = Integer.parseInt(fields[3]);
            a.games = Integer.parseInt(fields[4]);
            accounts.put(key, a);
        }
    }

    /**
     * 모든 계정을 파일에 저장합니다. 임시 파일에 먼저 쓴 뒤 바꿔치기해서, 저장 도중 서버가 꺼져도 파일이 깨지지 않게 합니다. 리눅스 같은 POSIX 시스템에서는 폴더와
     * 파일 권한을 소유자 전용으로 제한합니다(Windows에서는 무시).
     */
    private void saveAccounts() {
        try {
            Files.createDirectories(dataFile.getParent());
            // 폴더 권한 700: 다른 사용자가 계정 파일을 못 보게 함
            try {
                Files.setPosixFilePermissions(
                        dataFile.getParent(),
                        Set.of(
                                PosixFilePermission.OWNER_READ,
                                PosixFilePermission.OWNER_WRITE,
                                PosixFilePermission.OWNER_EXECUTE));
            } catch (UnsupportedOperationException ignored) {
            }
            Properties p = new Properties();
            for (Map.Entry<String, Account> e : accounts.entrySet()) {
                Account a = e.getValue();
                p.setProperty(
                        e.getKey(),
                        a.salt + ":" + a.hash + ":" + a.best + ":" + a.wins + ":" + a.games);
            }
            Path temp = dataFile.resolveSibling(dataFile.getFileName() + ".tmp");
            try (OutputStream out = Files.newOutputStream(temp)) {
                p.store(out, "Tetris accounts");
            }
            Files.move(
                    temp,
                    dataFile,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING); // 다 쓴 임시 파일로 교체
            // 파일 권한 600: 소유자만 읽고 쓰기
            try {
                Files.setPosixFilePermissions(
                        dataFile,
                        Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
            } catch (UnsupportedOperationException ignored) {
            }
        } catch (IOException ex) {
            ex.printStackTrace();
        }
    }

    /** 추측할 수 없는 세션 토큰을 만듭니다(보안 난수 24바이트를 URL에 안전한 Base64 문자열로 변환). 방 코드 생성에도 씁니다. */
    private String token() {
        byte[] bytes = new byte[24];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * 비밀번호를 PBKDF2-HMAC-SHA256으로 120,000번 반복 해시해 256비트 결과를 Base64로 돌려줍니다. 반복 횟수가 많아서 비밀번호 파일이 유출돼도
     * 무작위 대입으로 알아내기 어렵습니다.
     */
    private String hash(String password, String salt) throws Exception {
        byte[] saltBytes = Base64.getDecoder().decode(salt);
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), saltBytes, 120_000, 256);
        byte[] hash =
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                        .generateSecret(spec)
                        .getEncoded();
        spec.clearPassword(); // 메모리에 남은 비밀번호 문자 배열을 지움
        return Base64.getEncoder().encodeToString(hash);
    }

    /** 계정마다 다른 16바이트 랜덤 salt를 만듭니다. 같은 비밀번호라도 계정마다 해시가 달라집니다. */
    private String newSalt() {
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    /** "a=1&b=2" 형식의 폼 요청 본문을 URL 디코딩해 이름 -> 값 맵으로 바꿉니다. */
    private static Map<String, String> parse(String body) {
        Map<String, String> p = new HashMap<>();
        for (String field : body.split("&")) {
            int equal = field.indexOf('=');
            if (equal > 0)
                p.put(
                        URLDecoder.decode(field.substring(0, equal), StandardCharsets.UTF_8),
                        URLDecoder.decode(field.substring(equal + 1), StandardCharsets.UTF_8));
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
     * IllegalArgumentException으로 던지고, handle()이 이를 {ok=false, error=메시지} 응답으로 바꿉니다. synchronized이므로
     * 모든 요청과 서버 타이머(main의 ticker)가 락 하나를 공유해 한 번에 하나씩 처리됩니다. p에는 클라이언트가 보낸 필드 외에 handle()이 붙인
     * _ip(접속자 IP)와 _secure(HTTPS 경로 여부)가 들어 있습니다.
     */
    private synchronized Properties command(Map<String, String> p) throws Exception {
        Properties result = new Properties();
        result.setProperty("ok", "true");
        String command = value(p, "cmd"),
                token = value(p, "token"),
                username = sessions.get(token); // 토큰이 없거나 틀리면 username은 null
        String ip = p.getOrDefault("_ip", "local");
        long nowMs = System.currentTimeMillis();
        if (username != null) sessionSeen.put(token, nowMs); // 세션 만료 시계를 다시 시작
        // 손님 발급은 IP당 1분에 20회, 가입은 5회까지만 허용
        if (command.equals("guest") || command.equals("register"))
            limit(
                    ipLimits,
                    ip + "|" + command,
                    command.equals("guest") ? 20 : 5,
                    "요청이 너무 많습니다. 잠시 뒤 다시 시도하세요");
        // 비밀번호가 오가는 계정 작업은 HTTPS 경로로 온 요청만 받음(평문 HTTP로 비밀번호가 새는 것을 막음)
        if ((command.equals("register") || command.equals("login") || command.equals("delete"))
                && "false".equals(p.get("_secure")))
            throw new IllegalArgumentException("계정 작업은 HTTPS 주소로만 할 수 있습니다");
        // [logout] 세션과 관련 기록을 모두 지움
        if (command.equals("logout")) {
            sessions.remove(token);
            sessionSeen.remove(token);
            authenticatedTokens.remove(token);
            limits.remove(token);
            return result;
        }
        // [guest] 로그인 없이 쓸 손님 세션 발급(손님1, 손님2 ...). 손님은 랭킹에 기록되지 않음
        if (command.equals("guest")) {
            String guest = "손님" + (++guestCount);
            String id = token();
            sessions.put(id, guest);
            sessionSeen.put(id, nowMs);
            result.setProperty("token", id);
            result.setProperty("name", guest);
            return result;
        }
        // [register / login] 회원가입 또는 로그인. 성공하면 회원 토큰을 발급함
        if (command.equals("register") || command.equals("login")) {
            String name = value(p, "name"), password = p.getOrDefault("password", "");
            // 이름: 영문/숫자/한글/_ 3~16자, 비밀번호: 8~128자
            if (!name.matches("[a-zA-Z0-9가-힣_]{3,16}")
                    || password.length() < 8
                    || password.length() > 128)
                throw new IllegalArgumentException("이름은 3~16자, 비밀번호는 8~128자로 입력하세요");
            // 손님, AI, 탈퇴한 사용자와 헷갈리는 이름은 가입 금지(대소문자 무시)
            if (command.equals("register") && name.matches("(?i)(손님|AI|탈퇴).*"))
                throw new IllegalArgumentException("'손님', 'AI', '탈퇴'로 시작하는 이름은 쓸 수 없습니다");
            // IP와 이름 조합마다 1분에 12회까지. 한 주소에서 틀려도 다른 사람의 같은 계정 로그인은 막히지 않습니다.
            limit(authLimits, ip + "|" + name, 12, "로그인 시도가 너무 많습니다. 잠시 뒤 다시 시도하세요");
            Account account = accounts.get(name);
            if (command.equals("register")) {
                if (account != null) throw new IllegalArgumentException("이미 사용 중인 이름입니다");
                account = new Account();
                account.salt = newSalt();
                account.hash = hash(password, account.salt);
                accounts.put(name, account);
                saveAccounts();
                // 로그인: 입력한 비밀번호를 같은 salt로 해시해 저장된 해시와 비교.
                // MessageDigest.isEqual은 상수 시간 비교라 응답 시간 차이로 해시를 추측하는 공격(타이밍 공격)을 막음
            } else if (account == null
                    || !java.security.MessageDigest.isEqual(
                            account.hash.getBytes(StandardCharsets.UTF_8),
                            hash(password, account.salt).getBytes(StandardCharsets.UTF_8)))
                throw new IllegalArgumentException("이름 또는 비밀번호가 맞지 않습니다");
            String id = token();
            sessions.put(id, name);
            sessionSeen.put(id, nowMs);
            authenticatedTokens.add(id); // 회원 토큰으로 표시
            result.setProperty("token", id);
            result.setProperty("name", name);
            return result;
        }
        // [leaderboard] 최고 점수 순 상위 20명 랭킹 텍스트 (로그인 없이도 조회 가능)
        if (command.equals("leaderboard")) {
            List<Map.Entry<String, Account>> ranking = new ArrayList<>(accounts.entrySet());
            ranking.sort((a, b) -> Integer.compare(b.getValue().best, a.getValue().best));
            StringBuilder text = new StringBuilder();
            for (int i = 0; i < Math.min(20, ranking.size()); i++) {
                Map.Entry<String, Account> e = ranking.get(i);
                text.append(i + 1)
                        .append(". ")
                        .append(e.getKey())
                        .append("  ")
                        .append(e.getValue().best)
                        .append("점  승")
                        .append(e.getValue().wins)
                        .append("/경기")
                        .append(e.getValue().games)
                        .append('\n');
            }
            result.setProperty("ranking", text.toString());
            return result;
        }
        // 여기부터는 손님이든 회원이든 유효한 토큰이 있어야 함
        if (username == null) throw new IllegalArgumentException("로그인이 필요합니다");
        // [delete] 회원 탈퇴: 비밀번호를 다시 확인한 뒤 계정, 그 계정의 모든 세션, 방 참가 정보를 정리
        if (command.equals("delete")) {
            if (!authenticatedTokens.contains(token))
                throw new IllegalArgumentException("회원 계정으로 로그인하세요");
            Account account = accounts.get(username);
            if (account == null
                    || !java.security.MessageDigest.isEqual(
                            account.hash.getBytes(StandardCharsets.UTF_8),
                            hash(p.getOrDefault("password", ""), account.salt)
                                    .getBytes(StandardCharsets.UTF_8)))
                throw new IllegalArgumentException("비밀번호가 맞지 않습니다");
            accounts.remove(username);
            // 같은 계정으로 로그인한 모든 토큰(다른 PC 포함)을 찾아 함께 정리
            Set<String> deleted = new HashSet<>();
            for (Map.Entry<String, String> e : sessions.entrySet())
                if (e.getValue().equals(username) && authenticatedTokens.contains(e.getKey()))
                    deleted.add(e.getKey());
            for (Room active : rooms.values())
                for (String id : deleted) {
                    active.spectators.remove(id);
                    active.lastSeen.remove(id);
                    if (active.status.equals("waiting")) { // 대기 중인 방: 그냥 빼고 필요하면 방장 넘김
                        active.games.remove(id);
                        active.names.remove(id);
                        if (id.equals(active.host) && !active.games.isEmpty())
                            active.host = active.games.keySet().iterator().next();
                    } else if (active.games.containsKey(id)) { // 진행 중/끝난 방: 이름만 가리고, 진행 중이면 기권
                        active.names.put(id, "탈퇴한 사용자");
                        if (active.status.equals("running")) active.games.get(id).forfeit();
                    }
                    sessions.remove(id);
                    authenticatedTokens.remove(id);
                    limits.remove(id);
                }
            for (String id : deleted) {
                sessions.remove(id);
                authenticatedTokens.remove(id);
                limits.remove(id);
            }
            rooms.entrySet().removeIf(e -> e.getValue().games.isEmpty()); // 아무도 안 남은 방 삭제
            authLimits
                    .keySet()
                    .removeIf(key -> key.endsWith("|" + username)); // 그 이름의 로그인 시도 기록도 삭제
            saveAccounts();
            return result;
        }
        // [profile] 내 정보(이름, 최고 점수, 승리, 경기 수). 손님은 모두 0
        if (command.equals("profile")) {
            Account a = authenticatedTokens.contains(token) ? accounts.get(username) : null;
            result.setProperty("name", username);
            result.setProperty("best", String.valueOf(a == null ? 0 : a.best));
            result.setProperty("wins", String.valueOf(a == null ? 0 : a.wins));
            result.setProperty("games", String.valueOf(a == null ? 0 : a.games));
            return result;
        }
        // [create / ai / match] 초대 방 만들기, AI 대전 방 만들기, 빠른 매칭(빈자리 있는 매칭 방에 들어가거나 새로 만듦)
        if (command.equals("create") || command.equals("ai") || command.equals("match")) {
            Room room = null;
            if (command.equals("match"))
                for (Room candidate : rooms.values())
                    if (candidate.type.equals("match")
                            && candidate.status.equals("waiting")
                            && candidate.games.size() < candidate.max) {
                        room = candidate;
                        break;
                    }
            if (room == null) {
                room = new Room();
                do {
                    room.code = token().substring(0, 6).toUpperCase();
                } while (rooms.containsKey(room.code)); // 겹치지 않는 6자리 방 코드
                room.host = token;
                room.type =
                        command.equals("ai") ? "ai" : command.equals("match") ? "match" : "private";
                room.max = Math.max(2, Math.min(5, integer(p, "max", 5)));
                rooms.put(room.code, room);
            }
            join(room, token, username, false);
            if (command.equals("ai")) { // AI를 같은 시드로 참가시키고 바로 시작
                GameEngine ai = new GameEngine("versus", room.seed, true);
                ai.setAiControlled(true);
                room.games.put("AI", ai);
                room.names.put("AI", "AI");
                room.start();
            }
            result.setProperty("room", room.code);
            return result;
        }
        // 아래 명령들은 모두 기존 방 코드(room 필드)가 필요함
        String code = value(p, "room").toUpperCase();
        Room room = rooms.get(code);
        if (room == null) throw new IllegalArgumentException("방을 찾을 수 없습니다");
        // [join / spectate] 방 코드로 참가 또는 관전
        if (command.equals("join") || command.equals("spectate")) {
            join(room, token, username, command.equals("spectate"));
            result.setProperty("room", code);
            return result;
        }
        // [state] 클라이언트가 주기적으로 부르는 폴링 요청. 방 상태와 참가자 전원의 스냅샷(p0., p1., ... 접두사)을 돌려줌
        if (command.equals("state")) {
            if (!room.games.containsKey(token) && !room.spectators.contains(token))
                throw new IllegalArgumentException("방에 참여하지 않았습니다");
            room.lastSeen.put(token, System.nanoTime()); // 살아 있다는 신호(연결 끊김 판정에 사용)
            result.setProperty("room", code);
            result.setProperty("status", room.status);
            result.setProperty("type", room.type);
            result.setProperty("result", room.result);
            result.setProperty("seconds", String.valueOf(Math.max(0, 180 - (int) room.elapsed)));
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
        // [rematch] 끝난 방에서 같은 사람들끼리 재대결 준비 (이미 다른 사람이 눌러 대기 중이면 그대로 둠)
        if (command.equals("rematch")) {
            if (!room.games.containsKey(token)) throw new IllegalArgumentException("방에 참여하지 않았습니다");
            if (room.status.equals("ended")) room.rematch(token);
            else if (!room.status.equals("waiting"))
                throw new IllegalArgumentException("경기가 끝난 뒤에 재대결할 수 있습니다");
            room.lastSeen.put(token, System.nanoTime());
            result.setProperty("room", code);
            return result;
        }
        // [start] 방장이 2명 이상 모였을 때 경기 시작
        if (command.equals("start")) {
            if (!room.host.equals(token) || !room.status.equals("waiting") || room.games.size() < 2)
                throw new IllegalArgumentException("방장만 2명 이상일 때 시작할 수 있습니다");
            room.start();
            return result;
        }
        // [action] 게임 조작 한 번. 서버의 GameEngine이 직접 실행하므로 클라이언트는 점수나 보드를 보낼 수 없음
        if (command.equals("action")) {
            if (!room.status.equals("running") || !room.games.containsKey(token))
                throw new IllegalArgumentException("플레이 중이 아닙니다");
            String action = value(p, "action");
            // 허용된 조작만 받음(온라인에는 pause가 없음)
            if (!Set.of(
                            "left", "right", "cw", "ccw", "soft", "drop", "hold", "double", "fill",
                            "bomb")
                    .contains(action)) throw new IllegalArgumentException("알 수 없는 조작입니다");
            // 조작 속도 제한: 토큰마다 1초 창에 40회까지 (매크로 등 비정상 입력 방지)
            long now = System.currentTimeMillis();
            long[] limit = limits.computeIfAbsent(token, ignored -> new long[] {now, 0});
            if (now - limit[0] >= 1000) {
                limit[0] = now;
                limit[1] = 0;
            }
            if (++limit[1] > 40) throw new IllegalArgumentException("조작 속도가 너무 빠릅니다");
            GameEngine game = room.games.get(token);
            room.lastSeen.put(token, System.nanoTime());
            game.action(
                    action, integer(p, "x", -1), integer(p, "y", -1)); // x, y는 폭탄 위치(그 밖의 조작은 -1)
            room.distribute(token, game.drainAttack());
            result.putAll(game.snapshot().properties("self.")); // 조작 결과를 바로 돌려줘 화면 반응을 빠르게 함
            return result;
        }
        // [leave] 방 나가기. 대기 중이면 그냥 빠지고, 경기 중이면 기권 처리
        if (command.equals("leave")) {
            room.spectators.remove(token);
            if (room.status.equals("waiting")) {
                room.games.remove(token);
                room.names.remove(token);
                if (token.equals(room.host) && !room.games.isEmpty())
                    room.host = room.games.keySet().iterator().next();
            } else if (room.games.containsKey(token)) {
                room.games.get(token).forfeit();
                room.lastSeen.remove(token);
            }
            if (room.games.isEmpty()) rooms.remove(code);
            return result;
        }
        // [replay] 내 게임의 리플레이 프레임(f0., f1., ... 접두사)을 돌려줌. 관전자는 첫 번째 참가자의 리플레이를 받음
        if (command.equals("replay")) {
            if (!room.games.containsKey(token) && !room.spectators.contains(token))
                throw new IllegalArgumentException("방에 참여하지 않았습니다");
            GameEngine game = room.games.getOrDefault(token, room.games.values().iterator().next());
            List<GameSnapshot> all = game.history(), frames = new ArrayList<>();
            // 응답 크기를 줄이려고 고른 간격으로 최대 1500프레임만 보냅니다(마지막 프레임은 항상 포함).
            int step = Math.max(1, (all.size() + 1499) / 1500);
            for (int i = 0; i < all.size(); i += step) frames.add(all.get(i));
            if (!all.isEmpty() && frames.get(frames.size() - 1) != all.get(all.size() - 1))
                frames.add(all.get(all.size() - 1));
            result.setProperty("frames", String.valueOf(frames.size()));
            for (int i = 0; i < frames.size(); i++)
                result.putAll(frames.get(i).properties("f" + i + "."));
            return result;
        }
        throw new IllegalArgumentException("알 수 없는 요청입니다");
    }

    /**
     * 1분 단위 요청 횟수 제한. table[key]에 {창 시작 시각, 횟수}를 두고, 1분이 지나면 새 창을 시작합니다. 한 창 안에서 max회를 넘으면 message로
     * 예외를 던져 요청을 거부합니다.
     */
    private static void limit(Map<String, long[]> table, String key, int max, String message) {
        long now = System.currentTimeMillis();
        long[] window = table.computeIfAbsent(key, ignored -> new long[] {now, 0});
        if (now - window[0] > 60_000) {
            window[0] = now;
            window[1] = 0;
        }
        if (++window[1] > max) throw new IllegalArgumentException(message);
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
                                sessions.remove(e.getKey());
                                authenticatedTokens.remove(e.getKey());
                                limits.remove(e.getKey());
                            }
                            return idle;
                        });
        authLimits.values().removeIf(w -> now - w[0] > 120_000);
        ipLimits.values().removeIf(w -> now - w[0] > 120_000);
    }

    /**
     * token 사용자를 방에 참가시키거나(spectate=false) 관전자로 넣습니다(spectate=true). 참가는 대기 중이고 자리가 남은 방만 가능하며, 같은
     * 회원 계정이 한 방에 두 번 들어갈 수 없습니다. 참가자에게는 방 시드로 만든 새 GameEngine을 줘서 모두 같은 블록 순서를 받게 합니다.
     */
    private void join(Room room, String token, String username, boolean spectate) {
        if (spectate) {
            if (room.games.containsKey(token))
                throw new IllegalArgumentException("참가 중인 방은 관전할 수 없습니다");
            room.spectators.add(token);
            return;
        }
        if (room.games.containsKey(token)) return; // 이미 참가 중이면 아무 일도 안 함
        if (!room.status.equals("waiting") || room.games.size() >= room.max)
            throw new IllegalArgumentException("입장할 수 없는 방입니다");
        if (authenticatedTokens.contains(token) && room.names.containsValue(username))
            throw new IllegalArgumentException("같은 계정은 한 방에 한 번만 참가할 수 있습니다");
        room.games.put(token, new GameEngine("versus", room.seed, true));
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
        // 브라우저로 서버 주소를 열었을 때 보여 줄 안내 페이지
        if (exchange.getRequestURI().getPath().equals("/")) {
            String html =
                    "<!doctype html><html lang='ko'><meta charset='utf-8'><title>Tetris 2026</title>"
                            + "<style>body{background:#0d1320;color:#e7f0ff;font:18px sans-serif;max-width:650px;margin:10vh auto;line-height:1.8}"
                            + "a{color:#50d9e0}code{color:#ffd47a}</style><h1>Tetris 2026 · Java 서버</h1>"
                            + "<p>서버가 실행 중입니다. 게임은 Java 17 데스크톱 앱에서 실행됩니다. 1인용은 인터넷 없이 플레이할 수 있습니다.</p>"
                            + "<p><a href='/client.jar'>Java 클라이언트 다운로드</a></p>"
                            + "<p><code>java -jar tetris2026.jar</code> · 온라인 설정에서 이 서버 주소를 입력하세요.</p></html>";
            byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
            return;
        }
        // 서버 실행 폴더의 tetris2026.jar를 클라이언트로 내려줌
        if (exchange.getRequestURI().getPath().equals("/client.jar")) {
            Path jar = Path.of("tetris2026.jar");
            if (Files.exists(jar)) {
                byte[] bytes = Files.readAllBytes(jar);
                exchange.getResponseHeaders().set("Content-Type", "application/java-archive");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            } else {
                exchange.sendResponseHeaders(404, -1);
            }
            return;
        }
        // 서버가 살아 있는지 확인하는 용도
        if (exchange.getRequestURI().getPath().equals("/health")) {
            byte[] bytes = "Tetris Java server OK".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
            return;
        }
        Properties reply = new Properties();
        int status = 200;
        try {
            if (!exchange.getRequestMethod().equals("POST")
                    || !exchange.getRequestURI().getPath().equals("/api"))
                throw new IllegalArgumentException("POST /api를 사용하세요");
            byte[] bytes =
                    exchange.getRequestBody().readNBytes(4096); // 본문은 최대 4KB까지만 읽음(과도한 요청 방지)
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
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        reply.store(output, "Tetris protocol");
        byte[] bytes = output.toByteArray();
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=ISO-8859-1");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    /**
     * 요청이 HTTPS 경로로 들어왔는지 판단합니다. HTTPS 역방향 프록시(https://server.so4.kr -> 1235번 포트)를 거친 요청은
     * X-Forwarded-* 헤더가 붙어 있거나 같은 컴퓨터에 있는 프록시에서 옵니다. 다른 컴퓨터가 평문 HTTP로 직접 접속한 요청에는 둘 다 없습니다.
     */
    private static boolean secure(HttpExchange exchange) {
        String proto = exchange.getRequestHeaders().getFirst("X-Forwarded-Proto");
        if (proto != null)
            return proto.trim()
                    .toLowerCase(java.util.Locale.ROOT)
                    .startsWith("https"); // 프록시가 알려 준 원래 프로토콜
        if (exchange.getRequestHeaders().getFirst("X-Forwarded-For") != null)
            return true; // 프록시를 거친 요청
        return exchange.getRemoteAddress().getAddress().isLoopbackAddress(); // 같은 컴퓨터(localhost)
    }

    /**
     * 요청 횟수 제한에 쓸 접속자 IP를 구합니다. Cloudflare의 CF-Connecting-IP가 있으면 그것을, 프록시를 거쳤으면 X-Forwarded-For의
     * 마지막 값(프록시가 직접 본 주소)을, 둘 다 없으면 실제 소켓 상대 주소를 씁니다.
     */
    private static String clientAddress(HttpExchange exchange) {
        String cloudflare = exchange.getRequestHeaders().getFirst("CF-Connecting-IP");
        if (cloudflare != null && !cloudflare.isBlank()) return cloudflare.trim();
        String forwarded = exchange.getRequestHeaders().getFirst("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            String[] hops = forwarded.split(",");
            return hops[hops.length - 1].trim(); // 앞쪽 값은 클라이언트가 위조할 수 있으므로 마지막 값을 씀
        }
        return exchange.getRemoteAddress().getAddress().getHostAddress();
    }

    /**
     * 서버 시작 지점입니다(실행: java -jar tetris2026.jar server [포트], 포트 기본값 1235). 0.0.0.0:포트에서 HTTP 요청을 받고,
     * 별도 타이머 스레드(ticker)가 0.05초마다 모든 방의 게임을 진행합니다.
     */
    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 1235;
        Path data =
                Path.of(
                        System.getProperty("user.home"),
                        ".tetris2026",
                        "server-accounts.properties");
        TetrisServer app = new TetrisServer(data);
        HttpServer server = HttpServer.create(new InetSocketAddress("0.0.0.0", port), 0);
        server.createContext("/", app::handle);
        server.setExecutor(Executors.newCachedThreadPool()); // 요청마다 스레드 풀에서 처리
        // 게임 진행 타이머: 0.05초(20Hz)마다 실행. command()와 같은 락(app)을 잡아 요청 처리와 동시에 상태를 바꾸지 않음
        ScheduledExecutorService ticker = Executors.newSingleThreadScheduledExecutor();
        ticker.scheduleAtFixedRate(
                () -> {
                    synchronized (app) {
                        for (Room room : app.rooms.values()) {
                            String previous = room.status;
                            room.tick(.05);
                            // 이번 tick에서 경기가 막 끝났다면 회원들의 최고 점수, 경기 수, 승리 수를 갱신하고 저장
                            if (!previous.equals("ended") && room.status.equals("ended")) {
                                for (Map.Entry<String, GameEngine> e : room.games.entrySet()) {
                                    // 회원 토큰만 기록(손님과 AI는 제외)
                                    Account account =
                                            app.authenticatedTokens.contains(e.getKey())
                                                    ? app.accounts.get(room.names.get(e.getKey()))
                                                    : null;
                                    if (account != null) {
                                        account.best =
                                                Math.max(
                                                        account.best,
                                                        e.getValue().snapshot().score);
                                        account.games++;
                                        if (e.getKey().equals(room.winner)
                                                && room.contested(room.winner)) account.wins++;
                                    }
                                }
                                app.saveAccounts();
                            }
                        }
                        app.expireSessions();
                        // 끝난 지 1시간 지난 방과 30분 넘게 대기만 한 방은 삭제
                        long now = System.nanoTime();
                        app.rooms
                                .entrySet()
                                .removeIf(
                                        e ->
                                                e.getValue().status.equals("ended")
                                                                && (now - e.getValue().endedAt)
                                                                                / 1e9
                                                                        > 3600
                                                        || e.getValue().status.equals("waiting")
                                                                && (now - e.getValue().waitingSince)
                                                                                / 1e9
                                                                        > 1800);
                    }
                },
                50,
                50,
                TimeUnit.MILLISECONDS);
        server.start();
        System.out.println("Tetris Java server listening on 0.0.0.0:" + port);
    }
}
