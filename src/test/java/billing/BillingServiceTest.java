package billing;

import billing.BillingService.Bill;
import billing.BillingService.LineItem;
import com.sun.net.httpserver.HttpServer;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;

/**
 * Plain-Java tests (no JUnit, no dependencies). Runs during the Docker build
 * in Cloud Build; if any check fails the build stops and nothing is deployed.
 */
public final class BillingServiceTest {

    private static int passed = 0;

    public static void main(String[] args) throws Exception {
        totalsAreCalculatedCorrectly();
        invalidInputIsRejected();
        billsCanBeListedAndDeleted();
        httpServerResponds();
        System.out.println("All " + passed + " tests passed");
    }

    static void totalsAreCalculatedCorrectly() {
        BillingService s = new BillingService();
        Bill b = s.createBill("Asha", "9999999999",
                List.of(new LineItem("Notebook", 2, new BigDecimal("50")),
                        new LineItem("Pen", 3, new BigDecimal("10.50"))),
                new BigDecimal("10"), new BigDecimal("18"));
        check("subtotal", "131.50", b.subtotal());   // 100 + 31.50
        check("discount", "13.15", b.discount());    // 10% of 131.50
        check("taxable", "118.35", b.taxableAmount());
        check("gst", "21.30", b.tax());              // 18% of 118.35 = 21.303
        check("total", "139.65", b.total());
        check("number", "INV-0001", b.number());
    }

    static void invalidInputIsRejected() {
        BillingService s = new BillingService();
        expectError("blank customer", () -> s.createBill(" ", "", List.of(new LineItem("A", 1, BigDecimal.ONE)), BigDecimal.ZERO, BigDecimal.ZERO));
        expectError("no items", () -> s.createBill("X", "", List.of(), BigDecimal.ZERO, BigDecimal.ZERO));
        expectError("zero qty", () -> new LineItem("A", 0, BigDecimal.ONE));
        expectError("negative price", () -> new LineItem("A", 1, new BigDecimal("-1")));
        expectError("discount > 100", () -> s.createBill("X", "", List.of(new LineItem("A", 1, BigDecimal.ONE)), new BigDecimal("101"), BigDecimal.ZERO));
    }

    static void billsCanBeListedAndDeleted() {
        BillingService s = new BillingService();
        List<LineItem> items = List.of(new LineItem("A", 1, BigDecimal.TEN));
        s.createBill("First", "", items, BigDecimal.ZERO, BigDecimal.ZERO);
        Bill second = s.createBill("Second", "", items, BigDecimal.ZERO, BigDecimal.ZERO);
        check("newest first", "Second", s.listBills().get(0).customer());
        check("total sales", "20.00", s.totalSales());
        check("delete", "true", String.valueOf(s.deleteBill(second.id())));
        check("count after delete", "1", String.valueOf(s.listBills().size()));
    }

    static void httpServerResponds() throws Exception {
        HttpServer server = App.start(0, new BillingService()); // port 0 = any free port
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            HttpClient client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();

            HttpResponse<String> health = client.send(HttpRequest.newBuilder(URI.create(base + "/health")).build(),
                    HttpResponse.BodyHandlers.ofString());
            check("health status", "200", String.valueOf(health.statusCode()));

            String form = "customer=Ravi&itemName=Tea&itemQty=2&itemPrice=15&itemName=&itemQty=1&itemPrice=&discount=0&gst=5";
            HttpResponse<String> created = client.send(HttpRequest.newBuilder(URI.create(base + "/bills"))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
            check("create redirect", "303", String.valueOf(created.statusCode()));

            HttpResponse<String> invoice = client.send(HttpRequest.newBuilder(URI.create(base + "/bills/1")).build(),
                    HttpResponse.BodyHandlers.ofString());
            check("invoice status", "200", String.valueOf(invoice.statusCode()));
            if (!invoice.body().contains("31.50")) throw new AssertionError("invoice should show total 31.50");
            passed++;
        } finally {
            server.stop(0);
        }
    }

    // ---------------------------------------------------------------- helpers

    private static void check(String name, String expected, Object actual) {
        if (!expected.equals(String.valueOf(actual))) {
            throw new AssertionError(name + ": expected " + expected + " but was " + actual);
        }
        passed++;
    }

    private static void expectError(String name, Runnable r) {
        try {
            r.run();
        } catch (IllegalArgumentException expected) {
            passed++;
            return;
        }
        throw new AssertionError(name + ": expected an error");
    }
}
