package billing;

import billing.BillingService.Bill;
import billing.BillingService.LineItem;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * Lightweight billing web app using only the JDK's built-in HTTP server.
 * No frameworks and no external dependencies.
 *
 * Cloud Run tells the container which port to listen on through the PORT
 * environment variable (default 8080), so we read it here.
 */
public final class App {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm a");

    private final BillingService service;

    public App(BillingService service) {
        this.service = service;
    }

    public static void main(String[] args) throws IOException {
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8080"));
        start(port, new BillingService());
        System.out.println("Billing app listening on port " + port);
    }

    /** Starts the server; used by main() and by the smoke test. */
    public static HttpServer start(int port, BillingService service) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("0.0.0.0", port), 0);
        App app = new App(service);
        server.createContext("/", app::handle);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        return server;
    }

    // ---------------------------------------------------------------- routing

    private void handle(HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod();
        String path = ex.getRequestURI().getPath();
        int status;
        try {
            status = route(ex, method, path);
        } catch (IllegalArgumentException e) {
            status = send(ex, 400, "text/html", page("Error",
                    "<div class='card'><h2>Could not save bill</h2><p class='err'>" + esc(e.getMessage())
                            + "</p><a class='btn' href='/'>Go back</a></div>"));
        } catch (Exception e) {
            e.printStackTrace();
            status = send(ex, 500, "text/plain", "Internal server error");
        }
        // stdout goes to Cloud Logging on Cloud Run
        System.out.println(method + " " + path + " -> " + status);
    }

    private int route(HttpExchange ex, String method, String path) throws IOException {
        if (path.equals("/health")) {
            return send(ex, 200, "text/plain", "OK");
        }
        if (path.equals("/") && method.equals("GET")) {
            return send(ex, 200, "text/html", homePage());
        }
        if (path.equals("/bills") && method.equals("POST")) {
            Bill bill = createFromForm(parseForm(ex));
            return redirect(ex, "/bills/" + bill.id());
        }
        if (path.equals("/api/bills") && method.equals("GET")) {
            return send(ex, 200, "application/json", billsJson());
        }
        if (path.startsWith("/bills/")) {
            String[] parts = path.split("/");
            int id = parseId(parts[2]);
            if (parts.length == 3 && method.equals("GET")) {
                return service.getBill(id)
                        .map(b -> sendQuiet(ex, 200, "text/html", invoicePage(b)))
                        .orElseGet(() -> sendQuiet(ex, 404, "text/plain", "Bill not found"));
            }
            if (parts.length == 4 && parts[3].equals("delete") && method.equals("POST")) {
                service.deleteBill(id);
                return redirect(ex, "/");
            }
        }
        return send(ex, 404, "text/plain", "Not found");
    }

    // ---------------------------------------------------------------- forms

    private Bill createFromForm(Map<String, List<String>> form) {
        List<String> names = form.getOrDefault("itemName", List.of());
        List<String> qtys = form.getOrDefault("itemQty", List.of());
        List<String> prices = form.getOrDefault("itemPrice", List.of());

        List<LineItem> items = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i).trim();
            if (name.isEmpty()) continue; // empty row on the form
            int qty = parseInt(i < qtys.size() ? qtys.get(i) : "", "Quantity for " + name);
            BigDecimal price = parseDecimal(i < prices.size() ? prices.get(i) : "", "Price for " + name);
            items.add(new LineItem(name, qty, price));
        }
        return service.createBill(first(form, "customer"), first(form, "phone"), items,
                parseDecimal(orDefault(first(form, "discount"), "0"), "Discount"),
                parseDecimal(orDefault(first(form, "gst"), "18"), "GST"));
    }

    private static Map<String, List<String>> parseForm(HttpExchange ex) throws IOException {
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Map<String, List<String>> map = new HashMap<>();
        for (String pair : body.split("&")) {
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            String key = URLDecoder.decode(eq < 0 ? pair : pair.substring(0, eq), StandardCharsets.UTF_8);
            String value = eq < 0 ? "" : URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
            map.computeIfAbsent(key, k -> new ArrayList<>()).add(value);
        }
        return map;
    }

    private static String first(Map<String, List<String>> form, String key) {
        List<String> v = form.get(key);
        return v == null || v.isEmpty() ? "" : v.get(0);
    }

    private static String orDefault(String v, String def) {
        return v == null || v.isBlank() ? def : v;
    }

    private static int parseInt(String s, String label) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(label + " must be a whole number");
        }
    }

    private static BigDecimal parseDecimal(String s, String label) {
        try {
            return new BigDecimal(s.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(label + " must be a number");
        }
    }

    private static int parseId(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    // ---------------------------------------------------------------- pages

    private static final String ITEM_ROW = """
            <tr>
              <td><input name="itemName" placeholder="Item name"></td>
              <td><input name="itemQty" type="number" min="1" value="1" class="qty"></td>
              <td><input name="itemPrice" type="number" min="0" step="0.01" placeholder="0.00" class="price"></td>
              <td class="r amt">0.00</td>
              <td><button type="button" class="icon" title="Remove" onclick="removeRow(this)">&times;</button></td>
            </tr>
            """;

    private static final String HOME_SCRIPT = """
            <script>
            const fmt = n => n.toFixed(2);
            function calc() {
              let sub = 0;
              document.querySelectorAll("#items tbody tr").forEach(r => {
                const q = parseFloat(r.querySelector(".qty").value) || 0;
                const p = parseFloat(r.querySelector(".price").value) || 0;
                r.querySelector(".amt").textContent = fmt(q * p);
                sub += q * p;
              });
              const d = sub * (parseFloat(document.getElementById("discount").value) || 0) / 100;
              const g = (sub - d) * (parseFloat(document.getElementById("gst").value) || 0) / 100;
              document.getElementById("pSub").textContent = fmt(sub);
              document.getElementById("pDisc").textContent = "-" + fmt(d);
              document.getElementById("pGst").textContent = fmt(g);
              document.getElementById("pTotal").textContent = "\\u20b9 " + fmt(sub - d + g);
            }
            function addRow() {
              const body = document.querySelector("#items tbody");
              const row = body.rows[0].cloneNode(true);
              row.querySelectorAll("input").forEach(i => i.value = i.classList.contains("qty") ? 1 : "");
              body.appendChild(row);
              row.querySelector("input").focus();
              calc();
            }
            function removeRow(btn) {
              const body = document.querySelector("#items tbody");
              if (body.rows.length > 1) btn.closest("tr").remove();
              else body.rows[0].querySelectorAll("input").forEach(i => i.value = i.classList.contains("qty") ? 1 : "");
              calc();
            }
            function filterBills(q) {
              q = q.toLowerCase();
              document.querySelectorAll("#bills tbody tr[data-s]").forEach(r =>
                r.style.display = r.dataset.s.includes(q) ? "" : "none");
            }
            document.addEventListener("input", calc);
            calc();
            </script>
            """;

    private static final String CSS = """
            *{box-sizing:border-box}
            body{font-family:system-ui,-apple-system,"Segoe UI",sans-serif;background:#fff7ed;margin:0;color:#1f2937}
            header{background:#c2410c;color:#fff;padding:0 24px;height:56px;display:flex;align-items:center;justify-content:space-between}
            header a{color:#fff;text-decoration:none}
            a{color:#c2410c}header .btn.light{color:#9a3412}
            .stat{border-left-color:#f97316}
            .brand{font-size:19px;font-weight:600}.brand span{opacity:.7;font-weight:400;font-size:14px;margin-left:6px}
            main{max-width:960px;margin:22px auto;padding:0 14px}
            .stats{display:grid;grid-template-columns:repeat(3,1fr);gap:14px;margin-bottom:18px}
            .stat{background:#fff;border-radius:10px;padding:14px 18px;box-shadow:0 1px 3px #0001;border-left:4px solid #ea580c}
            .stat b{display:block;font-size:22px;margin-top:4px}.stat small{color:#6b7280}
            .card{background:#fff;border-radius:10px;padding:20px 22px;margin-bottom:18px;box-shadow:0 1px 3px #0001}
            .card h2{margin:0 0 14px;font-size:17px;display:flex;justify-content:space-between;align-items:center}
            table{width:100%;border-collapse:collapse}
            th{font-size:12px;text-transform:uppercase;letter-spacing:.04em;color:#6b7280;background:#fff7ed}
            th,td{padding:8px 10px;border-bottom:1px solid #eef0f3;text-align:left}.r{text-align:right}
            input{width:100%;padding:8px 10px;border:1px solid #d1d5db;border-radius:6px;font-size:14px}
            input:focus{outline:2px solid #fdba74;border-color:#ea580c}
            label{display:block;font-size:13px;color:#4b5563}label input{margin-top:4px}
            .grid{display:grid;grid-template-columns:1fr 1fr;gap:14px;margin-bottom:14px}
            .split{display:grid;grid-template-columns:1fr 280px;gap:22px;margin-top:14px;align-items:start}
            .summary{background:#fff7ed;border-radius:8px;padding:12px 16px}
            .summary div{display:flex;justify-content:space-between;padding:4px 0;font-size:14px}
            .summary .grand{border-top:1px solid #d1d5db;margin-top:6px;padding-top:8px;font-size:18px;font-weight:700}
            .btn{display:inline-block;background:#ea580c;color:#fff;border:0;padding:10px 18px;border-radius:6px;cursor:pointer;text-decoration:none;font-size:14px;font-weight:500}
            .btn:hover{filter:brightness(.92)}.btn.full{width:100%;margin-top:12px;padding:12px}
            .alt{background:#6b7280}.del{background:#dc2626}.light{background:#ffedd5;color:#9a3412}
            .icon{background:none;border:0;font-size:20px;color:#9ca3af;cursor:pointer}.icon:hover{color:#dc2626}
            .actions{display:flex;gap:10px;margin-top:18px}.actions form{margin:0}
            .search{max-width:220px;font-size:13px;padding:6px 10px}
            .muted{color:#9ca3af;text-align:center;padding:18px}.err{color:#dc2626}
            .tag{background:#dcfce7;color:#166534;border-radius:20px;padding:2px 10px;font-size:12px}
            .inv-head{display:flex;justify-content:space-between;border-bottom:2px solid #c2410c;padding-bottom:12px;margin-bottom:14px}
            .inv-head h1{margin:0;font-size:22px;color:#c2410c}.inv-head p{margin:2px 0;color:#4b5563;font-size:14px}
            .total td{font-weight:700;font-size:17px;border-top:2px solid #c2410c;border-bottom:0}
            @media (max-width:700px){.stats,.grid,.split{grid-template-columns:1fr}}
            @media print{header,.actions{display:none}body{background:#fff}.card{box-shadow:none}}
            """;

    private String homePage() {
        List<Bill> bills = service.listBills();
        BigDecimal sales = service.totalSales();
        BigDecimal avg = bills.isEmpty() ? BigDecimal.ZERO.setScale(2)
                : sales.divide(BigDecimal.valueOf(bills.size()), 2, java.math.RoundingMode.HALF_UP);

        StringBuilder list = new StringBuilder();
        for (Bill b : bills) {
            String search = esc((b.number() + " " + b.customer() + " " + b.phone()).toLowerCase());
            list.append("<tr data-s=\"").append(search).append("\"><td><a href='/bills/").append(b.id()).append("'>")
                .append(b.number()).append("</a></td><td>").append(esc(b.customer())).append("</td><td>")
                .append(b.items().size()).append("</td><td>").append(DATE.format(b.createdAt()))
                .append("</td><td class='r'><b>₹ ").append(b.total()).append("</b></td></tr>");
        }
        if (list.isEmpty()) list.append("<tr><td colspan='5' class='muted'>No bills yet. Create your first bill above.</td></tr>");

        String body = "<div class='stats'>"
                + stat("Total bills", String.valueOf(bills.size()))
                + stat("Total sales", "₹ " + sales)
                + stat("Average bill", "₹ " + avg)
                + "</div>"
                + "<div class='card'><h2>New bill</h2><form method='post' action='/bills'>"
                + "<div class='grid'><label>Customer name *<input name='customer' required placeholder='e.g. Rahul Patil'></label>"
                + "<label>Phone<input name='phone' placeholder='e.g. 98XXXXXXXX'></label></div>"
                + "<table id='items'><thead><tr><th>Item</th><th style='width:90px'>Qty</th><th style='width:140px'>Price (₹)</th>"
                + "<th class='r' style='width:110px'>Amount</th><th style='width:40px'></th></tr></thead><tbody>"
                + ITEM_ROW.repeat(3) + "</tbody></table>"
                + "<button type='button' class='btn light' style='margin-top:10px' onclick='addRow()'>+ Add item</button>"
                + "<div class='split'><div class='grid'>"
                + "<label>Discount %<input id='discount' name='discount' type='number' min='0' max='100' step='0.01' value='0'></label>"
                + "<label>GST %<input id='gst' name='gst' type='number' min='0' max='100' step='0.01' value='18'></label></div>"
                + "<div><div class='summary'>"
                + "<div><span>Subtotal</span><span id='pSub'>0.00</span></div>"
                + "<div><span>Discount</span><span id='pDisc'>-0.00</span></div>"
                + "<div><span>GST</span><span id='pGst'>0.00</span></div>"
                + "<div class='grand'><span>Total</span><span id='pTotal'>₹ 0.00</span></div></div>"
                + "<button class='btn full'>Generate bill</button></div></div></form></div>"
                + "<div class='card'><h2>Recent bills <input class='search' placeholder='Search bills…' oninput='filterBills(this.value)'></h2>"
                + "<table id='bills'><thead><tr><th>Invoice</th><th>Customer</th><th>Items</th><th>Date</th><th class='r'>Total</th></tr></thead><tbody>"
                + list + "</tbody></table></div>"
                + HOME_SCRIPT;
        return page("Billing", body);
    }

    private static String stat(String label, String value) {
        return "<div class='stat'><small>" + label + "</small><b>" + value + "</b></div>";
    }

    private String invoicePage(Bill b) {
        StringBuilder rows = new StringBuilder();
        int n = 1;
        for (LineItem it : b.items()) {
            rows.append("<tr><td>").append(n++).append("</td><td>").append(esc(it.name()))
                .append("</td><td class='r'>").append(it.quantity()).append("</td><td class='r'>")
                .append(BillingService.money(it.unitPrice())).append("</td><td class='r'>")
                .append(it.amount()).append("</td></tr>");
        }
        return page(b.number(),
                "<div class='card'><div class='inv-head'><div><h1>INVOICE</h1><p>" + b.number() + "</p>"
                + "<p>" + DATE.format(b.createdAt()) + "</p></div>"
                + "<div style='text-align:right'><p><b>Bill to</b></p><p>" + esc(b.customer()) + "</p>"
                + (b.phone().isEmpty() ? "" : "<p>" + esc(b.phone()) + "</p>") + "<span class='tag'>Paid</span></div></div>"
                + "<table><thead><tr><th>#</th><th>Item</th><th class='r'>Qty</th><th class='r'>Rate (₹)</th><th class='r'>Amount (₹)</th></tr></thead>"
                + rows
                + sumRow("Subtotal", b.subtotal())
                + sumRow("Discount (" + b.discountPercent().stripTrailingZeros().toPlainString() + "%)", b.discount().negate())
                + sumRow("GST (" + b.taxPercent().stripTrailingZeros().toPlainString() + "%)", b.tax())
                + "<tr class='total'><td colspan='4' class='r'>Grand total</td><td class='r'>₹ " + b.total() + "</td></tr>"
                + "</table><div class='actions'><button class='btn' onclick='window.print()'>🖨 Print</button>"
                + "<a class='btn alt' href='/'>← Back</a>"
                + "<form method='post' action='/bills/" + b.id() + "/delete' onsubmit=\"return confirm('Delete this bill?')\">"
                + "<button class='btn del'>Delete</button></form>"
                + "</div></div>");
    }

    private static String sumRow(String label, BigDecimal value) {
        return "<tr><td colspan='4' class='r'>" + label + "</td><td class='r'>" + value + "</td></tr>";
    }

    private static String page(String title, String body) {
        return "<!DOCTYPE html><html lang='en'><head><meta charset='utf-8'>"
             + "<meta name='viewport' content='width=device-width,initial-scale=1'><title>" + esc(title) + " · Billing App</title>"
             + "<style>" + CSS + "</style></head><body>"
             + "<header><a class='brand' href='/'>🧾 Billing App<span>simple invoices</span></a>"
             + "<a class='btn light' href='/'>+ New bill</a></header>"
             + "<main>" + body + "</main></body></html>";
    }

    private String billsJson() {
        StringBuilder sb = new StringBuilder("[");
        for (Bill b : service.listBills()) {
            if (sb.length() > 1) sb.append(',');
            sb.append("{\"id\":").append(b.id())
              .append(",\"number\":\"").append(b.number())
              .append("\",\"customer\":\"").append(jsonEsc(b.customer()))
              .append("\",\"items\":").append(b.items().size())
              .append(",\"total\":").append(b.total()).append('}');
        }
        return sb.append(']').toString();
    }

    // ---------------------------------------------------------------- helpers

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    private static String jsonEsc(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static int redirect(HttpExchange ex, String location) throws IOException {
        ex.getResponseHeaders().set("Location", location);
        ex.sendResponseHeaders(303, -1);
        ex.close();
        return 303;
    }

    private static int send(HttpExchange ex, int status, String type, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", type + "; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
        return status;
    }

    private static int sendQuiet(HttpExchange ex, int status, String type, String body) {
        try {
            return send(ex, status, type, body);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }
}
