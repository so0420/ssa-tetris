package kr.ac.jbnu.se.tetris;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 리플레이 파일 저장소. 리플레이를 사용자 홈의 {@code .tetris2026/replays} 폴더에 저장하고, 최근 목록을 찾고, 다시 읽어 옵니다. 화면(대화상자)은
 * 다루지 않고 파일만 다룹니다. Tetris가 게임이 끝날 때 저장(save)하고, "리플레이" 메뉴에서 목록(recent, displayName)과 불러오기(load)를
 * 씁니다.
 */
final class ReplayStore {
    /** 목록에 보여 줄 최근 리플레이 최대 개수. 오래된 파일은 지우지 않고 목록에서만 뺍니다. */
    private static final int LIST_LIMIT = 30;

    /** 리플레이 파일 확장자. 목록을 만들 때 이 확장자의 파일만 리플레이로 봅니다. */
    private static final String EXTENSION = ".replay";

    /** 파일 이름에서 시각과 라벨을 나누는 구분자. 시각 형식에는 들어가지 않는 문자열이라 처음 나오는 곳이 경계입니다. */
    private static final String SEPARATOR = "__";

    /** 리플레이 파일 이름 앞에 붙는 시각 형식(밀리초까지 넣어 같은 초에 저장해도 이름이 겹치지 않게 함). */
    private static final DateTimeFormatter FILE_STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");

    /** 리플레이 제목(ReplayData.title) 앞에 붙는 시각 형식. 리플레이 창 제목에 보입니다. */
    private static final DateTimeFormatter TITLE_STAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    /** 리플레이 목록에 보여 주는 시각 형식. */
    private static final DateTimeFormatter LIST_STAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 정적 메서드만 있는 클래스라 객체를 만들지 않습니다. */
    private ReplayStore() {}

    /**
     * 리플레이 저장 폴더: 사용자 홈의 .tetris2026/replays
     *
     * @return 폴더 경로(있는지는 확인하지 않음)
     */
    private static Path dir() {
        return Path.of(System.getProperty("user.home"), ".tetris2026", "replays");
    }

    /**
     * 리플레이(프레임 목록 + 결과)를 Java 직렬화로 파일에 저장합니다. 파일 이름은 "{시각}__{라벨}.replay"입니다. 그래서 목록을 보여 줄 때 리플레이
     * 파일을 하나하나 열지 않고도 제목을 알 수 있습니다.
     *
     * @param label 제목과 파일 이름에 들어갈 라벨(예: "AI 대전")
     * @param frames 시간 순서의 프레임 목록
     * @param result 리플레이 요약에 보여 줄 최종 스냅샷
     * @param mode 모드별 최고 점수를 찾을 때 쓰는 모드 이름(온라인은 "online")
     * @throws IOException 폴더를 만들거나 파일을 쓰지 못했을 때
     */
    static void save(String label, List<GameSnapshot> frames, GameSnapshot result, String mode)
            throws IOException {
        // 제목과 파일 이름에 같은 시각을 쓰려고 한 번만 읽습니다.
        LocalDateTime now = LocalDateTime.now();
        // 제목 예: "2026-11-30 14:05 AI 대전"
        ReplayData data =
                new ReplayData(now.format(TITLE_STAMP) + " " + label, frames, result, mode);
        Files.createDirectories(dir()); // 처음 저장할 때 폴더를 만듦(이미 있으면 그대로)
        // 파일 이름에 쓸 수 없는 문자(\ / : * ? " < > |)는 _로 바꿉니다.
        String safeLabel = label.replaceAll("[\\\\/:*?\"<>|]", "_");
        // 예: "20261130-140512-345__AI 대전.replay"
        Path file = dir().resolve(now.format(FILE_STAMP) + SEPARATOR + safeLabel + EXTENSION);
        // try-with-resources: 쓰기에 실패해도 파일 스트림을 닫습니다.
        try (ObjectOutputStream output = new ObjectOutputStream(Files.newOutputStream(file))) {
            output.writeObject(data);
        }
    }

    /**
     * 최근 리플레이 파일을 최신순으로 최대 30개 찾습니다. 폴더가 없으면 먼저 만듭니다.
     *
     * @return 최신순 리플레이 파일 경로 목록. 없으면 빈 목록
     * @throws IOException 폴더를 만들거나 읽지 못했을 때
     */
    static List<Path> recent() throws IOException {
        Files.createDirectories(dir()); // 폴더가 없어도 오류 대신 빈 목록이 되게
        // 파일 이름이 시각으로 시작하므로 이름 역순 정렬 = 최신순
        // Files.list가 연 폴더 핸들을 닫기 위해 try-with-resources로 감쌉니다.
        try (Stream<Path> stream = Files.list(dir())) {
            return stream.filter(p -> p.toString().endsWith(EXTENSION)) // 리플레이가 아닌 파일은 제외
                    .sorted(Comparator.reverseOrder())
                    .limit(LIST_LIMIT)
                    .toList();
        }
    }

    /**
     * 리플레이 파일 이름("{시각}__{라벨}.replay")을 목록에 보여 줄 "yyyy-MM-dd HH:mm:ss · 라벨" 형태로 바꿉니다. 형식이 다르면 파일 이름
     * 그대로.
     *
     * @param file 리플레이 파일 경로
     * @return 목록에 보여 줄 이름(확장자 제외)
     */
    static String displayName(Path file) {
        // 끝의 확장자만 지웁니다. 점(.)이 정규식 문자라 Pattern.quote로 글자 그대로 비교합니다.
        String name =
                file.getFileName().toString().replaceFirst(Pattern.quote(EXTENSION) + "$", "");
        int split = name.indexOf(SEPARATOR); // 시각과 라벨의 경계
        if (split < 0) {
            return name; // 구분자가 없는 이름은 그대로
        }
        try {
            LocalDateTime time = LocalDateTime.parse(name.substring(0, split), FILE_STAMP);
            return time.format(LIST_STAMP) + " · " + name.substring(split + SEPARATOR.length());
        } catch (DateTimeParseException ex) {
            return name; // 시각 형식이 아닌 이름(사용자가 바꾼 파일 등)은 그대로 보여 줌
        }
    }

    /**
     * 리플레이 파일 하나를 읽어 옵니다.
     *
     * @param file 읽을 리플레이 파일
     * @return 저장된 리플레이 데이터
     * @throws IOException 파일을 읽지 못했거나, Java 직렬화 파일이 아니거나 손상되었거나, serialVersionUID가 달라 읽을 수 없을 때
     * @throws ClassNotFoundException 파일에 이 프로그램에 없는 클래스의 객체가 들어 있을 때
     */
    static ReplayData load(Path file) throws IOException, ClassNotFoundException {
        try (ObjectInputStream input = new ObjectInputStream(Files.newInputStream(file))) {
            // save()는 ReplayData 하나만 씁니다. 다른 객체가 들어 있으면 ClassCastException(RuntimeException)이 납니다.
            return (ReplayData) input.readObject();
        }
    }
}
