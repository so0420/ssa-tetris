package kr.ac.jbnu.se.tetris;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.SourceDataLine;

/**
 * 효과음과 배경 음악을 코드로 직접 합성합니다. 내려받은 음원 파일이나 네트워크가 필요 없습니다. 채널(효과음, 음악)마다 16비트 출력 라인을 하나씩 열어 두고 계속 씁니다.
 * 그래서 음마다 라인을 새로 여느라 딸깍 소리가 나거나 소리가 밀리는 일이 없습니다. 효과음과 음악은 각각 별도의 데몬 스레드에서 재생됩니다.
 *
 * <p>{@link Tetris}가 하나만 만들어 씁니다. 화면 스레드는 effect / setPlaying 같은 메서드로 요청만 남기고 바로 돌아오며, 실제 합성과 재생(오래
 * 걸리는 line.write)은 두 스레드가 맡으므로 게임 화면이 소리 때문에 멈추지 않습니다.
 */
public final class Sound {
    private static final float RATE = 22050; // 샘플링 주파수 (초당 샘플 수)
    // 22050Hz, 16비트, 모노, 부호 있음, 리틀 엔디언
    private static final AudioFormat FORMAT = new AudioFormat(RATE, 16, 1, true, false);

    /** 코로베이니키(저작권이 없는 러시아 민요, 테트리스 테마): {주파수 Hz (0 = 쉼표), 8분음표 몇 개 길이}. */
    private static final int[][] MELODY = {
        {659, 2}, {494, 1}, {523, 1}, {587, 2}, {523, 1}, {494, 1}, {440, 2}, {440, 1}, {523, 1},
        {659, 2}, {587, 1}, {523, 1}, {494, 3}, {523, 1}, {587, 2}, {659, 2}, {523, 2}, {440, 2},
        {440, 2}, {0, 2}, {0, 1}, {587, 2}, {698, 1}, {880, 2}, {784, 1}, {698, 1}, {659, 3},
        {523, 1}, {659, 2}, {587, 1}, {523, 1}, {494, 2}, {494, 1}, {523, 1}, {587, 2}, {659, 2},
        {523, 2}, {440, 2}, {440, 2}, {0, 2}
    };

    private static final int EIGHTH_MS = 170; // 8분음표 하나의 길이 (밀리초)

    // 화면 스레드가 넣고(offer) 효과음 스레드가 꺼내는(take) 스레드 안전한 큐
    private final BlockingQueue<String> effects =
            new ArrayBlockingQueue<>(4); // 재생 대기 중인 효과음 이름 (최대 4개)
    private static final System.Logger LOG = System.getLogger(Sound.class.getName()); // 버린 효과음 기록용

    // 여러 스레드에서 읽으므로 volatile
    private volatile boolean effectsEnabled = true; // 효과음 켜짐
    private volatile boolean musicEnabled = true; // 배경음 켜짐
    private volatile boolean playing; // 지금 게임이 진행 중인지

    /** 효과음 스레드와 음악 스레드를 시작합니다. 데몬 스레드라서 프로그램이 끝나면 함께 종료됩니다. */
    public Sound() {
        Thread effectThread = new Thread(this::effectLoop, "tetris-sound");
        effectThread.setDaemon(true);
        effectThread.start();
        Thread musicThread = new Thread(this::musicLoop, "tetris-music");
        musicThread.setDaemon(true);
        musicThread.start();
    }

    /**
     * 효과음 재생을 요청합니다. event는 주로 GameEngine.lastEvent() 값이고("clear", "bomb", "win" 등), Tetris가 직접
     * "lose", "hold"(카운트다운 삑 소리) 등을 넘기기도 합니다. 실제 재생은 효과음 스레드가 하므로 이 메서드는 바로 돌아옵니다.
     *
     * @param event 효과음 이름 (모르는 이름이면 짧은 기본음)
     */
    public void effect(String event) {
        if (!effectsEnabled) {
            return;
        }
        // 큐가 가득 차면 밀려서 늦게 재생하는 대신 그 효과음을 버림
        boolean queued = effects.offer(event);
        if (!queued) {
            LOG.log(System.Logger.Level.DEBUG, "효과음 큐가 가득 차서 버림: {0}", event);
        }
    }

    /**
     * 효과음만 켜거나 끕니다. 배경 음악에는 영향을 주지 않습니다. 이미 큐에 들어간 효과음은 그대로 재생됩니다.
     *
     * @param value true면 켬
     */
    public void setEnabled(boolean value) {
        effectsEnabled = value;
    }

    /**
     * 배경 음악만 켜거나 끕니다. 끄면 음악 스레드가 지금 재생 중인 한 음을 마친 뒤 멈춥니다.
     *
     * @param value true면 켬
     */
    public void setMusicEnabled(boolean value) {
        musicEnabled = value;
    }

    /**
     * 음악은 실제로 게임이 진행 중일 때만 나옵니다. 게임 루프가 매 틱마다 이 값을 갱신합니다.
     *
     * @param value 게임이 진행 중이면 true (일시정지, 카운트다운, 게임 종료, 온라인 대기·관전 중이면 false)
     */
    public void setPlaying(boolean value) {
        playing = value;
    }

    /**
     * 효과음이 켜져 있는지.
     *
     * @return 켜져 있으면 true
     */
    public boolean enabled() {
        return effectsEnabled;
    }

    /**
     * 배경 음악이 켜져 있는지.
     *
     * @return 켜져 있으면 true
     */
    public boolean musicEnabled() {
        return musicEnabled;
    }

    /**
     * 오디오 출력 라인을 열고 시작합니다. 사운드 장치가 없으면 null을 돌려주고, 그때는 소리 없이 게임만 진행됩니다.
     *
     * @return 열린 출력 라인, 사운드 장치를 쓸 수 없으면 null
     */
    private static SourceDataLine open() {
        try {
            SourceDataLine line = AudioSystem.getSourceDataLine(FORMAT);
            line.open(FORMAT, (int) RATE / 5); // 버퍼 크기: 약 0.1초 분량 (16비트라 샘플당 2바이트)
            line.start();
            return line;
        } catch (Exception ex) {
            return null;
        } // 오디오 장치는 없어도 됨
    }

    /**
     * 효과음 스레드 본체. 큐에서 효과음 이름을 하나씩 꺼내(없으면 기다림) 그에 맞는 음을 합성해 재생합니다. tone(주파수, 길이ms, 음량) 여러 개를 이어 붙여
     * 짧은 멜로디를 만듭니다. 스레드가 인터럽트되면 끝납니다.
     */
    private void effectLoop() {
        SourceDataLine line = open();
        while (!Thread.currentThread().isInterrupted()) {
            try {
                String event = effects.take(); // 다음 효과음이 올 때까지 대기
                if (line == null) {
                    continue; // 사운드 장치가 없으면 꺼내기만 하고 버림
                }
                // 이벤트 이름마다 다른 음을 합성 (주파수 Hz는 음이름에 맞춘 값: 440 = 라, 523 = 도 ...)
                switch (event) {
                    case "clear":
                        write(line, tone(660, 70, .30), tone(880, 110, .30));
                        break; // 줄 제거: 올라가는 두 음
                    case "win":
                        write(line, tone(523, 90, .30), tone(659, 90, .30), tone(784, 180, .30));
                        break; // 승리: 도-미-솔
                    case "bomb":
                        write(line, noise(220, .35));
                        break; // 폭탄: 폭발 노이즈
                    case "weather":
                        write(line, tone(196, 140, .25), tone(185, 160, .25));
                        break; // 날씨 이벤트: 낮은 경고음
                    case "item":
                        write(line, tone(988, 60, .22), tone(1319, 80, .22));
                        break; // 아이템 사용: 높은 반짝 소리
                    case "hold":
                        write(line, tone(440, 45, .18));
                        break; // 홀드 (카운트다운 삑 소리도 이 소리)
                    case "lose":
                        write(line, tone(330, 150, .28), tone(247, 260, .28));
                        break; // 패배: 내려가는 두 음
                    default:
                        write(line, tone(294, 35, .16)); // 블록 고정 등 기타
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt(); // 인터럽트 상태를 되살린 뒤 스레드를 끝냄
                return;
            }
        }
    }

    /**
     * 음악 스레드 본체. 게임이 진행 중이고 배경 음악이 켜져 있으면 MELODY를 한 음씩 끝없이 반복 재생합니다. 조건이 맞지 않으면 0.08초씩 쉬면서 기다리고, 다시
     * 켜지면 멈췄던 음부터 이어서 재생합니다.
     */
    private void musicLoop() {
        SourceDataLine line = open();
        int note = 0; // 다음에 연주할 음의 번호 (계속 증가, 나머지 연산으로 반복)
        while (!Thread.currentThread().isInterrupted()) {
            try {
                // 소리를 낼 수 없거나 낼 때가 아니면 잠깐 쉬고 다시 확인 (volatile 값을 계속 읽음)
                if (line == null || !musicEnabled || !playing) {
                    Thread.sleep(80);
                    continue;
                }
                int[] step = MELODY[note++ % MELODY.length]; // {주파수, 8분음표 개수}
                int millis = step[1] * EIGHTH_MS;
                // 주파수가 0이면 쉼표: 값이 모두 0인(무음) 샘플을 같은 길이만큼 씀
                // 배경 음악은 효과음(0.16~0.35)이 잘 들리도록 작은 음량 0.09로 재생
                write(
                        line,
                        step[0] == 0
                                ? new short[(int) (RATE * millis / 1000)]
                                : tone(step[0], millis, .09));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt(); // 인터럽트 상태를 되살린 뒤 스레드를 끝냄
                return;
            }
        }
    }

    /**
     * 16비트 샘플 배열들을 차례로 이어 붙여 바이트 배열로 바꾼 뒤 출력 라인에 씁니다. line.write는 재생할 공간이 생길 때까지 기다리므로, 이 호출이 곧
     * "재생하는 동안 기다리기" 역할을 합니다.
     *
     * @param line 쓸 출력 라인
     * @param parts 이어서 재생할 샘플 배열들 (순서대로)
     */
    private static void write(SourceDataLine line, short[]... parts) {
        // 전체 샘플 수를 먼저 세어 한 번에 쓸 바이트 배열을 만듦 (샘플 하나 = 2바이트)
        int length = 0;
        for (short[] part : parts) {
            length += part.length;
        }
        byte[] bytes = new byte[length * 2];
        int at = 0;
        // 리틀 엔디언: 하위 바이트를 먼저, 상위 바이트를 나중에 저장
        for (short[] part : parts) {
            for (short sample : part) {
                bytes[at++] = (byte) sample;
                bytes[at++] = (byte) (sample >> 8);
            }
        }
        line.write(bytes, 0, bytes.length);
    }

    /**
     * hz 주파수의 음을 millis 밀리초 동안 합성합니다. volume은 0~1 사이 음량입니다. 기본 사인파에 2배, 3배 배음을 조금 섞어 소리를 부드럽게 하고,
     * 시작과 끝에 음량을 서서히 올리고 내려(envelope) 딸깍 소리를 막습니다.
     *
     * @param hz 음의 주파수 (Hz)
     * @param millis 길이 (밀리초)
     * @param volume 음량 (0~1)
     * @return 22050Hz 16비트 샘플 배열
     */
    private static short[] tone(int hz, int millis, double volume) {
        int length = (int) (RATE * millis / 1000); // 길이(밀리초) → 샘플 수
        short[] samples = new short[length];
        for (int i = 0; i < length; i++) {
            // 앞 120샘플 동안 커지고, 끝 400샘플 동안 작아짐
            double envelope = Math.min(1, i / 120.0) * Math.min(1, (length - i) / 400.0);
            double phase = i * Math.PI * 2 * hz / RATE; // i번째 샘플의 사인파 각도(라디안)
            // 기본음 75% + 2배음 18% + 3배음 7% (합이 1이라 -1~1 범위를 넘지 않음)
            double wave =
                    Math.sin(phase) * .75 + Math.sin(phase * 2) * .18 + Math.sin(phase * 3) * .07;
            samples[i] = (short) (wave * 32767 * volume * envelope); // -1~1 값을 16비트 정수 범위로 변환
        }
        return samples;
    }

    /**
     * 폭탄 효과음용 "쿵" 하는 노이즈를 millis 밀리초 동안 합성합니다. 무작위 값을 저역 통과 필터로 걸러 둔탁하게 만들고, 70Hz 저음을 섞은 뒤 점점 작아지게
     * 합니다. 시드를 7로 고정해서 매번 같은 소리가 납니다.
     *
     * @param millis 길이 (밀리초)
     * @param volume 음량 (0~1)
     * @return 22050Hz 16비트 샘플 배열
     */
    private static short[] noise(int millis, double volume) {
        int length = (int) (RATE * millis / 1000);
        short[] samples = new short[length];
        java.util.Random random = new java.util.Random(7);
        double low = 0; // 필터를 거친 노이즈 값
        for (int i = 0; i < length; i++) {
            low = low * .85 + (random.nextDouble() * 2 - 1) * .15; // 이전 값과 섞어 높은 주파수를 줄임 (저역 통과)
            double envelope =
                    Math.min(1, i / 60.0) * (1 - (double) i / length); // 빠르게 커졌다가 끝까지 일정하게 줄어듦
            // 노이즈를 3배로 키우고 70Hz 사인파(묵직한 저음)를 0.5만큼 더한 값
            double wave =
                    Math.max(
                            -1,
                            Math.min(
                                    1,
                                    low * 3
                                            + Math.sin(i * Math.PI * 2 * 70 / RATE)
                                                    * .5)); // -1~1로 자름
            samples[i] = (short) (wave * 32767 * volume * envelope);
        }
        return samples;
    }
}
