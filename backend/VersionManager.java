import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;

public class VersionManager {
    private static final File LOG_FILE = new File("backend/repository/commits_log.txt");

    // commit entry with username & message
    public static synchronized void commit(String filename, String hash, String username, String message) throws IOException {
        List<String> lines = new ArrayList<>();
        if (LOG_FILE.exists()) lines.addAll(java.nio.file.Files.readAllLines(LOG_FILE.toPath()));

        String now = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date());
        // use ':::' as delimiter to avoid accidental splits in messages
        String safeMessage = message.replace("\n", " ").replace(":::", " ");
        String entry = filename + ":::" + hash + ":::" + now + ":::" + username + ":::" + safeMessage;
        lines.add(entry);

        try (BufferedWriter bw = new BufferedWriter(new FileWriter(LOG_FILE))) {
            for (String line : lines) {
                bw.write(line);
                bw.newLine();
            }
        }
    }

    // number of commits for a file
    public static synchronized int getVersionCount(String filename) throws IOException {
        if (!LOG_FILE.exists()) return 0;
        int count = 0;
        try (BufferedReader br = new BufferedReader(new FileReader(LOG_FILE))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith(filename + ":::")) count++;
            }
        }
        return count;
    }

    // hash for a given version (1-based index)
    public static synchronized String getHashForVersion(String filename, int version) throws IOException {
        if (!LOG_FILE.exists()) return null;
        int count = 0;
        try (BufferedReader br = new BufferedReader(new FileReader(LOG_FILE))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith(filename + ":::")) {
                    count++;
                    if (count == version) {
                        String[] p = line.split(":::", 5);
                        if (p.length >= 2) return p[1];
                    }
                }
            }
        }
        return null;
    }

    // return commit history JSON for a file (array of {version,hash,time,user,message})
    public static synchronized String getCommitsJson(String filename) throws IOException {
        if (!LOG_FILE.exists()) return "[]";
        List<String> results = new ArrayList<>();
        int version = 0;
        try (BufferedReader br = new BufferedReader(new FileReader(LOG_FILE))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith(filename + ":::")) {
                    version++;
                    String[] p = line.split(":::", 5);
                    String hash = p.length > 1 ? p[1] : "";
                    String time = p.length > 2 ? p[2] : "";
                    String user = p.length > 3 ? p[3] : "";
                    String msg = p.length > 4 ? p[4] : "";
                    // escape quotes in message/user
                    user = user.replace("\"", "\\\"");
                    msg = msg.replace("\"", "\\\"");
                    String obj = String.format("{\"version\":%d,\"hash\":\"%s\",\"time\":\"%s\",\"user\":\"%s\",\"message\":\"%s\"}",
                            version, hash, time, user, msg);
                    results.add(obj);
                }
            }
        }
        return "[" + String.join(",", results) + "]";
    }
}
