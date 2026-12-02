package kr.ac.jbnu.se.tetris;

import java.util.Map;
import java.util.Properties;

/** Run against an already started server, locally or through the public HTTPS domain. */
public final class ServerSmokeTest {
    public static void main(String[] args) throws Exception {
        NetworkClient client = new NetworkClient();
        client.setBase(args.length == 0 ? "http://localhost:1235" : args[0]);
        client.call("guest", Map.of());
        String room = client.call("ai", Map.of()).getProperty("room");
        Properties before = client.call("state", Map.of("room", room));
        if (!before.getProperty("status").equals("running")
                || !before.getProperty("count").equals("2"))
            throw new AssertionError("AI room did not start");
        client.call("action", Map.of("room", room, "action", "drop"));
        Properties after = client.call("state", Map.of("room", room));
        GameSnapshot mine = GameSnapshot.from(after, "p0.");
        if (mine.pieces < 1 || mine.score < 0)
            throw new AssertionError("server did not apply move");
        client.call("leave", Map.of("room", room));
        System.out.println("ServerSmokeTest OK on " + client.base());
    }
}
