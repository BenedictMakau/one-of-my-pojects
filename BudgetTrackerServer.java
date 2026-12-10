import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.*;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Personal Budget & Expense Tracker Web Server (with Monthly Limit & CSV Export)
 */
public class BudgetTrackerServer {

    private static final int PORT = 8080;
    private static final String DATA_FILE = "budget_records.txt";
    private static final String LIMIT_FILE = "budget_limit.txt";
    private static final List<Transaction> transactions = new ArrayList<>();
    private static double monthlyBudgetLimit = 0.0;

    public static void main(String[] args) throws IOException {
        loadRecordsFromFile();
        loadBudgetLimit();

        HttpServer server = HttpServer.create(new InetSocketAddress(PORT), 0);

        server.createContext("/", new HtmlPageHandler());
        server.createContext("/api/transactions", new TransactionApiHandler());
        server.createContext("/api/limit", new BudgetLimitHandler());
        server.createContext("/api/export.csv", new CsvExportHandler());

        server.setExecutor(null);
        server.start();

        System.out.println("====================================================");
        System.out.println("  ColorBudget Server is RUNNING locally!");
        System.out.println("  Open in browser: http://localhost:" + PORT);
        System.out.println("  Press Ctrl + C in terminal to stop.");
        System.out.println("====================================================");
    }

    static class Transaction {
        long id;
        String type;        // "INCOME" or "EXPENSE"
        String category;
        String description;
        double amount;
        String date;        // YYYY-MM-DD

        public Transaction(long id, String type, String category, String description, double amount, String date) {
            this.id = id;
            this.type = type;
            this.category = category;
            this.description = description;
            this.amount = amount;
            this.date = date;
        }

        public String toJson() {
            return String.format(
                java.util.Locale.US,
                "{\"id\":%d,\"type\":\"%s\",\"category\":\"%s\",\"description\":\"%s\",\"amount\":%.2f,\"date\":\"%s\"}",
                id, escapeJson(type), escapeJson(category), escapeJson(description), amount, escapeJson(date)
            );
        }

        public String toFileLine() {
            return id + "|" + type + "|" + category + "|" + description.replace("|", " ") + "|" + amount + "|" + date;
        }
    }

    static class HtmlPageHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            File htmlFile = new File("index.html");
            if (!htmlFile.exists()) {
                String error = "<h1>Error: index.html not found in project directory!</h1>";
                exchange.sendResponseHeaders(404, error.length());
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(error.getBytes(StandardCharsets.UTF_8));
                }
                return;
            }

            byte[] htmlBytes = Files.readAllBytes(htmlFile.toPath());
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
            exchange.sendResponseHeaders(200, htmlBytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(htmlBytes);
            }
        }
    }

    static class TransactionApiHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            String method = exchange.getRequestMethod();

            if ("GET".equalsIgnoreCase(method)) {
                StringBuilder jsonBuilder = new StringBuilder("[");
                for (int i = 0; i < transactions.size(); i++) {
                    jsonBuilder.append(transactions.get(i).toJson());
                    if (i < transactions.size() - 1) {
                        jsonBuilder.append(",");
                    }
                }
                jsonBuilder.append("]");
                sendJsonResponse(exchange, 200, jsonBuilder.toString());

            } else if ("POST".equalsIgnoreCase(method)) {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                Map<String, String> params = parseFormData(body);

                String type = params.getOrDefault("type", "EXPENSE");
                String category = params.getOrDefault("category", "General");
                String description = params.getOrDefault("description", "No description");
                double amount = Double.parseDouble(params.getOrDefault("amount", "0"));
                String date = params.getOrDefault("date", LocalDate.now().toString());
                if (date.isEmpty()) {
                    date = LocalDate.now().toString();
                }

                long id = System.currentTimeMillis();
                Transaction newTx = new Transaction(id, type, category, description, amount, date);
                transactions.add(0, newTx);
                saveRecordsToFile();

                sendJsonResponse(exchange, 201, newTx.toJson());

            } else if ("DELETE".equalsIgnoreCase(method)) {
                String query = exchange.getRequestURI().getQuery();
                if (query != null && query.startsWith("id=")) {
                    long idToDelete = Long.parseLong(query.substring(3));
                    transactions.removeIf(tx -> tx.id == idToDelete);
                    saveRecordsToFile();
                }
                sendJsonResponse(exchange, 200, "{\"status\":\"deleted\"}");

            } else {
                sendJsonResponse(exchange, 405, "{\"error\":\"Method not allowed\"}");
            }
        }
    }

    /**
     * Handles GET and POST for the monthly spending limit.
     */
    static class BudgetLimitHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            String method = exchange.getRequestMethod();
            if ("GET".equalsIgnoreCase(method)) {
                String json = String.format(java.util.Locale.US, "{\"monthlyLimit\":%.2f}", monthlyBudgetLimit);
                sendJsonResponse(exchange, 200, json);
            } else if ("POST".equalsIgnoreCase(method)) {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                Map<String, String> params = parseFormData(body);
                double newLimit = Double.parseDouble(params.getOrDefault("monthlyLimit", "0"));
                if (newLimit < 0) newLimit = 0;
                monthlyBudgetLimit = newLimit;
                saveBudgetLimit();
                String json = String.format(java.util.Locale.US, "{\"monthlyLimit\":%.2f}", monthlyBudgetLimit);
                sendJsonResponse(exchange, 200, json);
            } else {
                sendJsonResponse(exchange, 405, "{\"error\":\"Method not allowed\"}");
            }
        }
    }

    /**
     * Exports all transactions as a CSV file compatible with Microsoft Excel.
     */
    static class CsvExportHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            StringBuilder csv = new StringBuilder();
            csv.append("Date,Type,Category,Description,Amount\n");
            for (Transaction tx : transactions) {
                csv.append(escapeCsv(tx.date)).append(",")
                   .append(escapeCsv(tx.type)).append(",")
                   .append(escapeCsv(tx.category)).append(",")
                   .append(escapeCsv(tx.description)).append(",")
                   .append(String.format(java.util.Locale.US, "%.2f", tx.amount))
                   .append("\n");
            }

            byte[] bytes = csv.toString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/csv; charset=UTF-8");
            exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"budget_records.csv\"");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        }
    }

    private static void sendJsonResponse(HttpExchange exchange, int statusCode, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(statusCode, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static Map<String, String> parseFormData(String formData) {
        Map<String, String> map = new HashMap<>();
        if (formData == null || formData.isEmpty()) return map;
        for (String pair : formData.split("&")) {
            String[] parts = pair.split("=", 2);
            if (parts.length == 2) {
                String key = URLDecoder.decode(parts[0], StandardCharsets.UTF_8);
                String value = URLDecoder.decode(parts[1], StandardCharsets.UTF_8);
                map.put(key, value);
            }
        }
        return map;
    }

    private static void saveRecordsToFile() {
        try (BufferedWriter writer = new BufferedWriter(new FileWriter(DATA_FILE))) {
            for (Transaction tx : transactions) {
                writer.write(tx.toFileLine());
                writer.newLine();
            }
        } catch (IOException e) {
            System.err.println("Failed to save budget records: " + e.getMessage());
        }
    }

    private static void loadRecordsFromFile() {
        if (!Files.exists(Paths.get(DATA_FILE))) return;
        try (BufferedReader reader = new BufferedReader(new FileReader(DATA_FILE))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] parts = line.split("\\|");
                if (parts.length == 6) {
                    long id = Long.parseLong(parts[0]);
                    String type = parts[1];
                    String category = parts[2];
                    String description = parts[3];
                    double amount = Double.parseDouble(parts[4]);
                    String date = parts[5];
                    transactions.add(new Transaction(id, type, category, description, amount, date));
                }
            }
        } catch (IOException e) {
            System.err.println("Failed to load budget records: " + e.getMessage());
        }
    }

    private static void saveBudgetLimit() {
        try (BufferedWriter writer = new BufferedWriter(new FileWriter(LIMIT_FILE))) {
            writer.write(Double.toString(monthlyBudgetLimit));
        } catch (IOException e) {
            System.err.println("Failed to save budget limit: " + e.getMessage());
        }
    }

    private static void loadBudgetLimit() {
        if (!Files.exists(Paths.get(LIMIT_FILE))) return;
        try {
            String content = Files.readString(Paths.get(LIMIT_FILE)).trim();
            if (!content.isEmpty()) {
                monthlyBudgetLimit = Double.parseDouble(content);
            }
        } catch (Exception e) {
            System.err.println("Failed to load budget limit: " + e.getMessage());
        }
    }

    private static String escapeJson(String text) {
        return text.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String escapeCsv(String text) {
        String safe = text.replace("\"", "\"\"");
        return "\"" + safe + "\"";
    }
}