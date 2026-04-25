import com.sun.net.httpserver.*;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;

public class FileServer {
    private static final File REPO = new File("backend/repository");
    private static final File STORE = new File(REPO, ".store");
    private static final File LOG_FILE = new File(REPO, "commits_log.txt");

    public static void main(String[] args) throws Exception {
        if (!REPO.exists()) REPO.mkdirs();
        if (!STORE.exists()) STORE.mkdirs();
        if (!LOG_FILE.exists()) LOG_FILE.createNewFile();

        HttpServer server = HttpServer.create(new InetSocketAddress(8080), 0);
        server.createContext("/upload", new UploadHandler());
        server.createContext("/files", new ListHandler());
        server.createContext("/download", new DownloadHandler());
        server.createContext("/restore", new RestoreHandler());
        server.createContext("/commits", new CommitsHandler());

        System.out.println("🚀 MiniGit server running at http://localhost:8080");
        server.start();
    }

    private static void addCORS(HttpExchange ex) {
        Headers h = ex.getResponseHeaders();
        h.add("Access-Control-Allow-Origin", "*");
        h.add("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        h.add("Access-Control-Allow-Headers", "Content-Type");
    }

    // ----- Utility: parse multipart/form-data (preserving binary) -----
    // Returns map for text fields and filename + file bytes for file field
    private static class MultipartResult {
        public Map<String, String> fields = new HashMap<>();
        public String fileFieldName;
        public String filename;
        public byte[] fileBytes;
    }

    private static MultipartResult parseMultipart(byte[] rawData, String boundary) throws Exception {
        MultipartResult res = new MultipartResult();
        String sep = "--" + boundary;
        String all = new String(rawData, StandardCharsets.ISO_8859_1); // preserve bytes
        String[] parts = all.split(sep);

        for (String part : parts) {
            part = part.trim();
            if (part.length() == 0 || part.equals("--")) continue;
            // headers end at first blank line (\r\n\r\n)
            int headerEnd = part.indexOf("\r\n\r\n");
            if (headerEnd < 0) continue;
            String header = part.substring(0, headerEnd);
            String bodyStr = part.substring(headerEnd + 4);
            // body bytes:
            byte[] bodyBytes = bodyStr.getBytes(StandardCharsets.ISO_8859_1);
            // parse Content-Disposition to get name and optional filename
            String[] headerLines = header.split("\r\n");
            String disposition = null;
            for (String hline : headerLines) {
                if (hline.toLowerCase().startsWith("content-disposition")) {
                    disposition = hline;
                    break;
                }
            }
            if (disposition == null) continue;
            // extract name
            String name = null;
            String filename = null;
            String[] partsDisp = disposition.split(";");
            for (String p : partsDisp) {
                p = p.trim();
                if (p.startsWith("name=")) {
                    name = p.substring(5).trim();
                    if (name.startsWith("\"") && name.endsWith("\"")) name = name.substring(1, name.length()-1);
                } else if (p.startsWith("filename=")) {
                    filename = p.substring(9).trim();
                    if (filename.startsWith("\"") && filename.endsWith("\"")) filename = filename.substring(1, filename.length()-1);
                }
            }
            if (filename != null && filename.length() > 0) {
                // this part is the file
                res.fileFieldName = name;
                res.filename = filename;
                // trim possible trailing \r\n (multipart adds CRLF before boundary)
                // remove final \r\n if present
                if (bodyBytes.length >= 2 &&
                    bodyBytes[bodyBytes.length-2] == '\r' && bodyBytes[bodyBytes.length-1] == '\n') {
                    res.fileBytes = Arrays.copyOf(bodyBytes, bodyBytes.length-2);
                } else {
                    res.fileBytes = bodyBytes;
                }
            } else if (name != null) {
                // text field
                String value = new String(bodyBytes, StandardCharsets.UTF_8).trim();
                res.fields.put(name, value);
            }
        }
        return res;
    }

    // --- UPLOAD HANDLER (now accepts username & message) ---
    static class UploadHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange ex) throws IOException {
            addCORS(ex);
            if (ex.getRequestMethod().equalsIgnoreCase("OPTIONS")) {
                ex.sendResponseHeaders(204, -1);
                return;
            }
            if (!ex.getRequestMethod().equalsIgnoreCase("POST")) {
                ex.sendResponseHeaders(405, -1);
                return;
            }

            String contentType = ex.getRequestHeaders().getFirst("Content-type");
            if (contentType == null || !contentType.contains("boundary=")) {
                ex.sendResponseHeaders(400, -1);
                return;
            }

            String boundary = contentType.split("boundary=")[1];
            byte[] data = ex.getRequestBody().readAllBytes();

            try {
                MultipartResult m = parseMultipart(data, boundary);
                if (m.filename == null || m.fileBytes == null) {
                    ex.sendResponseHeaders(400, -1);
                    return;
                }
                String username = m.fields.getOrDefault("username", "anonymous");
                String message = m.fields.getOrDefault("message", "");

                // compute hash and store content-addressed
                String hash = sha1(m.fileBytes);
                File hashedFile = new File(STORE, hash + ".dat");
                if (!hashedFile.exists()) {
                    try (FileOutputStream fos = new FileOutputStream(hashedFile)) {
                        fos.write(m.fileBytes);
                    }
                }

                // commit entry with username + message
                VersionManager.commit(m.filename, hash, username, message);

                // write latest working copy (filename stays same)
                File current = new File(REPO, m.filename);
                try (FileOutputStream fos = new FileOutputStream(current)) {
                    fos.write(m.fileBytes);
                }

                String response = "✅ Committed new version of " + m.filename;
                byte[] resp = response.getBytes();
                ex.sendResponseHeaders(200, resp.length);
                ex.getResponseBody().write(resp);
                ex.close();

            } catch (Exception e) {
                e.printStackTrace();
                ex.sendResponseHeaders(500, -1);
            }
        }
    }

    // --- LIST FILES (with version count) ---
    static class ListHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange ex) throws IOException {
            addCORS(ex);
            if (ex.getRequestMethod().equalsIgnoreCase("OPTIONS")) {
                ex.sendResponseHeaders(204, -1);
                return;
            }

            File[] files = REPO.listFiles((dir, name) ->
                    !name.equals(".store") && !name.equals("commits_log.txt"));
            if (files == null) files = new File[0];

            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < files.length; i++) {
                File f = files[i];
                double sizeKB = Math.round(f.length() / 1024.0 * 10.0) / 10.0;
                String modified = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss")
                        .format(new Date(f.lastModified()));
                int version = VersionManager.getVersionCount(f.getName());
                sb.append("{")
                  .append("\"name\":\"").append(f.getName()).append("\",")
                  .append("\"sizeKB\":").append(sizeKB).append(",")
                  .append("\"modified\":\"").append(modified).append("\",")
                  .append("\"version\":").append(version)
                  .append("}");
                if (i < files.length - 1) sb.append(",");
            }
            sb.append("]");

            byte[] bytes = sb.toString().getBytes();
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        }
    }

    // --- DOWNLOAD (latest) ---
    static class DownloadHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange ex) throws IOException {
            addCORS(ex);
            if (ex.getRequestMethod().equalsIgnoreCase("OPTIONS")) {
                ex.sendResponseHeaders(204, -1);
                return;
            }

            String query = ex.getRequestURI().getQuery();
            if (query == null || !query.startsWith("file=")) {
                ex.sendResponseHeaders(400, -1);
                return;
            }
            String fileName = query.split("=")[1];
            File file = new File(REPO, fileName);
            if (!file.exists()) {
                ex.sendResponseHeaders(404, -1);
                return;
            }

            ex.getResponseHeaders().add("Content-Disposition", "attachment; filename=" + fileName);
            ex.getResponseHeaders().add("Content-Type", "application/octet-stream");
            ex.sendResponseHeaders(200, file.length());
            Files.copy(file.toPath(), ex.getResponseBody());
            ex.close();
        }
    }

    // --- RESTORE old version (download specific version) ---
    static class RestoreHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange ex) throws IOException {
            addCORS(ex);
            if (ex.getRequestMethod().equalsIgnoreCase("OPTIONS")) {
                ex.sendResponseHeaders(204, -1);
                return;
            }

            String query = ex.getRequestURI().getQuery();
            if (query == null || !query.contains("file=") || !query.contains("version=")) {
                ex.sendResponseHeaders(400, -1);
                return;
            }

            // allow either order
            Map<String,String> qmap = new HashMap<>();
            for (String kv : query.split("&")) {
                String[] p = kv.split("=",2);
                if (p.length==2) qmap.put(p[0], p[1]);
            }
            String fileName = qmap.get("file");
            int version = Integer.parseInt(qmap.get("version"));

            String hash = VersionManager.getHashForVersion(fileName, version);
            if (hash == null) {
                ex.sendResponseHeaders(404, -1);
                return;
            }

            File oldFile = new File(STORE, hash + ".dat");
            if (!oldFile.exists()) {
                ex.sendResponseHeaders(404, -1);
                return;
            }

            ex.getResponseHeaders().add("Content-Disposition", "attachment; filename=" + fileName);
            ex.getResponseHeaders().add("Content-Type", "application/octet-stream");
            ex.sendResponseHeaders(200, oldFile.length());
            Files.copy(oldFile.toPath(), ex.getResponseBody());
            ex.close();
        }
    }

    // --- COMMITS endpoint: returns commit history array for a file ---
    static class CommitsHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange ex) throws IOException {
            addCORS(ex);
            if (ex.getRequestMethod().equalsIgnoreCase("OPTIONS")) {
                ex.sendResponseHeaders(204, -1);
                return;
            }

            String query = ex.getRequestURI().getQuery();
            if (query == null || !query.startsWith("file=")) {
                ex.sendResponseHeaders(400, -1);
                return;
            }
            String fileName = query.split("=")[1];

            String json = VersionManager.getCommitsJson(fileName);
            if (json == null) {
                ex.sendResponseHeaders(404, -1);
                return;
            }
            ex.getResponseHeaders().add("Content-Type", "application/json");
            byte[] bytes = json.getBytes();
            ex.sendResponseHeaders(200, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        }
    }

    // --- SHA-1 helper ---
    public static String sha1(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-1");
        byte[] digest = md.digest(data);
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
