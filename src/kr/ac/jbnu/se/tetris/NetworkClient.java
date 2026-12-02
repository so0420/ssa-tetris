package kr.ac.jbnu.se.tetris;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Properties;

/**
 * 게임 클라이언트가 온라인 서버(TetrisServer)와 통신하는 클래스입니다. 외부 라이브러리 없이 Java 기본 HTTP API만 씁니다. 로그인하거나 손님으로 접속해
 * 받은 토큰을 기억했다가 이후 모든 요청에 붙입니다.
 */
public final class NetworkClient {
    // 네트워크 스레드와 화면(Swing) 스레드가 함께 읽으므로 volatile
    private volatile String base = Protocol.DEFAULT_SERVER; // 서버 주소(끝의 / 없이)
    // 세션 토큰과 표시 이름(접속 전에는 빈 문자열)
    private volatile String token = "";
    private volatile String name = "";

    /**
     * 서버 주소를 바꿉니다. http:// 또는 https://로 시작하고 호스트가 있어야 하며, ?쿼리나 #조각은 허용하지 않습니다. 끝에 붙은 /는 지워서 저장합니다.
     * 토큰과 이름은 건드리지 않으므로, 다른 서버로 바꿀 때는 부르는 쪽이 clear()도 함께 부릅니다.
     *
     * @param value 사용자가 입력한 서버 주소(앞뒤 공백은 무시)
     * @throws IllegalArgumentException 주소 형식이 틀린 경우
     */
    public void setBase(String value) {
        String url = value.trim();
        // HttpURLConnection으로 보낼 수 있는 http/https 주소만 허용
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw new IllegalArgumentException("http:// 또는 https:// 주소를 입력하세요");
        }
        // URI.create는 문법이 틀리면 IllegalArgumentException을 던지므로 그 경우도 같은 종류의 예외가 됨
        URI uri = URI.create(url);
        // 요청 주소는 base + "/api"로 만들기 때문에 쿼리나 조각이 붙어 있으면 주소가 깨짐
        if (uri.getHost() == null || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("올바른 서버 주소를 입력하세요");
        }
        base = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    /**
     * 현재 서버 주소입니다.
     *
     * @return 끝의 / 없는 서버 주소
     */
    public String base() {
        return base;
    }

    /**
     * 서버가 알려 준 내 이름입니다(손님이면 "손님N").
     *
     * @return 표시 이름. 접속 전이거나 clear() 뒤에는 빈 문자열
     */
    public String name() {
        return name;
    }

    /**
     * 현재 세션 토큰입니다.
     *
     * @return 세션 토큰. 접속 전이거나 clear() 뒤에는 빈 문자열
     */
    public String token() {
        return token;
    }

    /** 로그아웃할 때 토큰과 이름을 지웁니다. 서버 주소는 그대로 둡니다. */
    public void clear() {
        token = "";
        name = "";
    }

    /**
     * 같은 서버 주소, 토큰, 이름을 가진 복사본을 만듭니다(원본에 영향 없이 따로 요청을 보낼 때 사용). 예를 들어 방 나가기 요청은 작업 스레드에서 나중에 실행되는데,
     * 그 사이 원본이 로그아웃이나 서버 변경으로 바뀌어도 복사본은 원래 서버와 토큰으로 요청을 보냅니다.
     *
     * @return 지금 상태를 그대로 담은 새 NetworkClient
     */
    public NetworkClient copy() {
        NetworkClient copy = new NetworkClient();
        copy.base = base;
        copy.token = token;
        copy.name = name;
        return copy;
    }

    /**
     * 서버에 명령 하나를 보내고 응답을 받습니다. "서버주소/api"로 cmd=명령&token=토큰&필드들 형식의 폼을 POST합니다. 응답은 Properties
     * 텍스트이고, ok가 true가 아니면 서버가 보낸 error 메시지로 IllegalArgumentException을 던집니다. 응답에 token이 들어 있으면(로그인,
     * 가입, 손님 발급) 새 토큰과 이름을 저장합니다. 네트워크를 기다리므로 화면 스레드가 아니라 별도 작업 스레드에서 불러야 합니다.
     *
     * @param command 서버 명령 이름(Protocol.CMD_* 상수)
     * @param fields 명령과 함께 보낼 필드(예: room, name, password). cmd와 token은 여기서 자동으로 붙임
     * @return 서버가 보낸 응답 필드 전체(ok=true 포함)
     * @throws IllegalArgumentException 평문 HTTP로 계정 작업을 하려 하거나, 서버가 ok=false로 거절한 경우(메시지는 사용자에게 보여 줄
     *     문구)
     * @throws Exception 접속 실패, 시간 초과 등 네트워크 오류
     */
    public Properties call(String command, Map<String, String> fields) throws Exception {
        URI endpoint = URI.create(base + "/api");
        // 비밀번호가 오가는 계정 작업은 HTTPS 주소에서만 보냄(같은 컴퓨터 localhost 테스트는 예외)
        if ((command.equals(Protocol.CMD_REGISTER)
                        || command.equals(Protocol.CMD_LOGIN)
                        || command.equals(Protocol.CMD_DELETE))
                && endpoint.getScheme().equals("http")
                && !endpoint.getHost().equals("localhost")
                && !endpoint.getHost().equals("127.0.0.1")) {
            throw new IllegalArgumentException("계정 작업에는 HTTPS 서버 주소가 필요합니다");
        }
        // 요청 본문 만들기: 모든 이름과 값은 UTF-8로 URL 인코딩
        StringBuilder form =
                new StringBuilder("cmd=")
                        .append(URLEncoder.encode(command, StandardCharsets.UTF_8));
        // 토큰이 없을 때(접속 전, clear() 뒤)는 token 필드를 빼고 보냄
        if (!token.isEmpty()) {
            form.append("&token=").append(URLEncoder.encode(token, StandardCharsets.UTF_8));
        }
        for (Map.Entry<String, String> entry : fields.entrySet()) {
            form.append('&')
                    .append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8))
                    .append('=')
                    .append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
        }
        HttpURLConnection connection = (HttpURLConnection) endpoint.toURL().openConnection();
        connection.setConnectTimeout(4000);
        connection.setReadTimeout(6000); // 접속 4초, 응답 6초 넘게 걸리면 실패 처리
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        // 본문 형식을 밝힘(서버의 parse()는 UTF-8 폼으로 디코딩)
        connection.setRequestProperty(
                "Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
        try (OutputStream output = connection.getOutputStream()) {
            output.write(form.toString().getBytes(StandardCharsets.UTF_8));
        }
        Properties response = new Properties();
        // 오류 응답(400 이상)도 본문에 error 메시지가 있으므로 getErrorStream으로 읽음
        // Properties.load는 서버의 Properties.store와 같은 형식(ISO-8859-1 + 유니코드 이스케이프)이라 한글도 그대로 복원됨
        try (InputStream input =
                connection.getResponseCode() < 400
                        ? connection.getInputStream()
                        : connection.getErrorStream()) {
            response.load(input);
        } finally {
            connection.disconnect();
        }
        // ok 필드가 없거나 true가 아니면 실패로 봄
        if (!Boolean.parseBoolean(response.getProperty("ok", "false"))) {
            throw new IllegalArgumentException(response.getProperty("error", "서버 오류"));
        }
        // 로그인/가입/손님 발급 응답이면 새 세션으로 교체
        if (response.containsKey("token")) {
            token = response.getProperty("token");
            name = response.getProperty("name", "");
        }
        return response;
    }
}
