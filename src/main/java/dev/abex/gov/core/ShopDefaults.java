package dev.abex.gov.core;

/** Immutable setup settings; negative one disables a trading side. Both off is a safe default. */
public record ShopDefaults(int qty, double buy, double sell) {
    public static final ShopDefaults INITIAL = new ShopDefaults(1, -1, -1);

    public ShopDefaults {
        if (qty < 1 || qty > 64) throw new IllegalArgumentException("Quantity must be 1 to 64.");
        validatePrice(buy); validatePrice(sell);
    }

    private static void validatePrice(double value) {
        if (!MoneyAmounts.price(value))
            throw new IllegalArgumentException(MoneyAmounts.HELP + " Maximum 1000000; use - for off.");
    }

    private static int quantity(String text) {
        try { return Integer.parseInt(text); }
        catch (NumberFormatException ex) { throw new IllegalArgumentException("Quantity must be 1 to 64."); }
    }

    private static double price(String text) {
        if (text.equals("-")) return -1;
        try {
            double value = Double.parseDouble(text);
            if (value < 0) throw new NumberFormatException();
            validatePrice(value);
            return value;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(MoneyAmounts.HELP + " Maximum 1000000; use - for off.");
        }
    }

    public ShopDefaults update(String[] pairs) {
        if (pairs.length % 2 != 0) throw new IllegalArgumentException("Use /c shop default [qty N] [buy P|-] [sell P|-].");
        int q = qty; double b = buy, s = sell;
        for (int i = 0; i < pairs.length; i += 2) {
            switch (pairs[i].toLowerCase(java.util.Locale.ROOT)) {
                case "qty" -> q = quantity(pairs[i + 1]);
                case "buy" -> b = price(pairs[i + 1]);
                case "sell" -> s = price(pairs[i + 1]);
                default -> throw new IllegalArgumentException("Unknown default: " + pairs[i] + "; use qty, buy or sell.");
            }
        }
        return new ShopDefaults(q, b, s);
    }

    public ShopDefaults trailing(String[] numbers) {
        if (numbers.length > 3) throw new IllegalArgumentException("Use /c shop create [qty] [buy|-] [sell|-] [city].");
        return new ShopDefaults(numbers.length > 0 ? quantity(numbers[0]) : qty,
                numbers.length > 1 ? price(numbers[1]) : buy, numbers.length > 2 ? price(numbers[2]) : sell);
    }

    public ShopDefaults sign(String quantity, String prices, String lastLine) {
        if (!lastLine.isBlank()) throw new IllegalArgumentException("Leave sign line 4 empty.");
        int q = quantity.isBlank() ? qty : quantity(quantity.trim());
        if (prices.isBlank()) return new ShopDefaults(q, buy, sell);
        String[] sides = prices.trim().split(":", -1);
        if (sides.length != 2 || sides[0].isBlank() || sides[1].isBlank())
            throw new IllegalArgumentException("Sign line 3 must be buy:sell, e.g. 10:4 or 10:-.");
        return new ShopDefaults(q, price(sides[0].trim()), price(sides[1].trim()));
    }
}
