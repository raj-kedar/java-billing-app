package billing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Billing logic. Bills are kept in memory (like the original Todo app),
 * so they disappear when the Cloud Run instance restarts or scales to zero.
 */
public final class BillingService {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    /** One line on a bill: item name, quantity and unit price. */
    public record LineItem(String name, int quantity, BigDecimal unitPrice) {
        public LineItem {
            if (name == null || name.isBlank()) throw new IllegalArgumentException("Item name is required");
            if (quantity <= 0) throw new IllegalArgumentException("Quantity must be at least 1");
            if (unitPrice == null || unitPrice.signum() < 0) throw new IllegalArgumentException("Price cannot be negative");
            name = name.trim();
        }

        public BigDecimal amount() {
            return money(unitPrice.multiply(BigDecimal.valueOf(quantity)));
        }
    }

    /** A complete bill / invoice. */
    public record Bill(int id, String customer, String phone, List<LineItem> items,
                       BigDecimal discountPercent, BigDecimal taxPercent, LocalDateTime createdAt) {

        public BigDecimal subtotal() {
            return money(items.stream().map(LineItem::amount).reduce(BigDecimal.ZERO, BigDecimal::add));
        }

        public BigDecimal discount() {
            return money(subtotal().multiply(discountPercent).divide(HUNDRED));
        }

        public BigDecimal taxableAmount() {
            return money(subtotal().subtract(discount()));
        }

        public BigDecimal tax() {
            return money(taxableAmount().multiply(taxPercent).divide(HUNDRED));
        }

        public BigDecimal total() {
            return money(taxableAmount().add(tax()));
        }

        public String number() {
            return String.format("INV-%04d", id);
        }
    }

    private final Map<Integer, Bill> bills = new ConcurrentHashMap<>();
    private final AtomicInteger nextId = new AtomicInteger(1);

    public Bill createBill(String customer, String phone, List<LineItem> items,
                           BigDecimal discountPercent, BigDecimal taxPercent) {
        if (customer == null || customer.isBlank()) throw new IllegalArgumentException("Customer name is required");
        if (items == null || items.isEmpty()) throw new IllegalArgumentException("Add at least one item");
        checkPercent(discountPercent, "Discount");
        checkPercent(taxPercent, "GST");

        int id = nextId.getAndIncrement();
        Bill bill = new Bill(id, customer.trim(), phone == null ? "" : phone.trim(), List.copyOf(items),
                discountPercent, taxPercent, LocalDateTime.now(java.time.ZoneId.of("Asia/Kolkata")));
        bills.put(id, bill);
        return bill;
    }

    public Optional<Bill> getBill(int id) {
        return Optional.ofNullable(bills.get(id));
    }

    /** Newest bill first. */
    public List<Bill> listBills() {
        List<Bill> list = new ArrayList<>(bills.values());
        list.sort(Comparator.comparingInt(Bill::id).reversed());
        return list;
    }

    public boolean deleteBill(int id) {
        return bills.remove(id) != null;
    }

    public BigDecimal totalSales() {
        return money(bills.values().stream().map(Bill::total).reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    private static void checkPercent(BigDecimal value, String label) {
        if (value == null || value.signum() < 0 || value.compareTo(HUNDRED) > 0) {
            throw new IllegalArgumentException(label + " must be between 0 and 100");
        }
    }

    static BigDecimal money(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }
}
