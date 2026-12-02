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
    private static final System.Logger LOG =
            System.getLogger(AccountStore.class.getName()); // 저장 실패 기록용
    private static final int FIELD_COUNT = 5; // 한 줄의 필드 수: salt, 해시, 최고점수, 승리수, 경기수
    private static final int SALT_BYTES = 16; // 계정마다 새로 만드는 salt 길이(바이트)
    private static final int HASH_ITERATIONS = 120_000; // PBKDF2 반복 횟수(클수록 무작위 대입이 느려짐)
    private static final int HASH_BITS = 256; // 해시 결과 길이(비트)

    /** 회원 한 명의 정보: 비밀번호 salt와 해시, 최고 점수, 승리 수, 경기 수. 값은 AccountStore만 바꾸고, 밖에서는 읽기만 합니다. */
    static final class Account {
        private String salt; // 비밀번호 salt(Base64 문자열)
        private String hash; // salt로 계산한 PBKDF2 비밀번호 해시(Base64 문자열)
        private int best; // 온라인 경기 최고 점수
        private int wins; // 랭킹에 인정된 승리 수
        private int games; // 기록된 온라인 경기 수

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

    /**
     * dataFile에 저장된 계정 정보를 불러옵니다. 파일이 아직 없으면 빈 목록으로 시작하고, 파일은 처음 저장할 때 만듭니다.
     *
     * @param dataFile 계정 저장 파일 경로
     * @throws IOException 계정 파일을 읽지 못한 경우
     */
    AccountStore(Path dataFile) throws IOException {
        this.dataFile = dataFile;
        load();
    }

    /**
     * name 회원의 계정을 찾습니다.
     *
     * @param name 회원 이름
     * @return 그 회원의 계정. 없으면 null
     */
    Account find(String name) {
        return accounts.get(name);
    }

    /**
     * 새 salt로 비밀번호를 해시한 계정을 name으로 등록하고 파일에 저장합니다. 이름이 이미 있는지는 부르는 쪽이 먼저 확인합니다(이미 있으면 덮어씀).
     *
     * @param name 새 회원 이름
     * @param password 평문 비밀번호(해시만 저장하고 평문은 남기지 않음)
     * @throws GeneralSecurityException PBKDF2 해시를 계산하지 못한 경우
     */
    void register(String name, String password) throws GeneralSecurityException {
        Account account = new Account();
        account.salt = newSalt();
        account.hash = hash(password, account.salt);
        accounts.put(name, account);
        save();
    }

    /**
     * name 회원의 계정을 지우고 파일에 저장합니다.
     *
     * @param name 탈퇴할 회원 이름
     */
    void remove(String name) {
        accounts.remove(name);
        save();
    }

    /**
     * name 회원의 경기 결과 한 건을 반영합니다(최고 점수 갱신, 경기 수 +1, 이겼으면 승리 수 +1). 계정이 없으면 아무 일도 하지 않습니다. 한 경기의 참가자를
     * 모두 반영한 뒤 한 번만 저장하도록, 저장은 부르는 쪽이 save()로 합니다.
     *
     * @param name 회원 이름
     * @param score 이번 경기 점수
     * @param won 랭킹에 인정되는 승리면 true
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

    /**
     * 최고 점수가 높은 순서로 회원 이름을 최대 limit명까지 돌려줍니다. 점수가 같은 회원끼리의 순서는 정해져 있지 않습니다(HashMap 순서).
     *
     * @param limit 돌려줄 최대 인원
     * @return 순위 순서의 회원 이름 목록
     */
    List<String> ranking(int limit) {
        List<Map.Entry<String, Account>> sorted = new ArrayList<>(accounts.entrySet());
        // b와 a를 바꿔 비교해 내림차순(최고 점수가 큰 사람이 앞)으로 정렬
        sorted.sort((a, b) -> Integer.compare(b.getValue().best, a.getValue().best));
        List<String> names = new ArrayList<>();
        for (int i = 0; i < Math.min(limit, sorted.size()); i++) {
            names.add(sorted.get(i).getKey());
        }
        return names;
    }

    /**
     * 계정 파일을 읽어 accounts에 채웁니다. 파일이 없으면 아무 일도 하지 않습니다. 한 줄 형식: 이름=salt:해시:최고점수:승리수:경기수
     *
     * @throws IOException 파일을 읽지 못한 경우
     * @throws NumberFormatException 점수·승리·경기 수 자리에 숫자가 아닌 값이 있는 경우
     */
    private void load() throws IOException {
        if (!Files.exists(dataFile)) {
            return;
        }
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(dataFile)) {
            p.load(in);
        }
        for (String key : p.stringPropertyNames()) {
            // limit -1: 끝의 빈 필드도 버리지 않아 필드 수를 정확히 셈
            String[] fields = p.getProperty(key).split(":", -1);
            if (fields.length != FIELD_COUNT) {
                continue; // 필드 수가 맞지 않는 줄은 건너뜀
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
            // load()와 같은 "salt:해시:최고점수:승리수:경기수" 형식으로 한 줄씩 만듦
            Properties p = new Properties();
            for (Map.Entry<String, Account> e : accounts.entrySet()) {
                Account a = e.getValue();
                p.setProperty(
                        e.getKey(),
                        a.salt + ":" + a.hash + ":" + a.best + ":" + a.wins + ":" + a.games);
            }
            // 같은 폴더의 "파일이름.tmp"에 먼저 다 씀(쓰는 도중 꺼져도 원래 파일은 그대로 남음)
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
            // 저장 실패로 요청 처리나 게임 타이머가 멈추지 않도록 기록만 하고 넘어감(메모리의 계정은 그대로 유지)
            LOG.log(System.Logger.Level.ERROR, "계정 파일을 저장하지 못했습니다: " + dataFile, ex);
        }
    }

    /**
     * path의 권한을 주어진 POSIX 권한으로 제한합니다. POSIX 권한이 없는 파일 시스템(Windows)에서는 아무 일도 하지 않습니다.
     *
     * @param path 권한을 바꿀 파일이나 폴더
     * @param permissions 남길 권한 목록(나머지는 모두 제거)
     * @throws IOException 권한을 바꾸지 못한 경우
     */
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
     *
     * @param name 회원 이름
     * @param password 입력한 평문 비밀번호
     * @return 비밀번호가 맞으면 true
     * @throws GeneralSecurityException PBKDF2 해시를 계산하지 못한 경우
     */
    boolean passwordMatches(String name, String password) throws GeneralSecurityException {
        Account account = accounts.get(name);
        if (account == null) {
            return false; // 계정이 없으면 해시를 계산하지 않고 바로 실패
        }
        return MessageDigest.isEqual(
                account.hash.getBytes(StandardCharsets.UTF_8),
                hash(password, account.salt).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 비밀번호를 PBKDF2-HMAC-SHA256으로 120,000번 반복 해시해 256비트 결과를 Base64로 돌려줍니다. 반복 횟수가 많아서 비밀번호 파일이 유출돼도
     * 무작위 대입으로 알아내기 어렵습니다.
     *
     * @param password 평문 비밀번호
     * @param salt Base64로 인코딩된 salt
     * @return Base64로 인코딩된 해시
     * @throws GeneralSecurityException 이 JVM에 PBKDF2WithHmacSHA256 알고리즘이 없는 경우 등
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

    /**
     * 계정마다 다른 16바이트 랜덤 salt를 만듭니다. 같은 비밀번호라도 계정마다 해시가 달라집니다.
     *
     * @return Base64로 인코딩된 salt
     */
    private String newSalt() {
        byte[] bytes = new byte[SALT_BYTES];
        random.nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }
}
