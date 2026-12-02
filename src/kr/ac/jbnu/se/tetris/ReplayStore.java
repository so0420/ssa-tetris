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
 * 다루지 않고 파일만 다룹니다.
 */
final class ReplayStore {
    /** 목록에 보여 줄 최근 리플레이 개수. */
    private static final int LIST_LIMIT = 30;

    /** 리플레이 파일 확장자. */
    private static final String EXTENSION = ".replay";

    /** 파일 이름에서 시각과 라벨을 나누는 구분자. */
    private static final String SEPARATOR = "__";

    /** 리플레이 파일 이름 앞에 붙는 시각 형식(밀리초까지 넣어 같은 초에 저장해도 이름이 겹치지 않게 함). */
    private static final DateTimeFormatter FILE_STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");

    /** 리플레이 제목 앞에 붙는 시각 형식. */
    private static final DateTimeFormatter TITLE_STAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    /** 리플레이 목록에 보여 주는 시각 형식. */
    private static final DateTimeFormatter LIST_STAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 정적 메서드만 있는 클래스라 객체를 만들지 않습니다. */
    private ReplayStore() {}

    /** 리플레이 저장 폴더: 사용자 홈의 .tetris2026/replays */
    private static Path dir() {
        return Path.of(System.getProperty("user.home"), ".tetris2026", "replays");
    }

    /**
     * 리플레이(프레임 목록 + 결과)를 Java 직렬화로 파일에 저장합니다. 파일 이름은 "{시각}__{라벨}.replay"입니다. 그래서 목록을 보여 줄 때 리플레이
     * 파일을 하나하나 열지 않고도 제목을 알 수 있습니다.
     *
     * @param label 제목과 파일 이름에 들어갈 라벨(예: "AI 대전")
     * @param mode 모드별 최고 점수를 찾을 때 쓰는 모드 이름(온라인은 "online")
     * @throws IOException 폴더를 만들거나 파일을 쓰지 못했을 때
     */
    static void save(String label, List<GameSnapshot> frames, GameSnapshot result, String mode)
            throws IOException {
        LocalDateTime now = LocalDateTime.now();
        ReplayData data =
                new ReplayData(now.format(TITLE_STAMP) + " " + label, frames, result, mode);
        Files.createDirectories(dir());
        // 파일 이름에 쓸 수 없는 문자(\ / : * ? " < > |)는 _로 바꿉니다.
        String safeLabel = label.replaceAll("[\\\\/:*?\"<>|]", "_");
        Path file = dir().resolve(now.format(FILE_STAMP) + SEPARATOR + safeLabel + EXTENSION);
        try (ObjectOutputStream output = new ObjectOutputStream(Files.newOutputStream(file))) {
            output.writeObject(data);
        }
    }

    /**
     * 최근 리플레이 파일을 최신순으로 최대 30개 찾습니다. 폴더가 없으면 먼저 만듭니다.
     *
     * @throws IOException 폴더를 만들거나 읽지 못했을 때
     */
    static List<Path> recent() throws IOException {
        Files.createDirectories(dir());
        // 파일 이름이 시각으로 시작하므로 이름 역순 정렬 = 최신순
        try (Stream<Path> stream = Files.list(dir())) {
            return stream.filter(p -> p.toString().endsWith(EXTENSION))
                    .sorted(Comparator.reverseOrder())
                    .limit(LIST_LIMIT)
                    .toList();
        }
    }

    /**
     * 리플레이 파일 이름("{시각}__{라벨}.replay")을 목록에 보여 줄 "yyyy-MM-dd HH:mm:ss · 라벨" 형태로 바꿉니다. 형식이 다르면 파일 이름
     * 그대로.
     */
    static String displayName(Path file) {
        String name =
                file.getFileName().toString().replaceFirst(Pattern.quote(EXTENSION) + "$", "");
        int split = name.indexOf(SEPARATOR);
        if (split < 0) {
            return name;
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
     * @throws IOException 파일을 읽지 못했을 때
     * @throws ClassNotFoundException 파일 내용이 이 프로그램의 리플레이 형식이 아닐 때
     */
    static ReplayData load(Path file) throws IOException, ClassNotFoundException {
        try (ObjectInputStream input = new ObjectInputStream(Files.newInputStream(file))) {
            return (ReplayData) input.readObject();
        }
    }
}
