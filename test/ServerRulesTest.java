package kr.ac.jbnu.se.tetris;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

/** Exercises room, winner, account and input validation rules without a network or clock wait. */
public final class ServerRulesTest {
    private static final Method COMMAND;

    static {
        try {
            COMMAND = TetrisServer.class.getDeclaredMethod("command", Map.class);
            COMMAND.setAccessible(true);
        } catch (Exception ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    private static Properties call(TetrisServer server, String... pairs) throws Exception {
        Map<String, String> fields = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2) fields.put(pairs[i], pairs[i + 1]);
        try {
            return (Properties) COMMAND.invoke(server, fields);
        } catch (InvocationTargetException ex) {
            throw (Exception) ex.getCause();
        }
    }

    private static void rejected(TetrisServer server, String... pairs) throws Exception {
        try {
            call(server, pairs);
            throw new AssertionError("invalid request was accepted");
        } catch (IllegalArgumentException expected) {
        }
    }

    private static Object field(Object owner, String name) throws Exception {
        Field f = owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(owner);
    }

    private static void number(Object owner, String name, Number value) throws Exception {
        Field f = owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(owner, value);
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("tetris-rules-");
        try {
            TetrisServer server = new TetrisServer(dir.resolve("accounts.properties"));
            Properties[] guests = new Properties[6];
            for (int i = 0; i < guests.length; i++) guests[i] = call(server, "cmd", "guest");
            String host = guests[0].getProperty("token");
            String code = call(server, "cmd", "create", "token", host).getProperty("room");
            for (int i = 1; i < 5; i++)
                call(server, "cmd", "join", "token", guests[i].getProperty("token"), "room", code);
            String observer = guests[5].getProperty("token");
            rejected(server, "cmd", "join", "token", observer, "room", code);
            call(server, "cmd", "spectate", "token", observer, "room", code);
            call(server, "cmd", "start", "token", host, "room", code);
            Properties state = call(server, "cmd", "state", "token", host, "room", code);
            check(state.getProperty("count").equals("5"), "five-player room");
            check(
                    state.getProperty("p0.next").equals(state.getProperty("p1.next")),
                    "same initial sequence for opponents");
            rejected(server, "cmd", "action", "token", observer, "room", code, "action", "drop");
            rejected(server, "cmd", "action", "token", host, "room", code, "action", "setScore");

            Map<String, Object> rooms = (Map<String, Object>) field(server, "rooms");
            Object room = rooms.get(code);
            Map<String, GameEngine> games = (Map<String, GameEngine>) field(room, "games");
            GameEngine first = games.get(host), second = games.get(guests[1].getProperty("token"));
            number(first, "lines", 10);
            number(first, "score", 9999);
            char[][] firstBoard = (char[][]) field(first, "board");
            for (int row = 18; row < 22; row++) firstBoard[row][0] = 'G';
            number(second, "lines", 9);
            number(second, "score", 100);
            ((char[][]) field(second, "board"))[21][0] = 'G';
            number(room, "elapsed", 180.0);
            Method finish = room.getClass().getDeclaredMethod("finish");
            finish.setAccessible(true);
            finish.invoke(room);
            state = call(server, "cmd", "state", "token", observer, "room", code);
            check(
                    state.getProperty("result").equals(guests[1].getProperty("name") + " 승리"),
                    "timeout winner uses cleared minus remaining rows");

            String transfer = call(server, "cmd", "create", "token", host).getProperty("room");
            String nextHost = guests[1].getProperty("token");
            call(server, "cmd", "join", "token", nextHost, "room", transfer);
            call(server, "cmd", "leave", "token", host, "room", transfer);
            check(
                    call(server, "cmd", "state", "token", nextHost, "room", transfer)
                            .getProperty("host")
                            .equals("true"),
                    "host transfers on leave");

            String username = "rules_user", password = "rules_password_123";
            String account =
                    call(server, "cmd", "register", "name", username, "password", password)
                            .getProperty("token");
            String accountRoom =
                    call(server, "cmd", "create", "token", account).getProperty("room");
            String duplicate =
                    call(server, "cmd", "login", "name", username, "password", password)
                            .getProperty("token");
            rejected(server, "cmd", "join", "token", duplicate, "room", accountRoom);
            call(server, "cmd", "join", "token", host, "room", accountRoom);
            call(server, "cmd", "start", "token", account, "room", accountRoom);
            call(server, "cmd", "delete", "token", account, "password", password);
            rejected(server, "cmd", "profile", "token", duplicate);
            check(
                    call(server, "cmd", "state", "token", host, "room", accountRoom)
                            .getProperty("p0.name")
                            .equals("탈퇴한 사용자"),
                    "deletion anonymizes room history");
            check(
                    !call(server, "cmd", "leaderboard").getProperty("ranking").contains(username),
                    "deletion removes ranking");
            TetrisServer restarted = new TetrisServer(dir.resolve("accounts.properties"));
            rejected(restarted, "cmd", "login", "name", username, "password", password);

            // three players: someone who forfeited cannot win at the time limit
            TetrisServer rules = new TetrisServer(dir.resolve("rules.properties"));
            String[] t = new String[3], n = new String[3];
            for (int i = 0; i < 3; i++) {
                Properties g = call(rules, "cmd", "guest");
                t[i] = g.getProperty("token");
                n[i] = g.getProperty("name");
            }
            String three = call(rules, "cmd", "create", "token", t[0]).getProperty("room");
            call(rules, "cmd", "join", "token", t[1], "room", three);
            call(rules, "cmd", "join", "token", t[2], "room", three);
            call(rules, "cmd", "start", "token", t[0], "room", three);
            Object threeRoom = ((Map<String, Object>) field(rules, "rooms")).get(three);
            Map<String, GameEngine> threeGames =
                    (Map<String, GameEngine>) field(threeRoom, "games");
            Method distribute =
                    threeRoom.getClass().getDeclaredMethod("distribute", String.class, int.class);
            distribute.setAccessible(true);
            for (int i = 0; i < 4; i++) distribute.invoke(threeRoom, t[0], 1);
            check(
                    threeGames.get(t[1]).snapshot().pending == 2
                            && threeGames.get(t[2]).snapshot().pending == 2,
                    "single-line attacks rotate between opponents");
            number(threeGames.get(t[0]), "lines", 20);
            call(rules, "cmd", "leave", "token", t[0], "room", three);
            number(threeGames.get(t[1]), "lines", 3);
            number(threeRoom, "elapsed", 180.0);
            Method finishThree = threeRoom.getClass().getDeclaredMethod("finish");
            finishThree.setAccessible(true);
            finishThree.invoke(threeRoom);
            check(
                    call(rules, "cmd", "state", "token", t[1], "room", three)
                            .getProperty("result")
                            .equals(n[1] + " 승리"),
                    "forfeited player is not ranked at the time limit");

            // rematch reopens the same room for players still there
            call(rules, "cmd", "rematch", "token", t[1], "room", three);
            state = call(rules, "cmd", "state", "token", t[1], "room", three);
            check(
                    state.getProperty("status").equals("waiting")
                            && state.getProperty("count").equals("2")
                            && state.getProperty("host").equals("true"),
                    "rematch keeps remaining players");
            rejected(rules, "cmd", "spectate", "token", t[1], "room", three);

            // account protections
            rejected(rules, "cmd", "register", "name", "손님99", "password", "abcdefgh1");
            rejected(
                    rules,
                    "cmd",
                    "register",
                    "name",
                    "plain_user",
                    "password",
                    "abcdefgh1",
                    "_secure",
                    "false");
            String member =
                    call(
                                    rules,
                                    "cmd",
                                    "register",
                                    "name",
                                    "plain_user",
                                    "password",
                                    "abcdefgh1",
                                    "_ip",
                                    "1.1.1.1")
                            .getProperty("token");
            for (int i = 0; i < 13; i++)
                try {
                    call(
                            rules,
                            "cmd",
                            "login",
                            "name",
                            "plain_user",
                            "password",
                            "wrong-password",
                            "_ip",
                            "6.6.6.6");
                } catch (IllegalArgumentException ignored) {
                }
            rejected(
                    rules,
                    "cmd",
                    "login",
                    "name",
                    "plain_user",
                    "password",
                    "abcdefgh1",
                    "_ip",
                    "6.6.6.6");
            call(
                    rules,
                    "cmd",
                    "login",
                    "name",
                    "plain_user",
                    "password",
                    "abcdefgh1",
                    "_ip",
                    "1.1.1.1");
            call(rules, "cmd", "logout", "token", member);
            rejected(rules, "cmd", "profile", "token", member);
            System.out.println("ServerRulesTest OK");
        } finally {
            try (java.util.stream.Stream<Path> files = Files.walk(dir)) {
                for (Path p : files.sorted(java.util.Comparator.reverseOrder()).toList())
                    Files.deleteIfExists(p);
            }
        }
    }
}
