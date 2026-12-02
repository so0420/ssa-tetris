import kr.ac.jbnu.se.tetris.Tetris;
import kr.ac.jbnu.se.tetris.TetrisServer;

/** 프로그램 시작 지점. 같은 JAR 하나로 게임 클라이언트와 온라인 서버를 모두 실행합니다. */
public class Main {
    /**
     * 첫 번째 인자가 "server"면 온라인 서버를, 아니면 Swing 게임 창을 띄웁니다. 예) {@code java -jar tetris2026.jar server
     * 1235} → 1235번 포트로 서버 실행 (포트 생략 시 서버 기본값 1235)
     */
    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("server"))
            TetrisServer.main(
                    args.length > 1
                            ? new String[] {args[1]}
                            : new String[0]); // 두 번째 인자(포트)만 서버에 넘김
        else Tetris.main(args);
    }
}
