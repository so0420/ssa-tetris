import kr.ac.jbnu.se.tetris.Tetris;
import kr.ac.jbnu.se.tetris.TetrisServer;

/**
 * 프로그램 시작 지점입니다. 같은 JAR 하나로 게임 클라이언트(Tetris)와 온라인 서버(TetrisServer)를 모두 실행하며, 어느 쪽을 띄울지는 명령줄 첫 번째
 * 인자로 정합니다.
 */
public class Main {
    /**
     * 첫 번째 인자가 "server"면 온라인 서버를, 아니면 Swing 게임 창을 띄웁니다. 예) {@code java -jar tetris2026.jar server
     * 1235} → 1235번 포트로 서버 실행 (포트 생략 시 서버 기본값 1235)
     *
     * @param args 명령줄 인자. {@code server [포트]} 형식이면 서버를 띄우고, 그 밖에는 게임 창을 띄웁니다(클라이언트는 인자를 쓰지 않음).
     * @throws Exception 서버를 띄우다 실패한 경우(포트가 숫자가 아니거나 이미 사용 중, 계정 파일 읽기 실패 등)
     */
    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("server")) {
            // 두 번째 인자(포트)만 서버에 넘김. 포트가 없으면 빈 배열을 넘겨 서버가 기본 포트를 쓰게 함
            TetrisServer.main(args.length > 1 ? new String[] {args[1]} : new String[0]);
        } else {
            // "server"가 아니면 게임 클라이언트 실행(Tetris.main은 Swing 스레드에 창 생성을 맡기고 바로 돌아옴)
            Tetris.main(args);
        }
    }
}
