package com.shreyas.url_shortner.util;

public class Base62 {

    private static final String CHARACTERS =
            "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    private static final long MAX_VALUE = power(62, 7) - 1;

    public static String encode(long number) {

        if (number < 0)
            throw new IllegalArgumentException("Number must be 0 or greater");
        if (number > MAX_VALUE)
            throw new IllegalArgumentException("Number must fit in 7 Base62 characters");

        StringBuilder sb = new StringBuilder();

        if (number == 0) {
            sb.append('0');
        }

        while (number > 0) {

            int remainder = (int)(number % 62);

            sb.append(CHARACTERS.charAt(remainder));

            number /= 62;
        }

        return sb.reverse().toString();
    }

    public static long decode(String value) {
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("Value must not be empty");
        }

        long number = 0;
        for (int i = 0; i < value.length(); i++) {
            int digit = CHARACTERS.indexOf(value.charAt(i));
            if (digit < 0 || number > (MAX_VALUE - digit) / 62) {
                throw new IllegalArgumentException("Value is not a valid seven-character Base62 number");
            }
            number = number * 62 + digit;
        }
        return number;
    }

    private static long power(long base, int exponent) {
        long result = 1;
        for (int i = 0; i < exponent; i++) {
            result *= base;
        }
        return result;
    }
}
