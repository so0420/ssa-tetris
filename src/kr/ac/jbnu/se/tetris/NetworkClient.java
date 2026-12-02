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
     * 형식이 틀리면 IllegalArgumentException을 던집니다.
     */
    public void setBase(String value) {
        String url = value.trim();
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw new IllegalArgumentException("http:// 또는 https:// 주소를 입력하세요");
        }
        URI uri = URI.create(url);
        if (uri.getHost() == null || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("올바른 서버 주소를 입력하세요");
        }
        base = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    /** 현재 서버 주소. */
    public String base() {
        return base;
    }

    /** 서버가 알려 준 내 이름(손님이면 "손님N"). */
    public String name() {
        return name;
    }

    /** 현재 세션 토큰. */
    public String token() {
        return token;
    }

    /** 로그아웃할 때 토큰과 이름을 지웁니다. */
    public void clear() {
        token = "";
        name = "";
    }

    /** 같은 서버 주소, 토큰, 이름을 가진 복사본을 만듭니다(원본에 영향 없이 따로 요청을 보낼 때 사용). */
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
        connection.setRequestProperty(
                "Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
        try (OutputStream output = connection.getOutputStream()) {
            output.write(form.toString().getBytes(StandardCharsets.UTF_8));
        }
        Properties response = new Properties();
        // 오류 응답(400 이상)도 본문에 error 메시지가 있으므로 getErrorStream으로 읽음
        try (InputStream input =
                connection.getResponseCode() < 400
                        ? connection.getInputStream()
                        : connection.getErrorStream()) {
            response.load(input);
        } finally {
            connection.disconnect();
        }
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
