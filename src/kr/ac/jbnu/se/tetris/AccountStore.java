package kr.ac.jbnu.se.tetris;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * 서버의 회원 계정 목록을 갖고 있는 클래스입니다. 계정 찾기, 가입, 탈퇴, 경기 결과 기록, 랭킹 순서, 파일 저장과 불러오기, 비밀번호 해시 계산과 비교를 여기서 합니다.
 * 동기화는 하지 않으므로 TetrisServer가 자기 락을 잡은 상태에서만 부릅니다.
 */
final class AccountStore {
    private static final System.Logger LOG = System.getLogger(AccountStore.class.getName());
    private static final int FIELD_COUNT = 5; // 한 줄의 필드 수: salt, 해시, 최고점수, 승리수, 경기수
    private static final int SALT_BYTES = 16;
    private static final int HASH_ITERATIONS = 120_000;
    private static final int HASH_BITS = 256;

    /** 회원 한 명의 정보: 비밀번호 salt와 해시, 최고 점수, 승리 수, 경기 수. 값은 AccountStore만 바꾸고, 밖에서는 읽기만 합니다. */
    static final class Account {
        private String salt;
        private String hash;
        private int best;
        private int wins;
        private int games;

        /** 최고 점수입니다. */
        int best() {
            return best;
        }

        /** 승리 수입니다. */
        int wins() {
            return wins;
        }

        /** 경기 수입니다. */
        int games() {
            return games;
        }
    }

    private final Path dataFile; // 계정 저장 파일 경로
    private final Map<String, Account> accounts = new HashMap<>(); // 이름 -> 계정
    private final SecureRandom random = new SecureRandom(); // salt 생성용 보안 난수

    /** dataFile에 저장된 계정 정보를 불러옵니다. */
    AccountStore(Path dataFile) throws IOException {
        this.dataFile = dataFile;
        load();
    }

    /** name 회원의 계정을 찾습니다. 없으면 null입니다. */
    Account find(String name) {
        return accounts.get(name);
    }

    /** 새 salt로 비밀번호를 해시한 계정을 name으로 등록하고 파일에 저장합니다. 이름이 이미 있는지는 부르는 쪽이 먼저 확인합니다. */
    void register(String name, String password) throws GeneralSecurityException {
        Account account = new Account();
        account.salt = newSalt();
        account.hash = hash(password, account.salt);
        accounts.put(name, account);
        save();
    }

    /** name 회원의 계정을 지우고 파일에 저장합니다. */
    void remove(String name) {
        accounts.remove(name);
        save();
    }

    /**
     * name 회원의 경기 결과 한 건을 반영합니다(최고 점수 갱신, 경기 수 +1, 이겼으면 승리 수 +1). 계정이 없으면 아무 일도 하지 않습니다. 한 경기의 참가자를
     * 모두 반영한 뒤 한 번만 저장하도록, 저장은 부르는 쪽이 save()로 합니다.
     */
    void recordResult(String name, int score, boolean won) {
        Account account = accounts.get(name);
        if (account == null) {
            return;
        }
        account.best = Math.max(account.best, score);
        account.games++;
        if (won) {
            account.wins++;
        }
    }

    /** 최고 점수가 높은 순서로 회원 이름을 최대 limit명까지 돌려줍니다. */
    List<String> ranking(int limit) {
        List<Map.Entry<String, Account>> sorted = new ArrayList<>(accounts.entrySet());
        sorted.sort((a, b) -> Integer.compare(b.getValue().best, a.getValue().best));
        List<String> names = new ArrayList<>();
        for (int i = 0; i < Math.min(limit, sorted.size()); i++) {
            names.add(sorted.get(i).getKey());
        }
        return names;
    }

    /** 계정 파일을 읽어 accounts에 채웁니다. 파일이 없으면 아무 일도 하지 않습니다. 한 줄 형식: 이름=salt:해시:최고점수:승리수:경기수 */
    private void load() throws IOException {
        if (!Files.exists(dataFile)) {
            return;
        }
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(dataFile)) {
            p.load(in);
        }
        for (String key : p.stringPropertyNames()) {
            String[] fields = p.getProperty(key).split(":", -1);
            if (fields.length != FIELD_COUNT) {
                continue; // 형식이 깨진 줄은 건너뜀
            }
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
     * 모든 계정을 파일에 저장합니다. register()와 remove()는 스스로 부르고, 서버는 경기 결과를 기록한 뒤에 부릅니다. 임시 파일에 먼저 쓴 뒤
     * 바꿔치기해서, 저장 도중 서버가 꺼져도 파일이 깨지지 않게 합니다. 리눅스 같은 POSIX 시스템에서는 폴더와 파일 권한을 소유자 전용으로
     * 제한합니다(Windows에서는 무시).
     */
    void save() {
        try {
            Files.createDirectories(dataFile.getParent());
            // 폴더 권한 700: 다른 사용자가 계정 파일을 못 보게 함
            restrict(
                    dataFile.getParent(),
                    Set.of(
                            PosixFilePermission.OWNER_READ,
                            PosixFilePermission.OWNER_WRITE,
                            PosixFilePermission.OWNER_EXECUTE));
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
            Files.move(temp, dataFile, StandardCopyOption.REPLACE_EXISTING); // 다 쓴 임시 파일로 교체
            // 파일 권한 600: 소유자만 읽고 쓰기
            restrict(
                    dataFile,
                    Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        } catch (IOException ex) {
            LOG.log(System.Logger.Level.ERROR, "계정 파일을 저장하지 못했습니다: " + dataFile, ex);
        }
    }

    /** path의 권한을 주어진 POSIX 권한으로 제한합니다. POSIX 권한이 없는 파일 시스템(Windows)에서는 아무 일도 하지 않습니다. */
    private static void restrict(Path path, Set<PosixFilePermission> permissions)
            throws IOException {
        try {
            Files.setPosixFilePermissions(path, permissions);
        } catch (UnsupportedOperationException ignored) {
            // Windows처럼 POSIX 권한을 지원하지 않는 곳에서는 건너뜁니다.
        }
    }

    /**
     * 입력한 비밀번호가 name 회원의 비밀번호와 같은지 봅니다. 같은 salt로 해시해 저장된 해시와 비교합니다. MessageDigest.isEqual은 상수 시간
     * 비교라 응답 시간 차이로 해시를 추측하는 공격(타이밍 공격)을 막습니다. 그런 계정이 없으면 false입니다.
     */
    boolean passwordMatches(String name, String password) throws GeneralSecurityException {
        Account account = accounts.get(name);
        if (account == null) {
            return false;
        }
        return MessageDigest.isEqual(
                account.hash.getBytes(StandardCharsets.UTF_8),
                hash(password, account.salt).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 비밀번호를 PBKDF2-HMAC-SHA256으로 120,000번 반복 해시해 256비트 결과를 Base64로 돌려줍니다. 반복 횟수가 많아서 비밀번호 파일이 유출돼도
     * 무작위 대입으로 알아내기 어렵습니다.
     */
    private static String hash(String password, String salt) throws GeneralSecurityException {
        byte[] saltBytes = Base64.getDecoder().decode(salt);
        PBEKeySpec spec =
                new PBEKeySpec(password.toCharArray(), saltBytes, HASH_ITERATIONS, HASH_BITS);
        byte[] hash =
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                        .generateSecret(spec)
                        .getEncoded();
        spec.clearPassword(); // 메모리에 남은 비밀번호 문자 배열을 지움
        return Base64.getEncoder().encodeToString(hash);
    }

    /** 계정마다 다른 16바이트 랜덤 salt를 만듭니다. 같은 비밀번호라도 계정마다 해시가 달라집니다. */
    private String newSalt() {
        byte[] bytes = new byte[SALT_BYTES];
        random.nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }
}
